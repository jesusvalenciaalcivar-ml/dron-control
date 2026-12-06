# Protocolo teléfono → PC

Contrato entre la app del dron y la app de escritorio (proyecto AgroScan-Desktop). Si se cambia un lado, se cambia aquí y en el otro.
Hay dos canales, los dos sobre el Wi-Fi `AgroScan` de la PC y sin internet:

| Canal | Qué lleva | Teléfono | PC |
|---|---|---|---|
| **Telemetría en vivo** — UDP 8765 | Posición, batería, estado y ruta, varias veces por segundo. Si se pierde un paquete no importa | `network/TelemetryStream`, `network/TelemetryPacket` | `features/telemetry/TelemetryReceiver` |
| **Registros de vuelo** — HTTP (TCP) 8766 | El registro de cada salida y sus eventos con las **marcas del video**. Cada envío se confirma | `network/FlightLogSync` | `features/flightlog/FlightLogServer` |
| **Vista previa de la cámara** — HTTP (TCP) 8766, ruta `/camara` | ~4 imágenes JPEG por segundo durante la misión, solo para mirar | `network/CameraFeed`, `network/CameraFrame` | `features/camera/CameraFeed` |

Las secciones que siguen hasta "Registros de vuelo" son de la telemetría en vivo.

## Transporte
- **UDP**, del teléfono a la PC, puerto **8765**. El teléfono envía; la PC escucha **solo en su IP de la zona móvil** (`192.168.137.1`) y solo mientras la Red Local está encendida.
- La PC es la zona móvil de Windows: SSID `AgroScan`, IP fija `192.168.137.1`. El teléfono se une a esa red con `PcLink`
  y ata el socket a ella (`Network.bindSocket`), porque ese Wi-Fi no es la red por defecto del teléfono (no tiene internet).
- Un datagrama = un objeto JSON (UTF-8). Los campos desconocidos se ignoran y un campo sin dato **no se envía** (el receptor lo toma como "sin dato").
- Sin conexión ni confirmación: no hay nada que se pueda colgar. Un paquete perdido lo reemplaza el siguiente.

## Cuándo se envía
| Paquete | Frecuencia | Para qué |
|---|---|---|
| `tel` | cada 0,5 s mientras el teléfono esté conectado a la PC | Datos vivos: posición, batería, estado de la misión |
| `plan` | cada 5 s, desde que el operador inicia una salida (antes de despegar) y mientras dura | La misión: nombre, número de salida, altura, modo, origen y ruta (se repite porque UDP puede perderlo) |
| `lote` | igual que `plan` | El contorno del lote |

Importante: `plan` y `lote` salen **al iniciar la salida** (cuando se pulsa iniciar tras el checklist), no mientras solo se planifica o verifica; antes de eso solo va `tel`. Para que el mapa de la PC no cambie de golpe sin aviso, mientras el operador prepara la misión `tel` lleva `etapa` y la PC muestra "Marcando el perímetro…", "Generando la ruta…" o "Verificando antes de despegar…" hasta que llega el `plan`.

El teléfono envía desde un hilo propio y nunca espera a la red: un Wi-Fi caído o lento no afecta al vuelo. Si el enlace se cae,
la app lo vuelve a pedir con los mismos datos (`PcLink.shouldReconnect`): **durante una misión cada 10 s, sin límite**; fuera de
misión cada 30 s y solo los primeros 5 min (después lo normal es que la PC esté apagada). Android puede volver a mostrar su aviso
de confirmación al reconectar.

