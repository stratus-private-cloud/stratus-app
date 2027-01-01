package dev.stratus.core.i18n

import android.os.LocaleList

// The whole list and not `Locale.getDefault()`: that one is what Android
// settled on after weighing the list against the resources in the APK, and
// the sentences are not resources. A language chosen for this app alone, in
// the system's settings, is at the head of it.
internal actual fun preferredLanguages(): List<String> =
    LocaleList.getDefault().let { wanted -> List(wanted.size()) { wanted[it].toLanguageTag() } }
