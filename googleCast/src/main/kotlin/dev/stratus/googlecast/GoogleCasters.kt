package dev.stratus.googlecast

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import dev.stratus.core.cast.Caster
import dev.stratus.core.cast.CasterProvider
import dev.stratus.core.cast.NoCaster

/**
 * Casting where the phone can, and the whole app minus the Chromecasts where it
 * cannot.
 *
 * The Cast SDK lives inside Google Play Services. A phone without them -- a
 * de-Googled ROM, a Huawei -- installs and runs this perfectly well, and asking
 * before touching `CastContext` is all it takes: the alternative is a crash on
 * exactly the devices whose owners chose them on purpose.
 */
class GoogleCasters : CasterProvider {
    override fun caster(context: Context): Caster =
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS) {
            GoogleCaster(context)
        } else {
            NoCaster()
        }
}
