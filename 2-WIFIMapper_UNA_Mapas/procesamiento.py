"""Preparación de mediciones, agrupación por proximidad y figuras descriptivas."""
from pathlib import Path
import re

import numpy as np
import pandas as pd
from pyproj import Transformer
from scipy.spatial import cKDTree
from scipy.sparse.csgraph import connected_components


def localizar(carpeta):
    familias = ['puntos_medidos', 'escaneos', 'detecciones']
    for base in (carpeta, carpeta / 'datos'):
        if not base.is_dir():
            continue
        por_tipo = {n: [p for p in base.iterdir() if re.fullmatch(
            re.escape(n) + r'(?:\s*\(\d+\))?\.csv', p.name, re.I)] for n in familias}
        if all(por_tipo.values()):
            if any(len(lista) != 1 for lista in por_tipo.values()):
                raise ValueError(f'Hay varias exportaciones en {base}. Deja un solo juego de CSV.')
            return [por_tipo[n][0] for n in familias]
        limpio = base / 'puntos_idw.csv'
        if limpio.is_file():
            return limpio
    raise ValueError(f'No se encontró un juego completo de tres CSV ni puntos_idw.csv en {carpeta} o datos/.')


def preparar(archivos):
    visitas, scans, det = [pd.read_csv(p, encoding='utf-8-sig') for p in archivos]
    for tabla, clave in ((visitas, 'visita_id'), (scans, 'escaneo_id')):
        if tabla[clave].isna().any() or tabla[clave].duplicated().any():
            raise ValueError(f'Clave vacía o repetida en {clave}')
    if not det.escaneo_id.isin(scans.escaneo_id).all() or not scans.visita_id.isin(visitas.visita_id).all():
        raise ValueError('Hay lecturas sin escaneo o escaneos sin visita asociada.')
    visitas = visitas[visitas.ssid.eq('UNAP WIFI') & visitas.piso.str.strip().eq('Exterior')].copy()
    det = det[det.rssi_dbm.between(-120, 0, inclusive='left')]
    maximos = det.groupby('escaneo_id').rssi_dbm.max()
    datos = scans.join(maximos, on='escaneo_id').groupby('visita_id').rssi_dbm.agg(['median', 'count'])
    visitas = visitas.drop(columns='escaneos_con_deteccion').join(datos, on='visita_id')
    validas = visitas[visitas['count'].gt(0) & visitas.lat.between(-90, 90) & visitas.lon.between(-180, 180)]
    elegidas = validas.sort_values(['count', 'inicio_unix_ms', 'visita_id']).drop_duplicates('punto_id', keep='last')
    limpio = elegidas.rename(columns={'median':'rssi_dbm','count':'escaneos_con_deteccion','estado':'estado_original'})
    auditoria = dict(visitas_objetivo=len(visitas), puntos_visitados=int(visitas.punto_id.nunique()),
                     ids_sin_medicion_util=sorted(set(visitas.punto_id)-set(elegidas.punto_id)))
    return limpio.sort_values('punto_id'), auditoria


def inventario(df, distancia):
    bajo = df[df.rssi_dbm < -70].sort_values('punto_id').copy()
    columnas = ['zona','puntos','debiles','muy_debiles','min_dbm','mediana_dbm','max_dbm','ids']
    filas = []
    if len(bajo):
        tr = Transformer.from_crs(4326, 32719, always_xy=True)
        arbol = cKDTree(np.column_stack(tr.transform(bajo.lon.to_numpy(), bajo.lat.to_numpy())))
        grafo = arbol.sparse_distance_matrix(arbol, distancia, output_type='coo_matrix')
        _, etiquetas = connected_components(grafo, directed=False)
        for i, grupo in bajo.groupby(etiquetas):
            v = grupo.rssi_dbm
            filas.append([f'Z{i+1:02}',len(v),int((v>=-80).sum()),int((v < -80).sum()),
                          v.min(),v.median(),v.max(),', '.join(map(str,grupo.punto_id))])
    return pd.DataFrame(filas, columns=columnas)


def graficos(df, categorias, clasificar, salida):
    import matplotlib.pyplot as plt
    v = df.rssi_dbm
    cod = clasificar(v)
    fig, ax = plt.subplots(figsize=(7,4), layout='constrained')
    barras = ax.bar([c['nombre'] for c in categorias], [(cod==k).sum() for k in range(1,4)],
                    color=[c['color'] for c in categorias])
    ax.bar_label(barras, labels=[f'{b.get_height():.0f} ({b.get_height()/len(v):.1%})' for b in barras], padding=3)
    ax.margins(y=.18)
    ax.set(ylabel='Puntos medidos',title='UNAP WIFI · Puntos por categoría')
    fig.savefig(salida/'barras_por_categoria.png', dpi=200)
    plt.close(fig)
    fig, ax = plt.subplots(figsize=(7,4), layout='constrained')
    bins = np.arange(5*np.floor(v.min()/5),5*np.ceil(v.max()/5)+6,5)
    ax.hist(v, bins=bins, color='#316e88', edgecolor='white')
    for limite in (-80,-70):
        ax.axvline(limite, color='#743d29', linestyle='--',label=f'{limite} dBm')
    ax.set(xlabel='RSSI medido por punto (dBm)',ylabel='Puntos medidos',title='UNAP WIFI · Distribución del RSSI')
    ax.legend()
    fig.savefig(salida/'histograma_rssi.png', dpi=200)
    plt.close(fig)
