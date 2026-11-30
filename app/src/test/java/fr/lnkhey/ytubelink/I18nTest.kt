package fr.lnkhey.ytubelink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Both languages must be complete: every text used in the code (Kotlin and
 * web interface) exists in English and French, with the same placeholders.
 */
class I18nTest {
    private val src = File("src/main")

    private fun placeholders(text: String) = Regex("%[sd]|\\{[a-z]+\\}").findAll(text).map { it.value }.sorted().toList()

    @Test
    fun kotlinLanguagesHaveTheSameKeys() {
        assertEquals(I18n.EN.keys.sorted(), I18n.FR.keys.sorted())
        for ((key, en) in I18n.EN) {
            assertEquals("placeholders of $key", placeholders(en), placeholders(I18n.FR.getValue(key)))
        }
    }

    @Test
    fun everyKotlinKeyExists() {
        val used = HashSet<String>()
        val call = Regex("""I18n\.t\(\s*(?:if \([^)]*\) )?"([a-z0-9_]+)"(?:\s*else\s*"([a-z0-9_]+)")?""")
        File(src, "java").walk().filter { it.extension == "kt" }.forEach { f ->
            call.findAll(f.readText()).forEach { m -> m.groupValues.drop(1).filter { it.isNotEmpty() }.forEach { used.add(it) } }
        }
        assertTrue("no I18n.t call found", used.size > 20)
        val missing = used.filter { it !in I18n.EN }
        assertTrue("missing keys: $missing", missing.isEmpty())
    }

    @Test
    fun formatsWithArguments() {
        I18n.withLang("en") {
            assertEquals("Connecting to Living room…", I18n.t("connecting_to", "Living room"))
            assertEquals("3 videos added", I18n.t("videos_added", 3))
        }
        I18n.withLang("fr-FR") {
            assertEquals("Connexion à Salon…", I18n.t("connecting_to", "Salon"))
        }
        // Unknown language: falls back to the app language, never crashes.
        I18n.withLang("de") { assertTrue(I18n.t("no_tv").isNotEmpty()) }
    }

    /** Keys of the `en: { … }` or `fr: { … }` block of assets/web/i18n.js. */
    private fun webKeys(lang: String): Map<String, String> {
        val text = File(src, "assets/web/i18n.js").readText()
        val start = text.indexOf("\n  $lang: {")
        assertTrue("block $lang missing", start >= 0)
        val end = text.indexOf("\n  },", start)
        val out = LinkedHashMap<String, String>()
        Regex("""^\s+([a-z0-9_]+):\s*'((?:[^'\\]|\\.)*)'""", RegexOption.MULTILINE)
            .findAll(text.substring(start, end))
            .forEach { out[it.groupValues[1]] = it.groupValues[2] }
        return out
    }

    @Test
    fun webLanguagesHaveTheSameKeys() {
        val en = webKeys("en")
        val fr = webKeys("fr")
        assertTrue("too few web texts", en.size > 50)
        assertEquals(en.keys.sorted(), fr.keys.sorted())
        for ((key, value) in en) assertEquals("placeholders of $key", placeholders(value), placeholders(fr.getValue(key)))
    }

    @Test
    fun everyWebKeyExists() {
        val en = webKeys("en")
        val used = HashSet<String>()
        val js = File(src, "assets/web/app.js").readText()
        Regex("""\bt\('([a-z0-9_]+)'""").findAll(js).forEach { used.add(it.groupValues[1]) }
        val html = File(src, "assets/web/index.html").readText()
        Regex("""data-i18n(?:-html)?="([a-z0-9_]+)"""").findAll(html).forEach { used.add(it.groupValues[1]) }
        Regex("""data-i18n-attr="([^"]+)"""").findAll(html).forEach { m ->
            m.groupValues[1].split(',').forEach { used.add(it.substringAfter(':').trim()) }
        }
        assertTrue("no web key found", used.size > 50)
        val missing = used.filter { it !in en }
        assertTrue("missing web keys: $missing", missing.isEmpty())
    }
}
