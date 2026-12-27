package com.jesus.dronplataneras.mission

import com.jesus.dronplataneras.planning.DroneProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointPlanReliefTest {

    private fun relief(vararg ground: Double, agl: Double = 40.0, takeoff: Double = 100.0) = WaypointPlan(
        missionName = "Lote con loma",
        altitudeM = agl,
        speedMs = 5.0,
        photoEveryM = 5.0,
        headingDeg = 90.0,
        waypoints = ground.mapIndexed { i, g ->
            Waypoint(-3.26 - i * 0.0001, -79.96, g + agl - takeoff, surveyLeg = i % 2 == 1, groundM = g)
        },
        aglM = agl,
        takeoffGroundM = takeoff
    )

    @Test
    fun `el JSON de una ruta con relieve se lee igual que se escribio`() {
        val plan = relief(100.0, 112.5, 108.25, 95.0)
        assertEquals(plan, WaypointPlan.parse(plan.toJson()))
    }

    @Test
    fun `una ruta sin relieve no escribe campos de relieve`() {
        val plan = WaypointPlan(
            "Plana", 60.0, 5.0, 5.0, 90.0,
            listOf(Waypoint(-3.26, -79.96, 60.0), Waypoint(-3.261, -79.96, 60.0))
        )
        val json = plan.toJson()
        assertFalse(json.contains("suelo_m"))
        assertFalse(json.contains("agl_m"))
        assertEquals(plan, WaypointPlan.parse(json))
        assertFalse(plan.followsTerrain)
    }

    @Test
    fun `rebasar recalcula la altura con el terreno del despegue real`() {
        val plan = relief(100.0, 112.0, 95.0)          // se planeó suponiendo un despegue a 100 m
        val rebased = plan.rebasedTo(130.0)               // el dron despega en un punto 30 m más alto
        assertEquals(130.0, rebased.takeoffGroundM!!, 1e-9)
        // altura = suelo + agl - despegue
        assertEquals(listOf(10.0, 22.0, 5.0), rebased.waypoints.map { it.altitudeM })
        // el suelo y el resto no cambian
        assertEquals(plan.waypoints.map { it.groundM }, rebased.waypoints.map { it.groundM })
        assertEquals(plan.waypoints.map { it.surveyLeg }, rebased.waypoints.map { it.surveyLeg })
    }

    @Test
    fun `rebasar con el mismo despegue no cambia nada`() {
        val plan = relief(100.0, 112.0, 95.0)
        assertEquals(plan, plan.rebasedTo(100.0))
    }

    @Test
    fun `una ruta de altura fija se devuelve igual al rebasar`() {
        val plan = WaypointPlan("P", 60.0, 5.0, 5.0, 90.0, listOf(Waypoint(-3.26, -79.96, 60.0), Waypoint(-3.261, -79.96, 60.0)))
        assertSame(plan, plan.rebasedTo(500.0))
    }

    @Test
    fun `una ruta con algun waypoint sin suelo no se considera con relieve`() {
        val plan = relief(100.0, 110.0)
        val mixed = plan.copy(waypoints = listOf(plan.waypoints[0], plan.waypoints[1].copy(groundM = null)))
        assertFalse(mixed.followsTerrain)
        assertSame(mixed, mixed.rebasedTo(50.0))
    }

    @Test
    fun `con relieve la altura sobre el despegue puede ser negativa si el terreno baja`() {
        val plan = relief(100.0, 40.0)                // el segundo punto está 60 m más abajo: 40 + 40 - 100 = -20
        assertEquals(-20.0, plan.waypoints[1].altitudeM, 1e-9)
        assertEquals(plan, WaypointPlan.parse(plan.toJson()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `una ruta sin relieve sigue rechazando alturas menores de 5 m`() {
        val plan = WaypointPlan("P", 3.0, 5.0, 5.0, 90.0, listOf(Waypoint(-3.26, -79.96, 3.0), Waypoint(-3.261, -79.96, 3.0)))
        WaypointPlan.parse(plan.toJson())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `se rechaza un agl fuera de rango`() {
        WaypointPlan.parse(relief(100.0, 105.0, agl = 130.0, takeoff = 100.0).toJson())
    }

    @Test
    fun `cortar una subruta conserva el relieve`() {
        val sub = relief(100.0, 105.0, 110.0, 115.0).slice(1, 2)
        assertTrue(sub.followsTerrain)
        assertEquals(listOf(105.0, 110.0), sub.waypoints.map { it.groundM })
        assertNull(WaypointPlan.parse(sub.toJson()).waypoints.firstOrNull { it.groundM == null })
    }

    @Test
    fun `las salidas cuentan el tiempo de subir y bajar en una pendiente fuerte`() {
        // Mismo recorrido horizontal (100 m a 5 m/s = 20 s por tramo), pero el terreno sube 80 m por tramo (80 / 1,6 m/s = 50 s)
        fun plan(dz: Double) = WaypointPlan(
            "P", 40.0, 5.0, 5.0, 90.0,
            (0..6).map { Waypoint(-3.26, -79.96 + it * 0.0009, 40.0 + (if (it % 2 == 0) 0.0 else dz), surveyLeg = true) }
        )
        val profile = DroneProfile.MINI_3
        fun minutes(p: WaypointPlan) = (SortiePlanner.split(p, 0, null, 5.0, profile) as SplitResult.Ok).sorties.sumOf { it.flightMinutes }
        assertTrue(minutes(plan(80.0)) > minutes(plan(0.0)) + 2.0)
    }
}
