package com.jesus.dronplataneras.map

/**
 * Lo que se guarda en el nombre de cada área descargada y cómo se junta el avance de varias descargas. Es lógica pura (sin el SDK de Mapbox) y está probada.
 */
internal object OfflineRegionId {

    const val PREFIX = "agroscan-"

    /** Qué parte (0 a 1) del avance total corresponde a los estilos del mapa (pequeños); el resto son los mosaicos del área. */
    const val STYLES_SHARE = 0.05f

    private val FORMAT = Regex("^" + Regex.escape(PREFIX) + "(\\d+)-(\\d+)x(\\d+)$")

    data class Parsed(val createdAt: Long, val widthM: Int, val heightM: Int)

    /** `agroscan-<instante en ms>-<ancho>x<alto>` (ancho y alto del área en metros). */
    fun make(createdAtMs: Long, widthM: Int, heightM: Int) = "$PREFIX$createdAtMs-${widthM}x$heightM"

    /** null si el nombre no es de un área de AgroScan. */
    fun parse(id: String): Parsed? {
        val m = FORMAT.matchEntire(id) ?: return null
        return Parsed(m.groupValues[1].toLongOrNull() ?: return null, m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3].toIntOrNull() ?: 0)
    }

    /** Segundos sin que cambie el avance a partir de los cuales se avisa que algo frena la descarga. */
    const val STALL_NOTICE_S = 20

    /**
     * Aviso que se muestra junto al avance cuando algo frena la descarga; null si va bien. [waitS]: lo que Mapbox pidió esperar (null si no lo dijo);
     * [stalledS]: segundos que lleva sin avanzar.
     */
    fun slowdownNotice(waitS: Int?, stalledS: Int): String? = when {
        waitS != null && waitS > 0 -> "Mapbox está limitando las descargas (demasiadas solicitudes): reintenta en $waitS s"
        stalledS >= STALL_NOTICE_S ->
            "Sin avance hace $stalledS s. Mapbox suele limitar las descargas (error 429) y reintenta solo cada minuto: espera o cancela"
        else -> null
    }

    /** Avance total (0 a 1) a partir del de cada estilo y del de los mosaicos: los estilos pesan [STYLES_SHARE] en conjunto. */
    fun mixProgress(styles: List<Float>, tiles: Float): Float {
        val styleAvg = if (styles.isEmpty()) 1f else styles.map { it.coerceIn(0f, 1f) }.average().toFloat()
        return (STYLES_SHARE * styleAvg + (1 - STYLES_SHARE) * tiles.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    }
}
