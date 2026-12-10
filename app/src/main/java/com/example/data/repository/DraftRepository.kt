package com.example.data.repository
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import com.example.ui.state.DraftState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
@Singleton
class DraftRepository @Inject constructor(
    private val secureStorage: SecureStorage
) {
    private val _draftState = MutableStateFlow(loadDraft())
    val draftState: StateFlow<DraftState> = _draftState.asStateFlow()
    private val persistScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private var persistJob: kotlinx.coroutines.Job? = null
    private fun schedulePersist() {
        persistJob?.cancel()
        val snapshot = _draftState.value
        persistJob = persistScope.launch {
            kotlinx.coroutines.delay(400)
            try {
                secureStorage.putString(StorageKeys.DRAFT_TITLE, snapshot.title)
                secureStorage.putString(StorageKeys.DRAFT_PRICE, snapshot.price)
                secureStorage.putString(StorageKeys.DRAFT_VIDEO_URL, snapshot.videoUrl)
                secureStorage.putString(StorageKeys.DRAFT_DESCRIPTION, snapshot.description)
                secureStorage.putInt(StorageKeys.DRAFT_CATEGORY_INDEX, snapshot.categoryIndex)
            } catch (_: Exception) {}
        }
    }
    private fun loadDraft(): DraftState = DraftState(
        title = secureStorage.getString(StorageKeys.DRAFT_TITLE, "") ?: "",
        price = secureStorage.getString(StorageKeys.DRAFT_PRICE, "") ?: "",
        videoUrl = secureStorage.getString(StorageKeys.DRAFT_VIDEO_URL, "") ?: "",
        description = secureStorage.getString(StorageKeys.DRAFT_DESCRIPTION, "") ?: "",
        categoryIndex = secureStorage.getInt(StorageKeys.DRAFT_CATEGORY_INDEX, 0)
    )
    fun updateTitle(value: String) {
        _draftState.update { it.copy(title = value) }
        schedulePersist()
    }
    fun updatePrice(value: String) {
        _draftState.update { it.copy(price = value) }
        schedulePersist()
    }
    fun updateVideoUrl(value: String) {
        _draftState.update { it.copy(videoUrl = value) }
        schedulePersist()
    }
    fun updateDescription(value: String) {
        _draftState.update { it.copy(description = value) }
        schedulePersist()
    }
    fun updateCategoryIndex(value: Int) {
        _draftState.update { it.copy(categoryIndex = value) }
        schedulePersist()
    }
    fun clear() {
        persistJob?.cancel()
        _draftState.value = DraftState()
        secureStorage.remove(StorageKeys.DRAFT_TITLE)
        secureStorage.remove(StorageKeys.DRAFT_PRICE)
        secureStorage.remove(StorageKeys.DRAFT_VIDEO_URL)
        secureStorage.remove(StorageKeys.DRAFT_DESCRIPTION)
        secureStorage.remove(StorageKeys.DRAFT_CATEGORY_INDEX)
    }
    // Suspending flush: cancels the debounced write and persists NOW on IO,
    // so callers that must not lose the draft (app backgrounding, submit)
    // can await completion instead of racing the 400ms debounce + launch.
    // (The previous flush() only launched another async write and returned.)
    suspend fun flush() {
        persistJob?.cancel()
        persistJob = null
        val snapshot = _draftState.value
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                secureStorage.putString(StorageKeys.DRAFT_TITLE, snapshot.title)
                secureStorage.putString(StorageKeys.DRAFT_PRICE, snapshot.price)
                secureStorage.putString(StorageKeys.DRAFT_VIDEO_URL, snapshot.videoUrl)
                secureStorage.putString(StorageKeys.DRAFT_DESCRIPTION, snapshot.description)
                secureStorage.putInt(StorageKeys.DRAFT_CATEGORY_INDEX, snapshot.categoryIndex)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }
}
