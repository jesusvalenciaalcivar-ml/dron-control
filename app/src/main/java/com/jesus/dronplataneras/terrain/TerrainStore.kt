package com.jesus.dronplataneras.terrain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.jesus.dronplataneras.survey.GeoCoord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Teselas de elevación en disco. Se bajan una vez (al planificar, con internet) y quedan guardadas: en el campo, sin señal, la app despega con
 * el terreno que ya tiene. Cada tesela cubre unos 2,4 km de lado en el ecuador (menos lejos de él).
 */
object TerrainStore {

    private const val TAG = "TerrainStore"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 10_000

    /** Holgura alrededor de la ruta (m): cubre el punto de origen y el tránsito hasta el lote. */
    const val DEFAULT_BUFFER_M = 1_500.0

    /** Terreno cargado y cuántas teselas faltaron (0 = completo). */
    class Loaded(val model: ElevationModel, val requested: Int, val missing: Int) {
        val complete get() = missing == 0
    }

    private const val MAX_IN_MEMORY = 24
    private val memory = object : LinkedHashMap<TileKey, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileKey, FloatArray>) = size > MAX_IN_MEMORY
    }

    private fun file(context: Context, k: TileKey) = File(File(context.filesDir, "terrain"), "${k.z}_${k.x}_${k.y}.png")

    /**
     * Carga el terreno que cubre [points] con [bufferM] de holgura: lo que esté en disco y, de lo que falte, lo que se pueda bajar. Si la red no
     * responde se deja de intentar con el resto (sin señal no tiene sentido esperar tesela por tesela). Una tesela que no se consiguió deja sin
     * dato su zona (el planificador y el despegue lo tratan como «sin terreno»).
     */
    suspend fun load(context: Context, points: List<GeoCoord>, bufferM: Double = DEFAULT_BUFFER_M): Loaded =
        withContext(Dispatchers.IO) {
            val keys = TerrariumTiles.tilesCovering(points, bufferM)
            val tiles = HashMap<TileKey, FloatArray>()
            var networkUp = true
            for (k in keys) {
                var tile = cached(k) ?: readFromDisk(context, k)
                if (tile == null && networkUp) {
                    val (fetched, reachable) = fetch(context, k)
                    tile = fetched
                    networkUp = reachable
                }
                if (tile != null) tiles[k] = tile
            }
            Loaded(TileElevationModel(tiles), keys.size, keys.size - tiles.size)
        }

    private fun cached(k: TileKey): FloatArray? = synchronized(memory) { memory[k] }

    private fun remember(k: TileKey, tile: FloatArray) {
        synchronized(memory) { memory[k] = tile }
    }

    private fun readFromDisk(context: Context, k: TileKey): FloatArray? {
        val f = file(context, k)
        if (!f.exists()) return null
        val tile = decodePng(f.readBytes())
        if (tile == null) f.delete()          // archivo corrupto: se vuelve a bajar
        else remember(k, tile)
        return tile
    }

    /** (la tesela o null, si la red respondió). Que el servidor diga que no la tiene cuenta como respuesta; un error de conexión no. */
    private fun fetch(context: Context, k: TileKey): Pair<FloatArray?, Boolean> = try {
        val conn = URL(TerrariumTiles.url(k)).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "Tesela $k: HTTP ${conn.responseCode}")
                null to true
            } else {
                val bytes = conn.inputStream.use { it.readBytes() }
                val tile = decodePng(bytes)?.also {
                    val f = file(context, k)
                    f.parentFile?.mkdirs()
                    f.writeBytes(bytes)
                    remember(k, it)
                }
                tile to true
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        Log.w(TAG, "No se pudo bajar la tesela $k", e)
        null to false
    }

    private fun decodePng(bytes: ByteArray): FloatArray? {
        val opts = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return try {
            if (bmp.width != TerrariumTiles.SIZE || bmp.height != TerrariumTiles.SIZE) return null
            val px = IntArray(TerrariumTiles.SIZE * TerrariumTiles.SIZE)
            bmp.getPixels(px, 0, TerrariumTiles.SIZE, 0, 0, TerrariumTiles.SIZE, TerrariumTiles.SIZE)
            TerrariumTiles.decode(px)
        } finally {
            bmp.recycle()
        }
    }
}
