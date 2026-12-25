package com.ghassanstore.app.ui.viewmodel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
data class ReelUploadState(
    val reelId: String,
    val progress: Float,
    val isDone: Boolean = false,
    val hasFailed: Boolean = false
)
class ShopReelUploadTracker(
    private val scope: CoroutineScope
) {
    private val _reelUploadState = MutableStateFlow<ReelUploadState?>(null)
    val reelUploadState: StateFlow<ReelUploadState?> = _reelUploadState.asStateFlow()
    private var dismissJob: kotlinx.coroutines.Job? = null
    fun startReelUpload(reelId: String) {
        dismissJob?.cancel()
        dismissJob = null
        _reelUploadState.value = ReelUploadState(reelId = reelId, progress = 0.1f)
    }
    fun updateReelUploadProgress(reelId: String, progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        _reelUploadState.update { current ->
            val s = current
            if (s == null || s.reelId != reelId || s.isDone || s.hasFailed) s
            else s.copy(progress = p)
        }
    }
    fun finishReelUpload() {
        dismissJob?.cancel()
        _reelUploadState.update { it?.copy(progress = 1f, isDone = true) }
        dismissJob = scope.launch {
            kotlinx.coroutines.delay(2000)
            _reelUploadState.update { if (it?.isDone == true) null else it }
        }
    }
    fun failReelUpload() {
        dismissJob?.cancel()
        _reelUploadState.update { it?.copy(hasFailed = true) }
        dismissJob = scope.launch {
            kotlinx.coroutines.delay(3000)
            _reelUploadState.update { if (it?.hasFailed == true) null else it }
        }
    }
}
