<h1 align="center">WIFIMapper · UNA Puno</h1>

<p align="center">
  <strong>Mapa de cobertura exterior de la red UNAP WIFI en la Universidad Nacional del Altiplano de Puno.</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-Kotlin-3DDC84?logo=android&logoColor=white" alt="Android">
  <img src="https://img.shields.io/badge/Python-3.10%2B-3776AB?logo=python&logoColor=white" alt="Python">
  <img src="https://img.shields.io/badge/Leaflet-1.9-199900?logo=leaflet&logoColor=white" alt="Leaflet">
  <img src="https://img.shields.io/badge/IDW-Interpolaci%C3%B3n-0ea5e9" alt="IDW">
  <img src="https://img.shields.io/badge/License-CC%20BY--NC--SA-lightgrey" alt="License">
</p>

<p align="center">
  <a href="./app/">Aplicación Android</a> ·
  <a href="./mapas/">Procesamiento en Python</a> ·
  <a href="./mapas/resultados/mapa_calor_unap.html">Mapa interactivo</a> ·
  <a href="./mapas/resultados/mapa_calor_unap.pdf">Mapa en PDF</a>
</p>

---

## Descripción

¿En qué puntos del campus llega con menor potencia la señal institucional? WIFIMapper registra la intensidad de señal recibida (RSSI) en puntos de campo y estima su distribución entre puntos cercanos mediante interpolación por distancia inversa (IDW).

El levantamiento produjo **169 puntos con RSSI utilizable**. En **80** de ellos la señal medida fue inferior a −70 dBm, lo que evidencia zonas del campus con cobertura insuficiente.

<p align="center">
  <img src="./mapas/resultados/mapa_calor_unap.png" alt="Mapa de cobertura exterior de UNAP WIFI" width="800">
</p>

> **Explorar el mapa.** Descarga el [archivo HTML](./mapas/resultados/mapa_calor_unap.html) y ábrelo con doble clic. Incluye la cartografía del campus y funciona sin conexión. Selecciona un marcador para consultar el RSSI medido, pulsa sobre la superficie para consultar el RSSI estimado o abre el inventario para localizar los puntos de un grupo.

---

## Tabla de contenidos

