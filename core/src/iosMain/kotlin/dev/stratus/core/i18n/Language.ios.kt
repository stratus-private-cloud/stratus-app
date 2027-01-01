package dev.stratus.core.i18n

import platform.Foundation.NSLocale
import platform.Foundation.preferredLanguages

// Read once: iOS ends an app whose language is changed, so it cannot go stale.
private val languages: List<String> by lazy { NSLocale.preferredLanguages.filterIsInstance<String>() }

internal actual fun preferredLanguages(): List<String> = languages
