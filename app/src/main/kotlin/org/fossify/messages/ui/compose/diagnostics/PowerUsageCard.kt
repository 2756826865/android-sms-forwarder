package org.fossify.messages.ui.compose.diagnostics

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.fossify.messages.R
import org.fossify.messages.helpers.PowerUsageSettings
import org.fossify.messages.services.BackgroundActivityStats

@Composable
internal fun PowerUsageCard() {
    val context = LocalContext.current
    val stats by BackgroundActivityStats.current.collectAsState()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.gateway_power_usage_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.gateway_power_usage_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(
                    R.string.gateway_background_activity,
                    stats.serviceStarts, stats.reusedReceipts, stats.recoveryScans, stats.emptyAlertChecks,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = {
                val message = when (PowerUsageSettings.open(context)) {
                    PowerUsageSettings.Destination.BATTERY_USAGE -> null
                    PowerUsageSettings.Destination.APP_DETAILS -> R.string.gateway_power_usage_app_details
                    PowerUsageSettings.Destination.SYSTEM_SETTINGS,
                    PowerUsageSettings.Destination.UNAVAILABLE -> R.string.gateway_power_usage_manual
                }
                if (message != null) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }) {
                Text(stringResource(R.string.gateway_power_usage_open))
            }
        }
    }
}
