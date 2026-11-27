# WiFiMapper UNA 3.2: cambios y verificación

La versión 3.2 parte del código de 3.1 y toma la pestaña Redes como referencia visual. Con ella, el equipo puede planificar recorridos, medir UNAP WIFI con diagnóstico de cada solicitud de escaneo, pasar el trabajo entre teléfonos y exportar a Python, QGIS y Google Earth. La base `campus.db` de 3.1 se actualiza sin borrar ni renombrar nada (versión 1 → 2). El ZIP de mapa de calor mantiene exactamente el formato anterior.

**Límite de esta entrega:** no se compiló con Gradle ni se generó el APK. El entorno de trabajo no tiene acceso a Google Maven, Maven Central ni a la distribución de Gradle. Tampoco hubo emulador ni teléfono conectado. Abajo se detalla qué se verificó y qué falta.

## Cambios

### 1. Mapa y ubicación en vivo
- Un punto azul con borde blanco y un círculo de precisión en metros reemplazan al marcador «Tu ubicación». El punto se vuelve gris cuando la posición tiene más de 30 s.
- Una posición nueva mueve solo ese punto. El mapa se crea una vez y se conserva al cambiar de pestaña, con su zoom, cámara, pines y filtro de piso.
- **Mi ubicación** centra una vez. **Seguir** acompaña al usuario. Arrastrar con un dedo pausa el seguimiento, avisa con un mensaje y deja el botón visible para reactivarlo.
- Un chip muestra el estado con texto, icono y color: sin permiso, ubicación apagada, buscando GPS, posición desactualizada (con su antigüedad) o precisión. Tocarlo lleva a la solución.
- La escucha de ubicación funciona solo con la app visible y en Medir o Mapa (o durante una captura). Hay una sola escucha a la vez.
- Se conserva la configuración de OpenStreetMap de 3.1: URL oficial, identificación de la app, caché y vigencia extendida. La atribución queda siempre visible y abre la página de derechos de OSM.
- Pines numerados (P01, P02…) que se distinguen por forma y color: círculo = Detectada, cuadrado = No detectada, triángulo = Incompleta, rombo con borde = Pendiente.

### 2. Puntos del recorrido
- Al tocar un pin aparece una hoja con la etiqueta, el uid, la referencia, el sector, el piso y el estado, y las acciones **Medir aquí**, **Editar** y **Quitar del mapa**.
- Un punto sin visitas se elimina tras confirmar. Un punto con visitas se archiva: deja el recorrido activo y sigue en Resultados y en las exportaciones. **Puntos archivados** permite restaurarlo con su historial.
- Editar un punto no cambia sus visitas: cada una conserva la coordenada y los datos registrados.
- Nuevas acciones **Importar puntos** y **Exportar puntos** con `puntos.geojson`: una FeatureCollection de Point [lon, lat] con uid, etiqueta, referencia, sector, piso y archivado, que incluye pendientes. **Importar sectores** sigue cargando polígonos.

### 3. Medición y diagnóstico
- Se conservan `UNAP WIFI` como red por defecto, el SSID exacto, la meta configurable (1–20) y la elección de ubicación por plano o GPS.
- La captura vive fuera de la pantalla y sobrevive a un giro. Muestra «2 de 3 escaneos válidos», el tiempo transcurrido, la hora del último escaneo válido y cuántos escaneos detectaron la red.
- El estado de la última solicitud se muestra con mensajes distintos: rechazada por Android (con el tiempo hasta el siguiente intento), aceptada y esperando resultados, resultados no actualizados y sin lecturas nuevas.
- Solo cuentan lecturas nuevas y distintas: posteriores al escaneo válido anterior, de menos de 10 s y con BSSID distintos. Con cero escaneos válidos la visita queda **Incompleta**. Detectada, No detectada e Incompleta siguen siendo estados distintos.
- Cada visita registra su actividad (inicio, solicitudes aceptadas o rechazadas, resultados no actualizados, sin lecturas nuevas, escaneos válidos y fin). Resultados la muestra como hechos, sin atribuir causas.

### 4. Exportar, compartir y restaurar
- Cada exportación ofrece **Guardar archivo** (selector de Android) y **Compartir** (hoja del sistema con el FileProvider y la lógica de Redes).
- `WiFiMapper_campus.zip` mantiene los nombres, columnas y relaciones de 3.1. `rssi_max_dbm` es el valor principal y `rssi_mediana_dbm` el complementario. No detectada conserva estado y coordenadas con el RSSI vacío.
- `puntos_cobertura.kml` incluye estilos y leyenda para los cuatro estados. Para cada punto usa la visita más reciente del SSID elegido, con fecha, SSID, RSSI, conteos y origen de la ubicación, y la coordenada de esa visita. Los pendientes usan su coordenada planificada. Los archivados van en una carpeta oculta.
- `proyecto_wifi.zip` incluye todos los puntos (también pendientes y archivados), las visitas, escaneos, detecciones, actividad y sectores. Su `manifest.json` trae la versión del formato, las claves de relación, las filas y el SHA-256 de cada archivo.
- **Importar proyecto** valida el paquete completo, compara por uid (nunca solo por la etiqueta) y muestra los conflictos antes de reemplazar. Todo se aplica en una sola transacción, incluidos los sectores. Importarlo dos veces equivale a importarlo una vez. Cada teléfono conserva sus números locales para la interfaz y el ZIP de mapa de calor.

