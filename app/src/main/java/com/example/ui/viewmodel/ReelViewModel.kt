package com.example.ui.viewmodel
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.data.database.ReelEntity
import com.example.domain.repository.ReelRepositoryInterface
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
    private val savedStateHandle: SavedStateHandle,
    private val reelRepository: ReelRepositoryInterface
) : AndroidViewModel(application) {
    val selectedVideoUri: StateFlow<String?> =
        savedStateHandle.getStateFlow("selected_video_uri", null)
    fun setSelectedVideoUri(uriString: String?) {
        savedStateHandle["selected_video_uri"] = uriString
    }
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
    init {
        loadReels()
    }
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
    fun addReel(productId: String, videoUri: String, description: String) {
        _isLoading.value = true
        viewModelScope.launch {
            try {
                val result = reelRepository.addReel(productId, videoUri, description)
                when (result) {
                    is Result.Success -> loadReels()
                    is Result.Error -> _error.value = userErrorString(result.error)
                    else -> {}
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = userErrorString(e)
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun addReelDirectly(productId: String, videoUri: String, description: String) {
        _isLoading.value = true
        viewModelScope.launch {
            try {
                when (val result = reelRepository.addReelDirectly(productId, videoUri, description)) {
                    is Result.Success -> loadReels()
                    is Result.Error -> _error.value = userErrorString(result.error)
                    else -> {}
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = userErrorString(e)
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun toggleLike(reelId: String, productId: String?) {
        viewModelScope.launch {
            reelRepository.toggleLike(reelId, productId)
        }
    }
    fun isLiked(reelId: String): Boolean = likedReelIds.value.contains(reelId)
    fun setReaction(reelId: String, reaction: String?) {
        viewModelScope.launch {
            reelRepository.setReaction(reelId, reaction)
        }
    }
    fun getReaction(reelId: String): String? = reelReactions.value[reelId]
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
