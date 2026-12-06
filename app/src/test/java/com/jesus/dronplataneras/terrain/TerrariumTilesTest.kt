package com.jesus.dronplataneras.terrain

import com.jesus.dronplataneras.survey.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerrariumTilesTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun `decodifica la altura como R por 256 mas G mas B sobre 256 menos 32768`() {
        val px = IntArray(TerrariumTiles.SIZE * TerrariumTiles.SIZE) { argb(0x80, 0, 0) }   // 0 m
        px[1] = argb(0x81, 0x2C, 0x80)                                                       // 256 + 44 + 0,5 = 300,5 m
        px[2] = argb(0x7F, 0xFF, 0x00)                                                       // -1 m
        val h = TerrariumTiles.decode(px)
        assertEquals(0f, h[0], 1e-4f)
        assertEquals(300.5f, h[1], 1e-4f)
        assertEquals(-1f, h[2], 1e-4f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rechaza una tesela de tamano equivocado`() {
        TerrariumTiles.decode(IntArray(10))
    }

    @Test
    fun `la coordenada 0,0 cae en el centro de la cuadricula`() {
        val (x, y) = TerrariumTiles.tileCoords(0.0, 0.0)
        assertEquals(8192.0, x, 1e-9)
        assertEquals(8192.0, y, 1e-9)
    }

    @Test
    fun `el norte tiene y menor y el este x mayor`() {
        val (x0, y0) = TerrariumTiles.tileCoords(-3.26, -79.96)
        val (x1, y1) = TerrariumTiles.tileCoords(-3.25, -79.95)
        assertTrue(x1 > x0)
        assertTrue(y1 < y0)
    }

    @Test
    fun `un lote chico cabe en una tesela y la holgura puede sumar vecinas`() {
        val lote = listOf(LatLon(-3.2601, -79.9602), LatLon(-3.2611, -79.9590))
        assertEquals(1, TerrariumTiles.tilesCovering(lote).size)
        val grande = TerrariumTiles.tilesCovering(lote, bufferM = 5_000.0)
        assertTrue(grande.size > 1)
        assertTrue(TerrariumTiles.tilesCovering(lote).all { it in grande })
    }

    @Test
    fun `sin puntos no hay teselas`() {
        assertTrue(TerrariumTiles.tilesCovering(emptyList()).isEmpty())
    }

    /** Tesela cuya altura vale 10 m por columna de píxel: una rampa en x fácil de verificar. */
    private fun rampX() = FloatArray(256 * 256) { i -> (i % 256) * 10f }

    @Test
    fun `interpola en bilineal entre centros de pixel`() {
        val (cx, cy) = TerrariumTiles.tileCoords(-3.2605, -79.9595)
        val key = TileKey(TerrariumTiles.ZOOM, cx.toInt(), cy.toInt())
        val modelo = TileElevationModel(mapOf(key to rampX()))
        // Posición dentro de la tesela, lejos de los bordes
        val col = (cx - key.x) * 256 - 0.5
        assertEquals(col * 10, modelo.elevationM(-3.2605, -79.9595)!!, 1e-3)
    }

    @Test
    fun `sin la tesela no hay dato`() {
        val modelo = TileElevationModel(emptyMap())
        assertNull(modelo.elevationM(-3.2605, -79.9595))
    }

    @Test
    fun `entre dos teselas usa la vecina y si falta devuelve null`() {
        // Punto justo en el borde este de la tesela: el píxel de la derecha está en la tesela vecina
        val (cx, cy) = TerrariumTiles.tileCoords(-3.2605, -79.9595)
        val ty = cy.toInt()
        val tx = cx.toInt()
        // longitud del borde entre tx y tx+1
        val n = (1 shl TerrariumTiles.ZOOM).toDouble()
        val lonBorde = (tx + 1) / n * 360.0 - 180.0
        val lat = -3.2605
        val izq = TileKey(TerrariumTiles.ZOOM, tx, ty)
        val der = TileKey(TerrariumTiles.ZOOM, tx + 1, ty)
        val soloIzq = TileElevationModel(mapOf(izq to FloatArray(256 * 256) { 100f }))
        assertNull(soloIzq.elevationM(lat, lonBorde))
        val ambas = TileElevationModel(mapOf(izq to FloatArray(256 * 256) { 100f }, der to FloatArray(256 * 256) { 200f }))
        val h = ambas.elevationM(lat, lonBorde)
        assertNotNull(h)
        assertEquals(150.0, h!!, 1e-3)   // justo en el borde: mitad y mitad
    }
}
