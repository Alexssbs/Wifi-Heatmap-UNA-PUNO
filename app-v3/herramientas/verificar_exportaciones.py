#!/usr/bin/env python3
"""
Verifica los archivos que exporta WiFiMapper UNA 3.2 con lectores estándar de Python.

Uso:
    python3 verificar_exportaciones.py ARCHIVO [ARCHIVO ...]

Acepta, en cualquier combinación:
  - el ZIP de mapa de calor (puntos_medidos.csv, escaneos.csv, detecciones.csv, sectores.geojson);
  - puntos_cobertura.kml (Google Earth);
  - puntos.geojson (recorrido planificado);
  - proyecto_wifi.zip (respaldo completo para otro teléfono).

Comprueba columnas, conteos y relaciones entre tablas, coordenadas y estados. Termina con código 1
si encuentra problemas. Solo usa la biblioteca estándar; si pandas está instalado, también comprueba
que las tablas se cargan y se unen sin errores (útil antes de generar los mapas de calor).
"""
import csv
import hashlib
import io
import json
import statistics
import sys
import xml.etree.ElementTree as ET
import zipfile

POINTS_HEADER = [
    "punto_id", "visita_id", "referencia", "sector", "piso", "inicio_unix_ms", "fin_unix_ms", "ssid",
    "lat", "lon", "origen", "precision_gps_m", "meta", "estado", "escaneos_validos",
    "escaneos_con_deteccion", "rssi_max_dbm", "rssi_mediana_dbm",
]
SCANS_HEADER = ["escaneo_id", "visita_id", "fecha_unix_ms"]
DETECTIONS_HEADER = ["escaneo_id", "bssid", "rssi_dbm", "frecuencia_mhz", "canal"]
STATES = {"Detectada", "No detectada", "Incompleta"}
KML_NS = {"k": "http://www.opengis.net/kml/2.2"}

problems = []
file_start = 0  # problemas registrados antes del archivo que se está revisando


def fail(where, message):
    problems.append(f"{where}: {message}")


def report(text):
    """Resumen de un archivo: ✔ si no tuvo problemas, ✘ si los tuvo (se listan al final)."""
    mark = "✔" if len(problems) == file_start else "✘"
    print(f"{mark} {text}")


def read_csv(text):
    return list(csv.DictReader(io.StringIO(text)))


def num(value):
    return None if value in ("", None) else float(value)


# ---------------------------------------------------------------- mapa de calor

