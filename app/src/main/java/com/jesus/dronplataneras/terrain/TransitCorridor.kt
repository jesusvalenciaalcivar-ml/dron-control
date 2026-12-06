package com.jesus.dronplataneras.terrain

import com.jesus.dronplataneras.survey.GeoCoord
import com.jesus.dronplataneras.survey.LatLon
import com.jesus.dronplataneras.survey.distanceTo
import kotlin.math.ceil

/**
 * El tránsito del punto de origen al primer waypoint de una salida. El dron sube en vertical sobre el origen y recorre ese trayecto
 * a una sola altura; si el terreno del camino es más alto que el del primer waypoint, hay que subir más para librarlo.
 */
object TransitCorridor {

    /** Cada cuántos metros se mira el terreno del camino. */
    const val SAMPLE_STEP_M = 15.0

    /**
     * Altura sobre el despegue (m) con la que el dron mantiene [aglM] m sobre el terreno más alto entre [home] y [target], o null si
     * el modelo no cubre el camino (no se supone nada).
     *
     * @param homeGroundM terreno del origen (m sobre el mar), del mismo modelo, para que el sesgo del modelo se cancele
     */
    fun requiredAltitudeM(model: ElevationModel, home: GeoCoord, target: GeoCoord, homeGroundM: Double, aglM: Double): Double? {
        val n = ceil(home.distanceTo(target) / SAMPLE_STEP_M).toInt().coerceAtLeast(1)
        var highest = Double.NEGATIVE_INFINITY
        for (k in 0..n) {
            val t = k.toDouble() / n
            val p = LatLon(
                home.latitude + (target.latitude - home.latitude) * t,
                home.longitude + (target.longitude - home.longitude) * t
            )
            highest = maxOf(highest, model.elevationM(p) ?: return null)
        }
        return highest + aglM - homeGroundM
    }
}
