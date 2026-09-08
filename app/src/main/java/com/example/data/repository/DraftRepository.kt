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

/**
 * Single source for AddProduct/Reel draft persistence.
 * Previously ShopViewModel and ProductViewModel each kept separate draft fields
 * with same SecureStorage keys but different in-memory StateFlows → confusion.
 */
@Singleton
class DraftRepository @Inject constructor(
    private val secureStorage: SecureStorage
) {
    private val _draftState = MutableStateFlow(loadDraft())
    val draftState: StateFlow<DraftState> = _draftState.asStateFlow()

    // Debounced persistence: EncryptedSharedPreferences costs ~ms per write —
    // writing on every keystroke janks typing. Update memory immediately,
    // flush to disk 400ms after the last edit.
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

    // Additional ProductViewModel draft fields not in DraftState — persisted via same keys where applicable
    // We expose them as flows as well if needed, but keep DraftState as primary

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

    /** Flush pending debounced writes (call on publish/navigation). */
    fun flush() {
        // P4 FIX: لا تحجب خيط المنادي (~5 كتابات مشفرة ≈ إطار ضائع) — اكتب على
        // persistScope. آمن مع clear(): الإلغاء أولاً ثم المسح مرتب، فلا إحياء.
        persistJob?.cancel()
        val snapshot = _draftState.value
        persistJob = persistScope.launch {
            try {
                secureStorage.putString(StorageKeys.DRAFT_TITLE, snapshot.title)
                secureStorage.putString(StorageKeys.DRAFT_PRICE, snapshot.price)
                secureStorage.putString(StorageKeys.DRAFT_VIDEO_URL, snapshot.videoUrl)
                secureStorage.putString(StorageKeys.DRAFT_DESCRIPTION, snapshot.description)
                secureStorage.putInt(StorageKeys.DRAFT_CATEGORY_INDEX, snapshot.categoryIndex)
            } catch (_: Exception) {}
        }
    }
}