### 5. Interfaz
- Las cuatro pestañas Medir, Mapa, Redes y Resultados comparten la barra inferior. Medir, Mapa y Resultados conviven en una actividad que conserva sus vistas. Redes mantiene su radar, búsqueda, filtros y escaneo continuo, y un selector «Todas / red objetivo» reemplaza la opción de menú.
- Todo usa el lenguaje de Redes: Material 3, Barlow, paleta turquesa, temas claro y oscuro.
- **Medir** destaca el punto, la red objetivo, la ubicación y **Iniciar medición**, y durante la captura pone el progreso y el estado del escaneo en primer plano. **Mapa** ocupa casi toda la pantalla, con importar y exportar agrupados en el menú. **Resultados** muestra punto, fecha, SSID, RSSI y estado, con filtros por sector, fecha, red y estado, y exportación agrupada en Mapa de calor, Google Earth, Solo puntos y Proyecto completo.
- Los estados siempre llevan texto e icono además del color. Los controles táctiles miden al menos 48 dp, los textos largos pasan a la línea siguiente en lugar de cortarse y las filas de botones se reparten el ancho en pantallas angostas.

### Compatibilidad con 3.1
- Migración aditiva: se agregan columnas (uid, etiqueta, archivado, fechas y contadores) y las tablas `eventos` y `meta`. Las tablas `escaneos` y `detecciones` no cambian. Las visitas que apuntaban a un punto borrado recuperan ese punto como archivado.
- Las visitas y puntos de 3.1 reciben identificadores estables, derivados de su número local y su hora de inicio.
- **Firma del APK:** el APK 3.1 entregado está firmado con una clave de depuración creada el 25/11/2026 («CN=Android Debug»), que solo existe en la computadora que lo compiló. Si 3.2 se compila en otra computadora, Android no la instalará encima y habrá que desinstalar 3.1. Para ese caso, **Importar proyecto** también reconoce el ZIP «Exportar para mapa de calor» de 3.1 y recupera visitas, escaneos, detecciones, sectores y etiquetas. Ese ZIP no incluye los puntos sin visitas. Los pasos están en `CAMPO.md`.

## Verificación

### Qué se ejecutó (con datos simulados, en la computadora)
| Verificación | Herramienta | Resultado |
|---|---|---|
| 58 pruebas unitarias: 49 nuevas de la capa de datos y las 9 que ya existían (`WifiUtilsTest`) | Kotlin 2.0.21, JUnit 4.13.2, SQLite real (sqlite-jdbc 3.45.1) y el `org.json` de Android | **OK (58 tests)** |
| Exportaciones generadas con el código real: un recorrido con visitas Detectada, No detectada, Incompleta, Pendiente, de otra red y archivada; restauración en un «segundo teléfono» y reimportación | Python 3: `csv`, `json`, `xml.etree`, `zipfile` y pandas 3.0.5 (`herramientas/verificar_exportaciones.py`) | Todo correcto. El ZIP del segundo teléfono es idéntico al original y la segunda importación no cambió nada. |
| Recuperación de una exportación 3.1 | igual | El ZIP de mapa de calor después de recuperar es idéntico byte a byte al de 3.1, y recuperar dos veces no cambia nada. |
| Compilación de todo el código Kotlin de la app (incluido Redes) y de las pruebas instrumentadas | Kotlin 2.0.21 contra `android.jar` (API 23), con firmas mínimas de AndroidX, Material y osmdroid escritas a mano y R/ViewBinding generados de los recursos | 0 errores |
| Recursos | script propio: referencias `@string`, `@drawable` e `@id`, campos de ViewBinding usados y cantidad de argumentos de cada texto con formato | sin problemas |

