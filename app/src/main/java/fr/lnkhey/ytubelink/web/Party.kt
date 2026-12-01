package fr.lnkhey.ytubelink.web

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import fi.iki.elonen.NanoHTTPD
import fr.lnkhey.ytubelink.I18n
import fr.lnkhey.ytubelink.Journal
import fr.lnkhey.ytubelink.Store
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Party mode: a second web server, open on the Wi-Fi, for guests. They reach
 * it through a QR code whose address holds a secret key, changed on every
 * activation. The main server (127.0.0.1) doesn't change.
 */
object Party {
    const val PORT = 8766
    private const val TAG = "YTL.Party"

    private var server: WebServer? = null
    @Volatile
    private var key: String? = null
    private var qrFor: String? = null
    private var qrSvg: String = ""

    val isOn: Boolean get() = server != null

    // Guests' Wi-Fi: name and password typed once by the owner (wifi.json, on
    // the phone only), shown as a "join this Wi-Fi" QR code during the party.
    private var wifiFile: File? = null
    private var wifiSsid = ""
    private var wifiPass = ""
    private var wifiQrFor: String? = null
    private var wifiQrSvg = ""

    @Synchronized
    fun loadWifi(f: File) {
        wifiFile = f
        val o = Store.read(f) ?: return
        wifiSsid = o.optString("ssid")
        wifiPass = o.optString("password")
    }

    @Synchronized
    fun setWifi(ssid: String, password: String): String {
        val s = ssid.filter { !it.isISOControl() }.take(32)
        val p = password.filter { !it.isISOControl() }.take(63)
        if (s.isBlank()) throw IllegalArgumentException(I18n.t("wifi_name_needed"))
        if (p.isNotEmpty() && p.length < 8) throw IllegalArgumentException(I18n.t("wifi_password_short"))
        wifiSsid = s
        wifiPass = p
        wifiFile?.let { Store.write(it, JSONObject().put("ssid", s).put("password", p)) }
        return I18n.t("wifi_saved")
    }

    @Synchronized
    fun clearWifi(): String {
        wifiSsid = ""
        wifiPass = ""
        wifiFile?.delete()
        return I18n.t("wifi_removed")
    }

    /** For the owner's Wi-Fi window (filled in again). */
    @Synchronized
    fun wifiJson(): JSONObject = JSONObject().put("ssid", wifiSsid).put("password", wifiPass)

    /** A guest, recognised by a random id kept by their browser. */
    class Guest(val id: String, var name: String, var seen: Long, var admin: Boolean = false)

    private val guests = LinkedHashMap<String, Guest>()
    private const val ONLINE_MS = 20_000L

    /** Every guest request: remembers the guest and when they were last seen. */
    @Synchronized
    fun touch(id: String, name: String): Guest {
        val g = guests.getOrPut(id) { Guest(id, name, 0L) }
        if (name.isNotEmpty()) g.name = name
        g.seen = System.currentTimeMillis()
        return g
    }

    /** Guests connected right now (their page asks for the state every second). */
    @Synchronized
    fun onlineCount(): Int {
        val now = System.currentTimeMillis()
        return guests.values.count { now - it.seen < ONLINE_MS }
    }

    /** Promotes a guest to admin (everything with the music) or back. */
    @Synchronized
    fun setAdmin(id: String, on: Boolean): String {
        val g = guests[id] ?: throw IllegalArgumentException(I18n.t("guest_not_found"))
        g.admin = on
        Journal.log(TAG, "${g.name.ifEmpty { "guest" }} " + (if (on) "is now admin" else "is no longer admin"))
        return I18n.t(if (on) "guest_now_admin" else "guest_not_admin", g.name.ifEmpty { "?" })
    }

