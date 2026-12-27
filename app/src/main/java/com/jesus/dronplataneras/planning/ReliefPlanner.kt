package com.jesus.dronplataneras.planning

import com.jesus.dronplataneras.mission.WaypointPlan
import com.jesus.dronplataneras.survey.GeoCoord
import com.jesus.dronplataneras.survey.LatLon
import com.jesus.dronplataneras.survey.LocalFrame
import com.jesus.dronplataneras.survey.PolygonGeometry
import com.jesus.dronplataneras.survey.XY
import com.jesus.dronplataneras.survey.distanceTo
import com.jesus.dronplataneras.terrain.ElevationModel
import com.jesus.dronplataneras.terrain.elevationM
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Una ruta que sigue el terreno: los waypoints del zigzag más los puntos intermedios que hacen falta para que el dron suba y baje
 * con el suelo, y la altura del terreno bajo cada uno. La altura de vuelo de cada punto es `suelo + agl − suelo_del_despegue`.
 */
data class ReliefRoute(
    val points: List<LatLon>,
    /** Altura del terreno bajo cada punto sobre el nivel del mar (m). */
    val groundM: List<Double>,
    /** Para cada punto: true si el tramo que llega a él es de barrido (igual que en [CoveragePlanner.Result.surveyLeg]). */
    val surveyLeg: List<Boolean>,
    /** Altura sobre el terreno que se mantiene (m). */
    val aglM: Double,
    /** Terreno del punto de origen (m sobre el mar) con que se calcularon las alturas de vuelo. */
    val takeoffGroundM: Double
) {
    /** Altura de vuelo del punto [i] sobre el despegue (m). */
    fun altitudeM(i: Int) = groundM[i] + aglM - takeoffGroundM

    val maxAltitudeM get() = groundM.max() + aglM - takeoffGroundM

    /** Desnivel del terreno a lo largo de la ruta (m). */
    val reliefM get() = groundM.max() - groundM.min()

    /**
     * Segundos que el relieve añade al vuelo a la velocidad [speedMs]: en cada tramo, lo que sobra cuando manda la velocidad vertical
     * (ver [Photogrammetry.legSeconds]) frente a recorrerlo a la velocidad de la pasada.
     */
    fun extraSeconds(speedMs: Double, profile: DroneProfile = DroneProfile.MINI_3): Double =
        (1 until points.size).sumOf { i ->
            val len = points[i - 1].distanceTo(points[i])
            Photogrammetry.legSeconds(len, groundM[i] - groundM[i - 1], speedMs, profile) - len / speedMs
        }

    /** Pendiente máxima de un tramo (subida / distancia, en %). */
    val maxSlopePct: Double
        get() = (1 until points.size).maxOfOrNull { i ->
            val len = points[i - 1].distanceTo(points[i])
            if (len < 1.0) 0.0 else abs(groundM[i] - groundM[i - 1]) / len * 100
        } ?: 0.0
}

/**
 * Genera la ruta de barrido teniendo en cuenta el relieve desde el principio: cada waypoint recibe la altura que mantiene una
 * distancia fija sobre el terreno (el GSD y el traslape no cambian, así que la separación entre pasadas tampoco), y la dirección
 * de las pasadas se elige por el tiempo de vuelo real, que en un terreno inclinado sube si las pasadas suben y bajan la ladera.
 *
 * Todo es puro: el terreno entra como un [ElevationModel].
 */
object ReliefPlanner {

    /** Cada cuántos metros se mira el terreno a lo largo de un tramo (un píxel del modelo mide ~10 m). */
    const val SAMPLE_STEP_M = 15.0

    /** Un punto intermedio solo se conserva si sin él la altura se desviaría más de esto (m). */
    const val SIMPLIFY_TOL_M = 2.0

    /** Por debajo de este desnivel el lote se trata como plano y no se compara más de una dirección de pasada. */
    const val FLAT_RELIEF_M = 5.0

    /** Pendiente media (m/m) bajo la cual no se prueba la dirección de las curvas de nivel. */
    const val MIN_SLOPE_FOR_CONTOUR = 0.02

    /** Una dirección distinta de la más angosta solo gana si ahorra al menos esta fracción del tiempo. */
    const val MIN_GAIN = 0.02

    /** Cuántas direcciones de lado de lote se comparan como máximo. */
    private const val MAX_EDGE_CANDIDATES = 8

    /** Tope de puntos de la ruta con que se deja de afinar (el máximo de un plan es [WaypointPlan.MAX_WAYPOINTS]). */
    private const val MAX_POINTS = 1500

