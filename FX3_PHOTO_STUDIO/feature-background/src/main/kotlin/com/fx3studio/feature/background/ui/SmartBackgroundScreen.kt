package com.fx3studio.feature.background.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.feature.background.R
import com.fx3studio.feature.background.data.BackgroundRepository
import com.fx3studio.feature.background.domain.BackgroundAiAdvisor
import com.fx3studio.feature.background.domain.BackgroundDirector
import com.fx3studio.feature.background.domain.BackgroundOption
import com.fx3studio.feature.background.domain.BackgroundOutcome
import com.fx3studio.feature.background.domain.BackgroundStep
import com.fx3studio.feature.background.processing.BackgroundComposer

/**
 * AI SMART BACKGROUND DIRECTOR.
 * Step 1 asks whether to add a new background; choices are shown only after "Yes".
 * The approved composite is saved through [onSaveComposite] as a NEW photo; the original is never overwritten.
 */
@Composable
fun SmartBackgroundDirector(
    photoPath: String,
    repository: BackgroundRepository,
    composer: BackgroundComposer,
    advisor: BackgroundAiAdvisor?,
    preselectedBackgroundId: String? = null,
    director: BackgroundDirector = remember { BackgroundDirector() },
    onKeepOriginal: () -> Unit,
    onSaveComposite: suspend (Bitmap, BackgroundOption) -> Long,
    onOpenEditor: (Long) -> Unit,
) {
    val state by director.state.collectAsStateWithLifecycle()
    LaunchedEffect(preselectedBackgroundId) {
        // A Director recommendation can preselect a background, but only after the photographer said "Yes".
        if (preselectedBackgroundId != null && state.step == BackgroundStep.CHOOSE) repository.find(preselectedBackgroundId)?.let { director.select(it) }
    }
    when (state.step) {
        BackgroundStep.ASK -> AskStep(onYes = {
            director.accept()
            preselectedBackgroundId?.let { id -> repository.find(id)?.let { director.select(it) } }
        }, onNo = { director.keepOriginal(); onKeepOriginal() })
        BackgroundStep.CHOOSE -> BackgroundSelectionScreen(photoPath, repository, advisor, onSelect = { director.select(it) })
        BackgroundStep.PREVIEW -> BackgroundPreviewScreen(
            photoPath, state.selected!!, composer,
            onReject = { director.reject() },
            onApprove = { bmp -> val id = onSaveComposite(bmp, state.selected!!); director.approved(id) },
        )
        BackgroundStep.COMPLETED -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when (val o = state.outcome) {
                is BackgroundOutcome.Saved -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.bg_saved), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("bg_saved"))
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { onOpenEditor(o.newPhotoId) }) { Text(stringResource(R.string.bg_open_editor)) }
                }
                else -> Text(stringResource(R.string.bg_kept), style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("bg_kept"))
            }
        }
    }
}

@Composable
private fun AskStep(onYes: () -> Unit, onNo: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Card(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(stringResource(R.string.bg_ask_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                Spacer(Modifier.height(6.dp))
                Button(onClick = onYes, modifier = Modifier.fillMaxWidth().testTag("bg_yes")) { Text(stringResource(R.string.bg_ask_yes)) }
                OutlinedButton(onClick = onNo, modifier = Modifier.fillMaxWidth().testTag("bg_no")) { Text(stringResource(R.string.bg_ask_no)) }
            }
        }
    }
}
