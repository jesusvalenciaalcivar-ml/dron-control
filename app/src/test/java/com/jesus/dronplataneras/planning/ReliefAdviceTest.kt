package com.jesus.dronplataneras.planning

import com.jesus.dronplataneras.survey.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReliefAdviceTest {

    private fun route(vararg ground: Double, agl: Double = 40.0, takeoff: Double = ground.min(), stepM: Double = 100.0) = ReliefRoute(
        points = ground.indices.map { LatLon(-3.26 - it * stepM / 111_000.0, -79.96) },
        groundM = ground.toList(),
        surveyLeg = ground.map { true },
        aglM = agl,
        takeoffGroundM = takeoff
    )

    @Test
    fun `una ruta razonable no tiene avisos`() {
        assertTrue(ReliefAdvice.warnings(route(100.0, 110.0, 120.0), canopyM = 4.0).isEmpty())
    }

    @Test
    fun `avisa si el relieve obliga a pasar del maximo de altura`() {
        // 100 m de desnivel + 40 m sobre el suelo = 140 m sobre el despegue
        val w = ReliefAdvice.warnings(route(100.0, 200.0, stepM = 1000.0), canopyM = 4.0)
        assertEquals(1, w.size)
        assertTrue(w[0].contains("140"))
    }

    @Test
    fun `una ruta que pasa del maximo no se puede generar y una que no, si`() {
        assertTrue(ReliefAdvice.exceedsMaxAltitude(route(100.0, 200.0, stepM = 1000.0)))
        assertTrue(!ReliefAdvice.exceedsMaxAltitude(route(100.0, 150.0, stepM = 1000.0)))     // 90 m sobre el despegue
    }

    @Test
    fun `avisa si queda poca holgura sobre la copa`() {
        val w = ReliefAdvice.warnings(route(100.0, 101.0, agl = 20.0), canopyM = 8.0)
        assertEquals(1, w.size)
        assertTrue(w[0].contains("12"))
    }

    @Test
    fun `avisa de una pendiente muy fuerte`() {
        // 60 m de subida en 50 m
        val w = ReliefAdvice.warnings(route(100.0, 160.0, stepM = 50.0, agl = 20.0), canopyM = 0.0)
        assertTrue(w.any { it.contains("pendiente") })
    }

    @Test
    fun `el resumen dice el desnivel y la altura maxima`() {
        val s = ReliefAdvice.summary(route(100.0, 130.0))
        assertTrue(s.contains("30 m"))
        assertTrue(s.contains("70 m"))      // 130 + 40 - 100
    }
}