    @Synchronized
    private fun guestsJson(): org.json.JSONArray {
        val now = System.currentTimeMillis()
        val arr = org.json.JSONArray()
        for (g in guests.values.sortedWith(compareBy({ now - it.seen >= ONLINE_MS }, { it.name.lowercase() }))) {
            if (g.name.isEmpty()) continue
            arr.put(JSONObject().put("id", g.id).put("name", g.name).put("admin", g.admin).put("online", now - g.seen < ONLINE_MS))
        }
        return arr
    }

    @Synchronized
    fun start(ctx: Context): String {
        if (server != null) return I18n.t("party_already_on")
        val ip = localIp(ctx) ?: throw IllegalArgumentException(I18n.t("party_needs_wifi"))
        val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val k = bytes.joinToString("") { "%02x".format(it) }
        val s = WebServer(ctx, null, PORT, guest = true)
        try {
            s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        } catch (e: Exception) {
            throw IllegalArgumentException(I18n.t("party_start_failed", e.message ?: ""))
        }
        key = k
        server = s
        Journal.log(TAG, "party mode on at http://$ip:$PORT/")
        return I18n.t("party_on")
    }

    @Synchronized
    fun stop() {
        val s = server ?: return
        server = null
        key = null
        guests.clear()
        try {
            s.stop()
        } catch (e: Exception) {
            // already stopped
        }
        Journal.log(TAG, "party mode off")
    }

    /** Checks the key sent by a guest. */
    fun checkKey(given: String?): Boolean {
        val k = key ?: return false
        if (given.isNullOrEmpty()) return false
        return MessageDigest.isEqual(k.toByteArray(), given.toByteArray())
    }

    /** What the owner's interface shows: address and QR code. */
    @Synchronized
    fun stateJson(ctx: Context): JSONObject {
        val o = JSONObject().put("on", server != null).put("wifi", wifiSsid)
        val k = key
        if (server == null || k == null) return o
        val ip = localIp(ctx)
        if (ip == null) {
            o.put("error", I18n.t("party_wifi_lost"))
            return o
        }
        val url = "http://$ip:$PORT/?k=$k"
        if (url != qrFor) {
            qrSvg = qr(url)
            qrFor = url
        }
        o.put("url", url)
        o.put("qr", qrSvg)
        if (wifiSsid.isNotEmpty()) {
            val text = WifiQr.payload(wifiSsid, wifiPass)
            if (text != wifiQrFor) {
                wifiQrSvg = qr(text)
                wifiQrFor = text
            }
            o.put("wifiQr", wifiQrSvg)
        }
        o.put("guests", guestsJson())
        return o
    }

    /**
     * IPv4 address of the phone on the local network: the Wi-Fi if there is
     * one, otherwise a local interface (the hotspot for instance).
     */
    fun localIp(ctx: Context): String? {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                ) {
                    continue
                }
                val props = cm.getLinkProperties(net) ?: continue
                for (la in props.linkAddresses) {
                    val a = la.address
                    if (a is Inet4Address && a.isSiteLocalAddress) return a.hostAddress
                }
            }
        } catch (e: Exception) {
            // try another way
        }
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                if (CELLULAR.any { name.startsWith(it) }) continue
                for (a in nif.inetAddresses) {
                    if (a is Inet4Address && a.isSiteLocalAddress) return a.hostAddress
                }
            }
        } catch (e: Exception) {
            // no readable interface
        }
        return null
    }

    private val CELLULAR = listOf("rmnet", "ccmni", "v4-", "dummy", "tun", "ppp", "clat")

    /** QR code as SVG (one black square per module, white background). */
    private fun qr(text: String): String {
        val m = QRCodeWriter().encode(
            text,
            BarcodeFormat.QR_CODE,
            0,
            0,
            mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
        )
        val w = m.width
        val h = m.height
        val path = StringBuilder()
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (m.get(x, y)) path.append("M").append(x).append(',').append(y).append("h1v1h-1z")
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $w $h\" shape-rendering=\"crispEdges\">" +
            "<rect width=\"$w\" height=\"$h\" fill=\"#fff\"/><path fill=\"#000\" d=\"$path\"/></svg>"
    }
}
