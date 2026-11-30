package com.fx3studio.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.fx3studio.app.R
import com.fx3studio.app.ui.components.StatusTone
import com.fx3studio.domain.connection.CameraConnectionState

/** Status label and colour. CONNECTED is shown only for an actually opened PTP session. */
@Composable
fun connectionLabel(s: CameraConnectionState): Pair<String, StatusTone> = when (s) {
    CameraConnectionState.NoDevice -> stringResource(R.string.status_no_device) to StatusTone.IDLE
    is CameraConnectionState.Detected -> stringResource(R.string.status_detected) + " · " + s.device.displayName to StatusTone.WARN
    is CameraConnectionState.AwaitingPermission -> stringResource(R.string.status_awaiting_permission) to StatusTone.BUSY
    is CameraConnectionState.PermissionDenied -> stringResource(R.string.status_permission_denied) to StatusTone.ERROR
    is CameraConnectionState.Connecting -> stringResource(R.string.status_connecting) to StatusTone.BUSY
    is CameraConnectionState.Connected -> stringResource(R.string.status_connected) + " · " + s.camera.model to StatusTone.OK
    is CameraConnectionState.Disconnected -> stringResource(R.string.status_disconnected) + " · " + s.reason to StatusTone.WARN
    is CameraConnectionState.Error -> stringResource(R.string.status_error) to StatusTone.ERROR
}
