# WiFiMapper UNA Puno 3.2 — guía de campo

## Instalar

Abre esta carpeta en Android Studio con el SDK 35 y sincroniza Gradle (la primera vez necesita internet). Ejecuta la variante debug en un teléfono con Android 7.0 o superior, ubicación precisa y Wi-Fi activados.

**Actualizar desde 3.1 sin perder datos.** Si instalas 3.2 encima de 3.1, la base `campus.db` se actualiza sola: los puntos, visitas, escaneos y detecciones se conservan y el ZIP de mapa de calor sale igual que antes. Android solo permite instalar encima si los dos APK tienen la misma firma. El APK 3.1 que vino en el ZIP está firmado con una clave de depuración creada el 25/11/2026, que solo existe en la computadora que lo compiló. Un APK 3.2 compilado en otra computadora tendrá otra firma y Android pedirá desinstalar 3.1, lo que borra sus datos. En ese caso:

1. En 3.1, abre Resultados → **Exportar para mapa de calor** y guarda `WiFiMapper_campus.zip` (por ejemplo, en Descargas o en Drive).
2. Anota los puntos que aún no tienen visitas: ese ZIP no los incluye.
3. Desinstala 3.1 e instala 3.2.
4. En 3.2, abre Mapa → menú ⋮ → **Exportar e importar** → **Importar proyecto…**, elige ese ZIP y toca **Recuperar**. Vuelven las visitas, escaneos, detecciones, sectores y etiquetas (P01, P02…). Como la coordenada planificada de cada punto no viene en el ZIP, se usa la de su última visita con ubicación del plano o, si no hay, la de su última visita. Revisa los puntos en el mapa.

Recuperar el mismo ZIP dos veces no duplica nada.

## Pestañas

La barra inferior tiene cuatro pestañas: Medir, Mapa, Redes y Resultados. Mientras hay una medición en curso solo está disponible Medir.

## Mapa

- **Ubicación en vivo.** El punto azul con borde blanco muestra tu posición y el círculo, la precisión. Se actualiza sin cambiar el zoom, los pines ni los filtros. Si la posición tiene más de 30 s, el punto se ve gris.
- **Mi ubicación** centra el mapa una vez. **Seguir** mueve el mapa con cada posición nueva. Si arrastras el mapa, el seguimiento se pausa y el botón queda visible para reactivarlo.
- El chip superior indica el estado: sin permiso, ubicación apagada, buscando GPS, posición desactualizada o precisión en metros. Tócalo para resolverlo.
- **Crear un punto:** mantén pulsado el mapa y completa referencia, sector y piso. La etiqueta (P01, P02…) se asigna sola y nunca se reutiliza.
- **Pines:** cada estado tiene forma y color propios. Círculo verde = Detectada, cuadrado rojo = No detectada, triángulo ámbar = Incompleta, rombo blanco con borde turquesa = Pendiente. El estado sale de la visita más reciente a la red objetivo.
- **Tocar un pin** muestra la etiqueta, la referencia, el sector, el piso y el estado, con las acciones **Medir aquí**, **Editar** y **Quitar del mapa**. Un punto sin visitas se elimina después de confirmar. Un punto con visitas se archiva: sale del recorrido, pero su historial sigue en Resultados y en las exportaciones. Desde el menú → **Puntos archivados** puedes restaurarlo. Editar un punto no cambia las coordenadas guardadas en sus visitas anteriores.
- El chip de piso filtra los pines y sectores. El **menú ⋮** agrupa Leyenda, Importar puntos…, Exportar puntos (Guardar archivo o Compartir), Puntos archivados, Importar sectores… (polígonos GeoJSON) y Exportar e importar.
- El mapa usa las teselas oficiales de OpenStreetMap con identificación propia de la app y caché local. La atribución © OpenStreetMap contributors queda siempre visible.

## Medir

1. Elige el punto: desde Medir (**Elegir punto**) o desde el mapa (**Medir aquí**).
2. Revisa la red objetivo (por defecto `UNAP WIFI`). Se compara exactamente, con mayúsculas y espacios. En **Ajustes de campo** (engranaje) puedes cambiar la red, la meta de escaneos (1 a 20) y el umbral de precisión GPS.
3. Toca **Iniciar medición** y elige la ubicación de la visita: el punto del plano (con confirmación) o el GPS. El GPS solo se ofrece si hay una posición de los últimos 15 s que cumple el umbral.

