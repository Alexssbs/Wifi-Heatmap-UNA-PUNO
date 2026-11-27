# Herramientas

## verificar_exportaciones.py

Revisa los archivos que exporta WiFiMapper antes de usarlos en Python, QGIS o Google Earth.

```
python3 verificar_exportaciones.py WiFiMapper_campus.zip puntos_cobertura.kml puntos.geojson proyecto_wifi.zip
```

Reconoce cada archivo por su contenido y comprueba lo siguiente:

- **Mapa de calor (ZIP):** columnas exactas; que cada escaneo apunte a una visita y cada detección a un escaneo; que `escaneos_validos`, `escaneos_con_deteccion`, `rssi_max_dbm` y `rssi_mediana_dbm` coincidan con las tablas; y que No detectada tenga el RSSI vacío con coordenadas. Si pandas está instalado, también une las tres tablas como lo haría un script de mapa de calor.
- **KML:** un estilo por estado, la leyenda, coordenadas en orden longitud,latitud, RSSI solo en visitas con detección, la coordenada planificada en los pendientes y la de la visita en los medidos.
- **puntos.geojson:** una FeatureCollection de Point [longitud, latitud] con uid único y todas las propiedades.
- **proyecto_wifi.zip:** el manifiesto (filas y SHA-256 de cada archivo) y las relaciones entre puntos, visitas, escaneos, detecciones y eventos.

Termina con código 0 si todo está bien y con 1 si encontró problemas, que lista al final. Usa solo la biblioteca estándar; pandas es opcional.

## ejemplos_simulados/

Son archivos generados por el código de la app con datos **simulados**, no medidos en campo: coordenadas del campus de la Ciudad Universitaria y valores de RSSI inventados. Sirven para probar los scripts de mapas de calor y la importación antes de tener datos reales.

- `WiFiMapper_campus.zip`, `puntos_cobertura.kml`, `puntos.geojson`, `proyecto_wifi.zip`: un recorrido con un punto Detectado medido dos veces, uno No detectado, uno Incompleto, uno Pendiente para UNAP WIFI con una visita a eduroam, y uno archivado.
- `version_3.1_WiFiMapper_campus.zip`: una exportación con el formato de 3.1. En el teléfono puedes probar con ella **Importar proyecto… → Recuperar**.
