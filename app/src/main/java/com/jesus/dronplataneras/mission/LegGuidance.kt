package com.jesus.dronplataneras.mission

import com.jesus.dronplataneras.planning.Photogrammetry
import com.jesus.dronplataneras.survey.XY
import kotlin.math.abs

/**
 * Guía vertical de un tramo entre dos waypoints: la altura que toca a cada metro del tramo y la velocidad horizontal que el desnivel
 * permite. Con el terreno plano (misma altura en los dos extremos) la altura es constante; con relieve el dron sube y baja de forma
 * continua a lo largo del tramo. Puro y probado.
 */
object LegGuidance {

    /** Qué tan rápido se corrige un error de altura (m/s por cada m de error). */
    private const val ALTITUDE_GAIN = 0.8

    /**
     * Fracción (0 a 1) del tramo [from]→[to] que lleva recorrida el dron en [here]: su proyección sobre el tramo.
     * Un tramo sin largo cuenta como terminado.
     */
    fun progress(from: XY, to: XY, here: XY): Double {
        val d = to - from
        val len2 = d.x * d.x + d.y * d.y
        if (len2 < 1e-9) return 1.0
        return (((here.x - from.x) * d.x + (here.y - from.y) * d.y) / len2).coerceIn(0.0, 1.0)
    }

    /** Altura que toca a esa fracción del tramo (m sobre el despegue). */
    fun desiredAltitude(fromAltM: Double, toAltM: Double, progress: Double): Double =
        fromAltM + (toAltM - fromAltM) * progress.coerceIn(0.0, 1.0)

    /**
     * Velocidad horizontal máxima (m/s) para que un tramo de [lengthM] m con [climbM] m de desnivel no pida más velocidad vertical
     * que la permitida (la misma regla con que se estima el tiempo, ver [Photogrammetry.legSeconds]). Sin límite si casi no hay desnivel.
     */
    fun horizontalLimitMs(lengthM: Double, climbM: Double, maxVerticalMs: Double): Double {
        val c = abs(climbM)
        if (c < 0.05) return Double.MAX_VALUE
        return lengthM * maxVerticalMs * Photogrammetry.VERTICAL_USE / c
    }

    /**
     * Velocidad vertical a ordenar (m/s, positiva = subir): la que pide el perfil del tramo ([feedForwardMs]) más la corrección del
     * error de altura, sin pasar de [maxVerticalMs].
     */
    fun verticalCommandMs(desiredAltM: Double, currentAltM: Double, feedForwardMs: Double, maxVerticalMs: Double): Double =
        (feedForwardMs + (desiredAltM - currentAltM) * ALTITUDE_GAIN).coerceIn(-maxVerticalMs, maxVerticalMs)
}