## Paquete `tel`
```json
{"v":1,"tipo":"tel","seq":1042,"t_ms":1793022406491,"lat":-0.2994723,"lon":-79.4881712,"alt_m":25,"vel_ms":1.77,
 "rumbo":212,"bat":78,"sat":29,"enlace":92,"fase":"FLYING","volando":true,"wp":3,"wp_total":6,"avance":0.412,
 "dist_m":97.2,"grabando":true,"fotos":0,"t_vuelo_s":131}
```
| Campo | Unidad | Significado |
|---|---|---|
| `v` | – | Versión del protocolo (hoy 1) |
| `seq` | – | Contador del teléfono, crece de a 1 |
| `t_ms` | ms | Hora del teléfono (epoch UTC). El receptor descarta paquetes con `t_ms` menor o igual al último |
| `dron` | bool | El teléfono está conectado al dron. Con `false`, batería, altura, satélites… son valores por defecto: la PC debe mostrarlos como "sin dato". Ausente = `true` |
| `lat`, `lon` | grados | Posición del dron. **Ausentes** si no hay GPS |
| `alt_m` | m | Altura sobre el punto de despegue |
| `vel_ms` | m/s | Velocidad |
| `rumbo` | grados | Hacia dónde mira el dron (0 = norte, 90 = este). Ausente si no se conoce |
| `curso` | grados | Hacia dónde **se mueve** el dron (0 = norte, 90 = este), de la velocidad que mide el dron. **Ausente** si va a menos de 0,3 m/s. No es lo mismo que `rumbo`: en las misiones con rumbo fijo el dron vuela de costado o hacia atrás. La PC dibuja la flecha con `curso` y, si falta, con `rumbo` |
| `bat` | % | Batería |
| `sat` | – | Satélites GPS |
| `enlace` | 0–100 | Calidad del enlace de control |
| `fase` | texto | Fase de la salida: `IDLE`, `PREPARING`, `TAKING_OFF`, `CLIMBING`, `FLYING`, `PAUSED`, `HOLDING`, `RETURNING`, `FINISHED`… |
| `volando` | bool | El dron está en el aire |
| `wp`, `wp_total` | – | Waypoint objetivo y total de la ruta completa |
| `avance` | 0–1 | Avance de la ruta completa |
| `dist_m` | m | Metros de ruta recorridos |
| `grabando` | bool | La cámara está grabando video |
| `fotos` | – | Fotos tomadas en la salida (0 en misiones de video) |
| `t_vuelo_s` | s | Tiempo de la salida |
| `t_rec_s` | s | Segundos que lleva grabando el video de esta salida (0 si no graba) |
| `cuadros` | – | Cuadros del video que salen de lo recorrido (recorrido / separación entre cuadros), lo mismo que "Cuadros previstos" en la pantalla de misión |
| `etapa` | texto | Paso en que el operador prepara la misión en el teléfono: `perimetro` (editor del lote), `planificacion` o `verificacion`. **Ausente** fuera de esos pasos (inicio, vista de cámara, misión en vuelo). Lo fija `TelemetryStream.etapa` desde la navegación |

## Paquete `plan`
```json
{"v":1,"tipo":"plan","seq":1043,"t_ms":1793022406991,"mision":"Lote Norte - Barrido 1","salida":2,"salidas":3,
 "altura_m":25,"modo":"video","home":[-0.2990,-79.4890],"ruta":[-0.299472,-79.488171,-0.299536,-79.487808]}
```
| Campo | Significado |
|---|---|
| `mision` | Nombre de la misión |
| `salida`, `salidas` | Número de esta salida para el operador y total estimado ("salida 2 de 3") |
| `altura_m` | Altura de la ruta, en metros |
| `modo` | `video` o `foto` |
| `home` | Punto de origen `[lat, lon]`; ausente si aún no está fijado |
| `ruta` | Lista **plana** `[lat1, lon1, lat2, lon2, …]` con los waypoints de la **ruta completa** (6 decimales). Con más de 150 puntos se quitan los que casi no se apartan de la recta entre sus vecinos (Douglas–Peucker, tolerancia creciente desde 1 m), así las esquinas del zigzag se conservan aunque la ruta traiga cientos de puntos intermedios (ruta con relieve); siempre quedan el primero y el último |

## Paquete `lote`
```json
{"v":1,"tipo":"lote","seq":1044,"t_ms":1793022406991,"perimetro":[-0.2990,-79.4890,-0.2990,-79.4870,-0.3010,-79.4870,-0.3010,-79.4890]}
```
- `perimetro`: lista plana `[lat1, lon1, …]` con los vértices del lote en orden de captura (el último no repite el primero). Con más de 60 puntos se quitan los que casi no cambian la forma (misma simplificación que `ruta`).

