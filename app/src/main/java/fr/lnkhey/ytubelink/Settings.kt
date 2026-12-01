package fr.lnkhey.ytubelink

import org.json.JSONObject
import java.io.File

/** App settings, saved in settings.json. */
object Settings {
    /** Radio mode: when the queue reaches its end, suggested videos are added. */
    @Volatile var radio = false
    /** Fair queue: videos added "at the end" take turns between people. */
    @Volatile var fair = true
    /**
     * What party guests may do (admins may do everything): add (at the end),
     * jump (play now or next), playback (play, pause, seek, repeat, subtitles,
     * speed), skip, volume, reorder (and shuffle), remove (others' songs, clear),
     * votes (vote to skip, likes).
     */
    val RIGHTS = listOf("add", "jump", "playback", "skip", "volume", "reorder", "remove", "votes")
    private val rights = LinkedHashMap<String, Boolean>().apply { for (r in RIGHTS) put(r, true) }

    fun can(right: String): Boolean = rights[right] == true
    /** SponsorBlock: skip the non-music parts of music videos. */
    @Volatile var sponsorBlock = true
    /** Relaunch the TV's YouTube app (DIAL) when we want to play and it is closed. */
    @Volatile var autoLaunch = true
    /** Always without subtitles: turn them off for every video, and as soon as the TV turns them back on. */
    @Volatile var noCaptions = true
    /** Repeat: "off", "all" (the queue starts again) or "one" (the current song). */
    @Volatile var repeat = "off"
    /** Look for new versions of the app on GitHub. */
    @Volatile var updates = true
    /** Interface language: "auto" (phone language), "en" or "fr". */
    @Volatile var lang = "auto"

    private var file: File? = null

    @Synchronized
    fun load(f: File) {
        file = f
        val o = Store.read(f) ?: return
        radio = o.optBoolean("radio", radio)
        fair = o.optBoolean("fair", fair)
        if (RIGHTS.any { o.has("right:$it") }) {
            for (r in RIGHTS) rights[r] = o.optBoolean("right:$r", true)
        } else if (o.optString("guestPerm") == "add") {
            // Old setting "add only": add at the end, remove their own songs, votes.
            for (r in RIGHTS) rights[r] = r == "add" || r == "votes"
        }
        sponsorBlock = o.optBoolean("sponsorBlock", sponsorBlock)
        autoLaunch = o.optBoolean("autoLaunch", autoLaunch)
        noCaptions = o.optBoolean("noCaptions", noCaptions)
        updates = o.optBoolean("updates", updates)
        repeat = cleanRepeat(o.optString("repeat"))
        lang = cleanLang(o.optString("lang"))
    }

    private fun cleanRepeat(v: Any?): String = if (v == "all" || v == "one") v as String else "off"

    private fun cleanLang(v: Any?): String = if (v == "en" || v == "fr") v as String else "auto"

    fun toJson(): JSONObject = JSONObject()
        .put("radio", radio)
        .put("fair", fair)
        .also { for ((r, on) in rights) it.put("right:$r", on) }
        .put("sponsorBlock", sponsorBlock)
        .put("autoLaunch", autoLaunch)
        .put("noCaptions", noCaptions)
        .put("updates", updates)
        .put("repeat", repeat)
        .put("lang", lang)

    /** Changes a setting. Returns the message to show. */
    @Synchronized
    fun set(key: String, value: Any?): String {
        val on = value == true || value == "true"
        val message = when (key) {
            "radio" -> { radio = on; I18n.t(if (on) "radio_on" else "radio_off") }
            "fair" -> { fair = on; I18n.t(if (on) "fair_on" else "fair_off") }
            in RIGHTS.map { "right:$it" } -> {
                rights[key.removePrefix("right:")] = on
                I18n.t("guest_rights_changed")
            }
            "sponsorBlock" -> { sponsorBlock = on; I18n.t(if (on) "sponsorblock_on" else "sponsorblock_off") }
            "autoLaunch" -> { autoLaunch = on; I18n.t(if (on) "autolaunch_on" else "autolaunch_off") }
            "noCaptions" -> { noCaptions = on; I18n.t(if (on) "captions_always_off" else "captions_left_to_tv") }
            "repeat" -> {
                repeat = cleanRepeat(value)
                when (repeat) {
                    "all" -> I18n.t("repeat_all")
                    "one" -> I18n.t("repeat_one")
                    else -> I18n.t("repeat_off")
                }
            }
            "updates" -> { updates = on; I18n.t(if (on) "updates_on" else "updates_off") }
            "lang" -> { lang = cleanLang(value); I18n.t("language_changed") }
            else -> throw IllegalArgumentException(I18n.t("unknown_setting"))
        }
        file?.let { Store.write(it, toJson()) }
        return message
    }
}
