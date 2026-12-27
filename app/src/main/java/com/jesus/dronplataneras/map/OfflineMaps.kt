package com.jesus.dronplataneras.map

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mapbox.bindgen.Value
import com.mapbox.common.Cancelable
import com.mapbox.common.HttpServiceFactory
import com.mapbox.common.MapboxOptions
import com.mapbox.common.NetworkRestriction
import com.mapbox.common.TileRegion
import com.mapbox.common.TileRegionError
import com.mapbox.common.TileRegionErrorType
import com.mapbox.common.TileRegionLoadOptions
import com.mapbox.common.TileStore
import com.mapbox.geojson.MultiPolygon
import com.mapbox.geojson.Point
import com.mapbox.geojson.Polygon
import com.mapbox.maps.GlyphsRasterizationMode
import com.mapbox.maps.OfflineManager
import com.mapbox.maps.StylePackLoadOptions
import com.mapbox.maps.TilesetDescriptorOptions
import com.mapbox.maps.mapsOptions

/**
 * Descarga de áreas de mapa para usar sin internet (como "Mapas sin conexión").
 * Usa el mecanismo oficial de Mapbox: style packs + tile region en el TileStore.
 *
 * Para ver el mapa sin internet hacen falta **las dos cosas**: los estilos (definición, fuentes, iconos) y los mosaicos del área. Una descarga solo
 * se da por buena cuando terminaron los dos estilos y la región sin error; si algo falla, lo que se bajó de la región se borra. Se confía en el
 * resultado del SDK (no en comparar recursos completados con requeridos) y se recuerda cuáles quedaron confirmadas ([Region.confirmed]).
 *
 * Mapbox limita las solicitudes por token y por minuto (HTTP 429) y el almacén de mosaicos reintenta cada ~1 minuto sin avisar. Por eso se limitan las
 * solicitudes simultáneas ([MAX_REQUESTS_PER_HOST]), el avance y los avisos viven aquí ([active]) y la pantalla explica cuando algo frena la descarga
 * ([OfflineRegionId.slowdownNotice]).
 */
object OfflineMaps {

    private const val TAG = "OfflineMaps"
    private const val KEY_CONFIRMED = "descargas_confirmadas"

    /**
     * Solicitudes simultáneas a un mismo servidor de Mapbox: pocas a la vez reparten las de los estilos y las de los mosaicos a lo largo
     * del minuto en vez de gastar el tope de golpe.
     */
    private const val MAX_REQUESTS_PER_HOST: Byte = 3

    /**
     * Un área guardada. [confirmed]: la descarga terminó bien según el SDK (se recuerda en el teléfono). Si no, se juzga por [completed]/[required],
     * los recursos bajados y los que hacen falta: lo que quedó a medias (la app se cerró en plena descarga) no los tiene iguales.
     */
    data class Region(
        val id: String,
        val createdAt: Long,
        val sizeBytes: Long,
        val widthM: Int,
        val heightM: Int,
        val completed: Long,
        val required: Long,
        val confirmed: Boolean = false
    ) {
        val complete get() = confirmed || (required > 0 && completed >= required)
        val percent get() = if (complete) 100 else if (required > 0) (completed * 100 / required).toInt().coerceIn(0, 100) else 0
    }

    /** Cómo terminó una descarga: [error] es null si quedó completa; si no, el motivo en lenguaje del operador. */
    data class Result(val regionId: String, val sizeBytes: Long, val error: String?)

    /** Lo necesario para cancelar una descarga en curso (borra también lo que se había bajado de esa área). */
    class Handle internal constructor() {
        internal var cancelAction: () -> Unit = {}
        fun cancel() = cancelAction()
    }

    /** La descarga en curso, tal como la ve la pantalla. Vive aquí y no en la pantalla: cambiar de pestaña no la corta. */
    class Active internal constructor(val id: String, val widthM: Int, val heightM: Int) {
        /** Avance de 0 a 1 (estilos y mosaicos juntos). */
        var fraction by mutableFloatStateOf(0f)
            internal set