## Cómo decide la PC que hay señal
Hay señal si llegó un `tel` hace menos de **3 s**. Pasado ese tiempo muestra "Sin señal · último dato hace N s" y conserva la última posición en rojo. La misión en curso solo se muestra si el `plan` tiene menos de 15 s.
La PC arma la estela del dron con las posiciones recibidas y la vacía al empezar una salida nueva.

**Calidad de la señal:** cada paquete (`tel`, `plan`, `lote`) lleva `seq`, que crece de a 1. La PC cuenta cuántos números faltan
en los últimos 30 s y muestra "Señal Wi-Fi con el teléfono: N % de los datos llega" (`LinkMonitor` en la PC). Si el teléfono abre
la app de nuevo, `seq` vuelve a 0 y la medida empieza de cero.

## Registros del enlace (para revisar cortes después de volar)
Los dos lados anotan lo que pasa con la conexión, una línea por evento, un archivo por día:

| Dónde | Qué anota |
|---|---|
| PC: `Documentos\AgroScan\logs\pc-AAAA-MM-DD.log` (`core/EventLog`) | Red Local encendida/apagada (también si Windows la apaga), equipos conectados, primer paquete, **SEÑAL PERDIDA** / **SEÑAL RECUPERADA tras N s**, resumen por minuto (paquetes recibidos y perdidos, fase, dron, batería), planes recibidos, salidas recibidas, cámara (imágenes por minuto), Firewall, errores |
| Teléfono: `Android/data/<app>/files/logs/enlace-pc-AAAA-MM-DD.log` (`network/LinkLog`) | Conexión al Wi-Fi de la PC y sus cortes, reintentos, resumen por minuto (paquetes enviados, errores, **señal del Wi-Fi en dBm**, fase, dron, batería, altura), cámara, envío de registros de vuelo |

