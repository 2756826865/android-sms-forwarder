package org.fossify.messages.ui.compose.diagnostics

import androidx.compose.runtime.Composable

@Composable
internal fun MaterialSettingsHome(
    onOpen: (String) -> Unit,
    onOverlayChanged: (Boolean) -> Unit = {},
) {
    SchemeASettingsHome(onOpen = onOpen, onOverlayChanged = onOverlayChanged)
}
