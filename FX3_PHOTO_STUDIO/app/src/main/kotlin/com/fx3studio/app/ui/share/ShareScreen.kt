package com.fx3studio.app.ui.share

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.sharing.QrCode
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.LabeledSlider
import com.fx3studio.app.ui.components.PhotoPickerDialog
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.model.Photo
import com.fx3studio.domain.sharing.PhotoShare
import com.fx3studio.imaging.ExportOptions
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@Composable
fun ShareScreen(c: AppContainer, nav: Navigator, initialIds: List<Long>) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by c.photos.observeRecent(500).collectAsStateWithLifecycle(emptyList())
    val settings by c.settings.collectAsStateWithLifecycle()
    val address by c.shareServer.address.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf<List<Photo>>(emptyList()) }
    var picker by remember { mutableStateOf(false) }
    var hours by remember { mutableFloatStateOf(settings.shareLinkHours.toFloat()) }
    var qr by remember { mutableStateOf<Pair<String, Bitmap>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val active: List<PhotoShare> = remember(refresh, qr) { c.shareRegistry.active() }
    LaunchedEffect(initialIds, all.size) { if (chosen.isEmpty() && initialIds.isNotEmpty()) chosen = all.filter { it.id in initialIds } }
    if (picker) PhotoPickerDialog(all, true, chosen.map { it.id }.toSet(), { picker = false }) { chosen = it }
    val label = chosen.firstNotNullOfOrNull { it.customerId }?.let { "FX3 Studio" } ?: "FX3 Studio"

    AdaptivePanes(Modifier.fillMaxSize().padding(24.dp), 420.dp, paneStart = false, main = { mm ->
        Column(mm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenTitle(stringResource(R.string.nav_share))
            SectionCard {
                Button(onClick = { picker = true }) { Text(stringResource(R.string.action_select_photo) + " (${chosen.size})") }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) { chosen.take(8).forEach { PhotoThumb(it, Modifier.width(56.dp)) } }
                LabeledSlider(stringResource(R.string.share_expires), hours, 1f..168f, { hours = it }, format = { "${it.roundToInt()} h" })
            }
            SectionCard(stringResource(R.string.share_local)) {
                Text(stringResource(R.string.share_local_desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(address?.let { stringResource(R.string.share_server_on, it) } ?: stringResource(R.string.share_server_off), modifier = Modifier.padding(vertical = 6.dp))
                if (settings.offlineMode) Text("Offline mode does not block the local Wi-Fi server; it only blocks internet access.", style = MaterialTheme.typography.bodyMedium, color = StudioColors.TextDim)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (c.shareServer.start() == null) { message = ctx.getString(R.string.share_no_wifi); return@Button }
                        val share = c.shareRegistry.create(chosen.map { it.id }, label, (hours.roundToInt() * 3_600_000L), chosen.firstOrNull()?.customerId)
                        val url = c.shareServer.urlFor(share.token)!!
                        qr = url to QrCode.bitmap(url)
                    }, enabled = chosen.isNotEmpty()) { Text(stringResource(R.string.share_create)) }
                    if (address != null) OutlinedButton(onClick = { c.shareServer.stop(); c.shareRegistry.revokeAll(); qr = null; refresh++ }) { Text(stringResource(R.string.share_server_off)) }
                }
            }
            SectionCard(stringResource(R.string.share_remote)) {
                Text(stringResource(R.string.share_remote_desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!c.shareUpload.isConfigured) Text(stringResource(R.string.set_share_server) + " → " + stringResource(R.string.nav_settings), color = StudioColors.Amber)
                Button(onClick = {
                    scope.launch {
                        runCatching {
                            val files = chosen.map { p -> c.exporter.renderToCacheFile(p, c.effectiveParams(p), ExportOptions(settings.exportJpegQuality, true, 4096)) }
                            val url = c.shareUpload.upload(files, label, hours.roundToInt())
                            files.forEach { it.delete() }
                            qr = url to QrCode.bitmap(url)
                        }.onFailure { message = it.message }
                    }
                }, enabled = chosen.isNotEmpty() && c.shareUpload.isConfigured) { Text(stringResource(R.string.share_remote)) }
            }
            SectionCard(stringResource(R.string.share_android)) {
                Button(onClick = {
                    scope.launch {
                        runCatching {
                            val uris = chosen.map { p ->
                                val f = c.exporter.renderToCacheFile(p, c.effectiveParams(p), ExportOptions(settings.exportJpegQuality, settings.stripLocationOnExport))
                                FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            }
                            val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                                type = "image/jpeg"
                                if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            ctx.startActivity(Intent.createChooser(intent, null))
                        }.onFailure { message = it.message }
                    }
                }, enabled = chosen.isNotEmpty()) { Text(stringResource(R.string.share_android)) }
            }
            message?.let { Text(it, color = StudioColors.Amber) }
        } }, pane = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            qr?.let { (url, bmp) ->
                Image(bmp.asImageBitmap(), url, Modifier.size(380.dp).background(Color.White))
                Spacer(Modifier.height(8.dp))
                Text(url, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(16.dp))
            SectionCard(stringResource(R.string.share_active)) {
                if (active.isEmpty()) Text("—")
                active.forEach { s ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${s.photoIds.size} · ${s.token.take(8)}…")
                            Text("→ " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.expiresAt)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { c.shareRegistry.revoke(s.token); if (qr?.first?.contains(s.token) == true) qr = null; refresh++ }) { Text(stringResource(R.string.share_revoke)) }
                    }
                }
            }
        } })
}