        /** Hasta cuándo pidió esperar Mapbox (instante en ms), si está frenando la descarga; null si no lo ha dicho. */
        var backoffUntilMs by mutableStateOf<Long?>(null)
            internal set

        /** La última vez (instante en ms) que el avance cambió: si pasa mucho sin cambiar, algo la frena. */
        var lastChangeMs by mutableLongStateOf(System.currentTimeMillis())
            internal set
    }

    /** Una descarga que terminó (bien o mal) y que el usuario aún no ha visto. */
    class Finished(val result: Result, val widthM: Int, val heightM: Int)

    /** La descarga en curso (solo una a la vez), o null. */
    val active = mutableStateOf<Active?>(null)

    /** La última descarga terminada que el usuario aún no ha visto; la pantalla la pone en null al mostrarla. */
    val finished = mutableStateOf<Finished?>(null)

    private var activeHandle: Handle? = null

    private val offlineManager by lazy { OfflineManager() }

    /** El TileStore que usan los mapas de la app: el mismo en el que se guardan las descargas. */
    private val tileStore: TileStore
        get() = MapboxOptions.mapsOptions.tileStore ?: TileStore.create()

    private var prefs: SharedPreferences? = null
    private val prefsLock = Any()

    /**
     * Fija explícitamente el TileStore de los mapas, antes de crear ninguno (Mapbox lo pide una sola vez al arrancar la app), para que mapas y
     * descargas usen siempre el mismo. Si no se pudiera, se usa el predeterminado (el mismo archivo). Es idempotente.
     */
    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(MapConfig.PREFS, Context.MODE_PRIVATE)
        runCatching { if (MapboxOptions.mapsOptions.tileStore == null) MapboxOptions.mapsOptions.tileStore = TileStore.create() }
            .onFailure { Log.e(TAG, "No se pudo fijar el TileStore de los mapas; se usa el predeterminado", it) }
        runCatching { HttpServiceFactory.setMaxRequestsPerHost(MAX_REQUESTS_PER_HOST) }
            .onFailure { Log.w(TAG, "No se pudo limitar las solicitudes simultáneas a Mapbox", it) }
    }

    /** Ids de las descargas que el SDK dio por terminadas bien (se guardan en el teléfono). */
    private fun confirmedIds(): Set<String> = synchronized(prefsLock) { prefs?.getStringSet(KEY_CONFIRMED, null).orEmpty().toSet() }

    private fun setConfirmed(id: String, confirmed: Boolean) = synchronized(prefsLock) {
        val p = prefs ?: return@synchronized
        val ids = p.getStringSet(KEY_CONFIRMED, null).orEmpty().toMutableSet()
        if (if (confirmed) ids.add(id) else ids.remove(id)) p.edit().putStringSet(KEY_CONFIRMED, ids).apply()
    }

    /**
     * Empieza a descargar el rectángulo [sw]–[ne] (de [widthM] × [heightM] m) si no hay otra descarga en curso. El avance sale por [active] y, al
     * terminar, el resultado por [finished].
     */
    fun start(sw: Point, ne: Point, widthM: Int, heightM: Int, pixelRatio: Float) {
        if (active.value != null) return
        finished.value = null
        val id = OfflineRegionId.make(System.currentTimeMillis(), widthM, heightM)
        val a = Active(id, widthM, heightM)
        active.value = a
        val handle = download(
            id, sw, ne, pixelRatio,
            onProgress = { p -> if (p != a.fraction) { a.fraction = p; a.lastChangeMs = System.currentTimeMillis() } },
            onBackoff = { until -> a.backoffUntilMs = until },
            onDone = { r ->
                if (active.value === a) {
                    active.value = null
                    activeHandle = null
                    finished.value = Finished(r, widthM, heightM)
                }
            }
        )
        activeHandle = handle.takeIf { active.value === a }
    }

    /** Cancela la descarga en curso y borra lo que se había bajado de esa área. */
    fun cancelActive() {
        activeHandle?.cancel()
        activeHandle = null
        active.value = null
    }

    /**
     * Descarga el área [sw]–[ne] con el nombre [id]. [onProgress] recibe 0..1 (estilos y mosaicos juntos); [onBackoff], hasta cuándo pidió Mapbox esperar
     * (instante en ms) o null; [onDone] se llama una sola vez, desde un hilo del SDK, con el resultado. Devuelve lo necesario para cancelar.
     */
    private fun download(
        id: String,
        sw: Point,
        ne: Point,
        pixelRatio: Float,
        onProgress: (Float) -> Unit,
        onBackoff: (Long?) -> Unit,
        onDone: (Result) -> Unit
    ): Handle {
        val styles = MapConfig.MapType.entries.map { it.styleUri }
        val handle = Handle()
        val lock = Any()
        val cancelables = mutableListOf<Cancelable>()
        val stylePct = FloatArray(styles.size)
        var tilesPct = 0f
        var stylesLeft = styles.size
        var region: TileRegion? = null
        var finished = false

        fun report() {
            val p = synchronized(lock) { OfflineRegionId.mixProgress(stylePct.toList(), tilesPct) }
            onProgress(p)
        }

        /** Cierra la descarga una sola vez. Con error, cancela lo que siga y borra el pedazo de región que se haya bajado. */
        fun end(error: String?, done: TileRegion? = null) {
            synchronized(lock) {
                if (finished) return
                finished = true
            }
            if (error != null) {
                cancelables.forEach { runCatching { it.cancel() } }
                runCatching { tileStore.removeTileRegion(id) }
            } else {
                setConfirmed(id, true)
            }
            onDone(Result(id, done?.completedResourceSize ?: 0L, error))
        }

        fun maybeFinish() {
            val done = synchronized(lock) { if (finished || stylesLeft > 0) null else region } ?: return
            end(null, done)
        }

        handle.cancelAction = {
            synchronized(lock) { finished = true }
            cancelables.forEach { runCatching { it.cancel() } }
            runCatching { tileStore.removeTileRegion(id) }
        }

        // 1. Estilos (fuentes, iconos, definición) de satélite y estándar: así se puede cambiar de tipo de mapa sin internet.
        styles.forEachIndexed { i, uri ->
            cancelables += offlineManager.loadStylePack(
                uri,
                StylePackLoadOptions.Builder()
                    .glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY)
                    .build(),
                { p ->
                    if (p.requiredResourceCount > 0) synchronized(lock) { stylePct[i] = p.completedResourceCount.toFloat() / p.requiredResourceCount }
                    report()
                },
                { result ->
                    val pack = result.value
                    val error = result.error
                    when {
                        error != null -> {
                            Log.w(TAG, "StylePack $uri: $error")
                            end("No se pudo descargar el estilo del mapa: ${error.message}")
                        }
                        pack == null -> end("No se pudo descargar el estilo del mapa. Revisa la conexión y vuelve a intentarlo")
                        else -> {
                            Log.i(TAG, "StylePack $uri: ${pack.completedResourceCount} de ${pack.requiredResourceCount} recursos")
                            synchronized(lock) {
                                stylePct[i] = 1f
                                stylesLeft--
                            }
                            report()
                            maybeFinish()
                        }
                    }
                }
            )
        }

        // 2. Mosaicos del área para ambos estilos
        val descriptors = styles.map { uri ->
            offlineManager.createTilesetDescriptor(
                TilesetDescriptorOptions.Builder()
                    .styleURI(uri)
                    .pixelRatio(pixelRatio)
                    .minZoom(MapConfig.OFFLINE_MIN_ZOOM)
                    .maxZoom(MapConfig.OFFLINE_MAX_ZOOM)
                    .build()
            )
        }
        val area = Polygon.fromLngLats(
            listOf(
                listOf(
                    sw,
                    Point.fromLngLat(ne.longitude(), sw.latitude()),
                    ne,
                    Point.fromLngLat(sw.longitude(), ne.latitude()),
                    sw
                )
            )
        )
        cancelables += tileStore.loadTileRegion(
            id,
            TileRegionLoadOptions.Builder()
                .geometry(area)
                .descriptors(descriptors)
                .metadata(Value(id))
                .acceptExpired(true)
                .networkRestriction(NetworkRestriction.NONE)
                .build(),
            { progress ->
                // Cuando Mapbox rechaza por exceso de solicitudes (429) el almacén espera ~1 minuto y reintenta: aquí se sabe hasta cuándo
                val until = progress.backoffUntil?.time?.takeIf { it > System.currentTimeMillis() }
                onBackoff(until)
                if (until != null) {
                    Log.i(TAG, "TileRegion $id: Mapbox pide esperar ${(until - System.currentTimeMillis()) / 1000} s " +
                        "(recursos con error ${progress.erroredResourceCount}, esperas ${progress.totalTransfersWithBackoffCount})")
                }
                if (progress.requiredResourceCount > 0) {
                    synchronized(lock) { tilesPct = progress.completedResourceCount.toFloat() / progress.requiredResourceCount }
                    report()
                }
            }
        ) { result ->
            val loaded = result.value
            val error = result.error
            when {
                error != null -> {
                    Log.w(TAG, "TileRegion $id: $error")
                    end(describe(error))
                }
                loaded == null -> end("La descarga no terminó. Revisa la conexión y vuelve a intentarlo")
                else -> {
                    Log.i(TAG, "TileRegion $id: ${loaded.completedResourceCount} de ${loaded.requiredResourceCount} recursos, ${loaded.completedResourceSize} bytes")
                    synchronized(lock) {
                        region = loaded
                        tilesPct = 1f
                    }
                    report()
                    maybeFinish()
                }
            }
        }
        return handle
    }

    private fun describe(e: TileRegionError): String = when (e.type) {
        TileRegionErrorType.TILE_COUNT_EXCEEDED -> "El área tiene demasiados mosaicos: acerca el mapa y descarga una zona más chica"
        TileRegionErrorType.DISK_FULL -> "No hay espacio en el teléfono para esta descarga"
        TileRegionErrorType.PARTIAL_LOAD -> "La descarga quedó incompleta (fallaron algunos mosaicos). Revisa la conexión y vuelve a intentarlo"
        TileRegionErrorType.CANCELED -> "Descarga cancelada"
        else -> "No se pudo descargar: ${e.message}"
    }

    /** Áreas descargadas por AgroScan, de la más reciente a la más antigua (con cuántos recursos están completos). */
    fun list(onResult: (List<Region>) -> Unit) {
        tileStore.getAllTileRegions { result ->
            val confirmed = confirmedIds()
            val regions = result.value.orEmpty().mapNotNull { r ->
                val p = OfflineRegionId.parse(r.id) ?: return@mapNotNull null
                Region(r.id, p.createdAt, r.completedResourceSize, p.widthM, p.heightM, r.completedResourceCount, r.requiredResourceCount, r.id in confirmed)
            }.sortedByDescending { it.createdAt }
            onResult(regions)
        }
    }

    /** Esquinas (suroeste, noreste) del área guardada, o null si no se pudo leer. */
    fun bounds(id: String, onResult: (Pair<Point, Point>?) -> Unit) {
        tileStore.getTileRegionGeometry(id) { result ->
            val points = when (val g = result.value) {
                is Polygon -> g.coordinates().flatten()
                is MultiPolygon -> g.coordinates().flatten().flatten()
                else -> emptyList()
            }
            onResult(
                if (points.isEmpty()) null
                else Point.fromLngLat(points.minOf { it.longitude() }, points.minOf { it.latitude() }) to
                    Point.fromLngLat(points.maxOf { it.longitude() }, points.maxOf { it.latitude() })
            )
        }
    }

    /** Borra una región descargada. */
    fun delete(id: String) {
        tileStore.removeTileRegion(id)
        setConfirmed(id, false)
    }
}
