# Cobertura exterior de UNAP WIFI · UNA Puno

Descomprime el ZIP y abre resultados/mapa_calor_unap.html con doble clic. El HTML se puede copiar solo a otro equipo. Incluye el visor, calles, edificios, mediciones e interpolación. Funciona sin conexión y también desde localhost.

## Regeneración

Con Python 3.10 o posterior, desde la carpeta del programa:

    python -m pip install -r requirements.txt
    python generar_mapas.py

Busca primero junto al script y después en datos/. En cada carpeta prefiere el conjunto puntos_medidos.csv, escaneos.csv y detecciones.csv de la misma exportación. Acepta sufijos como (1) y también un puntos_idw.csv ya preparado. Una entrada explícita puede ser una carpeta o un archivo limpio. Las salidas se guardan en resultados/. Para otro levantamiento indica --esperados 0 o el número esperado. Usa --help para ver los parámetros.

## Resultados

* puntos_idw.csv contiene una fila por punto exterior con ubicación y RSSI de UNAP WIFI. Se toma la señal máxima entre BSSID por escaneo y la mediana de esos máximos por visita. Se elige la visita válida con más escaneos con detección y en empate la más reciente.
* mapa_calor_unap.html permite buscar puntos, consultar mediciones y RSSI estimado, filtrar marcadores, ajustar la opacidad y explorar el inventario. Seleccionar una zona encuadra y resalta sus puntos.
* mapa_calor_unap.png y mapa_calor_unap.pdf muestran la misma superficie IDW para el informe. En UTM 19S se usan celdas de 3 m, potencia 2 y hasta 8 vecinos en 60 m. Se exigen al menos 3 sitios y uno a 30 m o menos dentro de la envolvente convexa. Se consolidan sitios idénticos por mediana para interpolar. Puede añadirse un polígono GeoJSON con --poligono.
* barras_por_categoria.png e histograma_rssi.png describen los valores medidos por punto. Las categorías son aceptable (≥ −70), débil (≥ −80 y < −70) y muy débil (< −80 dBm).
* inventario_zonas_candidatas.csv reproduce la tabla del HTML. Se enlazan pares de puntos con RSSI inferior a −70 dBm separados hasta 30 m (--distancia-zonas). Cada grupo conectado recibe un código, incluyendo puntos aislados. Sus extremos pueden distar más de 30 m. La mediana resume los valores por punto del grupo.
* informe_validacion.json registra exclusiones, conteos, parámetros y comprobaciones de alineación.

## Cartografía

Fondo vectorial simplificado de edificios, vías y espacios verdes. Extensión del extracto: longitudes −70.027 a −70.011 y latitudes −15.833 a −15.817. Fuera de esta extensión el fondo pierde detalle. Las geometrías están en recursos/campus.geojson. © OpenStreetMap contributors, datos bajo Open Database License 1.0 (https://www.openstreetmap.org/copyright). Extracto de la API 0.6 de OpenStreetMap. Leaflet incluye su licencia en recursos/copyright. Los tres CSV originales están en datos/.
