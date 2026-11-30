package fr.lnkhey.ytubelink.lounge

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import fr.lnkhey.ytubelink.Journal
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI

/**
 * Finds TVs on the Wi-Fi with the DIAL protocol (used by Fire TV, Android TV,
 * etc.). When the YouTube app runs on the TV, it publishes its screenId: the
 * TV can then be paired without typing a code.
 */
object Dial {
    private const val TAG = "YTL.Dial"

    class Found(
        val name: String,
        val ip: String,
        val appUrl: String,
        val screenId: String?,
        val running: Boolean,
    ) {
        var paired = false

        fun toJson(): JSONObject = JSONObject()
            .put("name", name)
            .put("ip", ip)
            .put("appUrl", appUrl)
            .put("screenId", screenId ?: "")
            .put("running", running)
            .put("paired", paired)
    }

    fun discover(ctx: Context, http: OkHttpClient, timeoutMs: Long = 3000L): List<Found> {
        val locations = LinkedHashMap<String, String>() // LOCATION -> IP of the device
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("ytubelink-dial")
        lock.setReferenceCounted(false)
        lock.acquire()
        try {
            val socket = DatagramSocket()
            try {
                socket.soTimeout = 400
                val msg = ("M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n").toByteArray(Charsets.UTF_8)
                val group = InetAddress.getByName("239.255.255.250")
                socket.send(DatagramPacket(msg, msg.size, group, 1900))
                socket.send(DatagramPacket(msg, msg.size, group, 1900))
                val end = SystemClock.elapsedRealtime() + timeoutMs
                val buf = ByteArray(4096)
                while (SystemClock.elapsedRealtime() < end) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val location = header(text, "LOCATION") ?: continue
                    val sender = packet.address
                    // Security: only follow local addresses, and only the one of
                    // the device that answered.
                    if (sender != null && sender.isSiteLocalAddress && sameHost(location, sender.hostAddress)) {
                        locations[location] = sender.hostAddress ?: ""
                    }
                }
            } finally {
                socket.close()
            }
        } catch (e: Exception) {
            Journal.log(TAG, "SSDP search: ${e.message}")
        } finally {
            try {
                lock.release()
            } catch (e: Exception) {
                // ignored
            }
        }

        Journal.log(TAG, "${locations.size} DIAL device(s) found on the Wi-Fi")
        val result = ArrayList<Found>()
        for ((location, ip) in locations) {
            try {
                http.newCall(Request.Builder().url(location).build()).execute().use { resp ->
                    val appBase = resp.header("Application-URL")
                    val xml = resp.body?.string() ?: ""
                    if (appBase != null && sameHost(appBase, ip)) {
                        val name = tag(xml, "friendlyName") ?: ip
                        val appUrl = appBase.trimEnd('/') + "/YouTube"
                        var screenId: String? = null
                        var running = false
                        try {
                            http.newCall(Request.Builder().url(appUrl).build()).execute().use { r2 ->
                                if (r2.isSuccessful) {
                                    val x = r2.body?.string() ?: ""
                                    running = tag(x, "state") == "running"
                                    screenId = tag(x, "screenId")
                                }
                            }
                        } catch (e: Exception) {
                            Journal.log(TAG, "YouTube status on $ip: ${e.message}")
                        }
                        result.add(Found(name, ip, appUrl, screenId, running))
                    }
                }
            } catch (e: Exception) {
                Journal.log(TAG, "description $location: ${e.message}")
            }
        }
        return result
    }

    /** Launches (or brings to the foreground) the YouTube app on the TV. */
    fun launch(http: OkHttpClient, appUrl: String): Boolean {
        return try {
            val req = Request.Builder()
                .url(appUrl)
                .post("".toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { it.code in 200..299 }
        } catch (e: Exception) {
            Journal.log(TAG, "launch: ${e.message}")
            false
        }
    }

    private fun header(text: String, name: String): String? {
        for (line in text.split("\r\n", "\n")) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals(name, ignoreCase = true)) {
                return line.substring(idx + 1).trim().ifEmpty { null }
            }
        }
        return null
    }

    private fun tag(xml: String, name: String): String? {
        val m = Regex("<(?:\\w+:)?$name[^>]*>([^<]*)</(?:\\w+:)?$name>").find(xml) ?: return null
        return m.groupValues[1].trim().ifEmpty { null }
    }

    private fun sameHost(url: String, ip: String?): Boolean {
        if (ip.isNullOrEmpty()) return false
        return try {
            val u = URI(url)
            (u.scheme == "http" || u.scheme == "https") && u.host == ip
        } catch (e: Exception) {
            false
        }
    }
}
