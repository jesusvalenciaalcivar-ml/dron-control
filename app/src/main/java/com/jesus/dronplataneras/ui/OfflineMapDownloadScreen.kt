package com.jesus.dronplataneras.ui

import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jesus.dronplataneras.map.MapConfig
import com.jesus.dronplataneras.map.MapIcons
import com.jesus.dronplataneras.map.NetworkMonitor
import com.jesus.dronplataneras.map.OfflineMaps
import com.jesus.dronplataneras.map.OfflineRegionId
import com.jesus.dronplataneras.map.PhoneLocation
import com.jesus.dronplataneras.map.toPoint
import com.jesus.dronplataneras.survey.LatLon
import com.jesus.dronplataneras.survey.PolygonGeometry
import com.jesus.dronplataneras.telemetry.TelemetryManager
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraBoundsOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.ScreenCoordinate
import com.mapbox.maps.dsl.cameraOptions
import com.mapbox.maps.extension.compose.ComposeMapInitOptions
import com.mapbox.maps.extension.compose.MapEffect
import com.mapbox.maps.extension.compose.MapboxMap
import com.mapbox.maps.extension.compose.animation.viewport.rememberMapViewportState
import com.mapbox.maps.extension.compose.annotation.generated.PointAnnotationGroup
import com.mapbox.maps.extension.compose.annotation.generated.PolylineAnnotation
import com.mapbox.maps.extension.compose.rememberMapState
import com.mapbox.maps.extension.compose.style.MapStyle
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationOptions
import kotlinx.coroutines.delay

/** Recuadro de selección en fracciones del mapa (como DJI Fly: ancho, centrado arriba). */
private const val SEL_LEFT = 0.15f
private const val SEL_RIGHT = 0.85f
private const val SEL_TOP = 0.03f
private const val SEL_BOTTOM = 0.80f

/** Área máxima por descarga (km²): mantiene la descarga rápida y bajo el límite de Mapbox. */
private const val MAX_AREA_KM2 = 25.0

/**
 * Mapas sin conexión, al estilo DJI Fly: se mueve el mapa, lo que queda dentro del recuadro se
 * descarga con un toque. La pestaña "Descargas" lista y borra las áreas guardadas, y al tocar una se
 * ve en el mapa (con opción de probarla sin internet).
 */
@Composable
fun OfflineMapDownloadScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    remember { MapConfig.init(context) }
    var tab by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<OfflineMaps.Region?>(null) }

    val shown = preview
    if (shown != null) {
        RegionPreview(shown, onClose = { preview = null })
        return
    }

    Column(Modifier.fillMaxSize().background(Color.White)) {
        // Barra superior: atrás + pestañas centradas
        Box(Modifier.fillMaxWidth().height(52.dp)) {
            IconButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBackIos, contentDescription = "Volver", tint = Color(0xFF333333))
            }
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                TabLabel("Seleccionar mapa", tab == 0) { tab = 0 }
                TabLabel("Descargas", tab == 1) { tab = 1 }
            }
        }
        if (tab == 0) SelectArea() else DownloadsList(onOpen = { preview = it })
    }
    FinishedDialog(onShowDownloads = { tab = 1 })
}

@Composable
private fun TabLabel(text: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.clickable(onClick = onClick).padding(top = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text, fontSize = 17.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color(0xFF222222) else Color(0xFF777777)
        )
        Spacer(Modifier.height(8.dp))
        Box(Modifier.width(36.dp).height(3.dp).background(if (selected) Color(0xFF222222) else Color.Transparent))
    }
}

