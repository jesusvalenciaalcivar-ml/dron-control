package com.jesus.dronplataneras.map

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.mutableStateOf
import com.mapbox.common.OfflineSwitch

/**
 * Estado de internet observable desde Compose. En campo casi nunca hay datos: el mapa pasa a usar
 * solo los mosaicos descargados y la cuadrícula.
 *
 * También le dice a Mapbox si hay red ([OfflineSwitch]): con un Wi-Fi conectado pero sin internet (p. ej. la red de la PC de escritorio), el mapa sirve de
 * una vez lo descargado en vez de esperar a que venza cada petición.
 *
 * Nota: el control remoto RC-N1 conecta por USB, no consume la red del teléfono, así que esto
 * solo refleja Wi-Fi / datos móviles.
 */
object NetworkMonitor {

    /** Hay internet de verdad (validado por Android). */
    val isOnline = mutableStateOf(false)

    private val simulatedOffline = mutableStateOf(false)
    private var registered = false

    /** Lo que ven los mapas: internet, salvo que se esté probando «sin internet» (ver [simulateOffline]). */
    val mapsOnline: Boolean get() = isOnline.value && !simulatedOffline.value

    /**
     * Para probar que un área descargada se ve sin internet aunque haya red: mientras está activo, Mapbox solo usa lo guardado. Hay que volver a
     * ponerlo en false al terminar la prueba.
     */
    fun simulateOffline(on: Boolean) {
        simulatedOffline.value = on
        syncMapbox()
    }

    /**
     * Empieza a vigilar la conectividad y mantiene [isOnline] al día. Es idempotente.
     */
    fun start(context: Context) {
        if (registered) return
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        setOnline(cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }?.hasValidatedInternet() == true)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                setOnline(caps.hasValidatedInternet())
            }

            override fun onLost(network: Network) {
                setOnline(false)
            }
        })
        registered = true
    }

    private fun setOnline(value: Boolean) {
        isOnline.value = value
        syncMapbox()
    }

    private fun syncMapbox() {
        runCatching { OfflineSwitch.getInstance().isMapboxStackConnected = mapsOnline }
    }

    private fun NetworkCapabilities.hasValidatedInternet() =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