### Escenarios pedidos
| # | Escenario | Cómo se cubrió | Estado |
|---|---|---|---|
| 1 | Cuatro pestañas; ubicación simulada con Mapa visible; seguimiento y arrastre | `MapLocationTest` y `SurveySectionsTest` (instrumentadas: ubicación simulada, Seguir, deslizar, cambio de pestaña sin duplicar la escucha, cámara conservada) | Escritas y compiladas; **falta ejecutarlas en emulador** |
| 2 | Crear, editar, eliminar, archivar y restaurar con historial | `SurveyRepositoryTest` | ✔ JVM |
| 3 | Exportar e importar puntos y proyecto con pendientes, señal, sin detección e incompletas; el mismo paquete dos veces | `PointsGeoJsonTest`, `ProjectPackageTest`, `SurveyProjectInstrumentedTest` y archivos generados validados con Python | ✔ JVM y Python; la prueba instrumentada falta ejecutarla |
| 4 | Paquete inválido: la base no cambia | `ProjectPackageTest` (7 paquetes inválidos y un fallo a mitad de la importación que se revierte), `Legacy31Test` (5 archivos 3.1 inválidos) | ✔ JVM |
| 5 | KML (coordenadas, estados, RSSI) y CSV con un lector estándar (conteos y relaciones) | `CoverageKmlTest`, `HeatmapExportTest` y `verificar_exportaciones.py` con `xml.etree`, `csv` y pandas | ✔ JVM y Python |
| 6 | Selector para guardar y hoja de compartir reciben un archivo válido | `ShareAndSaveTest` (Espresso-Intents: lee el archivo entregado a ACTION_SEND y a ACTION_CREATE_DOCUMENT) | Escrita y compilada; **falta ejecutarla en emulador y probar con WhatsApp, Telegram y Gmail reales** |
| 7 | Actualización desde 3.1 con datos | `SurveyMigrationTest` (esquema y datos exactos de 3.1; mapa de calor idéntico antes y después), `SurveyMigrationInstrumentedTest` (actualización real con SQLiteOpenHelper), `Legacy31Test` (recuperación desde el ZIP de 3.1) | ✔ JVM; la prueba instrumentada falta ejecutarla |

### Qué no se ejecutó en emulador o dispositivo
Nada. No hubo emulador ni teléfono disponible y no se pudo descargar el SDK ni las dependencias. Por eso queda pendiente:
1. `./gradlew assembleDebug`. Es la primera comprobación: el enlace real de recursos (aapt2) y las firmas reales de las bibliotecas no se verificaron.
2. `./gradlew testDebugUnitTest`: las mismas 58 pruebas.
3. `./gradlew connectedDebugAndroidTest` en un emulador con API 34 o 35: 7 pruebas instrumentadas. Usan bases aparte y no tocan `campus.db`.
4. Revisión visual en pantallas pequeñas, letra grande y tema oscuro.

### Qué validar en campo con UNAP WIFI
- Cuántas solicitudes rechaza Android en cada modelo de teléfono. Desde Android 9 las apps en primer plano tienen un límite de escaneos (4 cada 2 minutos) y la app pide uno cada 30 s. El detalle de la visita registra solicitudes y rechazos.
- Que `UNAP WIFI` se detecte con su nombre exacto en 2,4 y 5 GHz, y si conviene otra meta de escaneos.
- La precisión real del GPS junto a los edificios y el umbral de 10 m para ofrecer la ubicación GPS frente a la del plano.
- La carga de teselas de OpenStreetMap en la red del campus y su caché sin conexión.
- Compartir `puntos.geojson`, `puntos_cobertura.kml` y los ZIP por WhatsApp, Telegram y Gmail, y abrir el KML en Google Earth.
- La actualización en un teléfono con datos reales de 3.1 (ver la firma del APK) o la recuperación desde su ZIP.
- El intercambio de `proyecto_wifi.zip` entre dos teléfonos con recorridos distintos, incluido un conflicto.
- La batería con la pantalla encendida durante jornadas largas.
- El flujo completo en Python con datos reales. Los archivos de `herramientas/ejemplos_simulados/` permiten preparar los scripts antes.

## Cómo compilar y probar
```
./gradlew assembleDebug                 # APK en app/build/outputs/apk/debug/
./gradlew testDebugUnitTest             # pruebas de la capa de datos (SQLite real en la computadora)
./gradlew connectedDebugAndroidTest     # pruebas en emulador o teléfono
python3 herramientas/verificar_exportaciones.py <archivos exportados>
```
Versión: `versionName 3.2`, `versionCode 5`. Para actualizar sobre 3.1 sin desinstalar, compila con la misma clave que firmó 3.1.

## Archivos principales
- `survey/data/`: lógica sin Android, probada en la computadora. Incluye el esquema y la migración (`SurveySchema`), el repositorio, las reglas de escaneo (`VisitRules`), los formatos `PointsGeoJson`, `HeatmapExport`, `CoverageKml` y `ProjectPackage`, y la compatibilidad con 3.1 (`Legacy31`).
- `survey/`: `SurveyActivity` (Medir, Mapa y Resultados), `FieldSession` (captura), `SurveyDb` y `AndroidSql`.
- `survey/ui/`: pantallas, hojas, pines, punto de ubicación e intercambio de archivos (`ExchangeUi`).
- `ui/AppNavigation.kt` y `ui/MainActivity.kt`: navegación común y Redes.
- `app/src/test/…/survey/data/` y `app/src/androidTest/…/survey/`: pruebas.
- `herramientas/`: validador de exportaciones y ejemplos simulados.
