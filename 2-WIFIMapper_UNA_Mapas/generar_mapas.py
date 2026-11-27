#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Mapa de cobertura exterior de UNAP WIFI en la UNA Puno.

Una sola superficie IDW (UTM 19S, EPSG:32719) alimenta dos salidas:
  * mapa_calor_unap.html  -> mapa interactivo (Leaflet)
  * mapa_calor_unap.png / .pdf -> figura estática (Matplotlib, 300 dpi)

Uso:
    python generar_mapas.py puntos_idw.csv --salida resultados
"""
from __future__ import annotations

from procesamiento import localizar, preparar, inventario, graficos



import argparse
import base64
import io
import json
import math
import sys
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Optional

RECURSOS = Path(__file__).resolve().parent / "recursos"

import numpy as np
import pandas as pd
import shapely
from pyproj import Transformer
from scipy.spatial import cKDTree
from shapely.geometry import MultiPoint, shape
from shapely.ops import unary_union

CRS_GEO = "EPSG:4326"
CRS_UTM = "EPSG:32719"
TITULO = "Cobertura exterior de UNAP WIFI en la UNA Puno"
FUENTE = "Mediciones de campo de la red UNAP WIFI (puntos_idw.csv)"

# ---------------------------------------------------------------------------
# Categorías: única fuente de verdad para HTML, PNG y PDF.
# Se evalúan en orden; `minimo=None` recoge todo lo que quede por debajo.
# ---------------------------------------------------------------------------
CATEGORIAS = [
    dict(id="aceptable", nombre="Aceptable", minimo=-70.0, color="#2e9e4f",
         color_nombre="Verde", rango="≥ −70 dBm"),
    dict(id="debil", nombre="Débil", minimo=-80.0, color="#f2c230",
         color_nombre="Amarillo", rango="≥ −80 y < −70 dBm"),
    dict(id="muy_debil", nombre="Muy débil", minimo=None, color="#d7301f",
         color_nombre="Rojo", rango="< −80 dBm"),
]
SIN_ESTIMACION = "Sin estimación"


def clasificar(valores) -> np.ndarray:
    """Código por valor: 0 = sin valor (NaN), 1 = Aceptable, 2 = Débil, 3 = Muy débil."""
    v = np.asarray(valores, dtype=float)
    cod = np.zeros(v.shape, dtype=np.uint8)
    ok = np.isfinite(v)
    cod[ok] = len(CATEGORIAS)
    for k in range(len(CATEGORIAS) - 1, -1, -1):
        minimo = CATEGORIAS[k]["minimo"]
        if minimo is not None:
            cod[ok & (v >= minimo)] = k + 1
    return cod


def hex_a_rgb(h: str) -> tuple[int, int, int]:
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


# ---------------------------------------------------------------------------
# Configuración
# ---------------------------------------------------------------------------
@dataclass
class ConfigIDW:
    potencia: float = 2.0
    vecinos: int = 8
    radio_m: float = 60.0
    min_vecinos: int = 3
    dist_max_m: float = 30.0
    celda_m: float = 3.0
    poligono: Optional[str] = None  # GeoJSON WGS84 opcional (máscara adicional)


# ---------------------------------------------------------------------------
# 1. Lectura y validación
# ---------------------------------------------------------------------------
COLUMNAS = ["punto_id", "visita_id", "referencia", "lat", "lon", "rssi_dbm",
            "escaneos_con_deteccion", "estado_original", "origen", "precision_gps_m"]
RSSI_MIN, RSSI_MAX = -120.0, 0.0       # rango físico razonable de un RSSI Wi-Fi (dBm)
DIST_ATIPICA_M = 1500.0                # distancia al centro a partir de la cual se advierte


def leer_y_validar(ruta: Path, esperados: Optional[int]):
    """Devuelve (DataFrame de puntos elegibles, informe)."""
    hallazgos: list[dict] = []

    def reg(nivel, codigo, detalle, filas=None):
        hallazgos.append(dict(nivel=nivel, codigo=codigo, detalle=detalle,
                              filas=[int(f) for f in (filas if filas is not None else [])]))

    raw = pd.read_csv(ruta, encoding="utf-8-sig", dtype=str, keep_default_na=False)
    raw.columns = [c.strip() for c in raw.columns]
    faltan = [c for c in COLUMNAS if c not in raw.columns]
    if faltan:
        raise SystemExit(f"ERROR: faltan columnas en el CSV: {faltan}")
    n_leidas = len(raw)
    df = raw[COLUMNAS].copy()
    df["fila_csv"] = np.arange(2, n_leidas + 2)  # la fila 1 es el encabezado

    for c in ("punto_id", "visita_id", "lat", "lon", "rssi_dbm",
              "escaneos_con_deteccion", "precision_gps_m"):
        df[c] = pd.to_numeric(df[c].str.strip().replace("", np.nan), errors="coerce")
    for c in ("referencia", "estado_original", "origen"):
        df[c] = df[c].str.strip()

    excluir = pd.Series(False, index=df.index)

    # Identificadores
    sin_id = df["punto_id"].isna() | (df["punto_id"] % 1 != 0)
    if sin_id.any():
        reg("ERROR", "id_invalido", "punto_id vacío o no entero; fila excluida.", df.loc[sin_id, "fila_csv"])
        excluir |= sin_id
    dup = df["punto_id"].duplicated(keep="first") & ~sin_id
    if dup.any():
        reg("ERROR", "id_duplicado",
            f"punto_id repetido (ids {sorted(df.loc[dup, 'punto_id'].astype(int).unique())}); "
            "se conserva la primera aparición.", df.loc[dup, "fila_csv"])
        excluir |= dup
    if df["referencia"].duplicated().any():
        reg("ADVERTENCIA", "referencia_duplicada", "Hay referencias repetidas.",
            df.loc[df["referencia"].duplicated(keep=False), "fila_csv"])
    if df["visita_id"].dropna().duplicated().any():
        reg("ADVERTENCIA", "visita_duplicada", "Hay visita_id repetidos.",
            df.loc[df["visita_id"].duplicated(keep=False), "fila_csv"])

    mal_visita = df.visita_id.isna() | df.visita_id.mod(1).ne(0)
    excluir |= mal_visita
    if mal_visita.any():
        reg("ERROR", "visita_invalida", "Identificador de visita inválido.", df.loc[mal_visita, "fila_csv"])

    # Coordenadas
    mal_coord = (df["lat"].isna() | df["lon"].isna()
                 | ~df["lat"].between(-90, 90) | ~df["lon"].between(-180, 180))
    if mal_coord.any():
        reg("ERROR", "coordenada_invalida", "lat/lon vacías, no numéricas o fuera de rango; fila excluida.",
            df.loc[mal_coord, "fila_csv"])
        excluir |= mal_coord

    # RSSI
    mal_rssi = df["rssi_dbm"].isna() | ~(df["rssi_dbm"] >= RSSI_MIN) | ~(df["rssi_dbm"] < RSSI_MAX)
    if mal_rssi.any():
        reg("ERROR", "rssi_invalido",
            f"rssi_dbm vacío, no numérico o fuera de [{RSSI_MIN:.0f}, {RSSI_MAX:.0f}) dBm; fila excluida.",
            df.loc[mal_rssi, "fila_csv"])
        excluir |= mal_rssi

    # Escaneos
    esc = df["escaneos_con_deteccion"]
    mal_esc = esc.isna() | (esc <= 0) | (esc % 1 != 0)
    if mal_esc.any():
        reg("ERROR", "escaneos_invalidos", "escaneos_con_deteccion no es un entero positivo; fila excluida.",
            df.loc[mal_esc, "fila_csv"])
        excluir |= mal_esc

    # Categóricas y opcionales (no excluyen)
    raros = ~df["origen"].isin(["gps", "plano"])
    if raros.any():
        reg("ADVERTENCIA", "origen_desconocido", "origen distinto de 'gps' o 'plano'.", df.loc[raros, "fila_csv"])
    estados_ok = {"Detectada", "Incompleta"}
    raros = ~df["estado_original"].isin(estados_ok)
    if raros.any():
        reg("ADVERTENCIA", "estado_desconocido", "estado_original inesperado.", df.loc[raros, "fila_csv"])
    inc = df["estado_original"] == "Incompleta"
    inc_ok = inc & ~excluir
    if inc_ok.any():
        reg("INFO", "incompletas_conservadas",
            f"{int(inc_ok.sum())} puntos con estado_original='Incompleta' tienen una lectura válida y se conservan.",
            df.loc[inc_ok, "fila_csv"])
    sin_prec = df["precision_gps_m"].isna()
    if sin_prec.any():
        origenes = df.loc[sin_prec, "origen"].value_counts().to_dict()
        gps_sin = sin_prec & (df["origen"] == "gps")
        reg("INFO", "precision_vacia",
            f"{int(sin_prec.sum())} puntos sin precision_gps_m (origen: {origenes}); dato opcional, no se excluyen.",
            df.loc[sin_prec, "fila_csv"])
        if gps_sin.any():
            reg("ADVERTENCIA", "gps_sin_precision", "Punto con origen 'gps' y sin precisión.", df.loc[gps_sin, "fila_csv"])
    if (df["precision_gps_m"] < 0).any():
        reg("ADVERTENCIA", "precision_negativa", "precision_gps_m negativa.", df.loc[df["precision_gps_m"] < 0, "fila_csv"])

    # Geometría
    vivos = df[~excluir]
    if len(vivos):
        iguales = vivos.duplicated(["lat", "lon"], keep=False)
        if iguales.any():
            reg("ADVERTENCIA", "coordenadas_repetidas",
                "Puntos con coordenadas idénticas (en el IDW pesan como un solo sitio).", vivos.loc[iguales, "fila_csv"])
        tr = Transformer.from_crs(CRS_GEO, CRS_UTM, always_xy=True)
        x, y = tr.transform(vivos["lon"].to_numpy(), vivos["lat"].to_numpy())
        d = np.hypot(x - np.median(x), y - np.median(y))
        lejos = d > DIST_ATIPICA_M
        if lejos.any():
            reg("ADVERTENCIA", "punto_atipico",
                f"Puntos a más de {DIST_ATIPICA_M:.0f} m del centro de la nube (posible error de coordenadas).",
                vivos.loc[lejos, "fila_csv"])
        ids = np.sort(vivos["punto_id"].astype(int).to_numpy())
        huecos = sorted(set(range(ids.min(), ids.max() + 1)) - set(ids.tolist()))
        if huecos:
            reg("INFO", "ids_con_huecos",
                f"Los punto_id no son consecutivos ({len(huecos)} ausentes entre {ids.min()} y {ids.max()}: {huecos}). "
                "La secuencia de IDs no determina el motivo de su ausencia.")

    elegibles = df[~excluir].copy().reset_index(drop=True)
    for c in ("punto_id", "visita_id", "escaneos_con_deteccion"):
        elegibles[c] = elegibles[c].astype(int)

    if esperados is not None and len(elegibles) != esperados:
        causa = "; ".join(f"{h['codigo']}: filas {h['filas']}" for h in hallazgos if h["nivel"] == "ERROR")
        reg("ERROR", "conteo_distinto",
            f"Se esperaban {esperados} puntos y quedaron {len(elegibles)} ({n_leidas} filas leídas). "
            f"Causas: {causa or 'filas leídas distintas de las esperadas'}.")
    elif esperados is not None:
        reg("INFO", "conteo_ok", f"{len(elegibles)} puntos elegibles, igual a los {esperados} esperados.")

    informe = dict(archivo=str(ruta), filas_leidas=int(n_leidas), puntos_elegibles=int(len(elegibles)),
                   puntos_esperados=esperados, hallazgos=hallazgos)
    return elegibles, informe


# ---------------------------------------------------------------------------
# 2. Superficie IDW (UTM 19S)
# ---------------------------------------------------------------------------
@dataclass
class Cuadricula:
    valores: np.ndarray      # (ny, nx) RSSI estimado en dBm (redondeado a 0,1); NaN = sin estimación
    mascara: np.ndarray      # (ny, nx) bool, True = celda estimada
    x0: float                # borde oeste de la cuadrícula (m, UTM)
    y_top: float             # borde norte (m, UTM)
    celda: float
    cfg: ConfigIDW
    limite: str              # descripción del límite de la estimación
    hull_xy: np.ndarray      # vértices de la envolvente (UTM)

    @property
    def ny(self): return self.valores.shape[0]
    @property
    def nx(self): return self.valores.shape[1]
    @property
    def extent(self):  # (xmin, xmax, ymin, ymax)
        return (self.x0, self.x0 + self.nx * self.celda, self.y_top - self.ny * self.celda, self.y_top)
    @property
    def codigos(self): return clasificar(self.valores)


def _poligono_utm(ruta: str):
    with open(ruta, encoding="utf-8") as f:
        gj = json.load(f)
    if gj.get("type") == "FeatureCollection":
        geoms = [shape(ft["geometry"]) for ft in gj["features"]]
    elif gj.get("type") == "Feature":
        geoms = [shape(gj["geometry"])]
    else:
        geoms = [shape(gj)]
    tr = Transformer.from_crs(CRS_GEO, CRS_UTM, always_xy=True)
    return shapely.transform(unary_union(geoms), lambda c: np.column_stack(tr.transform(c[:, 0], c[:, 1])))


def calcular_idw(df: pd.DataFrame, cfg: ConfigIDW) -> Cuadricula:
    tr = Transformer.from_crs(CRS_GEO, CRS_UTM, always_xy=True)
    df = df.groupby(["lat", "lon"], as_index=False).rssi_dbm.median()
    px, py = tr.transform(df["lon"].to_numpy(), df["lat"].to_numpy())
    z = df["rssi_dbm"].to_numpy(float)
    pts = np.column_stack([px, py])

    c = cfg.celda_m
    x0 = math.floor(px.min() / c) * c
    x1 = math.ceil(px.max() / c) * c
    y0 = math.floor(py.min() / c) * c
    y1 = math.ceil(py.max() / c) * c
    nx, ny = int(round((x1 - x0) / c)), int(round((y1 - y0) / c))
    xc = x0 + (np.arange(nx) + 0.5) * c
    yc = y1 - (np.arange(ny) + 0.5) * c            # fila 0 = norte
    XC, YC = np.meshgrid(xc, yc)
    celdas = np.column_stack([XC.ravel(), YC.ravel()])

    # Vecinos: hasta k dentro del radio de búsqueda
    k = min(cfg.vecinos, len(pts))
    tree = cKDTree(pts)
    d, idx = tree.query(celdas, k=k, distance_upper_bound=cfg.radio_m)
    d = d.reshape(-1, k)
    idx = idx.reshape(-1, k)
    valido = np.isfinite(d)
    n_vec = valido.sum(axis=1)
    d_min = np.where(valido.any(axis=1), np.where(valido, d, np.inf).min(axis=1), np.inf)

    # Ponderación por distancia inversa (piso de 1 cm para celdas sobre un punto)
    with np.errstate(divide="ignore", invalid="ignore"):
        w = np.where(valido, 1.0 / np.maximum(d, 0.01) ** cfg.potencia, 0.0)
    zv = np.where(valido, z[np.where(valido, idx, 0)], 0.0)
    est = np.where(w.sum(axis=1) > 0, (w * zv).sum(axis=1) / np.where(w.sum(axis=1) > 0, w.sum(axis=1), 1), np.nan)

    # Máscara: envolvente (frontera incluida) + criterios de vecindad (+ polígono opcional)
    hull = MultiPoint(pts).convex_hull
    en_hull = shapely.intersects_xy(hull, celdas[:, 0], celdas[:, 1])
    mask = en_hull & (n_vec >= cfg.min_vecinos) & (d_min <= cfg.dist_max_m)
    limite = "Envolvente convexa de los puntos medidos (única geometría disponible)"
    if cfg.poligono:
        poly = _poligono_utm(cfg.poligono)
        mask &= shapely.intersects_xy(poly, celdas[:, 0], celdas[:, 1])
        limite = "Polígono del área de estudio, además de la envolvente y los criterios de vecindad"

    est = np.where(mask, np.round(est, 1), np.nan).reshape(ny, nx)
    hull_xy = np.array(hull.exterior.coords) if hull.geom_type == "Polygon" else np.empty((0, 2))
    return Cuadricula(valores=est, mascara=mask.reshape(ny, nx), x0=x0, y_top=y1, celda=c,
                      cfg=cfg, limite=limite, hull_xy=hull_xy)


# ---------------------------------------------------------------------------
# Capa web: la misma cuadrícula UTM remuestreada (vecino más próximo) a un
# ráster uniforme en Web Mercator, que es como Leaflet coloca un ImageOverlay.
# ---------------------------------------------------------------------------
def _merc_y(lat_deg):
    return np.log(np.tan(np.pi / 4 + np.radians(lat_deg) / 2))


def _lat_de_merc(y):
    return np.degrees(2 * np.arctan(np.exp(y)) - np.pi / 2)


def raster_web(g: Cuadricula, resolucion_m: Optional[float] = None):
    """Devuelve (codigos[h,w], (sur, oeste, norte, este))."""
    res = resolucion_m or g.celda / 3.0
    xmin, xmax, ymin, ymax = g.extent
    inv = Transformer.from_crs(CRS_UTM, CRS_GEO, always_xy=True)
    lon_c, lat_c = inv.transform([xmin, xmax, xmin, xmax], [ymin, ymin, ymax, ymax])
    oeste, este, sur, norte = min(lon_c), max(lon_c), min(lat_c), max(lat_c)
    lat0 = (sur + norte) / 2
    w = int(math.ceil((este - oeste) * 111320.0 * math.cos(math.radians(lat0)) / res))
    h = int(math.ceil((norte - sur) * 110574.0 / res))
    lons = oeste + (np.arange(w) + 0.5) / w * (este - oeste)
    ym0, ym1 = _merc_y(norte), _merc_y(sur)
    lats = _lat_de_merc(ym0 + (np.arange(h) + 0.5) / h * (ym1 - ym0))
    LON, LAT = np.meshgrid(lons, lats)
    fwd = Transformer.from_crs(CRS_GEO, CRS_UTM, always_xy=True)
    E, N = fwd.transform(LON.ravel(), LAT.ravel())
    i = np.floor((np.asarray(E) - g.x0) / g.celda).astype(int)
    j = np.floor((g.y_top - np.asarray(N)) / g.celda).astype(int)
    dentro = (i >= 0) & (i < g.nx) & (j >= 0) & (j < g.ny)
    cod = np.zeros(h * w, dtype=np.uint8)
    cod[dentro] = g.codigos[j[dentro], i[dentro]]
    return cod.reshape(h, w), (sur, oeste, norte, este)


def codigos_a_rgba(cod: np.ndarray, alpha: int = 255) -> np.ndarray:
    rgba = np.zeros(cod.shape + (4,), dtype=np.uint8)   # 0 -> transparente
    for k, cat in enumerate(CATEGORIAS, start=1):
        m = cod == k
        rgba[m, :3] = hex_a_rgb(cat["color"])
        rgba[m, 3] = alpha
    return rgba


def verificar_alineacion(df: pd.DataFrame, g: Cuadricula, cod: np.ndarray, bounds) -> dict:
    """Cada punto medido debe caer, en el ráster web, sobre la categoría de su celda UTM.

    El ráster web tiene píxeles de ~1 m (celda/3): un punto a menos de medio píxel del borde de
    su celda puede caer en el píxel de la celda vecina. Por eso se acepta el código de cualquier
    celda tocada por el píxel (±medio píxel) y se informa aparte la coincidencia estricta.
    """
    sur, oeste, norte, este = bounds
    h, w = cod.shape
    tr = Transformer.from_crs(CRS_GEO, CRS_UTM, always_xy=True)
    E, N = tr.transform(df["lon"].to_numpy(), df["lat"].to_numpy())

    def codigo_utm(e, n):
        i = np.floor((e - g.x0) / g.celda).astype(int)
        j = np.floor((g.y_top - n) / g.celda).astype(int)
        ok = (i >= 0) & (i < g.nx) & (j >= 0) & (j < g.ny)
        return np.where(ok, g.codigos[np.clip(j, 0, g.ny - 1), np.clip(i, 0, g.nx - 1)], 0)

    esperado = codigo_utm(E, N)
    medio_px = g.celda / 3.0 / 2.0 * 1.05
    toleradas = [codigo_utm(E + dx, N + dy) for dx in (-medio_px, 0, medio_px) for dy in (-medio_px, 0, medio_px)]
    px = np.floor((df["lon"].to_numpy() - oeste) / (este - oeste) * w).astype(int)
    ym0, ym1 = _merc_y(norte), _merc_y(sur)
    py = np.floor((ym0 - _merc_y(df["lat"].to_numpy())) / (ym0 - ym1) * h).astype(int)
    obtenido = cod[np.clip(py, 0, h - 1), np.clip(px, 0, w - 1)]
    en_tolerancia = np.zeros(len(df), dtype=bool)
    for t in toleradas:
        en_tolerancia |= (t == obtenido)
    return dict(puntos=int(len(df)),
                discrepancias=int((~en_tolerancia).sum()),
                diferencias_por_borde_de_pixel=int(((esperado != obtenido) & en_tolerancia).sum()),
                puntos_en_celda_estimada=int((esperado > 0).sum()))


# ---------------------------------------------------------------------------
# 3. HTML interactivo
# ---------------------------------------------------------------------------
CSS = r"""
html,body{height:100%;margin:0}
.leaflet-container{font-family:system-ui,"Segoe UI",Roboto,Helvetica,Arial,sans-serif}
.capa-idw{image-rendering:pixelated;image-rendering:crisp-edges}
#panel{position:absolute;z-index:1000;top:12px;left:12px;width:324px;max-height:calc(100% - 24px);
 display:flex;flex-direction:column;background:#fff;color:#1c2a35;border:1px solid #c9d2d9;border-radius:10px;
 box-shadow:0 3px 16px rgba(18,32,43,.25);font:14px/1.45 system-ui,"Segoe UI",Roboto,Helvetica,Arial,sans-serif}