    data class Result(
        val coverage: CoveragePlanner.Result,
        val route: ReliefRoute,
        /** Tiempo de vuelo de la ruta con el relieve (s), sin tránsito ni subida inicial. */
        val seconds: Double,
        /** true si la dirección de las pasadas no es la más angosta del lote sino otra, elegida por el relieve. */
        val sweepChangedByRelief: Boolean,
        /** true si esa dirección es la de las curvas de nivel (altura casi constante dentro de cada pasada); false si es un lado del lote. */
        val alongContours: Boolean = false
    )

    /**
     * Tiempo de vuelo de [route] a [speedMs]: pasadas, giros y lo que añade el relieve.
     */
    fun seconds(coverage: CoveragePlanner.Result, route: ReliefRoute, speedMs: Double, profile: DroneProfile): Double =
        coverage.pathLengthM / speedMs + coverage.turns * Photogrammetry.TURN_SECONDS + route.extraSeconds(speedMs, profile)

    /**
     * @param homeGroundM terreno del punto de origen (m sobre el mar) si se conoce; si no, se supone el punto más bajo del lote
     *   (las alturas salen todas positivas y, para el límite de 120 m, del lado seguro). Al despegar se recalcula con el real.
     * @param coverHalfAlongM,coverHalfAcrossM ver [CoveragePlanner.plan]
     * @return null si el lote no es válido o el modelo no cubre la zona (no se inventa terreno)
     */
    fun plan(
        vertices: List<GeoCoord>,
        marginM: Double,
        lineSpacingM: Double,
        leadM: Double = CoveragePlanner.DEFAULT_LEAD_M,
        model: ElevationModel,
        aglM: Double,
        speedMs: Double,
        profile: DroneProfile = DroneProfile.MINI_3,
        homeGroundM: Double? = null,
        coverHalfAlongM: Double = 0.0,
        coverHalfAcrossM: Double = 0.0
    ): Result? {
        val base = CoveragePlanner.plan(
            vertices, marginM, lineSpacingM, leadM, coverHalfAlongM = coverHalfAlongM, coverHalfAcrossM = coverHalfAcrossM
        ) ?: return null
        val lot = sampleLot(vertices.first(), base.inner, model) ?: return null
        val lotMin = lot.minOf { it.third }

        fun evaluate(cov: CoveragePlanner.Result): Result? {
            val provisional = route(cov.path, cov.surveyLeg, model, aglM, homeGroundM ?: lotMin) ?: return null
            // Sin despegue conocido: el punto más bajo de todo lo que se vuela (la entrada de línea sale un poco del lote)
            val r = if (homeGroundM != null) provisional else provisional.copy(takeoffGroundM = minOf(lotMin, provisional.groundM.min()))
            return Result(cov, r, seconds(cov, r, speedMs, profile), false)
        }

        val first = evaluate(base) ?: return null
        val relief = lot.maxOf { it.third } - lot.minOf { it.third }
        if (relief < FLAT_RELIEF_M) return first

        val angles = CoveragePlanner.candidateSweepAngles(vertices, marginM).take(MAX_EDGE_CANDIDATES).toMutableList()
        val contour = contourAngle(lot)
        contour?.let { c -> if (angles.none { CoveragePlanner.sameDirection(it, c) }) angles += c }

        var best = first
        for (a in angles) {
            val alt = CoveragePlanner.plan(
                vertices, marginM, lineSpacingM, leadM, sweepAngle = a, coverHalfAlongM = coverHalfAlongM, coverHalfAcrossM = coverHalfAcrossM
            )?.let { evaluate(it) } ?: continue
            if (alt.seconds < best.seconds * (1 - MIN_GAIN) && !CoveragePlanner.sameDirection(alt.coverage.sweepAngle, base.sweepAngle)) {
                best = alt.copy(
                    sweepChangedByRelief = true,
                    alongContours = contour != null && CoveragePlanner.sameDirection(alt.coverage.sweepAngle, contour)
                )
            }
        }
        return best
    }

    /**
     * La ruta [path] con el terreno bajo cada punto y los puntos intermedios necesarios.
     * @return null si el modelo no tiene dato en algún punto
     */
    fun route(
        path: List<LatLon>,
        surveyLeg: List<Boolean>,
        model: ElevationModel,
        aglM: Double,
        takeoffGroundM: Double
    ): ReliefRoute? {
        if (path.isEmpty()) return null
        var tol = SIMPLIFY_TOL_M
        while (true) {
            val r = buildRoute(path, surveyLeg, model, aglM, takeoffGroundM, tol) ?: return null
            if (r.points.size <= MAX_POINTS || tol >= 8.0) return r
            tol *= 1.5
        }
    }

