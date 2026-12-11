package com.example.ui.viewmodel
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.data.database.ReelEntity
import com.example.data.repository.ShopRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.example.ui.state.userErrorString
@HiltViewModel
class ReelViewModel @Inject constructor(
    application: Application,
    // ReelRepositoryInterface deleted by F: delegations live on the concrete
    // ShopRepository (ReelStore/SocialStore).
    private val reelRepository: ShopRepository
) : AndroidViewModel(application) {
    // selectedVideoUri/setSelectedVideoUri deleted: grep-zero readers
    // (ReelEditorScreen keeps its own local selection state).
    private val _reels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val reels: StateFlow<List<ReelEntity>> = _reels.asStateFlow()
    private val _merchantReels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val merchantReels: StateFlow<List<ReelEntity>> = _merchantReels.asStateFlow()
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    val likedReelIds: StateFlow<Set<String>> = reelRepository.getLikedReelIds()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())
    val reelReactions: StateFlow<Map<String, String>> = reelRepository.getReelReactions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    private var reelsJob: Job? = null
    private var merchantReelsJob: Job? = null
    // Lazy: no init load. Creating this VM (e.g. as a screen-scoped default)
    // must not start a Room collect; screens that display reels call
    // loadReels() (internal refreshers below still do).
    fun loadReels() {
        reelsJob?.cancel()
        _isLoading.value = true
        reelsJob = viewModelScope.launch {
            reelRepository.getRecentVisibleReels(limit = 300)
                .catch { e ->
                    // A Room/IO failure must not crash the app.
                    _error.value = userErrorString(e)
                    _isLoading.value = false
                }
                .collect { reelList ->
                    _reels.value = reelList
                    _isLoading.value = false
                }
        }
    }
    fun loadReelsByMerchant(merchantId: String) {
        merchantReelsJob?.cancel()
        _isLoading.value = true
        _merchantReels.value = emptyList()
        merchantReelsJob = viewModelScope.launch {
            reelRepository.getRecentOwnerReelsByMerchant(merchantId, limit = 100)
                .catch { e ->
                    _error.value = userErrorString(e)
                    _isLoading.value = false
                }
                .collect { reelList ->
                    _merchantReels.value = reelList
                    _isLoading.value = false
                }
        }
    }
    fun clearMerchantReels() {
        merchantReelsJob?.cancel()
        _merchantReels.value = emptyList()
    }
    override fun onCleared() {
        super.onCleared()
        reelsJob?.cancel()
        merchantReelsJob?.cancel()
    }
    // addReel/addReelDirectly/isLiked/setReaction/getReaction deleted:
    // grep-zero callers in ui (publishing goes through ShopViewModel +
    // ReelUploadWorker; reactions/likes read the flows directly).
    fun toggleLike(reelId: String, productId: String?) {
        viewModelScope.launch {
            reelRepository.toggleReelLike(reelId, productId)
        }
    }
    fun clearError() { _error.value = null }
    fun softDeleteReel(reelId: String, onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            val ok = try {
                reelRepository.softDeleteReel(reelId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (ok) loadReels() else _error.value = "تعذر حذف الريل — تحقق من الاتصال"
            onResult?.invoke(ok)
        }
    }
    fun updateReelDescription(reelId: String, newDescription: String, onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            val updated = try {
                reelRepository.updateReelDescription(reelId, newDescription)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (updated) {
                loadReels()
            } else {
                _error.value = "تعذر تحديث وصف الريل. قد يحتاج المحتوى إلى مراجعة أو أن الاتصال غير متاح."
            }
            onResult?.invoke(updated)
        }
    }
    fun retryReelUpload(reelId: String) {
        viewModelScope.launch {
            reelRepository.retryReelUpload(reelId)
        }
    }
}
