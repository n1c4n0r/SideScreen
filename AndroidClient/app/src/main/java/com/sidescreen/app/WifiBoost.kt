package com.sidescreen.app

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/**
 * Mantiene la wifi despierta mientras llega imagen. Para ahorrar batería, Android la duerme entre
 * paquetes, y cada vez que lo hace la imagen y los toques llegan tarde.
 */
class WifiBoost(
    context: Context,
) {
    private val lock: WifiManager.WifiLock? =
        (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createWifiLock(MODE, "SideScreen:stream")
            ?.apply { setReferenceCounted(false) }

    fun setActive(active: Boolean) {
        try {
            if (active) lock?.acquire() else lock?.release()
        } catch (e: RuntimeException) {
            // Es una mejora: sin ella todo sigue funcionando.
            DiagLog.log("WB", "WiFi lock failed: ${e.message}")
        }
    }

    private companion object {
        @Suppress("DEPRECATION")
        val MODE =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
    }
}
