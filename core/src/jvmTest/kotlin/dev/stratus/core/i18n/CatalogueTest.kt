package dev.stratus.core.i18n

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The catalogues against the source (stratus-app#390), as the web's own test
 * is: every sentence said through `t` or `plural` is read out of the Kotlin,
 * and each language has to have exactly those.
 */
class CatalogueTest {

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val sources: List<File> = listOf(
        "core/src/commonMain", "core/src/jvmCommonMain", "core/src/androidMain", "core/src/iosMain",
        "ui/src/commonMain", "ui/src/androidMain", "ui/src/iosMain",
        "androidApp/src/main/kotlin", "googleCast/src/main",
    ).flatMap { File(root, it).walkTopDown().filter { f -> f.extension == "kt" && "/i18n/" !in f.invariantSeparatorsPath } }

    private val said: Map<String, String> by lazy { sentences(sources) }

    @Test
    fun everySentenceSaidHasItsSpanishAndNothingIsLeftOver() {
        assertTrue(said.size > 20, "the source was not found: ${said.size} sentences read from $root")
        for ((language, catalogue) in catalogues) {
            val missing = said.keys - catalogue.keys
            assertEquals(emptyList(), missing.map { "$it   (${said[it]})" }.sorted(), "said in the app and not in '$language'")
            assertEquals(emptyList(), (catalogue.keys - said.keys).sorted(), "in '$language' and said nowhere any more")
        }
    }

    @Test
    fun aTranslationFillsTheSamePlacesAsItsSentence() {
        val places = Regex("""\{\d\}""")
        for ((language, catalogue) in catalogues) {
            for ((sentence, translation) in catalogue) {
                assertEquals(
                    places.findAll(sentence).map { it.value }.toSet(),
                    places.findAll(translation).map { it.value }.toSet(),
                    "'$language' fills other places than \"$sentence\"",
                )
            }
        }
    }

    @Test
    fun aSentenceIsALiteralAndNeverATemplate() {
        // "Delete $name?" is a different string for every file and matches nothing.
        assertEquals(emptyList(), said.keys.filter { '$' in it })
    }

    @Test
    fun nothingAScreenDrawsIsSaidInEnglishAlone() {
        // Names and not sentences, which are the same in every language.
        val names = setOf("Stratus", "OK", "stratus.example.com")
        val drawn = Regex(
            """\b(?:Text|Page|Section|Footnote|Explain)\(\s*"((?:[^"\\]|\\.)*)"|contentDescription = "((?:[^"\\]|\\.)*)"""",
        )
        val filled = Regex("""\$\{[^}]*\}|\$\w+""")
        val bare = File(root, "ui/src/commonMain").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            drawn.findAll(file.readText())
                .map { it.groupValues[1] + it.groupValues[2] }
                .filter { it !in names && Regex("[A-Za-z]{2}").containsMatchIn(it.replace(filled, "")) }
                .map { "${file.name}: $it" }
        }.toList()
        assertEquals(emptyList(), bare, "drawn without going through t")
    }

    @Test
    fun theReaderReadsWhatTheCodeWrites() {
        val read = sentences(
            """
            const val NAMED = "Named elsewhere"
            Text(t("One"))
            t("Two {0}", name)
            t(
                "A long one " +
                    "over two lines",
            )
            plural(files.size, "{0} file", "{0} files")
            plural(count(a, b), "{0} \"quoted\"", "{0} quoted's")
            t(NAMED)
            format(x) // not(t("this"))?
            """.trimIndent(),
            "here",
        )
        assertEquals(
            setOf(
                "One", "Two {0}", "A long one over two lines", "{0} file", "{0} files",
                "{0} \"quoted\"", "{0} quoted's", "Named elsewhere", "this",
            ),
            read.keys,
        )
    }

    private fun sentences(files: List<File>): Map<String, String> {
        val all = files.associateWith { it.readText() }
        val constants = all.values.flatMap { CONSTANT.findAll(it) }.associate { it.groupValues[1] to unescaped(it.groupValues[2]) }
        val found = mutableMapOf<String, String>()
        for ((file, text) in all) found += sentences(text, file.relativeTo(root).path, constants)
        return found
    }

    /** Each sentence in [text], with where it was read. */
    private fun sentences(text: String, where: String, constants: Map<String, String>? = null): Map<String, String> {
        val named = constants ?: CONSTANT.findAll(text).associate { it.groupValues[1] to unescaped(it.groupValues[2]) }
        val found = mutableMapOf<String, String>()
        for (call in CALL.findAll(text)) {
            var at = call.range.last + 1
            val line = text.substring(0, at).count { it == '\n' } + 1
            repeat(if (call.groupValues[1] == "plural") 2 else 1) { nth ->
                // plural's first argument is the count, whatever expression that is.
                if (call.groupValues[1] == "plural" && nth == 0) at = afterArgument(text, at)
                val (sentence, next) = sentence(text, at, named)
                    ?: error("$where:$line: ${call.groupValues[1]}() has to be given its sentence as a literal, or the catalogue cannot be checked")
                found[sentence] = "$where:$line"
                at = afterArgument(text, next)
            }
        }
        return found
    }

    /** A literal, or several joined with `+`, or a constant's name, starting at [from]. */
    private fun sentence(text: String, from: Int, constants: Map<String, String>): Pair<String, Int>? {
        var at = skipBlank(text, from)
        NAME.matchAt(text, at)?.let { name -> return constants[name.value]?.let { it to name.range.last + 1 } }
        val whole = StringBuilder()
        while (true) {
            val literal = LITERAL.matchAt(text, at) ?: return null
            whole.append(unescaped(literal.groupValues[1]))
            at = skipBlank(text, literal.range.last + 1)
            if (text.getOrNull(at) != '+') return whole.toString() to at
            at = skipBlank(text, at + 1)
        }
    }

    /** Past the comma that ends the argument at [from], or at the call's closing bracket. */
    private fun afterArgument(text: String, from: Int): Int {
        var depth = 0
        var at = from
        while (at < text.length) {
            when (text[at]) {
                '"' -> at = (LITERAL.matchAt(text, at)?.range?.last ?: at)
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth == 0) return at else depth--
                ',' -> if (depth == 0) return at + 1
            }
            at++
        }
        return at
    }

    private fun skipBlank(text: String, from: Int): Int {
        var at = from
        while (at < text.length && text[at].isWhitespace()) at++
        return at
    }

    private fun unescaped(literal: String) = literal
        .replace("\\\"", "\"").replace("\\n", "\n").replace("\\$", "$").replace("\\\\", "\\")

    private companion object {
        val CALL = Regex("""(?<![A-Za-z0-9_.])(t|plural)\(""")
        val LITERAL = Regex(""""((?:[^"\\]|\\.)*)"""")
        val NAME = Regex("""[A-Z][A-Z0-9_]+""")
        val CONSTANT = Regex("""const val ([A-Z][A-Z0-9_]+) = "((?:[^"\\]|\\.)*)"""")
    }
}
