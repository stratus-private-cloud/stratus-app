package dev.stratus.core.i18n

import java.util.Locale

internal actual fun preferredLanguages(): List<String> = listOf(Locale.getDefault().toLanguageTag())