El teléfono manda sus registros de los últimos 7 días a la PC cada vez que envía registros de vuelo (al cerrar una salida y con
"Enviar vuelos pendientes"): `POST /logs/enlace-pc-AAAA-MM-DD.log` con el texto (puerto 8766). La PC los guarda en
`Documentos\AgroScan\logs\telefono\` (reemplaza el del mismo día; solo acepta ese formato de nombre). Así los dos registros
quedan juntos en la PC.

**Ahorro de energía de la zona móvil:** Windows apaga la zona móvil si cree que no hay nadie conectado. La app de escritorio lo
desactiva cada vez que enciende la Red Local (`NetworkOperatorTetheringManager.DisableNoConnectionsTimeout`, no pide permisos).

## Windows y seguridad
**El usuario no escribe ningún comando.** La primera vez que enciende la Red Local en la app de escritorio, Windows muestra una sola
ventana: *"¿Quieres permitir que esta aplicación haga cambios en el dispositivo?"* → **Sí**. Con eso la app crea la regla del Firewall
(`features/redlocal/LocalFirewall` en AgroScan-Desktop). Si la regla ya existe no vuelve a preguntar. Si el usuario responde **No**,
la pantalla de Red Local avisa que el teléfono no podrá enviar datos; basta con apagar y encender la Red Local para volver a intentarlo.

Crea dos reglas con esa única confirmación, lo más estrechas posible: entrada **UDP 8765** (`AgroScan telemetria xxxxxxxx`) y
**TCP 8766** (`AgroScan registros xxxxxxxx`), cada una solo en la IP local `192.168.137.1`, solo desde `192.168.137.0/24` y solo para el
programa de AgroScan (`AgroScan.exe` instalado, o el `java.exe` con que corre en desarrollo). `xxxxxxxx` es una huella de la ruta del
programa: si AgroScan cambia de lugar, las reglas se rehacen.

- Para quitarlas: en PowerShell como administrador, `Get-NetFirewallRule -DisplayName 'AgroScan *' | Remove-NetFirewallRule`.
- Si al abrir la app Windows muestra *"El Firewall de Windows bloqueó algunas características"*, se puede **cancelar**: la regla de arriba
  ya da el permiso justo que hace falta.
- El ahorro de energía de la zona móvil lo desactiva la app sola al encender la Red Local (ver "Registros del enlace").

**Qué tan expuesto queda el puerto.** Muy poco, por capas:
1. **El puerto solo existe en la red de la zona móvil.** La app lo abre en `192.168.137.1`, no en todas las redes de la PC: desde el Wi-Fi de
   la casa, la oficina o un café el puerto no existe. Con la Red Local apagada no hay ningún puerto abierto.
2. **La red tiene contraseña WPA2** que cambia cada vez que se abre la app de escritorio y solo se muestra en su pantalla: para entrar hay
   que estar viendo la PC.
3. **Firewall:** solo esa red, solo esos puertos, solo AgroScan (reglas de arriba).
4. **La app descarta** cualquier paquete cuyo origen no sea `192.168.137.x` (`LocalHotspot.isLocalNetwork`).
5. **El protocolo no lleva órdenes.** La PC solo lee el texto y lo muestra: no ejecuta nada ni abre archivos. Lo peor que logra un paquete
   falso es mostrar datos falsos o basura (que se descarta al leerla: JSON inválido, demasiado anidado o con tipos equivocados). Un paquete
   que provocara un error inesperado se descarta sin apagar el receptor.
6. La estela está limitada a 20.000 puntos, así que un flujo de paquetes no llena la memoria.

Lo que **no** hay: autenticación por paquete. Quien ya esté dentro de la red con la contraseña podría enviar telemetría falsa. Si algún día se
necesita, se añade un código compartido firmado (HMAC) en cada paquete; no hace falta mientras el protocolo no lleve órdenes.

## Probar sin el teléfono
Con la app de escritorio abierta y la **Red Local encendida** (el puerto solo existe en `192.168.137.1`), desde PowerShell en la misma PC:
```powershell
$u = New-Object System.Net.Sockets.UdpClient
$b = [Text.Encoding]::UTF8.GetBytes('{"v":1,"tipo":"tel","t_ms":1,"lat":-0.2995,"lon":-79.4881,"alt_m":25,"vel_ms":1.8,"bat":80,"sat":20,"fase":"FLYING","volando":true,"t_vuelo_s":60}')
$u.Send($b, $b.Length, "192.168.137.1", 8765) | Out-Null
```
(Enviar a `127.0.0.1` ya no llega: la app no escucha ahí.)

## Registros de vuelo (HTTP, puerto 8766)
El registro de cada salida (`salida-N.csv`, posición cada ~200 ms) y sus eventos (`salida-N.events.jsonl`, con las **marcas** que dicen
qué segundo del video corresponde a cada posición) pasan a la PC, que los junta con el video de la microSD para extraer los cuadros.

**Cuándo se envía**
- **Automático** al cerrar cada salida, si el teléfono está conectado a la PC (`MissionRunner` → `FlightLogSync.sendInBackground`). En
  segundo plano: nunca afecta al vuelo; si falla, queda pendiente.
- **Botón "Enviar vuelos pendientes"** en Red Local → PC, para lo que se voló sin la PC cerca.
- En los dos casos el teléfono primero pregunta qué salidas tiene la PC y envía **solo las que faltan**. No se marca nada en el teléfono:
  un corte a mitad, otra PC o una carpeta borrada en la PC se resuelven solos al volver a enviar.

**Peticiones** (por el Wi-Fi de la PC, `PcLink.network`; Android permite HTTP sin cifrar solo hacia `192.168.137.1`,
ver `res/xml/network_security_config.xml`):

`GET /salidas` → las salidas que la PC ya tiene:
```json
{"salidas":["7c9e6679-7425-40de-944b-e07fc1f90ae7"]}
```

`POST /salidas/<uuid de la salida>` → una salida con sus dos archivos (texto tal cual):
```json
{"v":1,
 "salida":{"uuid":"7c9e6679-…","indice":1,"estado":"COMPLETADA","inicio_ms":1793022406491,"fin_ms":1793023306491,
           "video_inicio_ms":1793022460000,"video_fin_ms":1793023250000},
 "vuelo":{"uuid":"0f8fad5b-…","inicio_ms":1793022000000,"modo":"video"},
 "mision":"Sector 1","lote":"Finca Sánchez",
 "registro_csv":"t_ms,lat,lon,…\n…","eventos_jsonl":"{\"t_ms\":…,\"evento\":\"marca\",…}\n…"}
