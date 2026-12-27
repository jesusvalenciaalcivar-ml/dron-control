package com.jesus.dronplataneras.network

import org.json.JSONArray
import org.json.JSONObject

/** Lo que va en cada paquete de telemetría hacia la PC. Un campo nulo (sin dato) no se envía. Formato en docs/PROTOCOLO_PC.md. */
data class TelemetrySample(
    val tMs: Long,
    val seq: Int,
    val lat: Double?,
    val lon: Double?,
    val altM: Double,
    val velMs: Double,
    val rumbo: Double?,
    /** Hacia dónde se mueve (grados brújula); null si está casi quieto. */
    val curso: Double? = null,
    val bat: Int,
    val sat: Int,
    val enlace: Int,
    val fase: String,
    val volando: Boolean,
    val wp: Int,
    val wpTotal: Int,
    val avance: Double,
    val distM: Double,
    val grabando: Boolean,
    val fotos: Int,
    val tVueloS: Long,
    /** Segundos que lleva grabando el video de esta salida (0 si no graba). */
    val tRecS: Int = 0,
    /** Cuadros del video que salen de lo recorrido (recorrido / separación entre cuadros), como en la pantalla de misión. */
    val cuadros: Int = 0,
    /** El teléfono está conectado al dron. Si no, batería, altura, GPS... son valores por defecto y la PC debe mostrarlos como "sin dato". */
    val dron: Boolean = true,
    /** Paso de preparación de la misión en el teléfono (ver TelemetryStream.etapa); null = no se envía. */
    val etapa: String? = null
)

/** Datos de la misión que se mandan al preparar la salida y mientras dura: quién es, qué número de salida y con qué parámetros. */
data class PlanInfo(
    val mision: String,
    /** Número de esta salida para el operador y total estimado ("salida 2 de 3"). */
    val salida: Int,
    val salidas: Int,
    val alturaM: Double,
    /** "video" o "foto". */
    val modo: String,
    /** Punto de origen (donde regresa el dron); null si aún no está fijado. */
    val home: Pair<Double, Double>?,
    /** Waypoints de la ruta completa. */
    val route: List<Pair<Double, Double>>
)

/** Arma los paquetes JSON (un datagrama UDP cada uno). Función pura: no toca el SDK ni la red. */
object TelemetryPacket {

    private const val VERSION = 1

    /** Más puntos que esto y el paquete se acerca a lo que cabe cómodo en un datagrama: se toma un punto de cada k (siempre con el último). */
    const val MAX_ROUTE_POINTS = 150
    const val MAX_PERIMETER_POINTS = 60

    fun telemetry(s: TelemetrySample): String = JSONObject().apply {
        put("v", VERSION)
        put("tipo", "tel")
        put("seq", s.seq)
        put("t_ms", s.tMs)
        put("dron", s.dron)
        s.lat?.let { put("lat", round(it, 7)) }
        s.lon?.let { put("lon", round(it, 7)) }
        put("alt_m", round(s.altM, 1))
        put("vel_ms", round(s.velMs, 2))
        s.rumbo?.let { put("rumbo", round(it, 0)) }
        s.curso?.let { put("curso", round(it, 0)) }
        put("bat", s.bat)
        put("sat", s.sat)
        put("enlace", s.enlace)
        put("fase", s.fase)
        put("volando", s.volando)
        put("wp", s.wp)
        put("wp_total", s.wpTotal)
        put("avance", round(s.avance, 3))
        put("dist_m", round(s.distM, 1))
        put("grabando", s.grabando)
        put("fotos", s.fotos)
        put("t_rec_s", s.tRecS)
        put("cuadros", s.cuadros)
        put("t_vuelo_s", s.tVueloS)
        s.etapa?.let { put("etapa", it) }
    }.toString()

    /** La misión y su ruta, como lista plana `[lat1, lon1, lat2, lon2, …]`. Se repite cada pocos segundos porque UDP puede perder paquetes. */
    fun plan(tMs: Long, seq: Int, p: PlanInfo): String = JSONObject().apply {
        put("v", VERSION)
        put("tipo", "plan")
        put("seq", seq)
        put("t_ms", tMs)
        put("mision", p.mision)
        put("salida", p.salida)
        put("salidas", p.salidas)
        put("altura_m", round(p.alturaM, 1))
        put("modo", p.modo)
        p.home?.let { (lat, lon) -> put("home", flat(listOf(lat to lon), 1)) }
        put("ruta", flat(p.route, MAX_ROUTE_POINTS))
    }.toString()

    /** El contorno del lote como lista plana `[lat1, lon1, …]`, en el orden de captura (el último punto no repite el primero). */
    fun lote(tMs: Long, seq: Int, perimeter: List<Pair<Double, Double>>): String = JSONObject().apply {
        put("v", VERSION)
        put("tipo", "lote")
        put("seq", seq)
        put("t_ms", tMs)
        put("perimetro", flat(perimeter, MAX_PERIMETER_POINTS))
    }.toString()

    private fun flat(points: List<Pair<Double, Double>>, max: Int): JSONArray {
        val kept = if (points.size > max) thin(points, max) else points
        return JSONArray().also { a -> kept.forEach { (lat, lon) -> a.put(round(lat, 6)); a.put(round(lon, 6)) } }
    }

    /**
     * Deja a lo sumo [max] puntos conservando la forma: quita los que casi no se apartan de la recta entre sus vecinos (Douglas–Peucker, con una tolerancia
     * que crece hasta que quepan), así las esquinas del zigzag no se pierden aunque la ruta traiga cientos de puntos intermedios (ruta con relieve). El primero
     * y el último siempre quedan. Si ni con una tolerancia enorme cabe, se toma uno de cada tantos.
     */
    private fun thin(points: List<Pair<Double, Double>>, max: Int): List<Pair<Double, Double>> {
        val (lat0, lon0) = points.first()
        val kx = 111_320.0 * Math.cos(Math.toRadians(lat0))
        val ky = 110_574.0
        val x = DoubleArray(points.size) { (points[it].second - lon0) * kx }
        val y = DoubleArray(points.size) { (points[it].first - lat0) * ky }
        var tol = 1.0
        while (tol < 5_000.0) {
            val keep = douglasPeucker(x, y, tol)
            if (keep.size <= max) return keep.map { points[it] }
            tol *= 1.6
        }
        val step = (points.size + max - 1) / max
        return points.filterIndexed { i, _ -> i % step == 0 || i == points.lastIndex }
    }

    private fun douglasPeucker(x: DoubleArray, y: DoubleArray, tol: Double): List<Int> {
        val keep = BooleanArray(x.size)
        keep[0] = true
        keep[x.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.add(0 to x.lastIndex)
        while (stack.isNotEmpty()) {
            val (lo, hi) = stack.removeLast()
            if (hi - lo < 2) continue
            val dx = x[hi] - x[lo]
            val dy = y[hi] - y[lo]
            val len = Math.hypot(dx, dy)
            var worst = -1
            var worstDist = tol
            for (k in lo + 1 until hi) {
                val d = if (len < 1e-9) Math.hypot(x[k] - x[lo], y[k] - y[lo]) else Math.abs(dx * (y[k] - y[lo]) - dy * (x[k] - x[lo])) / len
                if (d > worstDist) {
                    worstDist = d
                    worst = k
                }
            }
            if (worst >= 0) {
                keep[worst] = true
                stack.add(lo to worst)
                stack.add(worst to hi)
            }
        }
        return keep.indices.filter { keep[it] }
    }

    private fun round(x: Double, decimals: Int): Double {
        val k = Math.pow(10.0, decimals.toDouble())
        return Math.round(x * k) / k
    }
}
