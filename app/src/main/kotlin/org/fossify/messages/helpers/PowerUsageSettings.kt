package org.fossify.messages.helpers

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Opens an OS-owned screen without reading battery statistics or changing power settings. */
internal object PowerUsageSettings {
    enum class Destination { BATTERY_USAGE, APP_DETAILS, SYSTEM_SETTINGS, UNAVAILABLE }

    fun open(context: Context): Destination {
        val candidates = listOf(
            Destination.BATTERY_USAGE to Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
            Destination.APP_DETAILS to Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ),
            Destination.SYSTEM_SETTINGS to Intent(Settings.ACTION_SETTINGS),
        )
        for ((destination, intent) in candidates) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return destination
            } catch (_: ActivityNotFoundException) {
                // OEM may omit this screen; continue to the next read-only destination.
            } catch (_: SecurityException) {
                // OEM may restrict this screen; do not attempt to bypass the restriction.
            }
        }
        return Destination.UNAVAILABLE
    }
}
