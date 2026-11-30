package com.fx3studio.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Dest
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.BigActionButton
import com.fx3studio.app.ui.components.EmptyState
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.components.StatusPill
import com.fx3studio.app.ui.components.StatusTone
import com.fx3studio.app.ui.connectionLabel
import com.fx3studio.camera.uvc.UvcState
import com.fx3studio.domain.connection.CameraConnectionState
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun HomeScreen(c: AppContainer, nav: Navigator) {
    val state by c.sonyUsb.state.collectAsStateWithLifecycle()
    val photoCount by c.photos.observeCount().collectAsStateWithLifecycle(0)
    val customers by c.customers.observeCustomers("").collectAsStateWithLifecycle(emptyList())
    val sessions by c.customers.observeRecentSessions(6).collectAsStateWithLifecycle(emptyList())
    val recent by c.photos.observeRecent(16).collectAsStateWithLifecycle(emptyList())
    val uvc by c.uvc.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        ScreenTitle(stringResource(R.string.home_title))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            SectionCard(stringResource(R.string.home_connection), Modifier.weight(2f)) {
                val (label, tone) = connectionLabel(state)
                StatusPill(label, tone)
                Spacer(Modifier.height(12.dp))
                val caps = (state as? CameraConnectionState.Connected)?.camera?.capabilities
                CapabilityLine(stringResource(R.string.conn_usb_transfer), caps?.imageTransfer == true)
                CapabilityLine(stringResource(R.string.conn_remote), caps?.remoteCapture == true)
                CapabilityLine(stringResource(R.string.conn_uvc), uvc is UvcState.Streaming)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { nav.go(Dest.CAMERA) }) { Text(stringResource(R.string.nav_camera)) }
                    OutlinedButton(onClick = { scope.launch { c.sonyUsb.reconnect() } }) { Text(stringResource(R.string.action_reconnect)) }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SectionCard(stringResource(R.string.home_photos)) { Text("$photoCount", style = MaterialTheme.typography.headlineMedium) }
                SectionCard(stringResource(R.string.home_customers)) { Text("${customers.size}", style = MaterialTheme.typography.headlineMedium) }
            }
        }
        Spacer(Modifier.height(16.dp))
        SectionCard(stringResource(R.string.home_quick)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigActionButton(stringResource(R.string.nav_camera), Icons.Default.Usb, Modifier.weight(1f)) { nav.go(Dest.CAMERA) }
                BigActionButton(stringResource(R.string.nav_live), Icons.Default.Videocam, Modifier.weight(1f)) { nav.go(Dest.LIVE) }
                BigActionButton(stringResource(R.string.cust_new), Icons.Default.PersonAdd, Modifier.weight(1f)) { nav.go(Dest.CUSTOMERS) }
                BigActionButton(stringResource(R.string.nav_gallery), Icons.Default.Collections, Modifier.weight(1f)) { nav.go(Dest.GALLERY) }
                BigActionButton(stringResource(R.string.nav_ai), Icons.Default.AutoAwesome, Modifier.weight(1f)) { nav.go(Dest.AI) }
                BigActionButton(stringResource(R.string.nav_print), Icons.Default.Print, Modifier.weight(1f)) { nav.go(Dest.PRINT) }
                BigActionButton(stringResource(R.string.nav_share), Icons.Default.QrCode2, Modifier.weight(1f)) { nav.go(Dest.SHARE) }
                BigActionButton(stringResource(R.string.nav_lighting), Icons.Default.Lightbulb, Modifier.weight(1f)) { nav.go(Dest.LIGHTING) }
            }
        }
        Spacer(Modifier.height(16.dp))
        SectionCard(stringResource(R.string.home_recent_sessions)) {
            if (sessions.isEmpty()) Text(stringResource(R.string.home_no_sessions), color = MaterialTheme.colorScheme.onSurfaceVariant)
            sessions.forEach { (s, cust) ->
                Row(Modifier.fillMaxWidth().clickable { nav.customer(cust.id) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(cust.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(s.title, modifier = Modifier.weight(1f))
                    Text(DateFormat.getDateInstance().format(Date(s.date)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        SectionCard(stringResource(R.string.home_recent_photos)) {
            if (recent.isEmpty()) EmptyState(stringResource(R.string.no_photos))
            else LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(recent, key = { it.id }) { p -> PhotoThumb(p, Modifier.width(150.dp), onClick = { nav.editor(p.id) }) }
            }
        }
    }
}

@Composable
private fun CapabilityLine(label: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        StatusPill(stringResource(if (ok) R.string.conn_available else R.string.conn_unavailable), if (ok) StatusTone.OK else StatusTone.IDLE)
    }
}