def check_heatmap(name, z):
    files = set(z.namelist())
    for required in ("puntos_medidos.csv", "escaneos.csv", "detecciones.csv"):
        if required not in files:
            fail(name, f"falta {required}")
            return
    texts = {f: z.read(f).decode("utf-8-sig") for f in files if f.endswith(".csv")}
    for f, header in (("puntos_medidos.csv", POINTS_HEADER), ("escaneos.csv", SCANS_HEADER), ("detecciones.csv", DETECTIONS_HEADER)):
        got = next(csv.reader(io.StringIO(texts[f])))
        if got != header:
            fail(name, f"{f}: columnas {got}; se esperaban {header}")
    visits = read_csv(texts["puntos_medidos.csv"])
    scans = read_csv(texts["escaneos.csv"])
    detections = read_csv(texts["detecciones.csv"])
    visit_ids = {v["visita_id"] for v in visits}
    scan_ids = {s["escaneo_id"] for s in scans}
    if len(visit_ids) != len(visits):
        fail(name, "visita_id repetido en puntos_medidos.csv")
    for s in scans:
        if s["visita_id"] not in visit_ids:
            fail(name, f"escaneo {s['escaneo_id']} apunta a la visita {s['visita_id']}, que no existe")
    for d in detections:
        if d["escaneo_id"] not in scan_ids:
            fail(name, f"detección de {d['bssid']} apunta al escaneo {d['escaneo_id']}, que no existe")
    by_scan = {}
    for d in detections:
        by_scan.setdefault(d["escaneo_id"], []).append(int(d["rssi_dbm"]))
    for v in visits:
        own = [s["escaneo_id"] for s in scans if s["visita_id"] == v["visita_id"]]
        with_det = [s for s in own if s in by_scan]
        peaks = [max(by_scan[s]) for s in with_det]
        where = f"{name} visita {v['visita_id']}"
        if int(v["escaneos_validos"]) != len(own):
            fail(where, f"escaneos_validos={v['escaneos_validos']} pero hay {len(own)} escaneos")
        if int(v["escaneos_con_deteccion"]) != len(with_det):
            fail(where, f"escaneos_con_deteccion={v['escaneos_con_deteccion']} pero hay {len(with_det)}")
        expected_max = str(max(peaks)) if peaks else ""
        if v["rssi_max_dbm"] != expected_max:
            fail(where, f"rssi_max_dbm={v['rssi_max_dbm']!r}; se esperaba {expected_max!r}")
        expected_median = statistics.median(peaks) if peaks else None
        if (num(v["rssi_mediana_dbm"]) if v["rssi_mediana_dbm"] else None) != (float(expected_median) if expected_median is not None else None):
            fail(where, f"rssi_mediana_dbm={v['rssi_mediana_dbm']!r}; se esperaba {expected_median}")
        state = v["estado"]
        meta = int(v["meta"]) if v["meta"] else 1
        valid = int(v["escaneos_validos"])
        if state not in STATES and state != "En curso":
            fail(where, f"estado desconocido {state!r}")
        if state == "Detectada" and (not peaks or valid < meta):
            fail(where, "Detectada sin detecciones o sin completar la meta")
        if state == "No detectada" and (peaks or valid < meta or v["rssi_max_dbm"]):
            fail(where, "No detectada debe completar la meta, no tener detecciones y dejar el RSSI vacío")
        if state == "Incompleta" and valid >= meta and meta > 0 and v["inicio_unix_ms"]:
            fail(where, "Incompleta con la meta cumplida")
        if state in ("Detectada", "No detectada"):
            lat, lon = num(v["lat"]), num(v["lon"])
            if lat is None or lon is None or not (-90 <= lat <= 90 and -180 <= lon <= 180):
                fail(where, "visita completa sin coordenadas válidas")
    counts = {s: sum(1 for v in visits if v["estado"] == s) for s in sorted(STATES)}
    report(f"{name}: {len(visits)} visitas {counts}, {len(scans)} escaneos, {len(detections)} detecciones"
          + (", con sectores.geojson" if "sectores.geojson" in files else ""))
    try:
        import pandas as pd
    except ImportError:
        return
    pm = pd.read_csv(io.StringIO(texts["puntos_medidos.csv"]))
    es = pd.read_csv(io.StringIO(texts["escaneos.csv"]))
    de = pd.read_csv(io.StringIO(texts["detecciones.csv"]))
    joined = de.merge(es, on="escaneo_id").merge(pm[["visita_id", "lat", "lon", "estado"]], on="visita_id")
    if len(joined) != len(de):
        fail(name, "pandas: alguna detección no se une con su escaneo y visita")
    if not pd.api.types.is_numeric_dtype(pm["rssi_max_dbm"]):
        fail(name, "pandas: rssi_max_dbm no se lee como número")
    print(f"  pandas {pd.__version__}: {len(pm)} filas en puntos_medidos; unión detecciones→escaneos→visitas = {len(joined)} filas")


# ---------------------------------------------------------------- KML

def check_kml(name, data):
    root = ET.fromstring(data)
    placemarks = root.findall(".//k:Placemark", KML_NS)
    styles = {s.get("id") for s in root.findall(".//k:Style", KML_NS)}
    for needed in ("detectada", "no_detectada", "incompleta", "pendiente"):
        if needed not in styles:
            fail(name, f"falta el estilo {needed}")
    legend = root.find("k:Document/k:description", KML_NS)
    if legend is None or "Leyenda" not in (legend.text or ""):
        fail(name, "falta la leyenda en la descripción del documento")
    counts = {}
    for pm in placemarks:
        label = pm.findtext("k:name", default="?", namespaces=KML_NS)
        data_map = {d.get("name"): d.findtext("k:value", default="", namespaces=KML_NS) for d in pm.findall(".//k:Data", KML_NS)}
        state = data_map.get("estado", "")
        counts[state] = counts.get(state, 0) + 1
        coords = pm.findtext(".//k:coordinates", default="", namespaces=KML_NS).strip().split(",")
        try:
            lon, lat = float(coords[0]), float(coords[1])
        except (ValueError, IndexError):
            fail(f"{name} {label}", "coordenadas ilegibles")
            continue
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            fail(f"{name} {label}", f"coordenadas fuera de rango ({lon}, {lat})")
        style = pm.findtext("k:styleUrl", default="", namespaces=KML_NS)
        expected_style = {"Detectada": "#detectada", "No detectada": "#no_detectada", "Incompleta": "#incompleta", "Pendiente": "#pendiente"}.get(state)
        if style != expected_style:
            fail(f"{name} {label}", f"estado {state!r} con estilo {style!r}")
        rssi = data_map.get("rssi_max_dbm", "")
        if state == "Detectada" and not rssi:
            fail(f"{name} {label}", "Detectada sin RSSI")
        if state in ("No detectada", "Pendiente") and rssi:
            fail(f"{name} {label}", f"{state} con RSSI {rssi}")
        if state == "Pendiente" and data_map.get("coordenada") != "planificada":
            fail(f"{name} {label}", "un punto pendiente debe usar su coordenada planificada")
        if state != "Pendiente" and data_map.get("coordenada") != "visita":
            fail(f"{name} {label}", "un punto medido debe usar la coordenada de su visita")
    report(f"{name}: {len(placemarks)} puntos {counts}")


