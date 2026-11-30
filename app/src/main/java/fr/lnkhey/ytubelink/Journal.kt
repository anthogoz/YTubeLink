package fr.lnkhey.ytubelink

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Technical log visible in the app (Settings tab → Help → Show log): it keeps
 * the latest exchanges with the TV so that a problem can be diagnosed.
 */
object Journal {
    private const val MAX = 400
    private val lines = ArrayDeque<String>()
    private val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    fun log(tag: String, message: String) {
        Log.i(tag, message)
        val line = time.format(Date()) + " " + tag.removePrefix("YTL.") + " · " + message.take(400)
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX) lines.removeFirst()
        }
    }

    fun dump(): String = synchronized(lines) { lines.joinToString("\n") }
}
