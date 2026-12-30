package app.backseat.remote

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The texts of all the apps, the player's and the iPhone's too: every language has every text, with the same
 * things to fill in and all its plural forms. A new text is written in all of them or this fails.
 */
class TranslationsTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    /** Each language with the plural forms it needs (Unicode CLDR). */
    private val forms = mapOf(
        "en" to setOf("one", "other"), "de" to setOf("one", "other"),
        "cs" to setOf("one", "few", "many", "other"), "pl" to setOf("one", "few", "many", "other"),
        "fr" to setOf("one", "many", "other"), "es" to setOf("one", "many", "other"),
        "it" to setOf("one", "many", "other"), "pt" to setOf("one", "many", "other"),
    )
    private val folders = listOf("remote/src/commonMain/composeResources", "child/src/main/res", "remoteApp/src/main/res")

    /** By name; a plural's forms as `name/form`. */
    private fun texts(folder: String, language: String): Map<String, String> {
        val file = File(root, "$folder/values${if (language == "en") "" else "-$language"}/strings.xml")
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        fun Element.children(tag: String) = getElementsByTagName(tag).let { all -> (0 until all.length).map { all.item(it) as Element } }
        val single = document.children("string").filter { it.getAttribute("translatable") != "false" }.map { it.getAttribute("name") to it.textContent }
        val plural = document.children("plurals").flatMap { p -> p.children("item").map { "${p.getAttribute("name")}/${it.getAttribute("quantity")}" to it.textContent } }
        assertEquals((single + plural).size, (single + plural).toMap().size, "a text twice in $file")
        return (single + plural).toMap()
    }

    private fun toFillIn(text: String) = Regex("%\\d\\$\\w+").findAll(text).map { it.value }.sorted().toList()

    @Test fun everyLanguageHasEveryTextWithTheSameThingsToFillIn() {
        for (folder in folders) {
            val english = texts(folder, "en")
            val names = english.keys.map { it.substringBefore('/') }.toSet()
            for ((language, needed) in forms) {
                val theirs = texts(folder, language)
                assertEquals(names, theirs.keys.map { it.substringBefore('/') }.toSet(), "$folder in $language")
                for ((key, text) in theirs) {
                    val name = key.substringBefore('/')
                    assertTrue(text.isNotBlank(), "$folder $language $key")
                    val original = english[key] ?: english.getValue("$name/other")
                    assertEquals(toFillIn(original), toFillIn(text), "$folder $language $key")
                    // One lone percent sign or straight quote more is read as something else by one of the systems.
                    assertTrue('%' !in text.replace(Regex("%\\d\\$\\w+"), ""), "$folder $language $key")
                    assertTrue(language == "en" || '\'' !in text, "write ’ in $folder $language $key")
                }
                for (plural in theirs.keys.filter { '/' in it }.groupBy({ it.substringBefore('/') }, { it.substringAfter('/') })) {
                    assertEquals(needed, plural.value.toSet(), "$folder $language ${plural.key}")
                }
            }
        }
    }

    @Test fun nothingIsLeftInALanguageTheAppsDoNotOffer() {
        for (folder in folders) {
            val there = File(root, folder).list()!!.filter { it.startsWith("values-") && File(root, "$folder/$it/strings.xml").exists() }.map { it.removePrefix("values-") }
            assertEquals(forms.keys - "en", there.toSet(), folder)
        }
        for (app in listOf("child", "remoteApp")) {
            val offered = Regex("android:name=\"([^\"]+)\"").findAll(File(root, "$app/src/main/res/xml/locales_config.xml").readText()).map { it.groupValues[1] }.toSet()
            assertEquals(forms.keys, offered, app)
        }
    }

    @Test fun theIphoneAsksInEveryLanguage() {
        val app = File(root, "iosApp/iosApp")
        val plist = File(app, "Info.plist").readText()
        val offered = plist.substringAfter("CFBundleLocalizations").substringBefore("</array>").let { Regex("<string>([^<]+)").findAll(it).map { m -> m.groupValues[1] }.toSet() }
        assertEquals(forms.keys, offered.map { it.substringBefore('-') }.toSet())
        assertEquals(offered, app.list()!!.filter { it.endsWith(".lproj") }.map { it.removeSuffix(".lproj") }.toSet())
        val questions = Regex("<key>(\\w+UsageDescription)</key>\\s*<string>([^<]+)").findAll(plist).associate { it.groupValues[1] to it.groupValues[2] }
        assertTrue(questions.isNotEmpty())
        for (language in offered) {
            val theirs = Regex("\"(\\w+)\" = \"([^\"]+)\";").findAll(File(app, "$language.lproj/InfoPlist.strings").readText()).associate { it.groupValues[1] to it.groupValues[2] }
            assertEquals(questions.keys, theirs.keys, language)
            if (language == "en") assertEquals(questions, theirs)
        }
    }
}
