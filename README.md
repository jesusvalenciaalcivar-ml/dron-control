# AgroScan Pro (dron-control)

Aplicación Android que **mapea lotes de cultivo con un DJI Mini 3**: captura el perímetro del lote con el dron, genera la ruta de barrido,
la vuela de forma automática (repartida en las baterías que haga falta), registra todo para georreferenciar el video y guarda el historial
de lotes, misiones y vuelos. Está pensada para trabajar **sin internet**, en campo.

En el teléfono la app se llama **AgroScan-Pilot** (recurso `launcher_label`; el SDK de DJI sobrescribe `app_name`, por eso no se usa ese nombre).

Es una de las dos partes de un sistema mayor:

| Parte | Qué hace |
|---|---|
| **App móvil (este repositorio)** | Habla con el dron, levanta el perímetro, planifica con *coverage path planning*, vuela la ruta, guarda el historial |
| **App de escritorio** (otro repositorio) | Duplica el historial, hará de estación LAN/espejo durante la misión, extrae los cuadros del video, arma el ortomosaico y diagnostica el cultivo de plátano con IA |

## Qué hace la app

1. **Conectar** con el dron (SDK de DJI v5, control remoto RC-N1).
2. **Levantar el lote**: volar a cada esquina y fijar el vértice (con validación de GPS y de que el polígono no se cruce), o escribir las coordenadas.
    Al marcar, una **mira en el centro de la cámara** ("PUNTO A MARCAR") indica el punto que queda justo bajo el dron, que es la posición que se guarda como vértice (no lo que se ve en la imagen). La mira **se muestra siempre que el dron está en vuelo** y se corre en la imagen según el ángulo del gimbal (`nadirDrop`): con la cámara al suelo (-90°) cae en el centro; al inclinarla baja en la imagen, y si ya sale de la imagen se pega al borde de abajo en ámbar con el aviso "PUNTO BAJO EL DRON, FUERA DE LA IMAGEN". Usa el campo de visión vertical del video (`DroneProfile.videoVerticalFovDeg`, ~42,8° en el Mini 3) y un modelo de cámara simple: es una guía en hover, no una medición. Al marcar un vértice con la cámara inclinada, la app la baja sola (`GimbalLook`) para que se vea el punto marcado y **la devuelve al ángulo que tenía en cuanto llega abajo**, avisando en pantalla; si el operador mueve el gimbal a mano mientras baja, el regreso se cancela. Solo ocurre si el vértice se aceptó, y no se baja al entrar a la pantalla. Si el ángulo anterior se desconoce, baja pero no puede volver.