    private fun buildRoute(
        path: List<LatLon>,
        surveyLeg: List<Boolean>,
        model: ElevationModel,
        aglM: Double,
        takeoffGroundM: Double,
        tol: Double
    ): ReliefRoute? {
        val pts = mutableListOf<LatLon>()
        val ground = mutableListOf<Double>()
        val leg = mutableListOf<Boolean>()
        pts += path[0]
        ground += model.elevationM(path[0]) ?: return null
        leg += surveyLeg[0]
        for (i in 1 until path.size) {
            val a = path[i - 1]
            val b = path[i]
            val len = a.distanceTo(b)
            val n = ceil(len / SAMPLE_STEP_M).toInt().coerceAtLeast(1)
            val s = DoubleArray(n + 1) { len * it / n }
            val z = DoubleArray(n + 1)
            val at = Array(n + 1) { k ->
                val t = k.toDouble() / n
                LatLon(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t)
            }
            z[0] = ground.last()
            for (k in 1..n) z[k] = model.elevationM(at[k]) ?: return null
            for (k in keptIndices(s, z, tol)) {
                if (k == 0) continue
                pts += at[k]
                ground += z[k]
                leg += surveyLeg[i]
            }
        }
        return ReliefRoute(pts, ground, leg, aglM, takeoffGroundM)
    }

    /** Douglas–Peucker sobre el perfil (distancia, altura): índices que se conservan, con los dos extremos siempre. */
    private fun keptIndices(s: DoubleArray, z: DoubleArray, tol: Double): List<Int> {
        val keep = BooleanArray(s.size)
        keep[0] = true
        keep[s.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.add(0 to s.lastIndex)
        while (stack.isNotEmpty()) {
            val (lo, hi) = stack.removeLast()
            if (hi - lo < 2) continue
            var worst = -1
            var worstDev = tol
            for (k in lo + 1 until hi) {
                val t = (s[k] - s[lo]) / (s[hi] - s[lo])
                val dev = abs(z[k] - (z[lo] + (z[hi] - z[lo]) * t))
                if (dev > worstDev) {
                    worstDev = dev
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

    /** Terreno en una malla sobre el interior del lote: (x, y en m respecto de [origin], altura). null si el modelo no cubre algún punto. */
    private fun sampleLot(origin: GeoCoord, inner: List<LatLon>, model: ElevationModel): List<Triple<Double, Double, Double>>? {
        val frame = LocalFrame(origin)
        val ring = inner.map { frame.toXY(it) }
        val minX = ring.minOf { it.x }
        val maxX = ring.maxOf { it.x }
        val minY = ring.minOf { it.y }
        val maxY = ring.maxOf { it.y }
        // Una malla de ~20 × 20 como mucho: basta para el desnivel y la pendiente, y no encarece el cálculo
        val step = maxOf(SAMPLE_STEP_M, (maxX - minX) / 20, (maxY - minY) / 20)
        val out = mutableListOf<Triple<Double, Double, Double>>()
        var y = minY
        while (y <= maxY + 1e-9) {
            var x = minX
            while (x <= maxX + 1e-9) {
                val q = XY(x, y)
                if (PolygonGeometry.contains(ring, q)) {
                    out += Triple(x, y, model.elevationM(frame.toLatLon(q)) ?: return null)
                }
                x += step
            }
            y += step
        }
        // Un lote más angosto que la malla: al menos los vértices
        if (out.size < 3) {
            for (q in ring) out += Triple(q.x, q.y, model.elevationM(frame.toLatLon(q)) ?: return null)
        }
        return out
    }

    /**
     * Dirección de las curvas de nivel (perpendicular a la mayor pendiente) según el plano que mejor se ajusta al terreno del lote,
     * o null si es casi plano. Volar a lo largo de ellas mantiene la altura casi constante dentro de cada pasada.
     */
    private fun contourAngle(lot: List<Triple<Double, Double, Double>>): Double? {
        val n = lot.size
        if (n < 3) return null
        val mx = lot.sumOf { it.first } / n
        val my = lot.sumOf { it.second } / n
        val mz = lot.sumOf { it.third } / n
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        var sxz = 0.0
        var syz = 0.0
        for ((x, y, z) in lot) {
            val dx = x - mx
            val dy = y - my
            val dz = z - mz
            sxx += dx * dx
            sxy += dx * dy
            syy += dy * dy
            sxz += dx * dz
            syz += dy * dz
        }
        val det = sxx * syy - sxy * sxy
        if (abs(det) < 1e-9) return null
        val gx = (sxz * syy - syz * sxy) / det
        val gy = (syz * sxx - sxz * sxy) / det
        if (hypot(gx, gy) < MIN_SLOPE_FOR_CONTOUR) return null
        return atan2(gy, gx) + Math.PI / 2
    }
}
