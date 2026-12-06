package com.jesus.dronplataneras.terrain

import com.jesus.dronplataneras.survey.GeoCoord

/**
 * Altura del terreno sobre el nivel del mar (m). Devuelve null donde no hay dato (p. ej. una tesela que no se pudo bajar):
 * quien lo usa decide qué hacer, nunca se inventa una altura.
 */
fun interface ElevationModel {
    fun elevationM(latitude: Double, longitude: Double): Double?
}

fun ElevationModel.elevationM(p: GeoCoord): Double? = elevationM(p.latitude, p.longitude)
