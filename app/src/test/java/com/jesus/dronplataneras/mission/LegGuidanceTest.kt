package com.jesus.dronplataneras.mission

import com.jesus.dronplataneras.survey.XY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LegGuidanceTest {

    @Test
    fun `el avance es la proyeccion del dron sobre el tramo y se limita a 0-1`() {
        val from = XY(0.0, 0.0)
        val to = XY(100.0, 0.0)
        assertEquals(0.0, LegGuidance.progress(from, to, XY(0.0, 0.0)), 1e-9)
        assertEquals(0.25, LegGuidance.progress(from, to, XY(25.0, 8.0)), 1e-9)   // el desvío lateral no cuenta
        assertEquals(1.0, LegGuidance.progress(from, to, XY(150.0, 0.0)), 1e-9)
        assertEquals(0.0, LegGuidance.progress(from, to, XY(-20.0, 0.0)), 1e-9)
    }

    @Test
    fun `un tramo sin largo cuenta como terminado`() {
        assertEquals(1.0, LegGuidance.progress(XY(5.0, 5.0), XY(5.0, 5.0), XY(0.0, 0.0)), 1e-9)
    }

    @Test
    fun `la altura deseada sigue el perfil entre los dos waypoints`() {
        assertEquals(50.0, LegGuidance.desiredAltitude(50.0, 70.0, 0.0), 1e-9)
        assertEquals(60.0, LegGuidance.desiredAltitude(50.0, 70.0, 0.5), 1e-9)
        assertEquals(70.0, LegGuidance.desiredAltitude(50.0, 70.0, 1.0), 1e-9)
        assertEquals(70.0, LegGuidance.desiredAltitude(50.0, 70.0, 3.0), 1e-9)
    }

    @Test
    fun `en terreno plano el comando vertical es el de siempre`() {
        // Sin perfil (feed-forward 0) es un control proporcional: 0,8 m/s por cada metro de error, tope 2 m/s
        assertEquals(0.8, LegGuidance.verticalCommandMs(61.0, 60.0, 0.0, 2.0), 1e-9)
        assertEquals(2.0, LegGuidance.verticalCommandMs(80.0, 60.0, 0.0, 2.0), 1e-9)
        assertEquals(-2.0, LegGuidance.verticalCommandMs(40.0, 60.0, 0.0, 2.0), 1e-9)
        assertEquals(0.0, LegGuidance.verticalCommandMs(60.0, 60.0, 0.0, 2.0), 1e-9)
    }

    @Test
    fun `el feed-forward sostiene el ascenso del perfil sin esperar a que crezca el error`() {
        // Subiendo una ladera a 0,5 m/s, con el dron justo en el perfil, se ordena esa subida
        assertEquals(0.5, LegGuidance.verticalCommandMs(60.0, 60.0, 0.5, 2.0), 1e-9)
        // y nunca se pasa del tope
        assertEquals(2.0, LegGuidance.verticalCommandMs(60.0, 60.0, 5.0, 2.0), 1e-9)
    }

    @Test
    fun `el limite horizontal solo aparece cuando el desnivel pide mas velocidad vertical de la permitida`() {
        // 100 m con 10 m de desnivel: a 5 m/s serían 0,5 m/s verticales (< 1,6): sin límite práctico
        assertTrue(LegGuidance.horizontalLimitMs(100.0, 10.0, 2.0) > 5.0)
        // 20 m con 20 m de desnivel (45°): vertical 1,6 m/s => horizontal 1,6 m/s
        assertEquals(1.6, LegGuidance.horizontalLimitMs(20.0, 20.0, 2.0), 1e-9)
        // bajar cuenta igual que subir
        assertEquals(1.6, LegGuidance.horizontalLimitMs(20.0, -20.0, 2.0), 1e-9)
        // sin desnivel no hay límite
        assertEquals(Double.MAX_VALUE, LegGuidance.horizontalLimitMs(50.0, 0.0, 2.0), 0.0)
    }
}
