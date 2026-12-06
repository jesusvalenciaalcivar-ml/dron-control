package com.jesus.dronplataneras.network

import com.jesus.dronplataneras.data.AgroRepository
import com.jesus.dronplataneras.data.Historial
import com.jesus.dronplataneras.data.LoteConVertices
import com.jesus.dronplataneras.data.MisionCompleta
import com.jesus.dronplataneras.data.VueloCompleto
import com.jesus.dronplataneras.data.perimetro
import org.json.JSONArray
import org.json.JSONObject

/**
 * Envía a la PC todo el historial del teléfono (lotes con su perímetro, misiones con sus parámetros, vuelos y salidas) para que lo
 * guarde en su base de datos y se vea en su pantalla de Inicio. Formato en docs/PROTOCOLO_PC.md.
 *
 * - Todo cada vez y no solo lo nuevo: no hay que marcar nada aquí y la PC nunca queda a medias. La PC lo guarda por UUID, así que repetir no
 *   duplica nada.
 * - Pero no todo en un solo envío: con rutas que siguen el relieve cada misión y cada vuelo llevan cientos de KB, y la PC rechaza más de 64 MB
 *   de una vez. Se parte en envíos de unos [CHUNK_BYTES] y cada uno lleva misiones completas (con su lote y todos sus vuelos), así que la PC
 *   puede guardarlo sin esperar a los demás.
 * - Va junto con los registros de vuelo ([FlightLogSync.sendPending]): al cerrar cada salida y con "Enviar vuelos pendientes".
 */
object HistorySync {

    /** Tamaño aproximado de cada envío. Una sola misión con sus vuelos puede pasarlo, pero no llegaría a los 64 MB que acepta la PC. */
    const val CHUNK_BYTES = 8 * 1024 * 1024

    /**
     * Envía el historial; si la PC no lo guarda (sin sesión, base apagada) devuelve el motivo y va completo en el próximo envío. Si falla a
     * mitad, lo que la PC ya guardó queda guardado (cada envío es coherente por sí solo) y el resto va en el próximo.
     */
    suspend fun send(repo: AgroRepository): Result<Unit> = runCatching {
        for (chunk in chunks(repo.historial())) post(chunk.toByteArray(Charsets.UTF_8))
    }.onSuccess { LinkLog.log("historial", "Historial guardado en la base de la PC") }
        .onFailure { LinkLog.log("historial", "La PC no guardó el historial: ${it.message}") }