# ---------------------------------------------------------------- GeoJSON de puntos

def check_points(name, data):
    root = json.loads(data.decode("utf-8-sig"))
    if root.get("type") != "FeatureCollection":
        fail(name, "no es una FeatureCollection")
        return
    uids = set()
    archived = 0
    for i, f in enumerate(root.get("features", []), 1):
        g = f.get("geometry") or {}
        p = f.get("properties") or {}
        if g.get("type") != "Point":
            fail(name, f"entidad {i} no es Point")
            continue
        lon, lat = g["coordinates"][:2]
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            fail(name, f"entidad {i}: coordenadas fuera de rango")
        for key in ("uid", "etiqueta", "referencia", "sector", "piso", "archivado"):
            if key not in p:
                fail(name, f"entidad {i}: falta {key}")
        if p.get("uid") in uids:
            fail(name, f"uid repetido {p.get('uid')}")
        uids.add(p.get("uid"))
        archived += 1 if p.get("archivado") else 0
    report(f"{name}: {len(uids)} puntos ({archived} archivados), orden [longitud, latitud]")


# ---------------------------------------------------------------- proyecto

def check_project(name, z):
    files = set(z.namelist())
    manifest = json.loads(z.read("manifest.json").decode("utf-8"))
    if manifest.get("formato") != "wifimapper-proyecto":
        fail(name, "manifest.json con formato desconocido")
    for f, info in manifest.get("archivos", {}).items():
        if f not in files:
            fail(name, f"falta {f}")
            continue
        raw = z.read(f)
        if info.get("sha256") and hashlib.sha256(raw).hexdigest() != info["sha256"]:
            fail(name, f"{f}: suma SHA-256 distinta")
        if "filas" in info and len(read_csv(raw.decode("utf-8"))) != info["filas"]:
            fail(name, f"{f}: filas distintas de las del manifiesto")
    points = read_csv(z.read("puntos.csv").decode("utf-8"))
    visits = read_csv(z.read("visitas.csv").decode("utf-8"))
    scans = read_csv(z.read("escaneos.csv").decode("utf-8"))
    detections = read_csv(z.read("detecciones.csv").decode("utf-8"))
    events = read_csv(z.read("eventos.csv").decode("utf-8")) if "eventos.csv" in files else []
    pu = {p["punto_uid"] for p in points}
    vu = {v["visita_uid"] for v in visits}
    su = {s["escaneo_id"] for s in scans}
    for v in visits:
        if v["punto_uid"] and v["punto_uid"] not in pu:
            fail(name, f"visita {v['visita_uid']} sin su punto")
        if v["estado"] not in STATES:
            fail(name, f"visita {v['visita_uid']} con estado {v['estado']!r}")
    for s in scans:
        if s["visita_uid"] not in vu:
            fail(name, f"escaneo {s['escaneo_id']} sin su visita")
    for d in detections:
        if d["escaneo_id"] not in su:
            fail(name, f"detección sin su escaneo {d['escaneo_id']}")
    for e in events:
        if e["visita_uid"] not in vu:
            fail(name, "evento sin su visita")
    pending = len(pu - {v["punto_uid"] for v in visits})
    archived = sum(1 for p in points if p["archivado"] == "1")
    report(f"{name}: formato {manifest.get('version_formato')}, {len(points)} puntos ({pending} sin visitas, {archived} archivados), "
          f"{len(visits)} visitas, {len(scans)} escaneos, {len(detections)} detecciones, {len(events)} eventos"
          + (", con sectores" if "sectores.geojson" in files else ""))


def main(paths):
    if not paths:
        print(__doc__)
        return 2
    global file_start
    for path in paths:
        file_start = len(problems)
        try:
            data = open(path, "rb").read()
            if zipfile.is_zipfile(path):
                with zipfile.ZipFile(path) as z:
                    if "manifest.json" in z.namelist():
                        check_project(path, z)
                    else:
                        check_heatmap(path, z)
            elif data.lstrip().startswith(b"<?xml") or path.lower().endswith(".kml"):
                check_kml(path, data)
            else:
                check_points(path, data)
        except Exception as e:  # noqa: BLE001 - se informa cualquier archivo ilegible
            fail(path, f"no se pudo leer: {e}")
    if problems:
        print("\nProblemas encontrados:")
        for p in problems:
            print("  ✘ " + p)
        return 1
    print("\nTodo correcto.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