@Composable
private fun SelectArea() {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val online by NetworkMonitor.isOnline
    val t by TelemetryManager.telemetry

    val mapType by MapConfig.mapType
    val mapState = rememberMapState()
    val droneHasPosition = !t.latitude.isNaN() && t.latitude != 0.0
    val viewport = rememberMapViewportState {
        setCameraOptions {
            zoom(15.0)
            if (droneHasPosition) center(Point.fromLngLat(t.longitude, t.latitude))
            else center(Point.fromLngLat(-79.17, -0.25)) // Ecuador: hasta saber dónde está el operador
        }
    }
    var mapSize by remember { mutableStateOf(IntSize.Zero) }
    var corners by remember { mutableStateOf<Pair<Point, Point>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    // La descarga vive en OfflineMaps, no aquí: cambiar de pestaña no la corta
    val active = OfflineMaps.active.value
    val progress = active?.fraction
    val notice = slowdownNotice(active)
    // Ubicación del teléfono: el operador está donde quiere el mapa, así que se centra ahí y se marca
    var me by remember { mutableStateOf<LatLon?>(null) }
    var locating by remember { mutableStateOf(false) }

    fun locate(announce: Boolean) {
        if (locating) return
        locating = true
        PhoneLocation.find(context) { r ->
            locating = false
            r.position?.let { p ->
                me = p
                viewport.easeTo(cameraOptions { center(p.toPoint()); zoom(15.0) })
            }
            // al abrir la pantalla un fallo no estorba (el mapa queda donde estaba); al pedirlo, sí se explica
            r.error?.let { if (announce) message = it }
        }
    }
    LaunchedEffect(Unit) { locate(announce = false) }
    // Los avisos breves («Descarga cancelada», errores de ubicación) se quitan solos; lo que se está descargando manda
    LaunchedEffect(message, progress) {
        if (message != null && progress == null) {
            delay(5_000)
            message = null
        }
    }

    // Recalcular las esquinas del recuadro cuando se mueve el mapa
    val camera = viewport.cameraState
    LaunchedEffect(camera, mapSize) {
        if (mapSize.width == 0) return@LaunchedEffect
        val w = mapSize.width.toDouble()
        val h = mapSize.height.toDouble()
        val nw = mapState.coordinateForPixel(ScreenCoordinate(w * SEL_LEFT, h * SEL_TOP))
        val se = mapState.coordinateForPixel(ScreenCoordinate(w * SEL_RIGHT, h * SEL_BOTTOM))
        corners = Point.fromLngLat(nw.longitude(), se.latitude()) to Point.fromLngLat(se.longitude(), nw.latitude())
    }
    val sizeM = corners?.let { (sw, ne) ->
        val wM = PolygonGeometry.distanceMeters(sw.latitude(), sw.longitude(), sw.latitude(), ne.longitude())
        val hM = PolygonGeometry.distanceMeters(sw.latitude(), sw.longitude(), ne.latitude(), sw.longitude())
        wM to hM
    }
    val areaKm2 = sizeM?.let { it.first * it.second / 1e6 } ?: 0.0
    val tooBig = areaKm2 > MAX_AREA_KM2

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { mapSize = it }) {
            MapboxMap(
                modifier = Modifier.fillMaxSize(),
                composeMapInitOptions = remember { ComposeMapInitOptions(density, textureView = true) },
                compass = { },
                scaleBar = { },
                mapViewportState = viewport,
                mapState = mapState,
                style = { MapStyle(style = mapType.styleUri) }
            ) {
                // Tu ubicación (punto azul) y, si está conectado, el dron
                val markers = buildList {
                    me?.let { add(PointAnnotationOptions().withPoint(it.toPoint()).withIconImage(MapIcons.dot(density, 0xFF2563EB.toInt(), 16f))) }
                    if (droneHasPosition) add(PointAnnotationOptions().withPoint(Point.fromLngLat(t.longitude, t.latitude)).withIconImage(MapIcons.drone(density)))
                }
                if (markers.isNotEmpty()) PointAnnotationGroup(annotations = markers) { iconAllowOverlap = true }
            }
            // Oscurecer fuera del recuadro y marco blanco
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val l = maxWidth * SEL_LEFT
                val r = maxWidth * (1 - SEL_RIGHT)
                val top = maxHeight * SEL_TOP
                val bottom = maxHeight * (1 - SEL_BOTTOM)
                val shade = Color(0x55000000)
                Box(Modifier.align(Alignment.TopStart).fillMaxHeight().width(l).background(shade))
                Box(Modifier.align(Alignment.TopEnd).fillMaxHeight().width(r).background(shade))
                Box(Modifier.align(Alignment.TopCenter).padding(start = l, end = r).fillMaxWidth().height(top).background(shade))
                Box(Modifier.align(Alignment.BottomCenter).padding(start = l, end = r).fillMaxWidth().height(bottom).background(shade))
                Box(
                    Modifier.padding(start = l, end = r, top = top, bottom = bottom).fillMaxSize()
                        .border(2.dp, Color.White)
                )
            }
        }

        // Arriba a la derecha: tipo de mapa (se descargan ambos para el área) y «mi ubicación»
        Column(Modifier.align(Alignment.TopEnd).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
            Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xE6FFFFFF))) {
                MapConfig.MapType.entries.forEach { type ->
                    val sel = type == mapType
                    Text(
                        type.label,
                        modifier = Modifier
                            .clickable { MapConfig.setMapType(context, type) }
                            .background(if (sel) Color(0xFF222222) else Color.Transparent)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        color = if (sel) Color.White else Color(0xFF444444), fontSize = 13.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(Color(0xE6FFFFFF)).clickable { locate(announce = true) },
                contentAlignment = Alignment.Center
            ) {
                if (locating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(Icons.Filled.MyLocation, contentDescription = "Mi ubicación", tint = Color(0xFF2563EB), modifier = Modifier.size(22.dp))
            }
        }

        // Si algo frena la descarga (Mapbox limita las solicitudes), se dice: si no, el porcentaje parece congelado
        notice?.let {
            Text(
                it, color = Color.White, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 100.dp, start = 24.dp, end = 24.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        // Píldora inferior: instrucción + botón de descarga (o progreso)
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
                .height(48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val p = progress
            Text(
                when {
                    p != null -> "Descargando… ${(p * 100).toInt()} %"
                    message != null -> message!!
                    !online -> "Conéctate a internet para descargar"
                    tooBig -> "Área muy grande (%.0f km²): acerca el mapa".format(areaKm2)
                    else -> "Área de %.1f km². Mueve el mapa para elegirla".format(areaKm2)
                },
                color = Color(0xFF555555), fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 18.dp)
            )
            Box(Modifier.width(1.dp).fillMaxHeight().background(Color(0xFFE5E5E5)))
            val enabled = p == null && online && !tooBig && corners != null
            IconButton(
                enabled = p != null || enabled,
                onClick = {
                    if (p != null) {
                        OfflineMaps.cancelActive()
                        message = "Descarga cancelada"
                        return@IconButton
                    }
                    val (sw, ne) = corners ?: return@IconButton
                    message = null
                    OfflineMaps.start(sw, ne, sizeM?.first?.toInt() ?: 0, sizeM?.second?.toInt() ?: 0, density)
                }
            ) {
                Icon(
                    if (p != null) Icons.Filled.Close else Icons.Filled.Download,
                    contentDescription = if (p != null) "Cancelar" else "Descargar",
                    tint = if (p != null || enabled) Color(0xFF222222) else Color(0xFFBBBBBB)
                )
            }
        }

        // Franja inferior: espacio disponible
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(32.dp).background(Color(0xB3000000)),
            contentAlignment = Alignment.Center
        ) {
            val free = remember { StatFs(context.filesDir.path).availableBytes }
            Text("Disponible %.2f GB".format(free / 1_073_741_824.0), color = Color.White, fontSize = 13.sp)
        }
    }
}