#panel header{display:flex;align-items:center;gap:10px;padding:10px 12px;border-bottom:1px solid #e1e7ec}
#panel header .tit{flex:1;min-width:0}
#panel h1{font-size:15px;line-height:1.25;margin:0;font-weight:700}
#panel header p{margin:1px 0 0;font-size:12px;color:#51616e}
#btn-panel{flex:none;border:1px solid #b7c2cb;background:#f3f6f8;color:#1c2a35;border-radius:8px;
 padding:7px 11px;font:600 13px system-ui,sans-serif;cursor:pointer;min-height:36px}
#btn-panel:hover{background:#e7edf1}
.mini-leyenda{display:none;gap:10px;flex-wrap:wrap;font-size:12px;margin-top:4px}
.mini-leyenda span{display:inline-flex;align-items:center;gap:4px}
.cuerpo{overflow-y:auto;padding:2px 12px 12px;-webkit-overflow-scrolling:touch}
#panel.colapsado .cuerpo{display:none}
#panel.colapsado header{border-bottom:0}
.cuerpo section{padding:10px 0;border-bottom:1px solid #edf1f4}
.cuerpo h2{font-size:13.5px;margin:0 0 6px;font-weight:700}
.sw{display:inline-block;width:14px;height:14px;border-radius:3px;border:1px solid rgba(0,0,0,.35);flex:none;vertical-align:-2px}
.sw.sin{background:repeating-linear-gradient(45deg,#fff 0 3px,#b9c1c8 3px 4px);border-style:dashed}
.total{font-size:22px;font-weight:700;margin:0 0 4px}
.total small{font-size:13px;font-weight:400;color:#51616e}
.cnt{display:flex;align-items:center;gap:8px;padding:2px 0}
.cnt b{margin-left:auto;font-variant-numeric:tabular-nums}
.ley{display:grid;grid-template-columns:auto 1fr;gap:5px 8px;align-items:center;font-size:13px}
.ley small{display:block;color:#51616e;font-size:12px}
.nota{font-size:12px;color:#51616e;margin:6px 0 0}
#q{width:100%;box-sizing:border-box;padding:9px 10px;font-size:15px;border:1px solid #aab6c0;border-radius:8px}
#res{list-style:none;margin:6px 0 0;padding:0;max-height:180px;overflow:auto}
#res button{display:block;width:100%;text-align:left;border:0;background:none;padding:7px 6px;border-radius:6px;font:13px system-ui,sans-serif;color:#1c2a35;cursor:pointer}
#res button:hover,#res button:focus{background:#e9f1f7;outline:none}
#res .vacio{font-size:12.5px;color:#51616e;padding:4px 6px}
.chk{display:flex;align-items:center;gap:8px;padding:3px 0;font-size:13.5px;cursor:pointer}
.chk input{width:18px;height:18px;margin:0}
.fila-chk{display:flex;gap:14px;flex-wrap:wrap}
#mostrando{font-size:12.5px;color:#51616e;margin-top:6px}
#op{width:100%}
details summary{cursor:pointer;font-weight:700;font-size:13.5px;padding:2px 0}
details table{border-collapse:collapse;width:100%;font-size:12.5px;margin-top:6px}
details td{padding:3px 0;vertical-align:top;border-bottom:1px solid #f0f3f5}
details td:first-child{color:#51616e;padding-right:8px;width:46%}
.btn-campus{background:#fff;border:2px solid rgba(0,0,0,.25);border-radius:6px;padding:8px 11px;font:600 13px system-ui,sans-serif;color:#1c2a35;cursor:pointer;min-height:40px;box-shadow:none}
.btn-campus:hover{background:#f1f4f6}
.ficha{min-width:190px;font:13.5px/1.45 system-ui,"Segoe UI",sans-serif;color:#1c2a35}
.ficha h3{margin:0 0 2px;font-size:14.5px;line-height:1.3;word-break:break-word}
.ficha .sub{color:#51616e;font-size:12px;margin-bottom:6px}
.ficha .fila{display:flex;justify-content:space-between;gap:12px;padding:2px 0;border-top:1px solid #eef1f4}
.ficha .k{color:#51616e}
.ficha .v{font-weight:600;text-align:right}
.ficha .chip-cat{display:inline-flex;align-items:center;gap:5px}
.tt{font:600 12.5px system-ui,sans-serif}
.leaflet-control-layers{font-size:13.5px}
.leaflet-control-layers label{padding:3px 0}
@media (max-width:700px){
 #panel{top:auto;left:0;right:0;bottom:0;width:auto;max-height:56vh;border-radius:14px 14px 0 0;border-width:1px 0 0}
 #panel.colapsado .mini-leyenda{display:flex}
 .leaflet-control-layers-toggle{width:40px;height:40px}
}
@media (prefers-reduced-motion:reduce){*{transition:none!important;animation:none!important}}
"""

PANEL_HTML = r"""
<aside id="panel" aria-label="Panel de información">
 <header>
  <div class="tit">
   <h1>Cobertura exterior UNAP WIFI</h1>
   <p>Campus de la UNA Puno · RSSI en dBm</p>
   <div class="mini-leyenda" id="mini-ley"></div>
  </div>
  <button id="btn-panel" type="button" aria-expanded="true" aria-controls="cuerpo">Ocultar</button>
 </header>
 <div class="cuerpo" id="cuerpo">
  <section>
   <h2>Buscar punto</h2>
   <input id="q" type="search" placeholder="ID o referencia" autocomplete="off" aria-label="Buscar por ID o referencia">
   <ul id="res" aria-live="polite"></ul>
  </section>
  <section>
   <h2>Puntos medidos</h2>
   <p class="total" id="total"></p>
   <div id="conteos"></div>
  </section>
  <section>
   <h2>Leyenda</h2>
   <div class="ley" id="leyenda"></div>
   <p class="nota" id="nota-limite"></p>
  </section>
  <section>
   <h2>Filtrar marcadores</h2>
   <div id="f-cats"></div>
   <div class="nota" style="margin:6px 0 2px">Escaneos con detección</div>
   <div class="fila-chk" id="f-scans"></div>
   <div id="mostrando"></div>
   <p class="nota">Los filtros solo afectan a los marcadores; la superficie usa todos los puntos.</p>
  </section>
  <section>
   <h2><label for="op">Opacidad de la cobertura</label></h2>
   <input id="op" type="range" min="0" max="100" value="70">
  </section>
  <section><button id="abrir-inv" type="button">Ver inventario de zonas candidatas</button><dialog id="inventario" aria-labelledby="inv-titulo"><button id="cerrar-inv" type="button" style="float:right">Cerrar</button><h2 id="inv-titulo">Inventario de zonas candidatas</h2><label>Buscar zona o ID de punto <input type="search" id="busca-zona"></label>
   <p id="regla" class="nota"></p><div class="inv"><table><thead><tr><th>Zona</th><th>Puntos</th><th>Débil</th><th>Muy débil</th><th>Mín.</th><th>Mediana</th><th>Máx.</th><th>IDs</th></tr></thead><tbody id="zonas"></tbody></table></div>
   <p class="nota">RSSI en dBm. Selecciona un código para ubicar sus puntos.</p></dialog></section>
  <section style="border-bottom:0">
   <details>
    <summary>Método</summary>
    <table id="metodo"></table>
   </details>
  </section>
 </div>
</aside>
"""

JS = r"""
(function () {
'use strict';
var map = __MAPA__;
var CFG = __CFG__;
var CATS = CFG.categorias;
var DESKTOP_MIN = 701;

/* ---------- utilidades (el texto del CSV siempre entra como textContent) ---------- */
function h(tag, cls, text) { var e = document.createElement(tag); if (cls) e.className = cls; if (text !== undefined) e.textContent = text; return e; }
function norm(s) { return String(s).normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().trim(); }
function clasificar(v) {
  if (v === null || v === undefined || isNaN(v)) return null;
  for (var i = 0; i < CATS.length; i++) { if (CATS[i].minimo === null || v >= CATS[i].minimo) return CATS[i]; }
  return null;
}
function fmtMedido(v) { return (Number.isInteger(v) ? String(v) : v.toFixed(1)) + ' dBm'; }
function fmtEst(v) { return v.toFixed(1) + ' dBm'; }
function swatch(color) { var s = h('i', 'sw'); s.style.background = color; return s; }
function fila(k, v) {
  var r = h('div', 'fila'); r.appendChild(h('span', 'k', k));
  var s = h('span', 'v'); if (v instanceof Node) s.appendChild(v); else s.textContent = v; r.appendChild(s); return r;
}
function chipCat(c) { var s = h('span', 'chip-cat'); s.appendChild(swatch(c.color)); s.appendChild(document.createTextNode(c.nombre)); return s; }

/* ---------- UTM 19S (WGS84) en JavaScript: series de Krüger ---------- */
var UTM = (function () {
  var a = 6378137.0, f = 1 / 298.257223563, k0 = 0.9996, lon0 = -69 * Math.PI / 180;
  var n = f / (2 - f), n2 = n * n, n3 = n2 * n, n4 = n3 * n;
  var A = a / (1 + n) * (1 + n2 / 4 + n4 / 64);
  var al = [n / 2 - 2 * n2 / 3 + 5 * n3 / 16, 13 * n2 / 48 - 3 * n3 / 5, 61 * n3 / 240];
  var q = 2 * Math.sqrt(n) / (1 + n);
  return function (lat, lon) {
    var phi = lat * Math.PI / 180, lam = lon * Math.PI / 180 - lon0, s = Math.sin(phi);
    var t = Math.sinh(Math.atanh(s) - q * Math.atanh(q * s));
    var xi0 = Math.atan2(t, Math.cos(lam)), eta0 = Math.atanh(Math.sin(lam) / Math.sqrt(1 + t * t));
    var xi = xi0, eta = eta0;
    for (var j = 1; j <= 3; j++) {
      xi += al[j - 1] * Math.sin(2 * j * xi0) * Math.cosh(2 * j * eta0);
      eta += al[j - 1] * Math.cos(2 * j * xi0) * Math.sinh(2 * j * eta0);
    }
    return [500000 + k0 * A * eta, (lat < 0 ? 10000000 : 0) + k0 * A * xi];
  };
})();

/* ---------- cuadrícula IDW compartida (décimas de dBm, Int16) ---------- */
var G = CFG.grid;
var bin = atob(G.b64), u8 = new Uint8Array(bin.length);
for (var i0 = 0; i0 < bin.length; i0++) u8[i0] = bin.charCodeAt(i0);
var VALS = new Int16Array(u8.buffer);
function valorEnCelda(lat, lon) {
  var en = UTM(lat, lon);
  var i = Math.floor((en[0] - G.x0) / G.celda), j = Math.floor((G.yTop - en[1]) / G.celda);
  if (i < 0 || j < 0 || i >= G.nx || j >= G.ny) return null;
  var t = VALS[j * G.nx + i];
  return t === G.nodata ? null : t / 10;
}

/* ---------- panel y geometría ---------- */
var panel = document.getElementById('panel');
function esEscritorio() { return window.innerWidth >= DESKTOP_MIN; }
function ajustarControles() {
  var bl = document.querySelector('.leaflet-bottom.leaflet-left'), br = document.querySelector('.leaflet-bottom.leaflet-right');
  if (!bl || !br) return;
  if (esEscritorio()) {
    bl.style.left = (panel.classList.contains('colapsado') ? 12 : panel.offsetWidth + 24) + 'px'; bl.style.bottom = '0px'; br.style.bottom = '0px';
  } else {
    bl.style.left = '0px'; bl.style.bottom = panel.offsetHeight + 'px'; br.style.bottom = panel.offsetHeight + 'px';
  }
}
function margenes() {
  if (esEscritorio()) {
    var izq = panel.classList.contains('colapsado') ? 24 : panel.offsetWidth + 36;
    return { tl: [izq, 24], br: [64, 24] };
  }
  return { tl: [16, 16], br: [16, panel.offsetHeight + 16] };
}
function encuadrarCampus() {
  var m = margenes();
  map.fitBounds(CFG.vista, { paddingTopLeft: m.tl, paddingBottomRight: m.br, animate: false });
}
function abrir(latlng, contenido) {
  var m = margenes();
  L.popup({ maxWidth: 280, autoPanPaddingTopLeft: [m.tl[0], esEscritorio() ? 60 : 200], autoPanPaddingBottomRight: [20, esEscritorio() ? 24 : m.br[1]] })
    .setLatLng(latlng).setContent(contenido).openOn(map);
}

/* ---------- panes y capas ---------- */
map.createPane('cobertura'); map.getPane('cobertura').style.zIndex = 350;
var capaIDW = L.imageOverlay(CFG.overlay.url, CFG.overlay.bounds,
  { opacity: 0.7, pane: 'cobertura', className: 'capa-idw', alt: 'Cobertura estimada por IDW', interactive: false }).addTo(map);
var capaPuntos = L.layerGroup().addTo(map);

/* ---------- marcadores ---------- */
function contenidoPunto(p) {
  var c = clasificar(p.rssi), d = h('div', 'ficha');
  d.appendChild(h('h3', null, p.ref));
  d.appendChild(h('div', 'sub', 'Punto ' + p.id));
  d.appendChild(fila('Categoría', chipCat(c)));
  d.appendChild(fila('RSSI medido', fmtMedido(p.rssi)));
  d.appendChild(fila('Escaneos con detección', String(p.scans)));
  var org = p.origen === 'gps' ? 'GPS' : (p.origen === 'plano' ? 'Plano' : p.origen);
  if (p.prec !== null) org += ' (±' + p.prec.toFixed(1) + ' m)';
  d.appendChild(fila('Origen de la ubicación', org));
  if (p.estado) d.appendChild(fila('Estado original', p.estado));
  return d;
}
var marcadores = CFG.puntos.map(function (p) {
  var c = clasificar(p.rssi);
  var m = L.circleMarker([p.lat, p.lon], { radius: 7, color: '#14212b', weight: 1.8, fillColor: c.color,
    fillOpacity: 1, bubblingMouseEvents: false });
  var tt = h('span', 'tt', 'ID ' + p.id + ' · ' + fmtMedido(p.rssi));
  m.bindTooltip(tt, { direction: 'top', offset: [0, -6] });
  m.on('click', function () { abrir(m.getLatLng(), contenidoPunto(p)); });
  m._p = p; m._cat = c.id;
  return m;
});

/* ---------- consulta de la superficie ---------- */
map.on('click', function (e) {
  if (!map.hasLayer(capaIDW)) return;
  var v = valorEnCelda(e.latlng.lat, e.latlng.lng), d = h('div', 'ficha');
  if (v === null) {
    d.appendChild(h('h3', null, 'Sin estimación'));
    d.appendChild(h('div', 'sub', 'Esta zona queda fuera de la máscara de la superficie IDW.'));
  } else {
    d.appendChild(h('h3', null, 'Cobertura estimada por IDW'));
    d.appendChild(fila('RSSI estimado', fmtEst(v)));
    d.appendChild(fila('Categoría', chipCat(clasificar(v))));
  }
  abrir(e.latlng, d);
});

/* ---------- controles del mapa ---------- */
map.zoomControl.setPosition('topright');
L.control.scale({ metric: true, imperial: false, position: 'bottomleft', maxWidth: 140 }).addTo(map);
var Campus = L.Control.extend({
  options: { position: 'topright' },
  onAdd: function () {
    var b = L.DomUtil.create('button', 'btn-campus'); b.type = 'button'; b.textContent = 'Volver a la vista del campus';
    b.setAttribute('aria-label', 'Volver a la vista del campus');
    L.DomEvent.disableClickPropagation(b); L.DomEvent.on(b, 'click', encuadrarCampus); return b;
  }
});
map.addControl(new Campus());
var ovl = {}; ovl['Cobertura estimada por IDW'] = capaIDW; ovl['Puntos medidos'] = capaPuntos;
L.control.layers(null, ovl, { collapsed: !esEscritorio(), position: 'topright' }).addTo(map);

var dialogo=document.getElementById('inventario');
document.getElementById('abrir-inv').onclick=()=>dialogo.showModal();
document.getElementById('cerrar-inv').onclick=()=>dialogo.close();
document.getElementById('busca-zona').oninput=function(){
  var q=this.value.trim().toUpperCase();
  Array.from(document.getElementById('zonas').rows).forEach(function(row){
    row.hidden=!!q && !row.cells[0].textContent.includes(q) &&
      !row.cells[7].textContent.split(', ').includes(q);
  });
};
var seleccion=L.layerGroup().addTo(map);
document.getElementById('regla').textContent=CFG.zonas.length+' grupos. Se enlazan puntos medidos por debajo de −70 dBm separados hasta '+CFG.distancia+' m. Incluye puntos aislados.';
CFG.zonas.forEach(function(z){
  var row=h('tr'), cell=h('td'), btn=h('button',null,z.zona);
  btn.onclick=function(){
    dialogo.close();seleccion.clearLayers();
    var ids=z.ids.split(', ').map(Number);
    var coords=CFG.puntos.filter(p=>ids.includes(p.id)).map(p=>[p.lat,p.lon]);
    coords.forEach(ll=>L.circleMarker(ll,{radius:11,color:'#26395a',fill:false,interactive:false}).addTo(seleccion));
    var m=margenes();map.fitBounds(coords,{maxZoom:19,paddingTopLeft:m.tl,paddingBottomRight:m.br});
  };
  cell.appendChild(btn);row.appendChild(cell);
  ['puntos','debiles','muy_debiles','min_dbm','mediana_dbm','max_dbm','ids'].forEach(k=>row.appendChild(h('td',null,z[k])));
  document.getElementById('zonas').appendChild(row);
});
/* ---------- panel: contenidos ---------- */
document.getElementById('total').appendChild(document.createTextNode(String(CFG.conteos.total) + ' '));
document.getElementById('total').appendChild(h('small', null, 'puntos en el CSV'));
var cont = document.getElementById('conteos'), ley = document.getElementById('leyenda'), mini = document.getElementById('mini-ley');
CATS.forEach(function (c) {
  var r = h('div', 'cnt'); r.appendChild(swatch(c.color)); r.appendChild(h('span', null, c.nombre));
  r.appendChild(h('b', null, String(CFG.conteos[c.id]))); cont.appendChild(r);
  ley.appendChild(swatch(c.color));
  var t = h('div'); t.appendChild(h('strong', null, c.nombre + ' · ' + c.rango)); t.appendChild(h('small', null, c.color_nombre + ' · RSSI estimado y medido'));
  ley.appendChild(t);
  var ms = h('span'); ms.appendChild(swatch(c.color)); ms.appendChild(document.createTextNode(c.nombre)); mini.appendChild(ms);
});
ley.appendChild(h('i', 'sw sin'));
var tsin = h('div'); tsin.appendChild(h('strong', null, 'Sin estimación · celda fuera de la máscara')); tsin.appendChild(h('small', null, 'Transparente (se ve el mapa base)'));
ley.appendChild(tsin);
document.getElementById('nota-limite').textContent = 'Límite de la estimación: ' + CFG.limite + '.';
var mt = document.getElementById('metodo');
CFG.params.forEach(function (kv) { var tr = document.createElement('tr'); tr.appendChild(h('td', null, kv[0])); tr.appendChild(h('td', null, kv[1])); mt.appendChild(tr); });

/* ---------- filtros ---------- */
var fcats = {}, fscans = {};
var fc = document.getElementById('f-cats'), fs = document.getElementById('f-scans');
function casilla(texto, sw, estado, clave, destino) {
  var l = h('label', 'chk'); var i = document.createElement('input'); i.type = 'checkbox'; i.checked = true; estado[clave] = true;
  i.addEventListener('change', function () { estado[clave] = i.checked; aplicarFiltros(); });
  l.appendChild(i); if (sw) l.appendChild(swatch(sw)); l.appendChild(document.createTextNode(texto)); destino.appendChild(l); return i;
}
var inCat = {}, inScan = {};
CATS.forEach(function (c) { inCat[c.id] = casilla(c.nombre + ' (' + CFG.conteos[c.id] + ')', c.color, fcats, c.id, fc); });
CFG.escaneos.forEach(function (n) { inScan[n] = casilla(n + (n === 1 ? ' escaneo' : ' escaneos'), null, fscans, n, fs); });
function aplicarFiltros() {
  var vis = 0;
  marcadores.forEach(function (m) {
    var ok = fcats[m._cat] && fscans[m._p.scans];
    if (ok) { capaPuntos.addLayer(m); vis++; } else { capaPuntos.removeLayer(m); }
  });
  document.getElementById('mostrando').textContent = 'Mostrando ' + vis + ' de ' + marcadores.length + ' puntos';
}
aplicarFiltros();

/* ---------- búsqueda ---------- */
var q = document.getElementById('q'), res = document.getElementById('res');
function buscar(t) {
  t = norm(t); if (!t) return [];
  var exactos = [], resto = [];
  marcadores.forEach(function (m) {
    var p = m._p, id = String(p.id), r = norm(p.ref);
    if (id === t) exactos.push(m); else if (id.indexOf(t) === 0 || r.indexOf(t) !== -1) resto.push(m);
  });
  return exactos.concat(resto);
}
function irA(m) {
  var p = m._p;
  if (!fcats[m._cat]) { inCat[m._cat].checked = true; fcats[m._cat] = true; }
  if (!fscans[p.scans]) { inScan[p.scans].checked = true; fscans[p.scans] = true; }
  aplicarFiltros();
  if (!map.hasLayer(capaPuntos)) map.addLayer(capaPuntos);
  var mg = margenes();
  map.setView(m.getLatLng(), Math.max(map.getZoom(), 19), { animate: false });
  if (esEscritorio()) map.panBy([-(mg.tl[0] - 24) / 2, 0], { animate: false }); else map.panBy([0, mg.br[1] / 2 - 8], { animate: false });
  abrir(m.getLatLng(), contenidoPunto(p));
  if (!esEscritorio()) plegar(true);
}
function pintarResultados() {
  res.textContent = '';
  var r = buscar(q.value); if (!q.value.trim()) return;
  if (!r.length) { res.appendChild(h('li', 'vacio', 'Sin coincidencias')); return; }
  r.slice(0, 8).forEach(function (m) {
    var li = document.createElement('li'), b = h('button', null, 'ID ' + m._p.id + ' · ' + m._p.ref + ' · ' + fmtMedido(m._p.rssi));
    b.type = 'button'; b.addEventListener('click', function () { irA(m); }); li.appendChild(b); res.appendChild(li);
  });
  if (r.length > 8) res.appendChild(h('li', 'vacio', '+' + (r.length - 8) + ' más; afina la búsqueda'));
}
q.addEventListener('input', pintarResultados);
q.addEventListener('keydown', function (e) { if (e.key === 'Enter') { var r = buscar(q.value); if (r.length) irA(r[0]); } });

/* ---------- opacidad y plegado del panel ---------- */
document.getElementById('op').addEventListener('input', function (e) { capaIDW.setOpacity(e.target.value / 100); });
var btn = document.getElementById('btn-panel');
function plegar(si) {
  panel.classList.toggle('colapsado', si);
  btn.textContent = si ? (esEscritorio() ? 'Mostrar panel' : 'Mostrar') : (esEscritorio() ? 'Ocultar' : 'Plegar');
  btn.setAttribute('aria-expanded', String(!si)); ajustarControles();
}
btn.addEventListener('click', function () { plegar(!panel.classList.contains('colapsado')); });
L.DomEvent.disableClickPropagation(panel); L.DomEvent.disableScrollPropagation(panel);
window.addEventListener('resize', function () { plegar(panel.classList.contains('colapsado')); });

plegar(!esEscritorio());
encuadrarCampus();
window.__unap = { map: map, marcadores: marcadores, capaIDW: capaIDW, capaPuntos: capaPuntos, valorEnCelda: valorEnCelda, UTM: UTM, CFG: CFG };
})();
"""


def _b64(b: bytes) -> str:
    return base64.b64encode(b).decode("ascii")


def _json_script(obj) -> str:
    return json.dumps(obj, ensure_ascii=True, separators=(",", ":")).replace("</", "<\\/")


def fmt_num(v: float) -> str:
    return f"{v:g}".replace("-", "−")


def conteos_por_categoria(df: pd.DataFrame) -> dict:
    cod = clasificar(df["rssi_dbm"].to_numpy())
    out = {"total": int(len(df))}
    for k, c in enumerate(CATEGORIAS, start=1):
        out[c["id"]] = int((cod == k).sum())
    return out


def parametros_legibles(g: Cuadricula, n_puntos: int) -> list[list[str]]:
    c = g.cfg
    return [
        ["Método", "IDW (distancia inversa ponderada)"],
        ["Potencia", f"{c.potencia:g}"],
        ["Vecinos máximos", str(c.vecinos)],
        ["Radio de búsqueda", f"{c.radio_m:g} m"],
        ["Vecinos mínimos", str(c.min_vecinos)],
        ["Distancia máx. al punto más cercano", f"{c.dist_max_m:g} m"],
        ["Cuadrícula", f"{c.celda_m:g} m ({g.nx} × {g.ny} celdas)"],
        ["Sistema de cálculo", "UTM 19S (EPSG:32719); entrada WGS84 (EPSG:4326)"],
        ["Límite de la estimación", g.limite],
        ["Valor de entrada", "rssi_dbm (mediana del mejor RSSI por escaneo)"],
        ["Puntos usados", f"{n_puntos} (todos participan; los filtros no alteran la superficie)"],
        ["Redondeo", "RSSI estimado a 0,1 dBm antes de clasificar"],
    ]


def construir_html(df: pd.DataFrame, g: Cuadricula, ruta: Path, cod_web, bounds_web, zonas, distancia) -> None:
    from PIL import Image

    # PNG de la capa (RGBA, celdas excluidas transparentes)
    buf = io.BytesIO()
    Image.fromarray(codigos_a_rgba(cod_web)).save(buf, format="PNG", optimize=True)
    sur, oeste, norte, este = bounds_web

    # Cuadrícula numérica (décimas de dBm, Int16 little-endian) para consultar celdas
    NODATA = -32768
    tenths = np.where(g.mascara, np.round(g.valores * 10), NODATA).astype("<i2")

    puntos = [dict(id=int(r.punto_id), ref=r.referencia, lat=float(r.lat), lon=float(r.lon),
                   rssi=float(r.rssi_dbm), scans=int(r.escaneos_con_deteccion), origen=r.origen,
                   estado=r.estado_original,
                   prec=None if pd.isna(r.precision_gps_m) else float(r.precision_gps_m))
              for r in df.itertuples()]
    vista = [[float(df.lat.min()), float(df.lon.min())], [float(df.lat.max()), float(df.lon.max())]]
    cfg_js = dict(
        categorias=CATEGORIAS, puntos=puntos, conteos=conteos_por_categoria(df),
        escaneos=sorted({p["scans"] for p in puntos}), vista=vista, limite=g.limite,
        params=parametros_legibles(g, len(df)),
        grid=dict(x0=g.x0, yTop=g.y_top, celda=g.celda, nx=g.nx, ny=g.ny, nodata=NODATA, b64=_b64(tenths.tobytes())),
        overlay=dict(url="data:image/png;base64," + _b64(buf.getvalue()), bounds=[[sur, oeste], [norte, este]]),
    )

    centro = [(vista[0][0] + vista[1][0]) / 2, (vista[0][1] + vista[1][1]) / 2]
    import re
    css = (RECURSOS / "leaflet.css").read_text()
    for imagen in (RECURSOS / "images").glob("*.png"):
        css = css.replace("images/" + imagen.name, "data:image/png;base64," + _b64(imagen.read_bytes()))
    leaflet = (RECURSOS / "leaflet.js").read_text()
    base = (RECURSOS / "campus.geojson").read_text()
    inicio = f"var mapa = L.map('mapa', {{minZoom:13,maxZoom:21}}).setView({centro},17);"
    inicio += """
    mapa.createPane('cartografia');
    mapa.getPane('cartografia').style.zIndex=250;
    L.geoJSON(BASE, {pane:'cartografia',interactive:false, attribution:'&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>',
      style:function(f){let via=f.properties.tipo==='via', verde=f.properties.tipo==='verde';
      return {color:via?'#c6bbad':verde?'#b0c6ae':'#bdc5cb',weight:via?2:1,
      fillColor:verde?'#d6e6ce':'#d4d9de',fillOpacity:.8};}}).addTo(mapa);
    """.replace("BASE", base)
    cfg_js["zonas"] = zonas.to_dict("records")
    cfg_js["distancia"] = distancia
    js = JS.replace("__MAPA__", "mapa").replace("__CFG__", _json_script(cfg_js))
    html = (f'<!doctype html><html lang="es"><head><meta charset="utf-8"><meta name="viewport" '
            f'content="width=device-width, initial-scale=1"><title>{TITULO}</title><style>{css}\n{CSS}'
            '#inventario{width:min(850px,90vw);max-height:78vh;border:1px solid #ccd5d9;border-radius:12px;padding:18px}#inventario::backdrop{background:#17243288}#inventario .inv{max-height:49vh;margin-top:10px}#inventario table{width:100%;font-variant-numeric:tabular-nums}#inventario th{position:sticky;top:0;background:#eaf0f3}#inventario tr:nth-child(even){background:#f4f7f8}html,body,#mapa{height:100%;margin:0}#mapa{background:#f5f3ee}.inv{overflow:auto}'
            '.inv table{border-collapse:collapse;font-size:12px}.inv td,.inv th{padding:5px;border-bottom:1px solid #ddd}'
            '.inv button{cursor:pointer;color:#134761}</style></head><body><div id="mapa"></div>'
            f'{PANEL_HTML}<script>{leaflet}</script><script>{inicio}\n{js}</script></body></html>')
    ruta.write_text(html, encoding="utf-8")


# ---------------------------------------------------------------------------
# 4. Figura estática
# ---------------------------------------------------------------------------
def construir_figura(df: pd.DataFrame, g: Cuadricula, png: Path, pdf: Path, usar_mapa_base: bool = True) -> dict:
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    from matplotlib.lines import Line2D
    from matplotlib.patches import Patch, Rectangle

    plt.rcParams.update({"font.family": "DejaVu Sans", "hatch.color": "#7d868e", "hatch.linewidth": 0.6,
                         "pdf.fonttype": 42})
    fig = plt.figure(figsize=(12.0, 6.6))
    fig.text(0.018, 0.955, TITULO, fontsize=17, fontweight="bold", va="center", ha="left")
    fig.text(0.018, 0.905, "Superficie IDW del RSSI estimado (dBm) y puntos medidos", fontsize=10.5,
             color="#444", va="center", ha="left")
    ax = fig.add_axes([0.065, 0.085, 0.60, 0.77])
    axp = fig.add_axes([0.685, 0.085, 0.30, 0.80])
    axp.axis("off")

    xmin, xmax, ymin, ymax = g.extent
    margen = 12.0  # m de respiro para que los puntos del borde no queden recortados
    vx0, vx1, vy0, vy1 = xmin - margen, xmax + margen, ymin - margen, ymax + margen
    ax.set_xlim(vx0, vx1); ax.set_ylim(vy0, vy1); ax.set_aspect("equal", adjustable="box", anchor="W")
    ax.set_facecolor("#f1f2ee")

    # Fondo cartográfico tenue (opcional; la figura sigue válida sin él)
    base_ok, motivo = False, ""
    if usar_mapa_base:
        tr = Transformer.from_crs(CRS_GEO, CRS_UTM, always_xy=True)
        for f in json.loads((RECURSOS / "campus.geojson").read_text())["features"]:
            tipo = f["properties"]["tipo"]
            coords = f["geometry"]["coordinates"]
            xy = np.array(coords if tipo == "via" else coords[0])
            x, y = tr.transform(xy[:, 0], xy[:, 1])
            if tipo == "via":
                ax.plot(x, y, color="#c6bbad", lw=.6, zorder=0)
            else:
                ax.fill(x, y, color="#d6e6ce" if tipo == "verde" else "#d4d9de", zorder=0)
        base_ok = True
        ax.set_xlim(vx0, vx1); ax.set_ylim(vy0, vy1)

    # Zonas sin estimación: tinte gris + rayado, siempre reconocibles
    no_est = ~g.mascara
    npad = int(math.ceil(margen / g.celda)) + 1
    pad = np.pad(no_est, npad, constant_values=True)
    xc = g.x0 + (np.arange(-npad, g.nx + npad) + 0.5) * g.celda
    yc = g.y_top - (np.arange(-npad, g.ny + npad) + 0.5) * g.celda
    ax.contourf(xc, yc, pad.astype(float), levels=[0.5, 1.5], colors=["#9aa3aa"], alpha=0.14, zorder=1)
    ax.contourf(xc, yc, pad.astype(float), levels=[0.5, 1.5], colors="none", hatches=["////"], zorder=1.1)

    # Superficie: mismos códigos y colores que la capa web
    rgba = codigos_a_rgba(g.codigos, alpha=205)
    ax.imshow(rgba, extent=(xmin, xmax, ymin, ymax), origin="upper", interpolation="nearest", zorder=2)

    if len(g.hull_xy):
        ax.plot(g.hull_xy[:, 0], g.hull_xy[:, 1], ls=(0, (4, 3)), lw=0.9, color="#3b4650", zorder=3)

    # Puntos medidos
    tr = Transformer.from_crs(CRS_GEO, CRS_UTM, always_xy=True)
    px, py = tr.transform(df["lon"].to_numpy(), df["lat"].to_numpy())
    cods = clasificar(df["rssi_dbm"].to_numpy())
    cols = [CATEGORIAS[c - 1]["color"] for c in cods]
    ax.scatter(px, py, s=20, c=cols, edgecolors="#111111", linewidths=0.7, zorder=5)

    ax.set_xlabel("Este (m, UTM 19S)", fontsize=9)
    ax.set_ylabel("Norte (m, UTM 19S)", fontsize=9)
    ax.tick_params(labelsize=8)
    ax.xaxis.get_major_formatter().set_useOffset(False)
    ax.yaxis.get_major_formatter().set_useOffset(False)
    ax.ticklabel_format(style="plain")
    ax.xaxis.set_major_locator(plt.MultipleLocator(100)); ax.yaxis.set_major_locator(plt.MultipleLocator(100))
    ax.grid(color="#ffffff", alpha=0.5, lw=0.4, zorder=1.5)

    # Barra de escala (100 m) y flecha norte
    ancho = vx1 - vx0
    L = 100.0 if ancho > 450 else 50.0
    bx, by = vx0 + 0.045 * ancho, vy0 + 0.07 * (vy1 - vy0)
    ax.add_patch(Rectangle((bx - 10, by - 10), L + 44, 38, fc="white", ec="none", alpha=0.8, zorder=6))
    ax.add_patch(Rectangle((bx, by), L / 2, 6, fc="black", ec="black", lw=0.8, zorder=7))
    ax.add_patch(Rectangle((bx + L / 2, by), L / 2, 6, fc="white", ec="black", lw=0.8, zorder=7))
    for dx, t in ((0, "0"), (L / 2, f"{L / 2:g}"), (L, f"{L:g} m")):
        ax.text(bx + dx, by + 10, t, ha="center", va="bottom", fontsize=8.5, zorder=8)
    ax.annotate("", xy=(0.955, 0.945), xytext=(0.955, 0.835), xycoords="axes fraction",
                arrowprops=dict(arrowstyle="-|>", color="black", lw=1.6, mutation_scale=16), zorder=8)
    ax.text(0.955, 0.955, "N", transform=ax.transAxes, ha="center", va="bottom", fontsize=12, fontweight="bold",
            bbox=dict(fc="white", ec="none", alpha=0.75, pad=1.2), zorder=8)

    # Panel derecho: leyenda, conteos, método, fuente
    cnt = conteos_por_categoria(df)
    y = 0.995
    axp.text(0, y, "Leyenda · RSSI estimado", fontsize=11.5, fontweight="bold", va="top", transform=axp.transAxes)
    y -= 0.075
    for c in CATEGORIAS:
        axp.add_patch(Rectangle((0, y - 0.034), 0.055, 0.052, fc=c["color"], ec="#222", lw=0.7, transform=axp.transAxes))
        axp.text(0.08, y + 0.021, f"{c['nombre']}  {c['rango']}", fontsize=10.5, va="center", transform=axp.transAxes)
        axp.text(0.08, y - 0.017, f"{c['color_nombre']} · {cnt[c['id']]} puntos medidos", fontsize=8.5, color="#444",
                 va="center", transform=axp.transAxes)
        y -= 0.088
    axp.add_patch(Rectangle((0, y - 0.034), 0.055, 0.052, fc="#9aa3aa", alpha=0.18, ec="#7d868e", lw=0.7, hatch="////",
                            transform=axp.transAxes))
    axp.text(0.08, y + 0.021, "Sin estimación", fontsize=10.5, va="center", transform=axp.transAxes)
    axp.text(0.08, y - 0.017, "Fuera de la máscara (rayado gris)", fontsize=8.5, color="#444", va="center", transform=axp.transAxes)
    y -= 0.088
    axp.scatter([0.0275], [y - 0.008], s=34, c="white", edgecolors="#111", linewidths=0.8, transform=axp.transAxes, clip_on=False)
    axp.text(0.08, y + 0.021, "Punto medido", fontsize=10.5, va="center", transform=axp.transAxes)
    axp.text(0.08, y - 0.017, "Relleno = categoría de su RSSI medido", fontsize=8.5, color="#444", va="center", transform=axp.transAxes)
    y -= 0.075
    axp.plot([0, 0.055], [y - 0.008] * 2, ls=(0, (4, 3)), lw=1.0, color="#3b4650", transform=axp.transAxes)
    axp.text(0.08, y - 0.008, "Envolvente de los puntos (límite)", fontsize=9, va="center", transform=axp.transAxes)
    y -= 0.075

    c = g.cfg
    import textwrap
    metodo = (f"Método: IDW, potencia {c.potencia:g}, hasta {c.vecinos} vecinos, radio de búsqueda {c.radio_m:g} m, "
              f"mínimo {c.min_vecinos} vecinos y máximo {c.dist_max_m:g} m al punto medido más cercano; "
              f"celda de {c.celda_m:g} m en UTM 19S (EPSG:32719). Usa los {cnt['total']} puntos medidos "
              f"(mediana del mejor RSSI por escaneo).")
    metodo = "\n".join(textwrap.wrap(metodo, 50))
    axp.text(0, y, metodo, fontsize=8.8, va="top", linespacing=1.35, color="#222", transform=axp.transAxes)
    fuente = "\n".join(textwrap.wrap(f"Fuente: {FUENTE}.", 52))
    if base_ok:
        fuente += "\nMapa base: © OpenStreetMap contributors."
    axp.text(0, 0.0, fuente, fontsize=8.2, va="bottom", color="#333", linespacing=1.35, transform=axp.transAxes)

    fig.savefig(png, dpi=300, facecolor="white")
    fig.savefig(pdf, dpi=300, facecolor="white")
    plt.close(fig)
    return dict(mapa_base=base_ok, motivo_sin_mapa_base=motivo)


# ---------------------------------------------------------------------------
# Programa principal
# ---------------------------------------------------------------------------
def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Mapa de cobertura exterior de UNAP WIFI (HTML interactivo + figura estática).")
    carpeta_script = Path(__file__).resolve().parent
    ap.add_argument("csv", nargs="?", type=Path, default=None,
                    help="CSV de entrada (por defecto, puntos_idw.csv junto al script)")
    ap.add_argument("--salida", type=Path, default=carpeta_script / "resultados", help="carpeta de salida")
    ap.add_argument("--potencia", type=float, default=2.0)
    ap.add_argument("--vecinos", type=int, default=8)
    ap.add_argument("--radio", type=float, default=60.0, help="radio de búsqueda (m)")
    ap.add_argument("--min-vecinos", type=int, default=3)
    ap.add_argument("--dist-max", type=float, default=30.0, help="distancia máxima al punto más cercano (m)")
    ap.add_argument("--celda", type=float, default=3.0, help="tamaño de celda (m)")
    ap.add_argument("--poligono", type=str, default=None, help="GeoJSON WGS84 del área de estudio (máscara adicional)")
    ap.add_argument("--esperados", type=int, default=169, help="número de puntos esperado (0 = no comprobar)")
    ap.add_argument("--sin-mapa-base", action="store_true", help="no intentar descargar el mapa base de la figura")
    ap.add_argument("--distancia-zonas", type=float, default=30, help="distancia de enlace entre puntos débiles (m)")
    a = ap.parse_args(argv)

    if not np.isfinite(a.distancia_zonas) or a.distancia_zonas <= 0:
        ap.error("--distancia-zonas debe ser positiva y finita")
    a.salida.mkdir(parents=True, exist_ok=True)
    origen = a.csv or carpeta_script
    fuente = localizar(origen) if origen.is_dir() else origen
    auditoria = {}
    if isinstance(fuente, list):
        preparado, auditoria = preparar(fuente)
        fuente = a.salida / "puntos_idw.csv"
        preparado[COLUMNAS].to_csv(fuente, index=False)
    cfg = ConfigIDW(a.potencia, a.vecinos, a.radio, a.min_vecinos, a.dist_max, a.celda, a.poligono)

    df, informe = leer_y_validar(fuente, a.esperados or None)
    print(f"Filas leídas: {informe['filas_leidas']} | puntos elegibles: {informe['puntos_elegibles']}")
    for hlz in informe["hallazgos"]:
        filas = f" (filas CSV: {hlz['filas'][:12]}{'…' if len(hlz['filas']) > 12 else ''})" if hlz["filas"] else ""
        print(f"  [{hlz['nivel']}] {hlz['codigo']}: {hlz['detalle']}{filas}")
    if len(df) < max(cfg.min_vecinos, 1):
        print("ERROR: no hay puntos suficientes para interpolar.")
        return 1

    df[COLUMNAS].to_csv(a.salida / "puntos_idw.csv", index=False)
    zonas = inventario(df, a.distancia_zonas)
    zonas.to_csv(a.salida / "inventario_zonas_candidatas.csv",index=False,encoding="utf-8-sig")
    graficos(df, CATEGORIAS, clasificar, a.salida)
    informe.update(preparacion=auditoria, distancia_zonas_m=a.distancia_zonas, zonas=len(zonas))
    g = calcular_idw(df, cfg)
    cod_web, bounds_web = raster_web(g)
    alin = verificar_alineacion(df, g, cod_web, bounds_web)
    print(f"Cuadrícula {g.nx}×{g.ny} ({g.celda:g} m); celdas estimadas: {int(g.mascara.sum())} de {g.mascara.size}")
    print(f"Alineación capa web vs. cuadrícula UTM: {alin['discrepancias']} discrepancias en {alin['puntos']} puntos "
          f"({alin['diferencias_por_borde_de_pixel']} puntos a menos de medio píxel (~0,5 m) del borde de su celda)")

    html = a.salida / "mapa_calor_unap.html"
    png = a.salida / "mapa_calor_unap.png"
    pdf = a.salida / "mapa_calor_unap.pdf"
    construir_html(df, g, html, cod_web, bounds_web, zonas, a.distancia_zonas)
    estado_fig = construir_figura(df, g, png, pdf, usar_mapa_base=not a.sin_mapa_base)

    cod = g.codigos
    resumen = {CATEGORIAS[k - 1]["id"]: int((cod == k).sum()) for k in range(1, len(CATEGORIAS) + 1)}
    resumen["sin_estimacion"] = int((cod == 0).sum())
    informe.update(parametros=asdict(cfg), crs_calculo=CRS_UTM, limite_estimacion=g.limite,
                   cuadricula=dict(nx=g.nx, ny=g.ny, celdas_por_categoria=resumen),
                   conteo_puntos=conteos_por_categoria(df), alineacion_capa_web=alin, figura=estado_fig)
    (a.salida / "informe_validacion.json").write_text(json.dumps(informe, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"Listo: {html}, {png}, {pdf}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

# python -m http.server 8000 --directory .\resultados
#  http://localhost:8000/mapa_calor_unap.html 