- [Características](#características)
- [Arquitectura del flujo](#arquitectura-del-flujo)
- [Estructura del repositorio](#estructura-del-repositorio)
- [Reproducir los resultados](#reproducir-los-resultados)
- [Cómo se obtiene el RSSI de cada punto](#cómo-se-obtiene-el-rssi-de-cada-punto)
- [Interpolación IDW](#interpolación-idw)
- [Resultados del levantamiento](#resultados-del-levantamiento)
- [Créditos](#créditos)
- [Licencia](#licencia)

---

## Características

<table>
<tr>
<td width="50%">

**Captura en campo**
- Aplicación Android nativa para registrar visitas
- Escaneo de redes y detección de BSSID
- Exportación de visitas, escaneos y detecciones a CSV
- Funcionamiento sin conexión durante el levantamiento

**Procesamiento**
- Consolidación de un RSSI por punto medido
- Interpolación espacial IDW sobre cuadrícula de 3 m
- Proyección UTM 19S para coordenadas métricas
- Envolvente de mediciones para evitar extrapolación

</td>
<td width="50%">

**Visualización**
- Mapa interactivo HTML autocontenido
- Visor Leaflet con cartografía vectorial offline
- Consulta de RSSI medido y estimado por punto
- Inventario de zonas candidatas con búsqueda por grupo

**Reportes**
- Figuras PNG para el informe
- Mapa en PDF listo para impresión
- Inventario de zonas candidatas en CSV
- Informe de validación en JSON

</td>
</tr>
</table>

---

## Arquitectura del flujo

```mermaid
flowchart TD
    A["Medición en un punto · Android"] --> B["Exportación de visitas, escaneos y detecciones"]
    B --> C["Python · un RSSI por punto"]
    C --> D["Interpolación espacial IDW"]
    D --> E["Mapa interactivo HTML"]
    D --> F["Mapa para el informe · PNG y PDF"]
    C --> G["Gráficos e inventario de zonas candidatas"]
    classDef captura fill:#dbeafe,stroke:#2563eb,color:#172554
    classDef calculo fill:#dcfce7,stroke:#15803d,color:#14532d
    class A,B captura
    class C,D calculo
```

El flujo separa claramente la captura en campo de la etapa de cálculo. La aplicación Android produce tres archivos CSV que el módulo de Python consolida, interpola y convierte en productos listos para el informe y para la consulta interactiva.

---

## Estructura del repositorio

```
WIFIMapper-UNAP/
│
├── app/                              # Proyecto Android completo
│   └── ...                           # Se abre en Android Studio
│
├── mapas/
│   ├── generar_mapas.py              # Programa principal
│   ├── requirements.txt              # Dependencias de Python
│   │
│   ├── datos/                        # Exportación de la app
│   │   ├── puntos_medidos.csv
│   │   ├── escaneos.csv
│   │   └── detecciones.csv
│   │
│   ├── recursos/                     # Cartografía y recursos de Leaflet
│   │
│   └── resultados/                   # Productos generados
│       ├── mapa_calor_unap.html
│       ├── mapa_calor_unap.png
│       ├── mapa_calor_unap.pdf
│       ├── puntos_idw.csv
│       ├── inventario_zonas_candidatas.csv
│       ├── barras_por_categoria.png
│       ├── histograma_rssi.png
│       └── informe_validacion.json
│
└── README.md
```

| Carpeta | Contenido |
|---|---|
| `app/` | Proyecto Android completo. Se abre en Android Studio desde la carpeta que contiene el archivo de configuración de Gradle. |
| `mapas/` | Programa principal, módulo de procesamiento y dependencias de Python. |
| `mapas/datos/` | Exportación de la app con `puntos_medidos.csv`, `escaneos.csv` y `detecciones.csv`. |
| `mapas/recursos/` | Cartografía vectorial del campus y recursos de Leaflet para el visor sin conexión. |
| `mapas/resultados/` | HTML interactivo, figuras, CSV procesados e informe de validación. |

---

## Reproducir los resultados

Desde la raíz del repositorio, con Python 3.10 o posterior:

```bash
cd mapas
python -m pip install -r requirements.txt
python generar_mapas.py
```

El programa busca los archivos junto al script y después en `datos/`. Puedes usar los tres CSV de una misma exportación o un `puntos_idw.csv` ya preparado. Los resultados se escriben en `resultados/`.

Para consultar los parámetros disponibles:

```bash
python generar_mapas.py --help
```

---

## Cómo se obtiene el RSSI de cada punto

```mermaid
flowchart TD
    A["Detecciones de UNAP WIFI"] --> B["Por escaneo: señal más fuerte entre los BSSID"]
    B --> C{"¿Cuántos escaneos tuvieron detección en la visita?"}
    C -->|"Uno"| D["Usar el valor medido"]
    C -->|"Dos o más"| E["Calcular la mediana"]
    C -->|"Ninguno"| F["Visita sin RSSI utilizable"]
    D --> G["Elegir una visita válida por punto"]
    E --> G
    G --> H["puntos_idw.csv"]
```

Si se visitó un punto varias veces, se elige la visita válida con más escaneos con detección. En caso de empate se usa la más reciente. De los 170 puntos visitados, 169 aportaron una medición utilizable. El punto 109 quedó sin RSSI.

---

## Interpolación IDW

La interpolación por distancia inversa (IDW) asigna más peso a las mediciones cercanas. Los parámetros del cálculo son los siguientes:

<table>
<tr>
<th>Parámetro</th>
<th>Valor</th>
</tr>
<tr>
<td>Cuadrícula</td>
<td>3 m en UTM 19S</td>
</tr>
<tr>
<td>Potencia</td>
<td>2</td>
</tr>
<tr>
<td>Vecinos máximos</td>
<td>8 en un radio de 60 m</td>
</tr>
<tr>
<td>Sitios mínimos por celda</td>
<td>3</td>
</tr>
<tr>
<td>Radio mínimo requerido</td>
<td>30 m</td>
</tr>
</table>

Para colorear una celda se requieren al menos 3 sitios, uno a 30 m o menos, dentro de la envolvente de las mediciones. Las áreas sin suficientes observaciones aparecen sin estimación, lo que evita extrapolaciones engañosas.

---

## Resultados del levantamiento

<table>
<tr>
<th>Señal medida</th>
<th>RSSI por punto</th>
<th align="right">Puntos</th>
<th align="right">Porcentaje</th>
</tr>
<tr>
<td>Aceptable</td>
<td>≥ −70 dBm</td>
<td align="right">89</td>
<td align="right">52,7 %</td>
</tr>
<tr>
<td>Débil</td>
<td>≥ −80 y &lt; −70 dBm</td>
<td align="right">36</td>
<td align="right">21,3 %</td>
</tr>
<tr>
<td>Muy débil</td>
<td>&lt; −80 dBm</td>
<td align="right">44</td>
<td align="right">26,0 %</td>
</tr>
</table>

Los porcentajes corresponden a los puntos medidos. El [inventario de zonas candidatas](./mapas/resultados/inventario_zonas_candidatas.csv) reúne los 80 puntos con señal débil o muy débil en **43 grupos**. Se enlazan pares separados hasta 30 m y se incluyen puntos aislados. En el HTML puedes buscar un grupo por código o por ID de punto y ver su ubicación.

<details>
<summary><strong>Ver los gráficos de las mediciones</strong></summary>

<p align="center">
  <img src="./mapas/resultados/barras_por_categoria.png" alt="Cantidad y porcentaje de puntos medidos por categoría" width="700">
</p>

<p align="center">
  <img src="./mapas/resultados/histograma_rssi.png" alt="Distribución del RSSI medido por punto en dBm" width="700">
</p>

</details>

<p align="center">
  <a href="./mapas/resultados/mapa_calor_unap.pdf">Descargar el mapa en PDF</a> ·
  <a href="./mapas/resultados/puntos_idw.csv">Consultar las mediciones por punto</a> ·
  <a href="./mapas/resultados/informe_validacion.json">Ver el informe de validación</a>
</p>

---

## Créditos

Adaptación para la UNA Puno del proyecto WIFIMapper de Joël Smith-Gravel. El proyecto base utiliza la licencia CC BY-NC-SA. Cartografía del campus © [colaboradores de OpenStreetMap](https://www.openstreetmap.org/copyright). El visor utiliza Leaflet.

---

## Licencia

Distribuido bajo la licencia CC BY-NC-SA. Consulta el archivo `LICENSE` para más información.

---

<p align="center">
  <sub>Desarrollado para la Universidad Nacional del Altiplano de Puno.</sub>
</p>```
