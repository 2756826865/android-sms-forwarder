package org.fossify.messages.helpers

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PowerUsageSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun opensSystemBatteryUsageWithoutExtras() {
        val launcher = RecordingLauncher(context)
        assertEquals(PowerUsageSettings.Destination.BATTERY_USAGE, PowerUsageSettings.open(launcher))
        val intent = launcher.attempted.single()
        assertEquals(Intent.ACTION_POWER_USAGE_SUMMARY, intent.action)
        assertEquals(null, intent.extras)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun missingBatteryScreenFallsBackToOwnAppDetails() {
        val launcher = RecordingLauncher(context, missing = setOf(Intent.ACTION_POWER_USAGE_SUMMARY))
        assertEquals(PowerUsageSettings.Destination.APP_DETAILS, PowerUsageSettings.open(launcher))
        assertEquals("package:${context.packageName}", launcher.attempted.last().dataString)
    }

    @Test
    fun restrictedDetailsFallBackToSettingsWithoutChangingAnyOptions() {
        val launcher = RecordingLauncher(
            context,
            missing = setOf(Intent.ACTION_POWER_USAGE_SUMMARY),
            restricted = setOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
        )
        assertEquals(PowerUsageSettings.Destination.SYSTEM_SETTINGS, PowerUsageSettings.open(launcher))
        assertEquals(Settings.ACTION_SETTINGS, launcher.attempted.last().action)
    }

    @Test
    fun noMatchingSettingsActivityIsHandled() {
        val launcher = RecordingLauncher(context, missing = setOf(
            Intent.ACTION_POWER_USAGE_SUMMARY, Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Settings.ACTION_SETTINGS,
        ))
        assertEquals(PowerUsageSettings.Destination.UNAVAILABLE, PowerUsageSettings.open(launcher))
        assertEquals(3, launcher.attempted.size)
    }

    private class RecordingLauncher(
        context: Context,
        private val missing: Set<String> = emptySet(),
        private val restricted: Set<String> = emptySet(),
    ) : ContextWrapper(context) {
        val attempted = mutableListOf<Intent>()

        override fun startActivity(intent: Intent) {
            attempted += intent
            val action = requireNotNull(intent.action)
            if (action in missing) throw ActivityNotFoundException()
            if (action in restricted) throw SecurityException()
        }
    }
}
