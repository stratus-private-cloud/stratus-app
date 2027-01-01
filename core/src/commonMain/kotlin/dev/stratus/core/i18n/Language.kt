package dev.stratus.core.i18n

/**
 * The app in the phone's language (stratus-app#390), the way the web UI does
 * it (stratus-backend#738): **the English sentence is the key**. A text is
 * written where it is said, as it always was, and goes through [t]; a
 * language is a map from those sentences to its own, and a sentence it lacks
 * is said in English rather than not at all.
 *
 * In Kotlin and not in resources, because `:core` says things too -- a
 * notification, the tile, what a car is told -- and a Compose resource does
 * not reach the iOS bundle here (see "Marks" in CLAUDE.md). What varies
 * inside a sentence is numbered, `{0}`, so a language can put it elsewhere.
 *
 * `CatalogueTest` reads every sentence out of the source and fails on one a
 * language does not have, which is what makes a missing translation a red
 * test rather than an English line somebody finds on a phone.
 */
fun t(text: String, vararg args: Any?): String = translate(preferredLanguages(), text, *args)

/**
 * [one] for exactly one and [other] for the rest, which is the rule English
 * and Spanish share; a language with more forms than two needs more than
 * this. The count is `{0}` in both, and [more] follow it.
 */
fun plural(count: Int, one: String, other: String, vararg more: Any?): String =
    t(if (count == 1) one else other, count, *more)

/**
 * [text] in the first of [languages] the app speaks. English is one of
 * them, so somebody whose phone prefers English to Spanish gets English.
 */
internal fun translate(languages: List<String>, text: String, vararg args: Any?): String {
    val language = languages.asSequence()
        .map { it.substringBefore('-').substringBefore('_').lowercase() }
        .firstOrNull { it == ENGLISH || it in catalogues }
    val sentence = catalogues[language]?.get(text) ?: text
    if (args.isEmpty()) return sentence
    return PLACE.replace(sentence) { match ->
        args.getOrNull(match.groupValues[1].toInt())?.toString() ?: match.value
    }
}

/** Every language but English, which is the source. A new one is a file and a line here. */
internal val catalogues: Map<String, Map<String, String>> = mapOf("es" to Spanish)

/**
 * The phone's languages, most wanted first, as tags: `es-ES`, `en`. Asked
 * each time rather than kept, so a language changed in the system's settings
 * is the next sentence's language and nothing here has to be told.
 */
internal expect fun preferredLanguages(): List<String>

private const val ENGLISH = "en"
private val PLACE = Regex("""\{(\d)\}""")
