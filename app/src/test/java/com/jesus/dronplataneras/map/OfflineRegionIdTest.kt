package com.jesus.dronplataneras.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineRegionIdTest {

    @Test
    fun `el nombre se arma y se lee igual`() {
        val id = OfflineRegionId.make(1_793_195_900_084L, 1800, 1250)
        assertEquals("agroscan-1793195900084-1800x1250", id)
        assertEquals(OfflineRegionId.Parsed(1_793_195_900_084L, 1800, 1250), OfflineRegionId.parse(id))
    }

    @Test
    fun `lo que no es un area de AgroScan no se lee`() {
        assertNull(OfflineRegionId.parse("otra-region"))
        assertNull(OfflineRegionId.parse("agroscan-abc-10x20"))
        assertNull(OfflineRegionId.parse("agroscan-123-10"))
        assertNull(OfflineRegionId.parse("agroscan-123-10x20-extra"))
        assertNull(OfflineRegionId.parse(""))
    }

    @Test
    fun `el avance junta estilos y mosaicos y no pasa de 1`() {
        assertEquals(0f, OfflineRegionId.mixProgress(listOf(0f, 0f), 0f), 1e-6f)
        assertEquals(1f, OfflineRegionId.mixProgress(listOf(1f, 1f), 1f), 1e-6f)
        // estilos listos y mosaicos a la mitad: 5 % + la mitad del 95 %
        assertEquals(0.05f + 0.475f, OfflineRegionId.mixProgress(listOf(1f, 1f), 0.5f), 1e-6f)
        // mosaicos listos pero un estilo sin empezar: todavía no está completo
        assertEquals(0.95f + 0.025f, OfflineRegionId.mixProgress(listOf(1f, 0f), 1f), 1e-6f)
        assertEquals(1f, OfflineRegionId.mixProgress(listOf(2f), 3f), 1e-6f)
    }

    @Test
    fun `sin estilos que bajar cuentan como listos`() {
        assertEquals(0.05f, OfflineRegionId.mixProgress(emptyList(), 0f), 1e-6f)
    }

    @Test
    fun `se avisa cuando Mapbox frena la descarga y no mientras va bien`() {
        assertNull(OfflineRegionId.slowdownNotice(null, 0))
        assertNull(OfflineRegionId.slowdownNotice(null, OfflineRegionId.STALL_NOTICE_S - 1))
        // Mapbox dijo cuánto esperar: se muestra la cuenta
        assertTrue(OfflineRegionId.slowdownNotice(45, 3)!!.contains("45 s"))
        // No dijo nada pero lleva rato sin avanzar
        assertTrue(OfflineRegionId.slowdownNotice(null, 90)!!.contains("90 s"))
        // Una espera ya vencida (0 o negativa) no cuenta como espera
        assertNull(OfflineRegionId.slowdownNotice(0, 2))
        assertNull(OfflineRegionId.slowdownNotice(-5, 2))
    }
}
