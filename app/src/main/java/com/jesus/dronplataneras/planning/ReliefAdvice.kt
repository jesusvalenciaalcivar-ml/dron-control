package com.jesus.dronplataneras.planning

/**
 * Lo que el operador debe saber de una ruta con relieve, en su lenguaje. Puro y probado; la pantalla solo lo muestra.
 */
object ReliefAdvice {

    /** Holgura mínima (m) entre el dron y la copa del cultivo bajo la cual se avisa. */
    const val MIN_CLEARANCE_M = 15.0

    /** Pendiente (%) a partir de la cual el terreno es muy empinado para volarlo de forma continua. */
    const val STEEP_SLOPE_PCT = 100.0

    /**
     * true si la ruta pide subir por encima del máximo del dron sobre el despegue. Con el despegue supuesto en el punto más bajo es el peor caso, y el
     * que se guarda: una ruta así no se puede cargar (ver [com.jesus.dronplataneras.mission.WaypointPlan.parse]), por eso no se genera.
     */
    fun exceedsMaxAltitude(route: ReliefRoute, profile: DroneProfile = DroneProfile.MINI_3): Boolean = route.maxAltitudeM > profile.maxAltitudeM

    /** Una línea con el desnivel y la altura que pide la ruta. */
    fun summary(route: ReliefRoute): String =
        "Desnivel del terreno %.0f m · pendiente máx. %.0f %% · la ruta sube hasta %.0f m sobre el despegue".format(
            route.reliefM, route.maxSlopePct, route.maxAltitudeM
        )

    /**
     * Avisos que impiden o desaconsejan volar la ruta tal como está.
     * @param canopyM altura del cultivo (m)
     */
    fun warnings(route: ReliefRoute, canopyM: Double, profile: DroneProfile = DroneProfile.MINI_3): List<String> = buildList {
        if (exceedsMaxAltitude(route, profile)) {
            add(
                "El relieve obliga a subir hasta %.0f m sobre el despegue y el máximo es %.0f m: no se puede generar la ruta. Baja la altura sobre el terreno."
                    .format(route.maxAltitudeM, profile.maxAltitudeM)
            )
        }
        val clearance = route.aglM - canopyM
        if (clearance < MIN_CLEARANCE_M) {
            add(
                "Solo quedan %.0f m entre el dron y la copa: el Mini 3 no detecta obstáculos y el modelo de terreno tiene un error de varios metros. Sube la altura."
                    .format(clearance)
            )
        }
        if (route.maxSlopePct > STEEP_SLOPE_PCT) {
            add("Hay tramos con más de %.0f %% de pendiente: el dron irá muy despacio ahí. Revisa la ruta en el mapa.".format(STEEP_SLOPE_PCT))
        }
    }
}
