package com.example.wifimapper

import android.app.Application
import com.example.wifimapper.scan.ScanNotifications

/** Punto de entrada de la app: prepara el canal de notificaciones del escaneo. */
class WifiMapperApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ScanNotifications.createChannel(this)
    }
}