3. **Planificar**: altura, traslape lateral y frontal, margen interno, altura del cultivo y modo de captura (video o fotos). Calcula la ruta en zigzag,
   la resolución (GSD), el tiempo, la batería y **cuántas baterías** hacen falta. La ruta **sigue el relieve**: la altura es sobre el terreno, no sobre el
   despegue (ver [Ruta que sigue el relieve](#ruta-que-sigue-el-relieve)).
4. **Verificar**: checklist previo al despegue (batería, GPS, enlace, tarjeta microSD, ruta dentro del lote, punto de origen…) y plan de salidas. Cada punto que falla explica qué significa; si falta el punto de origen, indica cómo se registra y permite fijarlo en la posición del dron ("Fijar aquí").
5. **Volar** cada salida con Virtual Stick: despega, sube, recorre la ruta grabando, vuelve a casa y se detiene a ~2 m para que el operador decida si es seguro aterrizar.
6. **Guardar el historial**: lote → misiones → vuelos → salidas, con un registro de vuelo (CSV) por salida.
7. **Red local**: unirse desde la propia app al Wi-Fi `AgroScan` de la PC de escritorio (ver [Red local y galería](#red-local-y-galería-del-dron)).
8. **Galería del dron**: ver las fotos y videos de la microSD y descargarlos al teléfono (`Pictures/AgroScan`, `Movies/AgroScan`).

## Arquitectura

Aplicación de una sola `Activity` con Jetpack Compose. La lógica de dominio es pura Kotlin (sin SDK ni Android) y está probada; el SDK de DJI queda en
`sdk/`, `telemetry/`, `flight/` y `mission/MissionExecutor`.

| Paquete | Responsabilidad | Archivos principales |
|---|---|---|
| `survey/` | Geometría del lote y levantamiento del perímetro | `GeoCoord` (`LocalFrame`), `PolygonGeometry`, `SurveySession`, `SurveyVertex` |
| `planning/` | Fotogrametría y planificación de la ruta | `CoveragePlanner`, `ReliefPlanner` (+ `ReliefAdvice`), `Photogrammetry`, `DroneProfile`, `OverlapPreset`, `RouteChecks` |
| `terrain/` | Altura del terreno (modelo de elevación) | `ElevationModel`, `TerrariumTiles` / `TileElevationModel` (puros), `TransitCorridor`, `TerrainStore` (descarga y disco) |
| `mission/` | La ruta, su reparto en baterías y su ejecución | `WaypointPlan`, `SortiePlanner`, `Preflight`, `MissionRunner`, `MissionExecutor`, `LegGuidance`, `FlightLog`, `SdCard`, `DistanceMarker` |
| `data/` | Persistencia local (Room) | `AgroDatabase`, `Entities`, `Daos`, `AgroRepository`, `Migrations` |
| `map/` | Mapa satelital (Mapbox) y mapas sin conexión | `AgroMap`, `MapConfig`, `OfflineMaps`, `NetworkMonitor` |
| `sdk/` | Conexión con el dron y utilidades del SDK | `DJIConnectionManager`, `DJIUtils`, `AppStatus` |
| `telemetry/` | Telemetría y estado del dron | `TelemetryManager`, `TelemetryData`, `DroneInfo`, `GpsQuality` |
| `flight/` | Órdenes de vuelo y aterrizaje | `FlightActions`, `LandingGuard` |
| `camera/` | Órdenes a la cámara (modo y disparo) y archivos de la microSD | `CameraControl`, `MediaGalleryManager` (listar y descargar), `ChunkTracker` (verifica que la descarga llegó completa) |
| `network/` | Enlace Wi-Fi con la PC de escritorio: telemetría en vivo, registros de vuelo, vista previa de la cámara y registro del enlace | `PcLink`, `TelemetryStream` (UDP), `TelemetryPacket` (arma el JSON), `FlightLogSync` (HTTP), `CameraFeed` + `CameraFrame` (vista previa), `LinkLog` |
| `ui/` | Pantallas y componentes | `MainActivity` (navegación), `*Screen.kt`, `LocalNetworkScreen`, `GallerySection`, `NorthIndicator`, `AgroUi`, `AgroTheme`, `Formatters` |

Reparto del equipo: el módulo SIG y de planificación (`survey/`, `planning/`, `mission/WaypointPlan`, `data/`, `map/`) y la telemetría/conexión
(`sdk/`, `telemetry/`, `flight/`, `MissionExecutor`) son responsabilidades distintas; el contrato entre ambos es la ruta ([`WaypointPlan`](app/src/main/java/com/jesus/dronplataneras/mission/WaypointPlan.kt)).

### Flujo de una misión

```
Inicio ─► Editor de perímetro ─► Planificación ─► Verificación ─► Misión en vuelo
            (SurveySession)       (CoveragePlanner)   (Preflight +      (MissionRunner ─► MissionExecutor)
                                  (Photogrammetry)     SortiePlanner)            │
                                                                                 ▼
                                              Room: vuelos / salidas  +  registro de vuelo (CSV)
```

- `CoveragePlanner` genera el zigzag; `Photogrammetry` convierte altura y traslape en separación entre pasadas, velocidad, tiempo y batería.
- `ReliefPlanner` añade a ese zigzag el terreno bajo cada waypoint (y los puntos intermedios que hagan falta) y elige la dirección de las pasadas; ver abajo.
- `SortiePlanner` parte la ruta en **salidas** (una por batería), siempre entre pasadas, y calcula desde dónde reanudar tras una interrupción.
- `MissionRunner` valida el pre-vuelo, abre el vuelo y la salida en la base y lanza `MissionExecutor`; al terminar, cierra la salida y avanza el punto de reanudación.
- `MissionExecutor` vuela con Virtual Stick a 10 Hz, graba el video o dispara las fotos y escribe el registro de vuelo.
- En modo video, mientras graba y recorre una pasada, el ejecutor escribe un evento `marca` en el registro cada `foto_cada_m` metros (`DistanceMarker`).
  Las marcas **no se ven en el video**: relacionan el segundo del video con la posición, para que el escritorio limpie y ordene los cuadros
  (formato en [docs/ESTRUCTURA_DE_DATOS.md](docs/ESTRUCTURA_DE_DATOS.md#salida-neventsjsonl-una-línea-json-por-evento)).
- Durante la misión, la ventana pequeña de la cámara muestra una **"N"** roja sobre su borde que apunta al norte según el rumbo del dron.
  Solo se dibuja con el gimbal a nadir (-90° ± 5°, `isNadir`); con la cámara inclinada o sin dato se oculta, porque el norte ya no caería en el borde.

### Ruta que sigue el relieve

La altura de los waypoints se mantiene **sobre el terreno** (no sobre el despegue), así el GSD y el traslape no cambian aunque el lote tenga desnivel:

1. **Terreno** (`terrain/`): teselas de elevación «Terrarium» (AWS Open Data, zoom 14, ~10 m por píxel), bajadas con internet una sola vez al abrir el lote en
   Planificación y guardadas en `filesDir/terrain/` (cada una cubre ~2,4 km de lado en el ecuador). Sin internet y sin teselas guardadas no hay ruta con relieve (el
   interruptor «Seguir el relieve del terreno» se puede apagar para una ruta de altura fija, y el botón no genera una ruta plana en silencio); si la red no responde se
   deja de intentar con el resto de las teselas.
2. **Ruta** (`ReliefPlanner`): cada waypoint recibe `alt = suelo + agl − suelo_del_despegue`. Se muestrea el terreno cada 15 m a lo largo de cada tramo y se
   conservan solo los puntos intermedios que la altura necesita (Douglas–Peucker, tolerancia 2 m). Con desnivel de más de 5 m también se **compara la dirección
   de las pasadas** (los lados del lote y la de las curvas de nivel) por tiempo de vuelo real y se toma la más corta si ahorra ≥ 2 %: subir y bajar la ladera es más
   lento que volar a lo largo de ella. La separación entre pasadas no cambia (el GSD es constante).
3. **Al despegar** (`MissionRunner.startSortie`): el origen real del dron no es el que se supuso al planear, así que las alturas se **recalculan** con el terreno de
   donde despega (`WaypointPlan.rebasedTo`) antes del pre-vuelo; se usa el mismo modelo para el origen y la ruta, así su sesgo se cancela. Sin datos de terreno del origen
   no se vuela. Al planear, si el dron ya tiene su origen registrado se usa ese; si no, se supone el punto más bajo de la ruta (alturas todas positivas, del lado seguro
   para el límite de 120 m). El historial guarda la ruta planeada, no la recalculada. **Una ruta que pide más de 120 m sobre el despegue no se genera** (el botón se apaga con
   el motivo): no se podría volver a cargar, porque las rutas se validan con ese límite.
4. **Tránsito** (`TransitCorridor`): el dron sube en vertical sobre el origen y cruza hasta el primer waypoint a una sola altura; si el terreno de ese camino es más
   alto que el del primer waypoint, sube más (`altura_transito` en el registro). La altura de regreso a casa también cuenta esa altura, y el límite de 120 m del pre-vuelo también.
   Si el dron no llega a la altura de subida en el tiempo que daría media velocidad vertical + 20 s (p. ej. porque DJI Fly tiene un límite de altura menor), la salida se detiene.
5. **Ejecutor** (`LegGuidance`): la altura deseada se interpola a lo largo de cada tramo, con la subida del perfil como
   velocidad vertical previa, y la velocidad horizontal se limita para que el desnivel no pida más del 80 % de `DroneProfile.maxVerticalSpeedMs` (2 m/s). Con terreno
   plano la altura es constante. `SortiePlanner` y `Photogrammetry` cuentan ese tiempo extra en la batería, el vuelo y el video.
6. **Puntas del lote** (`CoveragePlanner.addTipSpurs`): el margen interno retira las pasadas del borde y en una punta aguda las retira mucho (un vértice de 8° con 5 m de margen
   retrocede 36 m, y las pasadas paralelas a un lado no entran en la cuña). Un vértice convexo que la huella de ningún tramo de barrido cubre (0,8 × la huella en la copa, con el rumbo fijo de la ruta) se visita con un waypoint
   sobre su bisectriz, dentro del lote, enganchado al extremo de pasada más cercano (cuenta como un giro más en la estimación). En lotes normales no añade nada.
7. **Avisos** (`ReliefAdvice`): relieve que obliga a pasar de 120 m sobre el despegue, menos de 15 m entre el dron y la copa y pendientes de más del 100 %.

**Límites del modelo:** mezcla varias fuentes y no se sabe cuánto de la copa de un cultivo alto refleja; tiene un error de varios metros y no ve lo que cambió desde que se construyó (el Mini 3
no tiene sensores de obstáculos: vuela con holgura sobre la copa). Los cercos, postes y cables no están en el modelo. El escritorio usa `agl_m` del evento `inicio` como altura de partida
de las imágenes (ver `ortomosaico/README.md`), porque `alt_m` (sobre el despegue) no sirve para armar el mosaico de un lote más bajo que el despegue.

### Batería y salidas

Una salida no pide nunca la batería llena: `DroneProfile.startBatteryMarginPct` (5 %) es lo que se da por gastado entre conectar, configurar y revisar antes de despegar, y el
presupuesto de una salida (`missionBudgetS`) es lo que da `100 − margen − reserva` %. Así, en una misión de varias baterías la primera salida pide como mucho el 95 %. La reserva (25 %) es lo que debe quedar al terminar para volver y aterrizar.

### Mapas sin conexión

Se bajan con internet desde «Mapas sin conexión» (Guardadas → Mapas offline): se mueve el mapa, lo que queda en el recuadro se descarga. La pantalla se centra en **tu ubicación**
(punto azul; botón «Mi ubicación») y muestra el área en km². Funcionamiento (Mapbox Maps SDK v11):

- Para ver el mapa sin internet hacen falta **los estilos y los mosaicos del área**. Una descarga se da por buena cuando terminaron los dos estilos (satélite y estándar) **y** la
  región; si algo falla, se borra lo bajado y se explica el motivo. Al terminar sale una ventana de confirmación con el tamaño. Las áreas incompletas se marcan en la lista.
- La descarga vive en `OfflineMaps`, no en la pantalla: cambiar de pestaña no la cancela, y «Descargas» muestra la que está en curso con su avance.
- Mapbox limita las solicitudes por token y por minuto (HTTP 429) y el almacén de mosaicos reintenta cada ~1 minuto sin avisar. La app limita las solicitudes simultáneas
  (`OfflineMaps.MAX_REQUESTS_PER_HOST`) y, si la descarga se frena, muestra «Mapbox está limitando las descargas… reintenta en N s» o «Sin avance hace N s». En logcat
  (etiquetas `OfflineMaps` y `Mapbox`) se ven los 429 y cuánto pide esperar Mapbox.
- El mapa satelital usa la Raster Tiles API de Mapbox, que requiere una cuenta con método de pago; una cuenta de prueba solo puede usar el mapa estándar.
- Se descarga del zoom 10 al 18 (`MapConfig.OFFLINE_MAX_ZOOM`). Sin internet el mapa no pasa del zoom 18 (más cerca no hay mosaicos); con internet llega hasta 22.
- `NetworkMonitor` le avisa a Mapbox si hay internet (`OfflineSwitch`): con un Wi-Fi conectado pero sin internet (p. ej. la red de la PC), Mapbox sirve de una vez lo guardado en vez de esperar a que venza
  cada petición. Mapas y descargas usan el mismo `TileStore` (se fija en `MapConfig.init`).
- En «Descargas», tocar un área la abre en el mapa; el interruptor **«Probar sin internet»** hace que Mapbox use solo lo guardado: si el área se ve así, sirve para volar sin señal.

### Seguridad del vuelo

- El pre-vuelo es el mismo en la pantalla, en el coordinador y en el ejecutor (`Preflight`).
- El ejecutor aborta por enlace perdido, mando recuperado por el piloto, batería baja, GPS ausente o desactualizado, dirección incorrecta o cámara que deja de captar.
- Antes de despegar prueba la cámara (foto de prueba) y verifica el gimbal a nadir.
- El cambio de la cámara entre video y foto se pide por el "modo plano" del SDK (`KeyCameraFlatMode`): el Mini 3 rechazaba el cambio clásico (`KeyCameraMode`) siempre con el error -15 (`NEED_REQUEST_AGAIN`), y por eso había que cambiarlo desde DJI Fly. Al preparar la cámara la app avisa "Cámara cambiada a modo …" (o el motivo si no pudo) y, si no lo logra, pide poner el selector foto/video del control remoto.
- El despegue se da por terminado al pasar de **0,5 m** con el dron en el aire (`TAKEOFF_DONE_ALT_M`): el Mini 3 se estabiliza a ~0,9–1,0 m, y con un umbral de 1,0 m las misiones abortaban con `TAKEOFF_FAILED`. Si no lo logra en 20 s, el aviso incluye la altura alcanzada.
- Si la cámara deja de grabar sola, el aborto (`RECORDING_FAILED`) informa el estado de la microSD **en el instante en que se detuvo** (`sdStateAtStop`); leerlo después mostraba "Lista" porque la tarjeta ya se había recuperado y ocultaba la causa real (p. ej. "Está escribiendo lento").
- Al empezar cada salida se baja la **altura de regreso a casa** del dron de los 100 m de fábrica a la de la ruta + 5 m (`FlightActions.returnHomeHeightFor`, mínimo 20 m). Esa altura la guarda el dron y la usan todos los regresos: el final de la misión, el botón RTH, la batería baja y las protecciones propias (enlace perdido). **El Mini 3 no ve obstáculos al frente**: la altura de regreso debe librar árboles, postes y cables entre el lote y el punto de origen. No se restaura al terminar: si vuelas con DJI Fly, revisa ese ajuste.
- El regreso a casa no aterriza solo: `LandingGuard` lo detiene a ~2 m y la barra de decisión pregunta al operador.
- Mientras el dron está en el aire no se puede salir de la pantalla de misión; hay un botón de control manual.

## Red local y galería del dron

Se entra desde el botón **Red local** de la pantalla de inicio (`LocalNetworkScreen`, dos pestañas).

**Conectar a PC** (`network/PcLink`)
- La PC de escritorio crea la zona Wi-Fi de Windows `AgroScan`; su IP siempre es `192.168.137.1` (editable en la pantalla).
- La app se une sola a esa red con la contraseña que muestra la PC (`WifiNetworkSpecifier` + `ConnectivityManager.requestNetwork`, tiempo máximo 30 s).
  Android pide confirmar **una vez** con su propio aviso. La red es de uso exclusivo de la app y no tiene internet: el tráfico hacia la PC debe salir por `PcLink.network`, no por un socket normal.
- Si el teléfono ya está en la subred de la PC (unido desde Ajustes) basta con eso y no pide contraseña.
- La contraseña se valida antes de pedir la red: **8 a 63 caracteres ASCII** (`PcLink.isValidPassword`); con otra cosa Android lanzaría una excepción. Cualquier excepción al armar o enviar la petición se muestra como aviso y el estado vuelve a "PC desconectada" (nunca se queda en "Conectando…").
- Requiere Android 10 (API 29) o más; en versiones anteriores hay que unirse al Wi-Fi desde Ajustes. Permiso añadido: `CHANGE_NETWORK_STATE`.
- **Telemetría en vivo (`network/TelemetryStream`):** con el teléfono conectado a la PC, cada 0,5 s manda por UDP (puerto 8765) la posición, batería, velocidad y estado de la misión, y cada 5 s, desde que se inicia una salida, la misión (nombre, número de salida, altura, modo, origen y ruta) y el contorno del lote. La app de escritorio los muestra en su pantalla de Telemetría (mapa con ruta y estela, tarjetas, batería del inicio). Va en un hilo aparte y sin conexión: una red caída o lenta nunca afecta al vuelo. Si el Wi-Fi se cae, la app lo vuelve a pedir: en misión cada 10 s, fuera de misión cada 30 s durante 5 min. Formato y reglas en [docs/PROTOCOLO_PC.md](docs/PROTOCOLO_PC.md).
- **Registro del enlace con la PC (`network/LinkLog`):** anota conexiones, cortes, reintentos y un resumen por minuto (paquetes, errores, señal del Wi-Fi en dBm, estado del dron) en `Android/data/<app>/files/logs/enlace-pc-AAAA-MM-DD.log`, y lo manda a la PC junto con los registros de vuelo para revisar los cortes después de volar.
- **Registros de vuelo a la PC (`network/FlightLogSync`):** al cerrar cada salida, si el teléfono está conectado a la PC, le envía por HTTP (puerto 8766) el registro de vuelo y los eventos con las **marcas del video** de cada salida que la PC todavía no tenga; el botón **Enviar vuelos pendientes** (Red Local → PC) hace lo mismo para lo que se voló sin la PC cerca. La PC los guarda en la carpeta de cada vuelo y ahí junta el video de la microSD. Android solo permite HTTP sin cifrar hacia la PC (`192.168.137.1`, ver `res/xml/network_security_config.xml`). Formato en [docs/PROTOCOLO_PC.md](docs/PROTOCOLO_PC.md).
- **Vista previa de la cámara en la PC (`network/CameraFeed`):** durante la misión, y solo mientras la pantalla de Telemetría de la PC está abierta, manda ~4 imágenes JPEG por segundo (960×540) de la cámara del dron. En otro hilo y descartando imágenes si la red va lenta: no afecta al vuelo. Es solo para mirar; el video bueno queda en la microSD.
- **Historial a la base de datos de la PC (`network/HistorySync`):** con cada envío de los registros de vuelo va también todo el historial (lotes con su perímetro, misiones, vuelos y salidas), partido en envíos de ~8 MB con misiones completas porque las rutas de relieve pesan cientos de KB; la PC lo guarda por UUID en PostgreSQL, a nombre de quien tiene la sesión allí. Formato en [docs/PROTOCOLO_PC.md](docs/PROTOCOLO_PC.md).

**Galería del dron** (`ui/GallerySection`, `camera/MediaGalleryManager`)
- Lista las fotos y videos de la microSD con su miniatura y permite descargarlos al teléfono: `Pictures/AgroScan` (fotos) y `Movies/AgroScan` (videos), vía MediaStore (Android 10+). Un archivo a la vez, con barra de progreso y botón para cancelar.
- Con el gestor de archivos del SDK activo la cámara no puede grabar ni volar, por eso solo se activa mientras la galería se usa y se libera al salir. **Está bloqueada con el dron en el aire, en misión o desconectado.**
- El SDK entrega el archivo en trozos con su posición (`offset`), a veces desordenados o repetidos, y avisa "terminó" incluso con errores. Por eso cada trozo se escribe en su posición exacta y la descarga solo se da por buena si llegaron **todos** los bytes (`ChunkTracker`); si faltan, espera hasta 5 s a los trozos tardíos y, si no llegan, borra el archivo a medias y avisa. Antes se guardaban videos corruptos por no hacer esto.
- **Ver un video sin descargarlo:** al tocar un video y luego ▶, el dron manda el video en baja resolución a la pantalla (`MediaManager.playVideoToSurface` del SDK; es lo mismo que "ver en baja resolución" de DJI Fly), con pausa, barra para saltar y tiempo. No se baja nada y el original 4K queda en la tarjeta. Sirve para teléfonos que no pueden decodificar 4K (el Infinix X6837 solo decodifica H.264 hasta 1440p). No se puede a la vez que una descarga, ni con el dron en el aire (igual que toda la galería). Si el dron no empieza a mandar video en 15 s, la pantalla avisa y sugiere descargar el video y verlo en la PC. **Sin probar con el dron**: la resolución exacta que manda el dron no está documentada y el reinicio al terminar el video (`seek(0)` + reanudar) es una suposición.
- El avance (porcentaje y MB/s, como en DJI Fly) se calcula con los **bytes ya guardados** sobre el tamaño del archivo y se refresca cada 0,5 s. No se usa el `onProgress` del SDK: sus dos números llegaban en otro orden y marcaba 100 % desde el primer instante aunque la descarga ni hubiera empezado.
- La descarga no es automática: el video no se pasa solo a la PC (no hay servidor ni protocolo todavía).

## Tarjeta microSD

Para grabar 4K el Mini 3 escribe ~100 Mbps (≈12,5 MB/s sostenidos); la tarjeta debe ser **U3/V30** o mejor, de marca (la velocidad de lectura es irrelevante para grabar). Hasta 32 GB se formatea FAT32 y por encima exFAT.
`mission/SdCard` traduce el estado que informa la cámara a un mensaje y a un nivel (info/aviso/error); `WRITING_SLOWLY` es error en video y aviso en fotos. Una tarjeta lenta provoca la pérdida de grabación a los pocos segundos (visto con una ENV 64 GB): el ejecutor aborta con `RECORDING_FAILED`.
Los eventos `grabando` / `grabacion_detenida` del registro llevan el estado de la tarjeta en ese momento.

## Datos

Toda la estructura de datos (base de datos, JSON de la ruta, registro de vuelo, archivos de intercambio, estado en memoria) está en
[docs/ESTRUCTURA_DE_DATOS.md](docs/ESTRUCTURA_DE_DATOS.md). El diagrama de la base de datos está en [docs/DIAGRAMA_BD.md](docs/DIAGRAMA_BD.md).

## Requisitos y compilación

- Android Studio reciente, JDK 21 (lo descarga Gradle según `gradle/gradle-daemon-jvm.properties`) y el SDK de Android (`compileSdk` 37). Dispositivo `arm64-v8a` (el SDK de DJI solo lo admite), `minSdk` 24, orientación horizontal.
- Un `local.properties` en la raíz (no se sube al repositorio):

  ```properties
  sdk.dir=C\:\\Users\\...\\Android\\Sdk
  DJI_API_KEY=<clave de la app registrada en DJI Developer>
  MAPBOX_ACCESS_TOKEN=pk.<token público de Mapbox>
  ```

  `DJI_API_KEY` es obligatoria (también vale como variable de entorno); sin `MAPBOX_ACCESS_TOKEN` el mapa no carga imágenes.

```bash
./gradlew :app:assembleDebug          # compilar el APK
./gradlew :app:testDebugUnitTest      # pruebas unitarias (JVM)
./gradlew :app:connectedDebugAndroidTest   # prueba de migración de la base (requiere dispositivo o emulador)
```

El build `debug` tiene `isDebuggable = false`: no se puede depurar ni leer el almacenamiento privado con `adb run-as`. Los registros de vuelo
solo se leen desde la app o con un build depurable.

## Pruebas

Las pruebas unitarias cubren la geometría, el planificador, la fotogrametría, el reparto en salidas, el pre-vuelo, el registro de vuelo, la lectura de la ruta
y la guardia de aterrizaje; y, de lo añadido después, `DistanceMarker` (marcas por distancia), `ChunkTracker` (descarga completa), `PcLink` (IP, subred y contraseña Wi-Fi) y `NorthIndicator` (posición de la "N" y gimbal a nadir).
**No hay pruebas del ejecutor con el dron**: antes de volar de verdad, probarlo en el simulador de DJI y a baja altura.
Tampoco se probaron sin dron la unión al Wi-Fi (`requestNetwork`) ni la escritura de la descarga (`MediaGalleryManager.Job`): solo su lógica pura.

## Limitaciones conocidas y pendientes

- **Lotes cóncavos:** el planificador solo avisa; la ruta puede salirse del lote (la verificación la bloquea si se aleja más de 10 m).
- **Servicio en primer plano:** no hay; Android podría pausar el proceso en una misión larga. La pantalla se mantiene encendida.
- **Ejes de Virtual Stick:** `MissionExecutor.groundPitchIsEast` se ajusta a mano; falta una calibración automática.
- **Espejo en vivo y sincronización con el escritorio:** los datos están preparados (UUID, registro de vuelo) pero no se transmiten. La app ya se une al Wi-Fi de la PC (`PcLink`) y le manda la telemetría en vivo; el historial y los registros de vuelo ya llegan a la PC; el video sigue saliendo por la microSD.
- **Regreso a casa (RTH):** en las pruebas iniciales nunca se vio moverse al dron; la misión termina con RTH, así que hay que confirmarlo a baja altura antes de una misión real.
- **Tarjeta microSD:** la ENV 64 GB probada es demasiado lenta para 4K; falta confirmar la Kingston Canvas Go! Plus (primero 4K ≥ 2 min en DJI Fly, luego una misión corta o en modo fotos).
- **Copias de seguridad:** `allowBackup="true"` con reglas de plantilla; ver [docs/ESTRUCTURA_DE_DATOS.md](docs/ESTRUCTURA_DE_DATOS.md#14-limitaciones-conocidas).
