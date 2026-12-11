package com.example.data.repository
import com.example.core.security.SecureStorage
import com.example.core.security.StorageKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Product-editor draft persisted by [DraftRepository] (was in the deleted ui/state/ShopUiState.kt). */
data class DraftState(
    val title: String = "",
    val price: String = "",
    val videoUrl: String = "",
    val description: String = "",
    val categoryIndex: Int = 0
)

@Singleton
class DraftRepository @Inject constructor(
    private val secureStorage: SecureStorage
) {
    // G-34: NO secure-storage IO in the constructor (singletons are first
    // touched on the main thread). The persisted draft loads async on IO.
    private val _draftState = MutableStateFlow(DraftState())
    val draftState: StateFlow<DraftState> = _draftState.asStateFlow()
    private val persistScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private val persistLock = Any()
    // G-36: writers capture the generation; clear() bumps it under the same
    // lock, so an in-flight debounced write can never resurrect a cleared draft.
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var persistJob: kotlinx.coroutines.Job? = null
    @Volatile private var loaded = false

    init {
        persistScope.launch {
            val restored = loadDraft()
            synchronized(persistLock) {
                // Don't clobber edit made before the load landed.
                if (_draftState.value == DraftState()) _draftState.value = restored
                loaded = true
            }
        }
    }

    private fun writeSnapshot(snapshot: DraftState) {
        secureStorage.putString(StorageKeys.DRAFT_TITLE, snapshot.title)
        secureStorage.putString(StorageKeys.DRAFT_PRICE, snapshot.price)
        secureStorage.putString(StorageKeys.DRAFT_VIDEO_URL, snapshot.videoUrl)
        secureStorage.putString(StorageKeys.DRAFT_DESCRIPTION, snapshot.description)
        secureStorage.putInt(StorageKeys.DRAFT_CATEGORY_INDEX, snapshot.categoryIndex)
    }

    private fun schedulePersist() {
        persistJob?.cancel()
        val snapshot = _draftState.value
        val gen = generation.get()
        persistJob = persistScope.launch {
            kotlinx.coroutines.delay(400)
            try {
                synchronized(persistLock) {
                    if (generation.get() == gen) writeSnapshot(snapshot)
                }
            } catch (_: Exception) {}
        }
    }
    private fun loadDraft(): DraftState = runCatching {
        DraftState(
            title = secureStorage.getString(StorageKeys.DRAFT_TITLE, "") ?: "",
            price = secureStorage.getString(StorageKeys.DRAFT_PRICE, "") ?: "",
            videoUrl = secureStorage.getString(StorageKeys.DRAFT_VIDEO_URL, "") ?: "",
            description = secureStorage.getString(StorageKeys.DRAFT_DESCRIPTION, "") ?: "",
            categoryIndex = secureStorage.getInt(StorageKeys.DRAFT_CATEGORY_INDEX, 0)
        )
    }.getOrDefault(DraftState())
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
        generation.incrementAndGet()
        persistJob?.cancel()
        persistJob = null
        _draftState.value = DraftState()
        // Locked against schedulePersist/flush writes (G-36).
        try {
            synchronized(persistLock) {
                secureStorage.remove(StorageKeys.DRAFT_TITLE)
                secureStorage.remove(StorageKeys.DRAFT_PRICE)
                secureStorage.remove(StorageKeys.DRAFT_VIDEO_URL)
                secureStorage.remove(StorageKeys.DRAFT_DESCRIPTION)
                secureStorage.remove(StorageKeys.DRAFT_CATEGORY_INDEX)
            }
        } catch (_: Exception) {}
    }
    // Suspending flush: cancels the debounced write and persists NOW on IO,
    // so callers that must not lose the draft (app backgrounding, submit)
    // can await completion instead of racing the 400ms debounce + launch.
    suspend fun flush() {
        persistJob?.cancel()
        persistJob = null
        val snapshot = _draftState.value
        val gen = generation.get()
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                synchronized(persistLock) {
                    if (generation.get() == gen) writeSnapshot(snapshot)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }
}
