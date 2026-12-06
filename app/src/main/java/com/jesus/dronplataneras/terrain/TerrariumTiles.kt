package com.jesus.dronplataneras.terrain

import com.jesus.dronplataneras.survey.GeoCoord
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.tan

/** Una tesela del mapa web (z/x/y). */
data class TileKey(val z: Int, val x: Int, val y: Int)

/**
 * Teselas de elevación «Terrarium» (AWS Open Data, `elevation-tiles-prod`): PNG de 256×256 donde la altura en metros es
 * `R·256 + G + B/256 − 32768`. A zoom 14 cada píxel mide ~9,5 m en el ecuador. Es un modelo de elevación mezclado de varias fuentes: no se
 * sabe cuánto de la copa de un cultivo alto refleja y su error absoluto es de varios metros. Por eso el plan se calcula siempre con diferencias
 * entre dos puntos del mismo modelo y se deja holgura sobre la copa.
 */
object TerrariumTiles {

    const val ZOOM = 14
    const val SIZE = 256

    fun url(k: TileKey) = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/${k.z}/${k.x}/${k.y}.png"

    /** Posición fraccionaria de una coordenada sobre la cuadrícula de teselas de [ZOOM] (x hacia el este, y hacia el sur). */
    fun tileCoords(latitude: Double, longitude: Double, z: Int = ZOOM): Pair<Double, Double> {
        val n = (1 shl z).toDouble()
        val x = (longitude + 180.0) / 360.0 * n
        val y = (1.0 - asinh(tan(Math.toRadians(latitude))) / PI) / 2.0 * n
        return x to y
    }

    /**
     * Teselas que cubren las coordenadas con [bufferM] metros de holgura alrededor (la ruta, el punto de origen y el tránsito
     * hasta ahí). Con una holgura de más, el borde de una tesela nunca deja un punto sin dato.
     */
    fun tilesCovering(points: List<GeoCoord>, bufferM: Double = 0.0, z: Int = ZOOM): Set<TileKey> {
        if (points.isEmpty()) return emptySet()
        val latBuf = Math.toDegrees(bufferM / 6_371_000.0)
        val minLat = points.minOf { it.latitude } - latBuf
        val maxLat = points.maxOf { it.latitude } + latBuf
        val midLat = (minLat + maxLat) / 2
        val lonBuf = latBuf / cos(Math.toRadians(midLat)).coerceAtLeast(0.01)
        val minLon = points.minOf { it.longitude } - lonBuf
        val maxLon = points.maxOf { it.longitude } + lonBuf
        val (x0, y1) = tileCoords(minLat, minLon, z)
        val (x1, y0) = tileCoords(maxLat, maxLon, z)
        val last = (1 shl z) - 1
        val out = LinkedHashSet<TileKey>()
        for (y in floor(y0).toInt().coerceIn(0, last)..floor(y1).toInt().coerceIn(0, last)) {
            for (x in floor(x0).toInt().coerceIn(0, last)..floor(x1).toInt().coerceIn(0, last)) out += TileKey(z, x, y)
        }
        return out
    }

    /** Alturas (m) de una tesela a partir de sus píxeles ARGB (`Bitmap.getPixels`), fila por fila. */
    fun decode(argb: IntArray): FloatArray {
        require(argb.size == SIZE * SIZE) { "Una tesela tiene ${SIZE * SIZE} píxeles, no ${argb.size}" }
        return FloatArray(argb.size) { i ->
            val p = argb[i]
            (((p shr 16) and 0xFF) * 256.0 + ((p shr 8) and 0xFF) + (p and 0xFF) / 256.0 - 32768.0).toFloat()
        }
    }
}

/**
 * Terreno armado con teselas ya bajadas. Interpola en bilineal entre los centros de los píxeles, también entre dos teselas;
 * si falta alguna de las que hacen falta para ese punto, no hay dato.
 */
class TileElevationModel(private val tiles: Map<TileKey, FloatArray>, private val z: Int = TerrariumTiles.ZOOM) : ElevationModel {

    override fun elevationM(latitude: Double, longitude: Double): Double? {
        val (fx, fy) = TerrariumTiles.tileCoords(latitude, longitude, z)
        val px = fx * TerrariumTiles.SIZE - 0.5
        val py = fy * TerrariumTiles.SIZE - 0.5
        val x0 = floor(px).toInt()
        val y0 = floor(py).toInt()
        val ax = px - x0
        val ay = py - y0
        val a = pixel(x0, y0) ?: return null
        val b = pixel(x0 + 1, y0) ?: return null
        val c = pixel(x0, y0 + 1) ?: return null
        val d = pixel(x0 + 1, y0 + 1) ?: return null
        return a * (1 - ax) * (1 - ay) + b * ax * (1 - ay) + c * (1 - ax) * ay + d * ax * ay
    }

    private fun pixel(ix: Int, iy: Int): Double? {
        val s = TerrariumTiles.SIZE
        val tile = tiles[TileKey(z, Math.floorDiv(ix, s), Math.floorDiv(iy, s))] ?: return null
        return tile[Math.floorMod(iy, s) * s + Math.floorMod(ix, s)].toDouble()
    }
}