```
| Campo | Significado |
|---|---|
| `salida.uuid` | UUID de la salida; debe coincidir con el de la dirección |
| `salida.indice` | Orden de la salida en el vuelo, desde 0 (la PC la guarda como `salida-<indice+1>`) |
| `salida.video_inicio_ms`, `video_fin_ms` | Cuándo empezó y terminó de grabar (epoch UTC). La PC los usa para saber a qué salida pertenece cada video de la microSD. `null` en modo foto |
| `vuelo.uuid`, `vuelo.inicio_ms`, `vuelo.modo` | Vuelo al que pertenece (todas sus salidas van a la misma carpeta) |
| `mision`, `lote` | Nombres, para que la carpeta sea legible |
| `registro_csv`, `eventos_jsonl` | Los dos archivos de la salida, sin cambios (formato en `docs/ESTRUCTURA_DE_DATOS.md`, sección 5) |

Respuestas: `200 {"ok":true,"nuevo":true}` (guardada), `200 {"ok":true,"nuevo":false}` (ya estaba: la PC no la toca), o un error
`4xx` con `{"error":"motivo"}`.

**Dónde queda en la PC:** `Documentos\AgroScan\vuelos\<fecha>_<lote>_<misión>_<uuid8>\salida-N\` (la carpeta base se puede cambiar
en Procesamiento). Ahí mismo el importador de la microSD copia los videos de esa salida (`video\`). Ver el README de AgroScan-Desktop.

**Seguridad:** las mismas capas que la telemetría (puerto solo en la Red Local, Firewall estrecho, solo equipos `192.168.137.x`) y
además: lo que llega solo se guarda como texto (nunca se ejecuta), los UUID se validan antes de usarlos en nombres de carpeta, cada
salida se escribe **una sola vez** (un envío falso no pisa uno real) y el cuerpo tiene un máximo de 64 MB.

## Historial para la base de datos de la PC (HTTP, puerto 8766, ruta `/sync`)
Los **lotes** (con su perímetro), las **misiones** (con sus parámetros y ruta), los **vuelos** y las **salidas** pasan a la base de datos
de la PC (PostgreSQL), para su pantalla de Inicio y lo que venga después (`network/HistorySync`).

**Cuándo:** en cada envío de los registros de vuelo (al cerrar cada salida y con "Enviar vuelos pendientes"), después de las salidas.
Va **todo el historial cada vez**, no solo lo nuevo: no se marca nada en el teléfono y la PC nunca queda a medias. La PC guarda cada
fila por su UUID, así que repetir no duplica nada. Como las rutas que siguen el relieve pesan cientos de KB por misión y por vuelo, el
historial **se parte en varios `POST /sync`** de unos 8 MB (la PC rechaza más de 64 MB de una vez). Cada envío es completo por sí solo: lleva
misiones enteras, con su lote y todos sus vuelos y salidas (y los lotes sin misiones van en el primero), así que la PC los guarda uno por
uno, cada uno en su transacción, sin importar el orden.

`POST /sync`:
```json
{"v":1,
 "lotes":[{"uuid":"…","nombre":"Finca Sánchez","area_ha":1.5,"creado_ms":1793195800000,"vertices":[[-0.299,-79.488],[-0.299,-79.487],…]}],
 "misiones":[{"uuid":"…","lote":"<uuid del lote>","nombre":"Sector 1","estado":"COMPLETADO","duracion_min":12.5,"fotos":80,
              "ruta":"<WaypointPlan en JSON, como texto>","creado_ms":…,"actualizado_ms":…,
              "parametros":{"altura_m":25,"traslape_lateral_pct":70,"traslape_frontal_pct":75,"margen_interno_m":3,"altura_copa_m":4,"modo":"video"}}],
 "vuelos":[{"uuid":"…","mision":"<uuid de la misión>","estado":"COMPLETADO","inicio_ms":…,"fin_ms":…,"modo":"video",
            "perimetro":"[[lat,lon],…] como texto","ruta":"<WaypointPlan volado, como texto>","total_wp":6,"siguiente_wp":6,
            "salidas":[{"uuid":"…","indice":0,"desde_wp":0,"hasta_wp":5,"estado":"COMPLETADA","motivo":null,"inicio_ms":…,"fin_ms":…,
                        "bateria_inicio":98,"bateria_fin":41,"video_inicio_ms":…,"video_fin_ms":…,"distancia_m":812.5}]}]}
