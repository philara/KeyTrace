package io.github.xxparthparekhxx.composekeyboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.NamedNodeMap
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import javax.xml.parsers.DocumentBuilderFactory
import java.io.File

/**
 * J2: guards English/Spanish string-key parity so the two locales can never
 * silently diverge.
 *
 * Parses res/values/strings.xml and res/values-es/strings.xml from the source
 * tree (the same files aapt2 packages into the APK) and asserts:
 *  - the same set of <string>, <plurals> and <string-array> names, ignoring
 *    translatable="false" entries,
 *  - the same format placeholders (%1$s, %1$d, …) per string name.
 *
 * Plain JUnit is used because the Robolectric resource table contains no app
 * package at all, so the packaged XMLs are not visible to instrumented-style
 * lookups from a JVM test.
 */
class StringParityTest {

    @Test
    fun englishAndSpanishHaveIdenticalStringKeysAndPlaceholders() {
        val english = parseStringsFile(sourceRes("values/strings.xml"))
        val spanish = parseStringsFile(sourceRes("values-es/strings.xml"))

        // Same string, plurals and string-array names (translatable="false"
        // entries are not translated, so they are excluded from the compare).
        assertEquals("string names", english.stringNames, spanish.stringNames)
        assertEquals("plurals names", english.pluralNames, spanish.pluralNames)
        assertEquals("string-array names", english.stringArrayNames, spanish.stringArrayNames)

        // Same format placeholders per translated string.
        for (name in english.stringNames) {
            val enPlaceholders = english.placeholders[name] ?: emptyList()
            val esPlaceholders = spanish.placeholders[name] ?: emptyList()
            assertEquals(
                "placeholders for <string name='$name'>",
                enPlaceholders, esPlaceholders
            )
        }
    }

    // ---------------------------------------------------------------------
    // Parsing
    // ---------------------------------------------------------------------

    private data class ParsedStrings(
        val stringNames: Set<String>,
        val pluralNames: Set<String>,
        val stringArrayNames: Set<String>,
        val placeholders: Map<String, List<String>>
    )

    private fun parseStringsFile(file: File): ParsedStrings {
        val factory = DocumentBuilderFactory.newInstance()
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(file)
        doc.documentElement.normalize()

        val stringNames = mutableSetOf<String>()
        val pluralNames = mutableSetOf<String>()
        val stringArrayNames = mutableSetOf<String>()
        val placeholders = mutableMapOf<String, List<String>>()

        val root = doc.documentElement
        for (i in 0 until root.childNodes.length) {
            val node = root.childNodes.item(i)
            when (node.nodeName) {
                "string" -> {
                    val attrs = node.attributes
                    val translatable = attrs.getNamedItem("translatable")?.nodeValue
                    if (translatable == "false") continue
                    val name = attrs.getNamedItem("name")?.nodeValue
                        ?: throw AssertionError("<string> without a name in $file")
                    stringNames.add(name)
                    placeholders[name] = placeholders(node.textContent)
                }
                "plurals" -> {
                    val name = node.attributes.getNamedItem("name")?.nodeValue
                        ?: throw AssertionError("<plurals> without a name in $file")
                    pluralNames.add(name)
                }
                "string-array" -> {
                    val name = node.attributes.getNamedItem("name")?.nodeValue
                        ?: throw AssertionError("<string-array> without a name in $file")
                    stringArrayNames.add(name)
                }
            }
        }

        return ParsedStrings(
            stringNames = stringNames,
            pluralNames = pluralNames,
            stringArrayNames = stringArrayNames,
            placeholders = placeholders.toMap()
        )
    }

    /**
     * Extracts the Android format placeholders from a translated string.
     * `%%` is an escaped literal percent and is not a placeholder.
     */
    private fun placeholders(text: String): List<String> {
        val withoutEscaped = text.replace("%%", "\u0000")
        val result = mutableListOf<String>()
        var index = 0
        while (true) {
            val pct = withoutEscaped.indexOf('%', index)
            if (pct < 0) break
            // Scan the format specifier: optional argument index, flags, width,
            // precision, then a conversion character.
            var cursor = pct + 1
            while (cursor < withoutEscaped.length && Character.isDigit(withoutEscaped[cursor])) {
                cursor++
            }
            if (cursor < withoutEscaped.length && withoutEscaped[cursor] == '$') cursor++
            while (cursor < withoutEscaped.length && "-#0+ ,".contains(withoutEscaped[cursor])) {
                cursor++
            }
            while (cursor < withoutEscaped.length && Character.isDigit(withoutEscaped[cursor])) {
                cursor++
            }
            if (cursor < withoutEscaped.length && withoutEscaped[cursor] == '.') {
                cursor++
                while (cursor < withoutEscaped.length && Character.isDigit(withoutEscaped[cursor])) {
                    cursor++
                }
            }
            if (cursor < withoutEscaped.length) {
                result.add(withoutEscaped.substring(pct, cursor + 1))
                index = cursor + 1
            } else {
                index = pct + 1
            }
        }
        return result
    }

    private fun NamedNodeMap?.getNamedItem(name: String): Node? = this?.getNamedItem(name)

    /**
     * Resolves a res/values file relative to the module dir the unit tests run
     * in (with fallbacks, as SwipeBeamTrieCollisionTest does for assets).
     */
    private fun sourceRes(relativePath: String): File {
        val candidates = listOf(
            File("src/main/res/$relativePath"),
            File("app/src/main/res/$relativePath"),
            File("../app/src/main/res/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("$relativePath not found; working dir ${File(".").absolutePath}")
    }
}
