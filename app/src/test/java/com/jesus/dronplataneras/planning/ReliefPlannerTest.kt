package com.jesus.dronplataneras.planning

import com.jesus.dronplataneras.survey.LatLon
import com.jesus.dronplataneras.survey.LocalFrame
import com.jesus.dronplataneras.survey.XY
import com.jesus.dronplataneras.terrain.ElevationModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ReliefPlannerTest {

    private val origin = LatLon(-3.26, -79.96)
    private val frame = LocalFrame(origin)
    private fun ll(x: Double, y: Double) = frame.toLatLon(XY(x, y))

    /** Lote rectangular de 300 m (este-oeste) × 150 m (norte-sur). */
    private val lot = listOf(ll(0.0, 0.0), ll(300.0, 0.0), ll(300.0, 150.0), ll(0.0, 150.0))

    /** Terreno inclinado: sube [slope] metros por metro hacia el este. */
    private fun slopeEast(slope: Double, base: Double = 100.0) =
        ElevationModel { lat, lon -> base + slope * frame.toXY(LatLon(lat, lon)).x }

    private val flat = ElevationModel { _, _ -> 250.0 }

    private fun plan(model: ElevationModel, home: Double? = null, agl: Double = 40.0) = ReliefPlanner.plan(
        lot, marginM = 10.0, lineSpacingM = 20.0, model = model, aglM = agl, speedMs = 5.0, homeGroundM = home
    )

    private fun bearingModulo180(b: Double) = b % 180.0

    @Test
    fun `terreno plano no agrega puntos y la altura es la misma en toda la ruta`() {
        val r = plan(flat, home = 250.0)!!
        assertEquals(r.coverage.path.size, r.route.points.size)
        assertTrue(r.route.points.indices.all { abs(r.route.altitudeM(it) - 40.0) < 1e-9 })
        assertEquals(0.0, r.route.extraSeconds(5.0), 1e-9)
        assertTrue(!r.sweepChangedByRelief)
        assertTrue(!r.alongContours)
    }

    @Test
    fun `la altura de cada punto es suelo mas agl menos suelo del despegue`() {
        val r = plan(slopeEast(0.1), home = 100.0)!!.route
        r.points.indices.forEach { i ->
            val x = frame.toXY(r.points[i]).x
            assertEquals(100.0 + 0.1 * x + 40.0 - 100.0, r.altitudeM(i), 1e-6)
        }
    }

    @Test
    fun `sin despegue conocido se supone el punto mas bajo del lote y todas las alturas son positivas`() {
        val r = plan(slopeEast(0.1))!!.route
        assertTrue(r.points.indices.minOf { r.altitudeM(it) } >= 40.0 - 1e-6)
        assertTrue(r.takeoffGroundM in 100.0..105.0)
    }

    @Test
    fun `una pendiente suave en linea recta no agrega puntos intermedios`() {
        // Una rampa uniforme se describe con los dos extremos: el perfil no se desvia de la recta
        val r = plan(slopeEast(0.1), home = 100.0)!!
        assertEquals(r.coverage.path.size, r.route.points.size)
    }

    @Test
    fun `una loma en medio de una pasada agrega puntos que la siguen`() {
        val loma = ElevationModel { lat, lon ->
            val p = frame.toXY(LatLon(lat, lon))
            100.0 + 12.0 * kotlin.math.exp(-((p.x - 150.0) * (p.x - 150.0)) / (2 * 30.0 * 30.0))
        }
        val r = plan(loma, home = 100.0)!!
        assertTrue(r.route.points.size > r.coverage.path.size)
        // el punto más alto de la ruta está sobre la cima (x ≈ 150) y mantiene el agl
        val top = r.route.groundM.indices.maxByOrNull { r.route.groundM[it] }!!
        assertEquals(150.0, frame.toXY(r.route.points[top]).x, 20.0)
        assertEquals(40.0 + r.route.reliefM, r.route.maxAltitudeM, 1.5)
    }

    @Test
    fun `una pendiente suave mantiene la direccion mas angosta del lote`() {
        val r = plan(slopeEast(0.1), home = 100.0)!!
        assertTrue(!r.sweepChangedByRelief)
        // pasadas este-oeste (rumbo 90 o 270)
        assertEquals(90.0, bearingModulo180(r.coverage.sweepBearingDeg), 1.0)
    }

    @Test
    fun `una pendiente fuerte hace volar a lo largo de las curvas de nivel`() {
        val r = plan(slopeEast(0.5), home = 100.0)!!
        assertTrue(r.sweepChangedByRelief)
        assertTrue("la ladera es un plano: la dirección elegida es la de las curvas de nivel", r.alongContours)
        // pasadas norte-sur (rumbo 0 o 180): cada pasada queda a una altura casi constante
        assertEquals(0.0, minOf(bearingModulo180(r.coverage.sweepBearingDeg), 180 - bearingModulo180(r.coverage.sweepBearingDeg)), 1.0)
        val alt = r.route
        val worstInPass = (1 until alt.points.size).filter { alt.surveyLeg[it] }.maxOf { abs(alt.altitudeM(it) - alt.altitudeM(it - 1)) }
        assertTrue("dentro de una pasada la altura debe ser casi constante: $worstInPass", worstInPass < 0.5)
        // y es más rápida que la dirección más angosta, que subiría y bajaría la ladera completa
        val base = CoveragePlanner.plan(lot, 10.0, 20.0)!!
        val baseRoute = ReliefPlanner.route(base.path, base.surveyLeg, slopeEast(0.5), 40.0, 100.0)!!
        assertTrue(r.seconds < ReliefPlanner.seconds(base, baseRoute, 5.0, DroneProfile.MINI_3))
    }

    @Test
    fun `sin dato de terreno no se inventa la ruta`() {
        val sinDato = ElevationModel { _, _ -> null }
        assertNull(plan(sinDato))
        val parcial = ElevationModel { lat, lon -> if (frame.toXY(LatLon(lat, lon)).x > 200) null else 100.0 }
        assertNull(plan(parcial))
    }

    @Test
    fun `el tiempo extra aparece solo donde manda la velocidad vertical`() {
        val suave = plan(slopeEast(0.1), home = 100.0)!!.route
        assertEquals(0.0, suave.extraSeconds(5.0), 1e-6)       // 0,5 m/s verticales < 1,6
        val fuerte = ReliefPlanner.route(
            CoveragePlanner.plan(lot, 10.0, 20.0)!!.let { it.path }, CoveragePlanner.plan(lot, 10.0, 20.0)!!.surveyLeg,
            slopeEast(0.5), 40.0, 100.0
        )!!
        assertTrue(fuerte.extraSeconds(5.0) > 100.0)
        assertTrue(fuerte.maxSlopePct in 45.0..55.0)
    }

    @Test
    fun `la ruta conserva la marca de barrido de cada tramo`() {
        val r = plan(slopeEast(0.5), home = 100.0)!!
        assertEquals(r.route.points.size, r.route.surveyLeg.size)
        assertNotNull(r.route.surveyLeg.firstOrNull { !it })
        assertNotNull(r.route.surveyLeg.firstOrNull { it })
        // un inicio de pasada (tramo que no es de barrido) por cada pasada
        assertEquals(r.coverage.passes, r.route.surveyLeg.count { !it })
    }
}