```
- Los hijos apuntan al padre por **UUID** (los id de Room no salen del teléfono). `vertices` va en el orden del perímetro, como `[lat, lon]`.
- Lo que no se sabe va como `null`. Estados: los nombres de los enums (`EstadoMision`, `EstadoVuelo`, `EstadoSalida`); `modo`: `video` o `foto`.

Respuestas: `200 {"ok":true,"lotes":1,"misiones":1,"vuelos":1,"salidas":1}`; `409` si nadie inició sesión en la PC (todo queda a nombre
de quien tiene la sesión: el teléfono no tiene cuentas); `400` si algo no es válido; `500` si la base de la PC falló. En todos los
errores la PC no guarda **nada de ese envío** (una sola transacción por envío; si el historial va en varios y falla el segundo, el primero
ya quedó guardado) y el siguiente envío trae todo otra vez. El teléfono lo anota en su registro del
enlace y lo muestra al pulsar "Enviar vuelos pendientes".

**Lo que no hace:** lo borrado en el teléfono no se borra en la PC, y lo que se edite en la PC no vuelve al teléfono.

**Seguridad:** las mismas capas que los registros de vuelo (Red Local, Firewall estrecho, solo `192.168.137.x`, 64 MB como máximo, nada
se ejecuta). A diferencia de las salidas, el historial **sí se actualiza** (el teléfono edita lotes y misiones): quien esté en la Red
Local podría cambiar nombres o estados, no borrar nada. La zona móvil tiene contraseña.

## Vista previa de la cámara (HTTP, puerto 8766, ruta `/camara`)
Para ver en la PC lo que mira la cámara mientras se vuela, como la ventana pequeña del teléfono. **Solo para mirar**: el video
bueno sigue grabándose en la microSD.

**Cuándo se envía:** solo con la **misión en curso** (`MissionExecutor.status.running`), el teléfono conectado a la PC y la
**pantalla de Telemetría de la PC abierta**. La PC lo dice en cada respuesta (`seguir`): mientras nadie mira, el teléfono solo
pregunta cada 3 s y **no le pide imágenes al SDK** (pedirlas lo obliga a decodificar el video aparte: gasta batería).

**Cómo:** el teléfono toma imágenes NV21 de la cámara (`ICameraStreamManager.addFrameListener`), una cada 250 ms como máximo, las
achica a la mitad (1920×1080 → 960×540, tomando un píxel de cada dos: `CameraFrame.halfNv21`), las comprime en JPEG (calidad 50,
~30–60 KB) y las envía. Achicar, comprimir y enviar va en otro hilo; si hay una imagen en camino, las nuevas se descartan: nunca se
acumulan ni frenan el control del vuelo. Mismo puerto que los registros: no hace falta otro permiso del Firewall.

`GET /camara` → `{"seguir":true|false}` (¿la PC quiere imágenes?)

`POST /camara` con el JPEG como cuerpo (`Content-Type: image/jpeg`) → `{"seguir":true|false}`. La PC acepta solo equipos de la
Red Local, solo JPEG (empiezan con `FF D8`) y de hasta 2 MB; la imagen solo se muestra (no se guarda en disco). Sin imágenes
durante 3 s, la PC deja de mostrar la última.

## Lo que NO hace
- No manda el video de la microSD por Wi-Fi: ese sale de la tarjeta y la PC lo importa (Procesamiento → Importar desde la microSD).
  La vista previa de la cámara es de baja calidad y no se guarda.
- No lleva órdenes de la PC al dron: el botón "ABORTAR (RTL)" de la PC no hace nada y cualquier orden tendría que diseñarse aparte (seguridad de vuelo).
- La telemetría en vivo no garantiza entrega; lo que importa del vuelo es el registro de vuelo, que sí se confirma (sección anterior).
