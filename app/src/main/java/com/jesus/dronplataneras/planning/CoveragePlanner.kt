package com.jesus.dronplataneras.planning

import com.jesus.dronplataneras.survey.GeoCoord
import com.jesus.dronplataneras.survey.LatLon
import com.jesus.dronplataneras.survey.LocalFrame
import com.jesus.dronplataneras.survey.PolygonGeometry
import com.jesus.dronplataneras.survey.XY
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Planificador de barrido en zigzag (boustrophedon) que corre en el móvil, sin internet.
 *
 * Es el generador de rutas de la app: produce los waypoints que vuela [com.jesus.dronplataneras.mission.MissionExecutor].
 * Cada pasada se extiende unos metros más allá del borde de barrido (entrada y salida de línea)
 * para que el dron ya vaya a velocidad de crucero cuando empieza a capturar imagen útil.
 *
 * Limitación conocida: en lotes cóncavos el margen interno es aproximado y una pasada puede
 * cortar el polígono en varios tramos que se unen con un vuelo recto por fuera del lote
 * ([Result.convex] = false avisa; [RouteChecks] bloquea el vuelo si la ruta se sale).
 */
object CoveragePlanner {

    /** Entrada/salida de línea por defecto, limitada además por el margen interno. */
    const val DEFAULT_LEAD_M = 8.0

    /** Fracción de la huella que se da por cubierta: el dron se corre del plan, y el borde de la imagen sale más deformado. */
    const val COVER_SAFETY = 0.8

    data class Result(
        /** Polígono reducido por el margen interno (Inward Buffer). */
        val inner: List<LatLon>,
        /** Waypoints del zigzag en orden de vuelo (inicio y fin de cada pasada, con entrada/salida de línea). */
        val path: List<LatLon>,
        /** Para cada waypoint de [path]: true si el tramo que llega a él es de barrido; false si es giro/tránsito. */
        val surveyLeg: List<Boolean>,
        val pathLengthM: Double,
        val passes: Int,
        /** Giros de la ruta: una por pasada más los tramos que visitan una punta del lote (cada uno cuesta un giro más). Es lo que cuenta la estimación de tiempo. */
        val turns: Int = passes,
        /** Rumbo de las pasadas en grados de brújula (0 = norte, 90 = este). */
        val sweepBearingDeg: Double,
        /** La misma dirección como ángulo matemático (radianes, en el plano local): lo que recibe [plan] en `sweepAngle`. */
        val sweepAngle: Double = 0.0,
        /** false = el lote (con margen) es cóncavo: la ruta puede salirse y hay que revisarla. */
        val convex: Boolean = true,
        /** Entrada/salida de línea realmente aplicada (m). */
        val leadM: Double = 0.0
    )

