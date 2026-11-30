package fr.lnkhey.ytubelink

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList

/**
 * Android 13+: makes the app's own language (Share menu entries, Android
 * dialogs…) follow the in-app language setting. Called only when the setting
 * changes, so a language picked in Android's settings is kept while the
 * in-app setting is "auto".
 */
object AppLocale {
    fun apply() {
        if (Build.VERSION.SDK_INT < 33) return
        try {
            val lm = Core.appCtx.getSystemService(LocaleManager::class.java) ?: return
            val wanted = if (Settings.lang == "auto") LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(Settings.lang)
            if (lm.applicationLocales != wanted) lm.applicationLocales = wanted
        } catch (e: Exception) {
            Journal.log("YTL.Locale", "app language: ${e.message}")
        }
    }
}
