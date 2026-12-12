package org.fossify.messages.services

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Process-local event counts. No polling, disk writes or message data. */
internal data class BackgroundActivityStats(
    val serviceStarts: Long = 0,
    val reusedReceipts: Long = 0,
    val recoveryScans: Long = 0,
    val emptyAlertChecks: Long = 0,
) {
    companion object {
        private val counts = MutableStateFlow(BackgroundActivityStats())
        val current = counts.asStateFlow()

        fun serviceStarted() = counts.update { it.copy(serviceStarts = it.serviceStarts + 1) }

        fun receiptReusedService() = counts.update { it.copy(reusedReceipts = it.reusedReceipts + 1) }

        fun recoveryScanned(hasPendingAlerts: Boolean) = counts.update {
            it.copy(
                recoveryScans = it.recoveryScans + 1,
                emptyAlertChecks = it.emptyAlertChecks + if (hasPendingAlerts) 0 else 1,
            )
        }
    }
}