    /**
     * @param marginM margen interno (buffer negativo) en metros
     * @param lineSpacingM separación entre pasadas en metros (de traslape lateral y altura)
     * @param leadM entrada/salida de línea deseada; nunca supera [marginM] para no salir del lote
     * @param coverHalfAlongM,coverHalfAcrossM lo que la cámara cubre, a cada lado del dron, a lo largo de la pasada y a lo ancho (mitad de la huella en la
     *   copa). Si un vértice del lote queda fuera de lo que cubren los tramos de barrido, se añade un tramo hasta cerca de él (ver [addTipSpurs]).
     *   0 = no se añade nada.
     * @param sweepAngle dirección de las pasadas (radianes, ángulo matemático en el plano local); null = la que deja el lote más
     *   angosto. Ver [candidateSweepAngles].
     * @return null si el polígono no es válido o el margen se come todo el lote
     */
    fun plan(
        vertices: List<GeoCoord>,
        marginM: Double,
        lineSpacingM: Double,
        leadM: Double = DEFAULT_LEAD_M,
        sweepAngle: Double? = null,
        coverHalfAlongM: Double = 0.0,
        coverHalfAcrossM: Double = 0.0
    ): Result? {
        if (vertices.size < 3 || lineSpacingM <= 0.5) return null
        if (PolygonGeometry.isSelfIntersecting(vertices)) return null

        val frame = LocalFrame(vertices.first())
        var ring = vertices.map { frame.toXY(it) }
        if (PolygonGeometry.signedArea(ring) < 0) ring = ring.reversed()

        val inner = if (marginM > 0.01) insetPolygon(ring, marginM) ?: return null else ring

        // Pasadas en la dirección que deja el polígono más angosto: menos pasadas = menos giros = menos batería
        val angle = sweepAngle ?: narrowestSweepAngle(inner)
        val rotated = inner.map { rotate(it, -angle) }

        val minY = rotated.minOf { it.y }
        val maxY = rotated.maxOf { it.y }
        val height = maxY - minY

        val lead = if (marginM > 0.01) minOf(leadM, marginM).coerceAtLeast(0.0) else 0.0

        // Centrar las pasadas dentro del alto disponible
        // 1 cm de tolerancia: el ruido de la proyección no debe sumar una pasada de más
        val count = maxOf(1, kotlin.math.ceil((height - 0.01) / lineSpacingM).toInt())
        val step = if (count > 1) height / count else 0.0
        val path = mutableListOf<XY>()
        val survey = mutableListOf<Boolean>()
        var passes = 0
        for (k in 0 until count) {
            val y = if (count == 1) minY + height / 2 else minY + step * (k + 0.5)
            val segments = scanline(rotated, y)
            if (segments.isEmpty()) continue
            val ordered = if (passes % 2 == 0) segments else segments.reversed().map { it.second to it.first }
            ordered.forEach { (x1, x2) ->
                val dir = if (x2 >= x1) 1.0 else -1.0
                // el tramo que llega al inicio de la pasada es giro/tránsito; el que llega al final es barrido
                path += XY(x1 - dir * lead, y); survey += false
                path += XY(x2 + dir * lead, y); survey += true
            }
            passes++
        }
        if (path.isEmpty()) return null

        // En el marco de las pasadas (x a lo largo, y a lo ancho) la huella de la cámara, que va con el rumbo fijo de la ruta, es un rectángulo con los lados en los ejes
        val spurs = if (coverHalfAlongM > 0 && coverHalfAcrossM > 0) {
            addTipSpurs(ring.map { rotate(it, -angle) }, path, survey, coverHalfAlongM * COVER_SAFETY, coverHalfAcrossM * COVER_SAFETY)
        } else 0
        val back = path.map { rotate(it, angle) }
        val length = back.zipWithNext().sumOf { (a, b) -> (b - a).length() }
        return Result(
            inner = inner.map { frame.toLatLon(it) },
            path = back.map { frame.toLatLon(it) },
            surveyLeg = survey,
            pathLengthM = length,
            passes = passes,
            turns = passes + spurs,
            sweepBearingDeg = ((90.0 - Math.toDegrees(angle)) % 360 + 360) % 360,
            sweepAngle = angle,
            convex = isConvex(inner),
            leadM = lead
        )
    }

    /**
     * Direcciones de pasada que vale la pena comparar: la de cada lado del lote (con el margen aplicado), de la más angosta a la
     * menos. Con relieve, [ReliefPlanner] elige entre ellas la que cuesta menos tiempo de vuelo. Vacío si el lote no es válido.
     */
    fun candidateSweepAngles(vertices: List<GeoCoord>, marginM: Double): List<Double> {
        if (vertices.size < 3 || PolygonGeometry.isSelfIntersecting(vertices)) return emptyList()
        val frame = LocalFrame(vertices.first())
        var ring = vertices.map { frame.toXY(it) }
        if (PolygonGeometry.signedArea(ring) < 0) ring = ring.reversed()
        val inner = if (marginM > 0.01) insetPolygon(ring, marginM) ?: return emptyList() else ring
        val byHeight = inner.indices.mapNotNull { i ->
            val d = inner[(i + 1) % inner.size] - inner[i]
            if (d.length() < 1e-6) return@mapNotNull null
            val a = atan2(d.y, d.x)
            val ys = inner.map { rotate(it, -a).y }
            a to (ys.max() - ys.min())
        }.sortedBy { it.second }
        // Dos lados paralelos (un rectángulo) dan la misma dirección: se deja una
        val out = mutableListOf<Double>()
        byHeight.forEach { (a, _) -> if (out.none { sameDirection(it, a) }) out += a }
        return out
    }

