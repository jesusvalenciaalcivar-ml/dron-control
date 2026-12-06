package com.jesus.dronplataneras.planning

import com.jesus.dronplataneras.survey.LatLon
import com.jesus.dronplataneras.survey.LocalFrame
import com.jesus.dronplataneras.survey.PolygonGeometry
import com.jesus.dronplataneras.survey.XY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Lotes con una punta muy aguda: la ruta debe llegar hasta donde la cámara alcanza, aunque el margen interno retire la punta.
 */
class CoveragePlannerTipTest {

    /** Un triángulo largo y angosto, con una punta muy aguda. */
    private val lote = listOf(
        LatLon(-0.27966262, -79.49675436), LatLon(-0.27974691, -79.49635678),
        LatLon(-0.28027111, -79.49632181), LatLon(-0.27968753, -79.49776319)
    )

    // Cámara a 30 m en video: huella de 39 × 22 m (el ancho cruza la pasada); pasadas cada ~12 m
    private val anchoHuellaM = 39.0
    private val altoHuellaM = 22.0
    private val separacionM = 12.0


    /** Rectángulos de huella de cada tramo de la ruta, en metros respecto del primer vértice. */
    private fun cubierto(frame: LocalFrame, path: List<LatLon>, p: XY): Boolean {
        for (i in 1 until path.size) {
            val a = frame.toXY(path[i - 1])
            val b = frame.toXY(path[i])
            val largo = hypot(b.x - a.x, b.y - a.y)
            if (largo < 1e-6) continue
            val ux = (b.x - a.x) / largo
            val uy = (b.y - a.y) / largo
            val along = (p.x - a.x) * ux + (p.y - a.y) * uy
            val across = -(p.x - a.x) * uy + (p.y - a.y) * ux
            if (along >= -altoHuellaM / 2 && along <= largo + altoHuellaM / 2 && abs(across) <= anchoHuellaM / 2) return true
        }
        return false
    }

    /** Fracción del área del lote que las huellas de la ruta alcanzan, muestreando una malla de 2 m. */
    private fun fraccionCubierta(path: List<LatLon>): Double {
        val frame = LocalFrame(lote.first())
        val ring = lote.map { frame.toXY(it) }
        var dentro = 0
        var cubiertos = 0
        var y = ring.minOf { it.y }
        while (y <= ring.maxOf { it.y }) {
            var x = ring.minOf { it.x }
            while (x <= ring.maxOf { it.x }) {
                val q = XY(x, y)
                if (PolygonGeometry.contains(ring, q)) {
                    dentro++
                    if (cubierto(frame, path, q)) cubiertos++
                }
                x += 2.0
            }
            y += 2.0
        }
        return cubiertos.toDouble() / dentro
    }

    @Test
    fun `sin alcance de camara la ruta es la de siempre y deja la punta`() {
        val r = CoveragePlanner.plan(lote, marginM = 5.0, lineSpacingM = separacionM)!!
        assertTrue(fraccionCubierta(r.path) < 0.99)
    }

    @Test
    fun `la ruta alcanza todo el lote aunque tenga una punta muy aguda`() {
        val r = CoveragePlanner.plan(lote, marginM = 5.0, lineSpacingM = separacionM, coverHalfAlongM = altoHuellaM / 2, coverHalfAcrossM = anchoHuellaM / 2)!!
        val fraccion = fraccionCubierta(r.path)
        assertTrue("la ruta solo alcanza el ${(fraccion * 100).toInt()} % del lote", fraccion >= 0.99)
    }

    @Test
    fun `la ruta sigue dentro del lote en la punta`() {
        val r = CoveragePlanner.plan(lote, marginM = 5.0, lineSpacingM = separacionM, coverHalfAlongM = altoHuellaM / 2, coverHalfAcrossM = anchoHuellaM / 2)!!
        // Alargar las pasadas hacia la punta no debe sacar la ruta del lote (la verificación bloquea más de 10 m afuera)
        assertTrue(RouteChecks.maxDistanceOutsideM(lote, r.path) < 1.0)
    }

    @Test
    fun `las marcas de barrido siguen siendo validas con el tramo de la punta`() {
        val r = CoveragePlanner.plan(lote, marginM = 5.0, lineSpacingM = separacionM, coverHalfAlongM = altoHuellaM / 2, coverHalfAcrossM = anchoHuellaM / 2)!!
        assertEquals(r.path.size, r.surveyLeg.size)
        assertTrue(!r.surveyLeg.first())                  // la ruta empieza con un tramo que no es de barrido
        // cada pasada empieza en un waypoint que no es de barrido y sigue con tramos de barrido: nunca dos inicios seguidos
        assertTrue(r.surveyLeg.count { !it } >= r.passes)
    }

    @Test
    fun `un lote normal no cambia con esta correccion`() {
        // Rectángulo de 100 × 60 m: sin puntas agudas no se añade nada a la ruta (pasadas a margen del borde, más la entrada y salida de línea)
        val frame = LocalFrame(LatLon(-3.26, -79.96))
        val rect = listOf(XY(0.0, 0.0), XY(100.0, 0.0), XY(100.0, 60.0), XY(0.0, 60.0)).map { frame.toLatLon(it) }
        val sin = CoveragePlanner.plan(rect, marginM = 5.0, lineSpacingM = 12.0)!!
        val r = CoveragePlanner.plan(rect, marginM = 5.0, lineSpacingM = 12.0, coverHalfAlongM = altoHuellaM / 2, coverHalfAcrossM = anchoHuellaM / 2)!!
        assertEquals(sin.path.size, r.path.size)         // las esquinas rectas ya las alcanza la cámara: no se añade nada
        val xs = r.path.map { frame.toXY(it).x }
        assertEquals(0.0, xs.min(), 0.05)       // 5 m de margen − 5 m de entrada de línea
        assertEquals(100.0, xs.max(), 0.05)
    }
}
