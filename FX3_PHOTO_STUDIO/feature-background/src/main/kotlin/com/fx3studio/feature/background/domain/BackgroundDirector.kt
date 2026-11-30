package com.fx3studio.feature.background.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class BackgroundStep { ASK, CHOOSE, PREVIEW, COMPLETED }

sealed interface BackgroundOutcome {
    /** The photographer kept the original background; nothing was written. */
    data object KeptOriginal : BackgroundOutcome
    /** The approved composite was saved as a NEW photo; the original is unchanged. */
    data class Saved(val newPhotoId: Long, val background: BackgroundOption) : BackgroundOutcome
}

data class BackgroundDirectorState(
    val step: BackgroundStep = BackgroundStep.ASK,
    val selected: BackgroundOption? = null,
    val outcome: BackgroundOutcome? = null,
)

/**
 * Workflow state machine of the AI Smart Background Director:
 * ASK ("add a new background?") → NO: keep original | YES: CHOOSE → PREVIEW (real composite) → approve/reject.
 * Background choices are not available before the photographer accepts in the ASK step.
 */
class BackgroundDirector(initial: BackgroundDirectorState = BackgroundDirectorState()) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<BackgroundDirectorState> = _state

    fun accept() { if (_state.value.step == BackgroundStep.ASK) _state.value = BackgroundDirectorState(BackgroundStep.CHOOSE) }

    fun keepOriginal() {
        if (_state.value.step == BackgroundStep.ASK) _state.value = BackgroundDirectorState(BackgroundStep.COMPLETED, null, BackgroundOutcome.KeptOriginal)
    }

    /** Ignored unless the photographer already accepted (prevents showing/using choices before the decision). */
    fun select(option: BackgroundOption): Boolean {
        val s = _state.value
        if (s.step != BackgroundStep.CHOOSE && s.step != BackgroundStep.PREVIEW) return false
        _state.value = BackgroundDirectorState(BackgroundStep.PREVIEW, option)
        return true
    }

    /** Reject the previewed composite and choose again. */
    fun reject() { if (_state.value.step == BackgroundStep.PREVIEW) _state.value = BackgroundDirectorState(BackgroundStep.CHOOSE) }

    /** Called after the approved composite was persisted as a new photo. */
    fun approved(newPhotoId: Long) {
        val s = _state.value
        val sel = s.selected ?: return
        if (s.step == BackgroundStep.PREVIEW) _state.value = BackgroundDirectorState(BackgroundStep.COMPLETED, sel, BackgroundOutcome.Saved(newPhotoId, sel))
    }
}