    /** true si los dos ángulos son la misma recta (difieren en 0 o π) con menos de 0,5° de diferencia. */
    fun sameDirection(a: Double, b: Double): Boolean {
        val d = abs(a - b) % Math.PI
        return minOf(d, Math.PI - d) < Math.toRadians(0.5)
    }

    /**
     * El margen interno retira las pasadas del borde y, en una punta aguda, las retira mucho: un vértice de 8° con 5 m de margen retrocede margen / sen(4°) = 36 m, y
     * las pasadas paralelas a un lado no entran en la cuña (a 5 m del borde la cuña ya no tiene ancho). La cámara ve 10–20 m a cada lado, pero no tanto.
     *
     * Por cada vértice convexo del lote [ring] (antihorario) que la huella de ningún tramo de barrido de [pts] cubra (medio rectángulo de [halfAlong] × [halfAcross] m
     * alrededor de cada punto del tramo), se añade un waypoint sobre su bisectriz, a 0,7 × el lado menor de la huella del vértice y por tanto dentro del lote, y se engancha
     * a la ruta en su punto más cercano:
     *  - si ese punto empieza una pasada, el nuevo waypoint va antes y el tramo hasta él es de barrido (la pasada empieza en la punta);
     *  - si termina una pasada, va después (la pasada sigue hasta la punta) y de ahí se va al inicio de la siguiente.
     * Las marcas [survey] siguen significando lo mismo: false = el tramo que llega es giro o tránsito. Todo está en el marco de las pasadas.
     * @return cuántos tramos de punta se añadieron
     */
    private fun addTipSpurs(ring: List<XY>, pts: MutableList<XY>, survey: MutableList<Boolean>, halfAlong: Double, halfAcross: Double): Int {
        var added = 0
        val n = ring.size
        for (i in 0 until n) {
            val v = ring[i]
            val prev = ring[(i + n - 1) % n]
            val next = ring[(i + 1) % n]
            val cross = (v.x - prev.x) * (next.y - v.y) - (v.y - prev.y) * (next.x - v.x)
            if (cross <= 0) continue                                                   // vértice cóncavo: no forma punta
            if (coveredBySurvey(pts, survey, v, halfAlong, halfAcross)) continue       // la cámara ya lo ve
            val toPrev = prev - v
            val toNext = next - v
            val bis = toPrev * (1 / toPrev.length()) + toNext * (1 / toNext.length())
            if (bis.length() < 1e-6) continue
            val tip = v + bis * (0.7 * minOf(halfAlong, halfAcross) / bis.length())
            if (!PolygonGeometry.contains(ring, tip)) continue
            val e = pts.indices.minByOrNull { (pts[it] - tip).length() } ?: continue
            if (survey[e]) {
                pts.add(e + 1, tip)
                survey.add(e + 1, true)
            } else {
                pts.add(e, tip)
                survey.add(e, false)
                survey[e + 1] = true
            }
            added++
        }
        return added
    }

    /** true si [p] cae dentro de la huella (rectángulo de ±[halfAlong] × ±[halfAcross] m con los lados en los ejes) de algún punto de un tramo de barrido. */
    private fun coveredBySurvey(pts: List<XY>, survey: List<Boolean>, p: XY, halfAlong: Double, halfAcross: Double): Boolean {
        for (k in 1 until pts.size) {
            if (!survey[k]) continue
            val a = pts[k - 1]
            val b = pts[k]
            val tx = reachInterval(a.x, b.x - a.x, p.x, halfAlong) ?: continue
            val ty = reachInterval(a.y, b.y - a.y, p.y, halfAcross) ?: continue
            if (maxOf(tx.first, ty.first) <= minOf(tx.second, ty.second)) return true
        }
        return false
    }