/** El aviso de que algo frena la descarga (Mapbox limita las solicitudes), o null si va bien; se actualiza cada segundo. */
@Composable
private fun slowdownNotice(active: OfflineMaps.Active?): String? {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active) {
        while (active != null) {
            nowMs = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val a = active ?: return null
    return OfflineRegionId.slowdownNotice(a.backoffUntilMs?.let { ((it - nowMs) / 1000).toInt() }, ((nowMs - a.lastChangeMs) / 1000).toInt())
}

/** La confirmación de una descarga terminada (bien o mal): una ventana que se ve en cualquiera de las dos pestañas. */
@Composable
private fun FinishedDialog(onShowDownloads: () -> Unit) {
    val fin = OfflineMaps.finished.value ?: return
    val r = fin.result
    val ok = r.error == null
    AlertDialog(
        onDismissRequest = { OfflineMaps.finished.value = null },
        icon = {
            Icon(
                if (ok) Icons.Filled.CheckCircle else Icons.Filled.Error, contentDescription = null,
                tint = if (ok) Color(0xFF00704A) else Color(0xFFB45309)
            )
        },
        title = { Text(if (ok) "Mapa descargado" else "No se pudo descargar") },
        text = {
            Text(
                if (ok) {
                    "Área de %.1f × %.1f km, %.0f MB. Ya está disponible sin internet (satélite y estándar, hasta el zoom %d). ".format(
                        fin.widthM / 1000.0, fin.heightM / 1000.0, r.sizeBytes / 1_048_576.0, MapConfig.OFFLINE_MAX_ZOOM.toInt()
                    ) + "Para comprobarlo, ábrela en «Descargas» y activa «Probar sin internet»."
                } else r.error ?: ""
            )
        },
        confirmButton = {
            TextButton(onClick = { OfflineMaps.finished.value = null; if (ok) onShowDownloads() }) { Text(if (ok) "Ver descargas" else "Entendido") }
        },
        dismissButton = if (ok) {
            { TextButton(onClick = { OfflineMaps.finished.value = null }) { Text("Seguir") } }
        } else null
    )
}

@Composable
private fun DownloadsList(onOpen: (OfflineMaps.Region) -> Unit) {
    var regions by remember { mutableStateOf<List<OfflineMaps.Region>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val active = OfflineMaps.active.value
    // Se vuelve a leer al empezar y al terminar una descarga
    LaunchedEffect(refresh, active) { OfflineMaps.list { regions = it } }
    val notice = slowdownNotice(active)

    // La que se está bajando va aparte, con su avance: el almacén ya la lista a medias
    val list = regions?.filter { it.id != active?.id }
    when {
        list == null && active == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        list.isNullOrEmpty() && active == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No hay mapas descargados", color = Color(0xFF888888))
        }
        else -> LazyColumn(
            Modifier.fillMaxSize().background(Color(0xFFF5F5F5)),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            active?.let { a -> item(key = "descargando") { ActiveDownloadCard(a, notice) } }
            items(list.orEmpty(), key = { it.id }) { r ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White).clickable { onOpen(r) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Map, contentDescription = null, tint = if (r.complete) Color(0xFF00704A) else Color(0xFFB45309))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Área de %.1f × %.1f km".format(r.widthM / 1000.0, r.heightM / 1000.0),
                            fontWeight = FontWeight.SemiBold, color = Color(0xFF222222)
                        )
                        Text(
                            "${formatFullDateTime(r.createdAt)} · %.0f MB".format(r.sizeBytes / 1_048_576.0),
                            color = Color(0xFF777777), fontSize = 13.sp
                        )
                        Text(
                            if (r.complete) "Completa · toca para verla" else "Incompleta (${r.percent} %): bórrala y vuelve a descargarla",
                            color = if (r.complete) Color(0xFF00704A) else Color(0xFFB45309), fontSize = 12.sp
                        )
                    }
                    IconButton(onClick = { OfflineMaps.delete(r.id); refresh++ }) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Eliminar", tint = Color(0xFF888888))
                    }
                }
            }
        }
    }
}

