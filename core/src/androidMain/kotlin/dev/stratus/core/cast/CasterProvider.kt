package dev.stratus.core.cast

import android.content.Context

/** What a module with a sender this one cannot carry is asked for. See `casterFor`. */
fun interface CasterProvider {
    fun caster(context: Context): Caster
}
