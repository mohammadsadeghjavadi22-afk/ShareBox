package com.sharebox.transfer

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi

/** Starts a user-approved LocalOnlyHotspot. Android owns the hotspot lifecycle and credentials. */
class LocalHotspotController(context: Context) {
    data class Details(val ssid: String, val password: String)
    interface Listener {
        fun onStarted(details: Details)
        fun onStopped()
        fun onFailed(reason: String)
    }

    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    @Volatile private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    @RequiresApi(Build.VERSION_CODES.O)
    @Synchronized fun start(listener: Listener) {
        if (reservation != null) { listener.onFailed("هات‌اسپات این جلسه از قبل فعال است."); return }
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    val config = r.wifiConfiguration
                    listener.onStarted(Details(config?.SSID.orEmpty(), config?.preSharedKey.orEmpty()))
                }
                override fun onStopped() { reservation = null; listener.onStopped() }
                override fun onFailed(reason: Int) {
                    reservation = null
                    listener.onFailed("Android نتوانست هات‌اسپات محلی را فعال کند (کد $reason).")
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (e: SecurityException) { listener.onFailed("مجوز لازم برای هات‌اسپات محلی داده نشده است.") }
        catch (e: Exception) { listener.onFailed("فعال‌سازی هات‌اسپات ناموفق بود: ${e.localizedMessage}") }
    }

    @Synchronized fun stop() {
        try { reservation?.close() } catch (_: Exception) { }
        reservation = null
    }
}