    private fun post(bytes: ByteArray) {
        val c = FlightLogSync.connection("/sync")
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            if (c.responseCode != 200) {
                val motivo = c.errorStream?.bufferedReader()?.readText()?.let { runCatching { JSONObject(it).optString("error") }.getOrNull() }
                error(motivo ?: "la PC respondió ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    /** Una misión con su lote y sus vuelos (o un lote sin misiones), ya como JSON: lo que la PC puede guardar sin necesitar nada más. */
    private class Grupo(val loteUuid: String, val lote: String, val misiones: List<String>, val vuelos: List<String>) {
        val bytes = lote.length + misiones.sumOf { it.length } + vuelos.sumOf { it.length }
    }

    /** Un envío: los grupos que caben juntos. Un lote que varios grupos comparten va una sola vez. */
    private class Envio {
        private val lotes = LinkedHashMap<String, String>()
        private val misiones = mutableListOf<String>()
        private val vuelos = mutableListOf<String>()
        var bytes = 0
            private set
        val vacio get() = lotes.isEmpty()

        fun agregar(g: Grupo) {
            if (lotes.putIfAbsent(g.loteUuid, g.lote) == null) bytes += g.lote.length
            misiones += g.misiones
            vuelos += g.vuelos
            bytes += g.misiones.sumOf { it.length } + g.vuelos.sumOf { it.length }
        }

        fun json(): String =
            """{"v":1,"lotes":[${lotes.values.joinToString(",")}],"misiones":[${misiones.joinToString(",")}],"vuelos":[${vuelos.joinToString(",")}]}"""
    }

    /**
     * El historial como JSON tal como lo espera la PC, en envíos de a lo sumo ~[maxBytes] (salvo una misión que sola los pase). Siempre hay al
     * menos uno, aunque no haya nada. Se arman de a uno, así no hace falta tener todo el historial convertido en memoria. Función pura.
     */
    fun chunks(h: Historial, maxBytes: Int = CHUNK_BYTES): Sequence<String> = sequence {
        val conMision = h.misiones.mapTo(HashSet()) { it.lote.lote.uuid }
        val vuelosDe = h.vuelos.groupBy { it.vuelo.misionId }
        val grupos: List<() -> Grupo> =
            h.lotes.filter { it.lote.uuid !in conMision }.map { l -> { Grupo(l.lote.uuid, lote(l), emptyList(), emptyList()) } } +
                h.misiones.map { mc ->
                    {
                        Grupo(mc.lote.lote.uuid, lote(mc.lote), listOf(mision(mc)), vuelosDe[mc.mision.id].orEmpty().map { vuelo(it, mc.mision.uuid) })
                    }
                }

        var envio = Envio()
        var enviados = 0
        for (armar in grupos) {
            val g = armar()
            if (!envio.vacio && envio.bytes + g.bytes > maxBytes) {
                yield(envio.json())
                enviados++
                envio = Envio()
            }
            envio.agregar(g)
        }
        if (!envio.vacio || enviados == 0) yield(envio.json())
    }

    private fun lote(l: LoteConVertices): String = JSONObject().apply {
        put("uuid", l.lote.uuid)
        put("nombre", l.lote.nombre)
        put("area_ha", l.lote.areaEstimadaHa)
        put("creado_ms", l.lote.fechaCreacion)
        put("vertices", JSONArray(l.perimetro().map { JSONArray().put(it.latitude).put(it.longitude) }))
    }.toString()

    private fun mision(mc: MisionCompleta): String {
        val m = mc.mision
        val p = mc.parametros
        return JSONObject().apply {
            put("uuid", m.uuid)
            put("lote", mc.lote.lote.uuid)
            put("nombre", m.nombre)
            put("estado", m.estado.name)
            put("duracion_min", m.duracionEstimadaMin)
            put("fotos", m.fotosEstimadas)
            put("ruta", m.rutaWaypointsJson ?: JSONObject.NULL)   // el JSON de la ruta va como texto, tal cual
            put("creado_ms", m.fechaCreacion)
            put("actualizado_ms", m.fechaActualizacion)
            put("parametros", JSONObject().apply {
                put("altura_m", p.alturaMetros)
                put("traslape_lateral_pct", p.traslapePorcentaje)
                put("traslape_frontal_pct", p.traslapeFrontalPorcentaje)
                put("margen_interno_m", p.margenInternoMetros)
                put("altura_copa_m", p.alturaCopaMetros)
                put("modo", p.modoCaptura.json)
            })
        }.toString()
    }

    private fun vuelo(vc: VueloCompleto, misionUuid: String): String {
        val v = vc.vuelo
        return JSONObject().apply {
            put("uuid", v.uuid)
            put("mision", misionUuid)
            put("estado", v.estado.name)
            put("inicio_ms", v.fechaInicio)
            put("fin_ms", v.fechaFin ?: JSONObject.NULL)
            put("modo", v.modoCaptura.json)
            put("perimetro", v.perimetroJson)
            put("ruta", v.rutaJson)
            put("total_wp", v.totalWaypoints)
            put("siguiente_wp", v.siguienteWaypoint)
            put("salidas", JSONArray(vc.salidas.sortedBy { it.indice }.map { s ->
                JSONObject().apply {
                    put("uuid", s.uuid)
                    put("indice", s.indice)
                    put("desde_wp", s.desdeWaypoint)
                    put("hasta_wp", s.hastaWaypoint)
                    put("estado", s.estado.name)
                    put("motivo", s.motivo ?: JSONObject.NULL)
                    put("inicio_ms", s.inicioMs)
                    put("fin_ms", s.finMs ?: JSONObject.NULL)
                    put("bateria_inicio", s.bateriaInicio)
                    put("bateria_fin", s.bateriaFin ?: JSONObject.NULL)
                    put("video_inicio_ms", s.videoInicioMs ?: JSONObject.NULL)
                    put("video_fin_ms", s.videoFinMs ?: JSONObject.NULL)
                    put("distancia_m", s.distanciaM)
                }
            }))
        }.toString()
    }
}
