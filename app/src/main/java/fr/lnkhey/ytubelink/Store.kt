package fr.lnkhey.ytubelink

import android.util.Log
import org.json.JSONObject
import java.io.File

/** Small JSON files in the app's private storage (atomic writes). */
object Store {
    fun read(file: File): JSONObject? = try {
        if (file.exists()) JSONObject(file.readText()) else null
    } catch (e: Exception) {
        Log.w("YTL.Store", "read ${file.name}: ${e.message}")
        null
    }

    fun write(file: File, data: JSONObject) {
        try {
            val text = data.toString()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w("YTL.Store", "write ${file.name}: ${e.message}")
        }
    }
}
