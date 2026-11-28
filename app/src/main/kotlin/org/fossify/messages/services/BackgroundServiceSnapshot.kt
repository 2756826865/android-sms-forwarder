package org.fossify.messages.services

internal data class BackgroundServiceSnapshot(
    val smsGuard: Boolean,
    val runnableSources: Int,
    val text: String,
    val localAuxServicesActive: Boolean = false,
) {
    val required: Boolean
        get() = smsGuard || runnableSources > 0 || localAuxServicesActive
}
