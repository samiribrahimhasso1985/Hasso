package com.fx3studio.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fx3studio.app.R
import com.fx3studio.app.ui.theme.StudioColors
import com.fx3studio.domain.model.Photo
import java.io.File
import kotlin.math.roundToInt

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier, actions: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
fun SectionCard(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 12.dp))
            content()
        }
    }
}

enum class StatusTone { OK, BUSY, WARN, ERROR, IDLE }

@Composable
fun StatusPill(text: String, tone: StatusTone, modifier: Modifier = Modifier) {
    val c = when (tone) {
        StatusTone.OK -> StudioColors.Green; StatusTone.BUSY -> StudioColors.Blue; StatusTone.WARN -> StudioColors.Amber
        StatusTone.ERROR -> StudioColors.Red; StatusTone.IDLE -> StudioColors.TextDim
    }
    Row(
        modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.15f)).border(BorderStroke(1.dp, c.copy(alpha = 0.5f)), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = c)
    }
}

@Composable
fun LabeledSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit,
    onFinished: () -> Unit = {}, format: (Float) -> String = { v -> ((v * 100).roundToInt()).toString() }, enabled: Boolean = true,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(format(value), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, onValueChangeFinished = onFinished, enabled = enabled)
    }
}

@Composable
fun PhotoThumb(
    photo: Photo, modifier: Modifier = Modifier, selected: Boolean = false, badge: String? = null,
    onClick: () -> Unit = {}, onLongClick: (() -> Unit)? = null,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val path = photo.editedPath?.takeIf { File(it).exists() } ?: photo.workingPath ?: photo.displayPath
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(StudioColors.Panel)
            .then(if (selected) Modifier.border(3.dp, StudioColors.Blue, RoundedCornerShape(10.dp)) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(ctx).data(File(path)).size(400).crossfade(true).build(),
            contentDescription = photo.fileName, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        if (photo.favorite) Icon(Icons.Default.Favorite, null, tint = StudioColors.Red, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp))
        if (selected) Icon(Icons.Default.CheckCircle, null, tint = StudioColors.Blue, modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp))
        val tags = listOfNotNull(if (photo.isRaw) "RAW" else null, badge)
        if (tags.isNotEmpty()) {
            Text(
                tags.joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xAA000000)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
fun ConfirmDialog(title: String, body: String, onConfirm: () -> Unit, onDismiss: () -> Unit, confirmText: String = stringResource(R.string.action_confirm)) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(body) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirmText, color = StudioColors.Red) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Grid photo picker dialog used by the editor, AI studio, print and sharing screens. */
@Composable
fun PhotoPickerDialog(photos: List<Photo>, multi: Boolean, initial: Set<Long> = emptySet(), onDismiss: () -> Unit, onPicked: (List<Photo>) -> Unit) {
    var chosen by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_select_photo)) },
        text = {
            if (photos.isEmpty()) EmptyState(stringResource(R.string.no_photos))
            else LazyVerticalGrid(GridCells.Adaptive(120.dp), Modifier.height(480.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(photos, key = { it.id }) { p ->
                    PhotoThumb(p, selected = p.id in chosen, onClick = {
                        if (multi) chosen = if (p.id in chosen) chosen - p.id else chosen + p.id
                        else { onPicked(listOf(p)); onDismiss() }
                    })
                }
            }
        },
        confirmButton = {
            if (multi) TextButton(onClick = { onPicked(photos.filter { it.id in chosen }); onDismiss() }) { Text(stringResource(R.string.action_apply) + " (${chosen.size})") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
fun ChipRow(options: List<Pair<String, Boolean>>, onClick: (Int) -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.foundation.lazy.LazyRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(options.size) { i ->
            val (label, sel) = options[i]
            androidx.compose.material3.FilterChip(selected = sel, onClick = { onClick(i) }, label = { Text(label, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

@Composable
fun BigActionButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(StudioColors.PanelHigh).clickable(onClick = onClick).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = StudioColors.Blue, modifier = Modifier.size(32.dp))
        Spacer(Modifier.height(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 2)
    }
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.0f KB".format(b / 1024.0)
    else -> "$b B"
}

/**
 * Tablet-landscape: side pane next to the main content. Portrait / narrow: main content on top (half height)
 * with the pane below, so controls never squeeze the image area.
 */
@Composable
fun AdaptivePanes(
    modifier: Modifier,
    paneWidth: androidx.compose.ui.unit.Dp,
    paneStart: Boolean,
    pane: @Composable (Modifier) -> Unit,
    main: @Composable (Modifier) -> Unit,
) {
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        if (maxWidth >= paneWidth * 2.3f) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (paneStart) pane(Modifier.width(paneWidth).fillMaxHeight())
                main(Modifier.weight(1f).fillMaxHeight())
                if (!paneStart) pane(Modifier.width(paneWidth).fillMaxHeight())
            }
        } else {
            val mainHeight = maxHeight * 0.5f
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                main(Modifier.fillMaxWidth().height(mainHeight))
                pane(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}