/** La descarga en curso, con su avance y, si algo la frena, el motivo. */
@Composable
private fun ActiveDownloadCard(a: OfflineMaps.Active, notice: String?) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Download, contentDescription = null, tint = Color(0xFF2563EB))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "Descargando área de %.1f × %.1f km".format(a.widthM / 1000.0, a.heightM / 1000.0),
                fontWeight = FontWeight.SemiBold, color = Color(0xFF222222)
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(progress = { a.fraction }, modifier = Modifier.fillMaxWidth())
            Text("${(a.fraction * 100).toInt()} %", color = Color(0xFF777777), fontSize = 13.sp)
            notice?.let { Text(it, color = Color(0xFFB45309), fontSize = 12.sp) }
        }
        IconButton(onClick = { OfflineMaps.cancelActive() }) {
            Icon(Icons.Filled.Close, contentDescription = "Cancelar", tint = Color(0xFF888888))
        }
    }
}

/**
 * Un área descargada en el mapa. Con «Probar sin internet» Mapbox usa solo lo guardado: si se ve, el área sirve para volar sin señal. El zoom
 * máximo es el descargado.
 */
@Composable
private fun RegionPreview(region: OfflineMaps.Region, onClose: () -> Unit) {
    val density = LocalDensity.current.density
    val mapType by MapConfig.mapType
    var bounds by remember { mutableStateOf<Pair<Point, Point>?>(null) }
    var offlineTest by remember { mutableStateOf(false) }
    val viewport = rememberMapViewportState { setCameraOptions { zoom(14.0); center(Point.fromLngLat(-79.17, -0.25)) } }

    LaunchedEffect(region.id) { OfflineMaps.bounds(region.id) { bounds = it } }
    LaunchedEffect(bounds) {
        val (sw, ne) = bounds ?: return@LaunchedEffect
        val pad = 24.0 * density
        viewport.setCameraOptions(
            viewport.cameraForCoordinates(listOf(sw, ne), cameraOptions { }, EdgeInsets(pad, pad, pad, pad), MapConfig.OFFLINE_MAX_ZOOM.toDouble(), null)
        )
    }
    // La prueba sin internet no debe quedar activa al salir de esta pantalla
    DisposableEffect(offlineTest) {
        NetworkMonitor.simulateOffline(offlineTest)
        onDispose { NetworkMonitor.simulateOffline(false) }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        MapboxMap(
            modifier = Modifier.fillMaxSize().clipToBounds(),
            composeMapInitOptions = remember { ComposeMapInitOptions(density, textureView = true) },
            compass = { },
            scaleBar = { },
            mapViewportState = viewport,
            style = { MapStyle(style = mapType.styleUri) }
        ) {
            MapEffect(Unit) { mapView ->
                mapView.mapboxMap.setBounds(CameraBoundsOptions.Builder().maxZoom(MapConfig.OFFLINE_MAX_ZOOM.toDouble()).build())
            }
            bounds?.let { (sw, ne) ->
                PolylineAnnotation(
                    points = listOf(
                        sw, Point.fromLngLat(ne.longitude(), sw.latitude()), ne, Point.fromLngLat(sw.longitude(), ne.latitude()), sw
                    )
                ) {
                    lineColor = Color.White
                    lineWidth = 2.0
                }
            }
        }
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Cerrar", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("Área de %.1f × %.1f km".format(region.widthM / 1000.0, region.heightM / 1000.0), color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(
                    if (offlineTest) "Sin internet: lo que se ve está guardado en el teléfono" else "Activa la prueba para ver solo lo guardado",
                    color = Color(0xFFDDDDDD), fontSize = 12.sp
                )
            }
            Text("Probar sin internet", color = Color.White, fontSize = 13.sp)
            Spacer(Modifier.width(8.dp))
            Switch(checked = offlineTest, onCheckedChange = { offlineTest = it })
            Spacer(Modifier.width(6.dp))
        }
    }
}
