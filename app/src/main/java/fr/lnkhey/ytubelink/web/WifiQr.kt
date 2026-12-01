package fr.lnkhey.ytubelink.web

/**
 * Text of a "join this Wi-Fi" QR code, in the standard format that phone
 * cameras (Android and iPhone) recognise: WIFI:T:WPA;S:name;P:password;;
 */
object WifiQr {
    /** Special characters of the format are escaped with a backslash. */
    private fun esc(s: String) = buildString {
        for (c in s) {
            if (c in "\\;,:\"") append('\\')
            append(c)
        }
    }

    /** An empty password means an open network. */
    fun payload(ssid: String, password: String): String =
        if (password.isEmpty()) {
            "WIFI:T:nopass;S:${esc(ssid)};;"
        } else {
            "WIFI:T:WPA;S:${esc(ssid)};P:${esc(password)};;"
        }
}