    /** Los t en [0, 1] con |a + d·t − p| ≤ h, o null si no hay ninguno. */
    private fun reachInterval(a: Double, d: Double, p: Double, h: Double): Pair<Double, Double>? {
        if (abs(d) < 1e-9) return if (abs(a - p) <= h) 0.0 to 1.0 else null
        val t0 = (p - h - a) / d
        val t1 = (p + h - a) / d
        val lo = maxOf(0.0, minOf(t0, t1))
        val hi = minOf(1.0, maxOf(t0, t1))
        return if (lo <= hi) lo to hi else null
    }

    /** true si el polígono es convexo (todos los giros van al mismo lado). */
    fun isConvex(p: List<XY>): Boolean {
        var sign = 0
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % p.size]
            val c = p[(i + 2) % p.size]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(cross) < 1e-9) continue
            val s = if (cross > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    /** Buffer interno por desplazamiento de lados. Exacto para polígonos convexos, aproximado en cóncavos. */
    fun insetPolygon(ccwRing: List<XY>, d: Double): List<XY>? {
        val n = ccwRing.size
        // Recta desplazada de cada lado: punto + dirección
        val lines = (0 until n).map { i ->
            val a = ccwRing[i]
            val b = ccwRing[(i + 1) % n]
            val dir = b - a
            val len = dir.length()
            if (len < 1e-6) return null
            val normalIn = XY(-dir.y / len, dir.x / len) // izquierda = interior en anillo antihorario
            (a + normalIn * d) to dir
        }
        val out = (0 until n).map { i ->
            val (p1, d1) = lines[(i - 1 + n) % n]
            val (p2, d2) = lines[i]
            intersect(p1, d1, p2, d2) ?: p2
        }
        // El margen no puede invertir el polígono ni hacerlo cruzarse
        val area = PolygonGeometry.signedArea(out)
        if (area <= 1.0) return null
        for (i in 0 until n) {
            for (j in i + 2 until n) {
                if (i == 0 && j == n - 1) continue
                if (PolygonGeometry.segmentsCross(out[i], out[(i + 1) % n], out[j], out[(j + 1) % n])) return null
            }
        }
        // Vértices que se salieron del original (margen > ancho local) => no válido
        if (out.any { !PolygonGeometry.contains(ccwRing, it) }) return null
        return out
    }

    // --- utilidades planas ---

    private fun narrowestSweepAngle(p: List<XY>): Double {
        var bestAngle = 0.0
        var bestHeight = Double.MAX_VALUE
        var bestLen = 0.0
        for (i in p.indices) {
            val d = p[(i + 1) % p.size] - p[i]
            val len = d.length()
            if (len < 1e-6) continue
            val a = atan2(d.y, d.x)
            val ys = p.map { rotate(it, -a).y }
            val h = ys.max() - ys.min()
            if (h < bestHeight - 1e-6 || (abs(h - bestHeight) <= 1e-6 && len > bestLen + 1e-6)) {
                bestHeight = h
                bestAngle = a
                bestLen = len
            }
        }
        return bestAngle
    }

    private fun rotate(p: XY, a: Double) = XY(p.x * cos(a) - p.y * sin(a), p.x * sin(a) + p.y * cos(a))

    private fun intersect(p1: XY, d1: XY, p2: XY, d2: XY): XY? {
        val den = d1.x * d2.y - d1.y * d2.x
        if (abs(den) < 1e-9) return null
        val t = ((p2.x - p1.x) * d2.y - (p2.y - p1.y) * d2.x) / den
        return p1 + d1 * t
    }

    /** Tramos [x1, x2] donde la recta horizontal y corta el interior del polígono. */
    private fun scanline(p: List<XY>, y: Double): List<Pair<Double, Double>> {
        val xs = mutableListOf<Double>()
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % p.size]
            if ((a.y <= y && b.y > y) || (b.y <= y && a.y > y)) {
                xs += a.x + (y - a.y) / (b.y - a.y) * (b.x - a.x)
            }
        }
        xs.sort()
        return xs.chunked(2).filter { it.size == 2 && it[1] - it[0] > 0.1 }.map { it[0] to it[1] }
    }
}
