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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class ReelViewModel @Inject constructor(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
    private val reelRepository: ReelRepositoryInterface
) : AndroidViewModel(application) {

    // P1 rotation survival: selected video URI as string in SavedStateHandle.
    val selectedVideoUri: StateFlow<String?> =
        savedStateHandle.getStateFlow("selected_video_uri", null)
    fun setSelectedVideoUri(uriString: String?) {
        savedStateHandle["selected_video_uri"] = uriString
    }

    private val _reels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val reels: StateFlow<List<ReelEntity>> = _reels

    // Root-cause fix: merchant-filtered loads used to overwrite the same
    // backing list as the global feed (opening a merchant profile swapped
    // Explore's list). Separate states; each loader owns exactly one.
    private val _merchantReels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val merchantReels: StateFlow<List<ReelEntity>> = _merchantReels

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _likedReelIds = MutableStateFlow<Set<String>>(emptySet())
    val likedReelIds: StateFlow<Set<String>> = _likedReelIds

    private val _reelReactions = MutableStateFlow<Map<String, String>>(emptyMap())
    val reelReactions: StateFlow<Map<String, String>> = _reelReactions

    private var reelsJob: Job? = null
    private var merchantReelsJob: Job? = null

    init {
        loadReels()
        loadLikedReels()
        loadReactions()
    }

    fun loadReels() {
        reelsJob?.cancel()
        _isLoading.value = true
        reelsJob = viewModelScope.launch {
            reelRepository.getAllReels().collect { reelList ->
                _reels.value = reelList
                _isLoading.value = false
            }
        }
    }

    fun loadReelsByMerchant(merchantId: String) {
        merchantReelsJob?.cancel()
        _isLoading.value = true
        merchantReelsJob = viewModelScope.launch {
            reelRepository.getReelsByMerchant(merchantId).collect { reelList ->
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
            val result = reelRepository.addReel(productId, videoUri, description)
            _isLoading.value = false
            when (result) {
                is Result.Success -> loadReels()
                is Result.Error -> _error.value = result.error.message
                else -> {}
            }
        }
    }

    fun addReelDirectly(productId: String, videoUri: String, description: String) {
        _isLoading.value = true
        viewModelScope.launch {
            // Root-cause fix: failures were swallowed (always reloaded as if
            // publishing succeeded). Surface them like addReel does.
            when (val result = reelRepository.addReelDirectly(productId, videoUri, description)) {
                is Result.Success -> loadReels()
                is Result.Error -> {
                    _isLoading.value = false
                    _error.value = result.error.message
                }
                else -> { _isLoading.value = false }
            }
        }
    }

    fun toggleLike(reelId: String, productId: String?) {
        viewModelScope.launch {
            reelRepository.toggleLike(reelId, productId)
        }
    }

    fun isLiked(reelId: String): Boolean = _likedReelIds.value.contains(reelId)

    fun setReaction(reelId: String, reaction: String?) {
        viewModelScope.launch {
            reelRepository.setReaction(reelId, reaction)
        }
    }

    fun getReaction(reelId: String): String? = _reelReactions.value[reelId]

    private fun loadLikedReels() {
        viewModelScope.launch {
            reelRepository.getLikedReelIds().collect {
                _likedReelIds.value = it
            }
        }
    }

    private fun loadReactions() {
        viewModelScope.launch {
            reelRepository.getReelReactions().collect {
                _reelReactions.value = it
            }
        }
    }

    fun clearError() { _error.value = null }

    fun softDeleteReel(reelId: String) {
        viewModelScope.launch {
            reelRepository.softDeleteReel(reelId)
            loadReels()
        }
    }
}