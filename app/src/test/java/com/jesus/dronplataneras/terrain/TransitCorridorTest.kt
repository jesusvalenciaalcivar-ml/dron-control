package com.jesus.dronplataneras.terrain

import com.jesus.dronplataneras.survey.LatLon
import com.jesus.dronplataneras.survey.LocalFrame
import com.jesus.dronplataneras.survey.XY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransitCorridorTest {

    private val origin = LatLon(-3.26, -79.96)
    private val frame = LocalFrame(origin)
    private fun ll(x: Double, y: Double) = frame.toLatLon(XY(x, y))

    @Test
    fun `en terreno plano basta la altura sobre el suelo`() {
        val flat = ElevationModel { _, _ -> 200.0 }
        assertEquals(40.0, TransitCorridor.requiredAltitudeM(flat, ll(0.0, 0.0), ll(300.0, 0.0), 200.0, 40.0)!!, 1e-9)
    }

    @Test
    fun `una loma entre el origen y el lote obliga a subir hasta librarla`() {
        // Origen y lote a 100 m; en medio una loma de 35 m
        val model = ElevationModel { lat, lon ->
            val x = frame.toXY(LatLon(lat, lon)).x
            if (x in 140.0..160.0) 135.0 else 100.0
        }
        val needed = TransitCorridor.requiredAltitudeM(model, ll(0.0, 0.0), ll(300.0, 0.0), 100.0, 40.0)!!
        assertEquals(75.0, needed, 1e-6)       // 135 + 40 - 100
    }

    @Test
    fun `si el lote esta mas abajo que el origen se sigue librando el origen`() {
        // Origen a 150 m, lote a 100 m: sobre el origen hay que estar a 40 m, aunque el lote pida menos
        val model = ElevationModel { lat, lon -> if (frame.toXY(LatLon(lat, lon)).x < 50) 150.0 else 100.0 }
        assertEquals(40.0, TransitCorridor.requiredAltitudeM(model, ll(0.0, 0.0), ll(300.0, 0.0), 150.0, 40.0)!!, 1e-6)
    }

    @Test
    fun `si el modelo no cubre el camino no se supone nada`() {
        val model = ElevationModel { lat, lon -> if (frame.toXY(LatLon(lat, lon)).x > 100) null else 100.0 }
        assertNull(TransitCorridor.requiredAltitudeM(model, ll(0.0, 0.0), ll(300.0, 0.0), 100.0, 40.0))
    }

    @Test
    fun `origen y primer waypoint en el mismo sitio`() {
        val flat = ElevationModel { _, _ -> 10.0 }
        assertEquals(30.0, TransitCorridor.requiredAltitudeM(flat, ll(5.0, 5.0), ll(5.0, 5.0), 10.0, 30.0)!!, 1e-9)
    }
}
