package com.nuvio.app.connect.receiver

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Airplay
import com.nuvio.app.connect.ConnectPanelCard
import com.nuvio.app.connect.ConnectPanelHeading
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp

@Composable
actual fun NativeReceiverPanel() {
    val native by DesktopAirPlayReceiver.state.collectAsState()
    val connect by ConnectReceiverRuntime.state.collectAsState()
    // Receiving is opt-in and must not compete with an incoming Connect session.
    LaunchedEffect(connect.activeSession?.sessionId) {
        if (connect.activeSession != null) DesktopAirPlayReceiver.stop()
    }
    ConnectPanelCard {
        ConnectPanelHeading("AirPlay receiver", Icons.Rounded.Airplay)
        Text("Mirror an iPhone, iPad or Mac to a separate playback window on this computer.", style = MaterialTheme.typography.bodySmall)
        Text(native.message, style = MaterialTheme.typography.bodySmall)
        native.pin?.let { Text("AirPlay code: $it", style = MaterialTheme.typography.titleLarge) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { DesktopAirPlayReceiver.start() },
                enabled = !native.active && connect.activeSession == null,
            ) { Text("Start AirPlay receiver") }
            if (native.active) {
                OutlinedButton(onClick = { DesktopAirPlayReceiver.stop() }) { Text("Stop AirPlay receiver") }
            }
        }
        Text("Screen mirroring and audio use UxPlay. Direct video casting depends on the sending app; protected video and AirPlay multi-room are not supported.", style = MaterialTheme.typography.bodySmall)
        Text("Chromecast receiving is not available on this desktop. Use RoosterTV Connect to receive playback from RoosterTV devices.", style = MaterialTheme.typography.bodySmall)
    }
}