Durante la captura la pantalla queda encendida. Verás «2 de 3 escaneos válidos», el tiempo transcurrido, la hora del último escaneo válido y cuántos escaneos detectaron la red. La app pide un escaneo a Android cada 30 s y muestra qué pasó con la última solicitud:

- **Solicitud rechazada por Android:** muestra cuánto falta para el siguiente intento.
- **Esperando resultados:** Android aceptó la solicitud y aún no entrega lecturas.
- **Resultados no actualizados** o **Sin lecturas nuevas:** no cuentan como escaneo.

Solo cuenta un escaneo con lecturas nuevas y distintas. La visita termina sola al llegar a la meta. Si sales de la app antes, la visita queda **Incompleta**, y lo mismo pasa si termina sin ningún escaneo válido. **No detectada** significa que se completó la meta y ningún escaneo encontró la red.

## Redes

Es el explorador de redes de siempre: radar, búsqueda, filtros y escaneo continuo. El selector superior alterna entre todas las redes y solo la red objetivo. Sus exportaciones son independientes de las visitas por punto.

## Resultados

Cada fila es una visita, con el punto, la fecha, la red, el RSSI máximo y el estado. Puedes filtrar por sector, fecha, red y estado. Toca una visita para ver su actividad: solicitudes aceptadas y rechazadas, resultados sin actualizar y escaneos válidos. Ese registro anota hechos y no atribuye causas. Las visitas de 3.1 muestran sus escaneos, sin registro de solicitudes.

## Exportar, compartir y restaurar

**Exportar e importar** (en el menú de Mapa y de Resultados) está agrupado por tarea, y cada exportación ofrece **Guardar archivo** (selector de Android) o **Compartir** (WhatsApp, Telegram, Gmail…):

| Tarea | Archivo | Contenido |
|---|---|---|
| Mapa de calor | `WiFiMapper_campus.zip` | `puntos_medidos.csv` (una fila por visita), `escaneos.csv`, `detecciones.csv` y `sectores.geojson` si existe. Mismo formato que 3.1. |
| Google Earth | `puntos_cobertura.kml` | Puntos medidos (coordenada de la visita) y pendientes (coordenada planificada) con estilos y leyenda. Para cada punto se usa la visita más reciente de la red elegida, con fecha, SSID, RSSI, escaneos y origen de la ubicación. |
| Solo puntos | `puntos.geojson` | El recorrido planificado: Point [longitud, latitud] con uid, etiqueta, referencia, sector, piso y archivado. Incluye pendientes. |
| Proyecto completo | `proyecto_wifi.zip` | Todos los puntos (también pendientes y archivados), visitas, escaneos, detecciones, actividad y sectores, con `manifest.json`. |

**Importar puntos** e **Importar proyecto** validan el archivo completo y muestran cuántos registros se agregan, cuántos ya existen y cuáles tienen datos distintos antes de guardar. Ante un conflicto eliges entre conservar los datos de tu teléfono o reemplazarlos. Los registros se comparan por su identificador global (uid), nunca solo por la etiqueta: dos puntos «P03» de teléfonos distintos se conservan como puntos distintos. Importar el mismo paquete dos veces equivale a importarlo una vez. Si un paquete es inválido, no se modifica ningún dato. **Importar proyecto** también reconoce el ZIP de mapa de calor de 3.1 (ver Instalar).

## Mapas de calor con Python

- Las fechas están en milisegundos Unix y las coordenadas en WGS84 (`lat`, `lon`).
- `escaneos.csv` y `detecciones.csv` se unen por `escaneo_id`. `escaneos.csv` y `puntos_medidos.csv` se unen por `visita_id`.
- Para interpolar (IDW), filtra por SSID, sector, piso y jornada. Toma las visitas **Detectada** con `rssi_max_dbm` como valor principal y `rssi_mediana_dbm` como complemento. La mediana se calcula sobre el máximo de cada escaneo que detectó la red. Proyecta a un sistema en metros antes de interpolar.
- **No detectada** conserva su estado y coordenadas con el RSSI vacío: úsala como observación categórica de ausencia. Excluye **Incompleta**.
- Si revisitaste un punto, elige una visita o agrega explícitamente antes de interpolar.
- `herramientas/verificar_exportaciones.py` revisa cualquier exportación (columnas, conteos, relaciones, coordenadas y estados) con la biblioteca estándar de Python, y además con pandas si está instalado.
