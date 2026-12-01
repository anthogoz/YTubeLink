package fr.lnkhey.ytubelink

import fr.lnkhey.ytubelink.web.WifiQr
import org.junit.Assert.assertEquals
import org.junit.Test

/** Text of the "join the Wi-Fi" QR code of party mode. */
class WifiQrTest {
    @Test
    fun protectedNetwork() {
        assertEquals("WIFI:T:WPA;S:Freebox-1234;P:motdepasse;;", WifiQr.payload("Freebox-1234", "motdepasse"))
    }

    @Test
    fun openNetwork() {
        assertEquals("WIFI:T:nopass;S:Café;;", WifiQr.payload("Café", ""))
    }

    @Test
    fun specialCharactersAreEscaped() {
        assertEquals(
            "WIFI:T:WPA;S:My\\;Wi\\,Fi;P:a\\:b\\\\c\\\"d;;",
            WifiQr.payload("My;Wi,Fi", "a:b\\c\"d"),
        )
    }
}
