package com.example.wifimapper

import com.example.wifimapper.util.WifiUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pruebas de la lógica pura (se ejecutan en la computadora, sin teléfono). */
class WifiUtilsTest {

    @Test
    fun canales_2_4_GHz() {
        assertEquals(1, WifiUtils.channelFor(2412))
        assertEquals(6, WifiUtils.channelFor(2437))
        assertEquals(13, WifiUtils.channelFor(2472))
        // La versión 1 devolvía 15 para este caso
        assertEquals(14, WifiUtils.channelFor(2484))
    }

    @Test
    fun canales_5_y_6_GHz() {
        assertEquals(36, WifiUtils.channelFor(5180))
        assertEquals(165, WifiUtils.channelFor(5825))
        assertEquals(177, WifiUtils.channelFor(5885))
        assertEquals(1, WifiUtils.channelFor(5955))
        assertEquals(2, WifiUtils.channelFor(5935))
        assertEquals(233, WifiUtils.channelFor(7115))
        assertEquals(-1, WifiUtils.channelFor(900))
    }

    @Test
    fun bandas() {
        assertEquals(WifiUtils.BAND_24, WifiUtils.bandFor(2437))
        assertEquals(WifiUtils.BAND_5, WifiUtils.bandFor(5180))
        assertEquals(WifiUtils.BAND_6, WifiUtils.bandFor(5955))
        assertEquals(WifiUtils.BAND_UNKNOWN, WifiUtils.bandFor(60000))
    }

    @Test
    fun seguridad_desde_capacidades() {
        assertEquals(WifiUtils.SEC_WPA2, WifiUtils.securityFor("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"))
        assertEquals(WifiUtils.SEC_WPA2, WifiUtils.securityFor("[RSN-PSK-CCMP][ESS]"))
        assertEquals(WifiUtils.SEC_WPA3, WifiUtils.securityFor("[RSN-SAE-CCMP][ESS][MFPR]"))
        assertEquals(WifiUtils.SEC_WPA2_WPA3, WifiUtils.securityFor("[WPA2-PSK+SAE-CCMP][RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals(WifiUtils.SEC_WPA2_ENTERPRISE, WifiUtils.securityFor("[WPA2-EAP-CCMP][RSN-EAP-CCMP][ESS]"))
        assertEquals(WifiUtils.SEC_WPA3_ENTERPRISE, WifiUtils.securityFor("[RSN-EAP_SUITE_B_192-GCMP-256][ESS]"))
        assertEquals(WifiUtils.SEC_OWE, WifiUtils.securityFor("[RSN-OWE-CCMP][ESS]"))
        assertEquals(WifiUtils.SEC_WPA, WifiUtils.securityFor("[WPA-PSK-TKIP][ESS]"))
        assertEquals(WifiUtils.SEC_WEP, WifiUtils.securityFor("[WEP][ESS]"))
        assertEquals(WifiUtils.SEC_OPEN, WifiUtils.securityFor("[ESS]"))
        assertEquals(WifiUtils.SEC_OPEN, WifiUtils.securityFor(null))
    }

    @Test
    fun etiquetas_de_la_version_1() {
        assertEquals(WifiUtils.SEC_OPEN, WifiUtils.normalizeSecurity("Ouvert"))
        assertEquals(WifiUtils.SEC_OWE, WifiUtils.normalizeSecurity("OWE (Open)"))
        assertEquals(WifiUtils.SEC_WPA3, WifiUtils.normalizeSecurity("WPA3-SAE"))
        assertEquals(WifiUtils.SEC_WPA2, WifiUtils.normalizeSecurity("WPA2"))
    }

    @Test
    fun riesgo() {
        assertTrue(WifiUtils.isRisky(WifiUtils.SEC_OPEN))
        assertTrue(WifiUtils.isRisky(WifiUtils.SEC_WEP))
        assertFalse(WifiUtils.isRisky(WifiUtils.SEC_WPA2))
        assertFalse(WifiUtils.isRisky(WifiUtils.SEC_OWE))
    }

    @Test
    fun senal() {
        assertEquals(4, WifiUtils.signalLevel(-45))
        assertEquals(3, WifiUtils.signalLevel(-60))
        assertEquals(2, WifiUtils.signalLevel(-72))
        assertEquals(1, WifiUtils.signalLevel(-80))
        assertEquals(0, WifiUtils.signalLevel(-92))
        assertEquals(100, WifiUtils.signalQuality(-40))
        assertEquals(50, WifiUtils.signalQuality(-75))
        assertEquals(0, WifiUtils.signalQuality(-110))
    }

    @Test
    fun distancia_crece_con_senal_mas_debil() {
        val cerca = WifiUtils.estimateDistance(-40, 2437)
        val lejos = WifiUtils.estimateDistance(-80, 2437)
        assertTrue(cerca < lejos)
        assertTrue(cerca >= 0.5)
    }

    @Test
    fun ssid_limpio() {
        assertEquals("", WifiUtils.cleanSsid("\u0000\u0000\u0000"))
        assertEquals("Café Ñandú", WifiUtils.cleanSsid("Café Ñandú"))
        assertEquals("", WifiUtils.cleanSsid(null))
    }
}
