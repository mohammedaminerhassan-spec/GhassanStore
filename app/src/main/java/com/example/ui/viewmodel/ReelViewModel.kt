package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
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
    private val reelRepository: ReelRepositoryInterface
) : AndroidViewModel(application) {

    private val _reels = MutableStateFlow<List<ReelEntity>>(emptyList())
    val reels: StateFlow<List<ReelEntity>> = _reels

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _likedReelIds = MutableStateFlow<Set<String>>(emptySet())
    val likedReelIds: StateFlow<Set<String>> = _likedReelIds

    private val _reelReactions = MutableStateFlow<Map<String, String>>(emptyMap())
    val reelReactions: StateFlow<Map<String, String>> = _reelReactions

    init {
        loadReels()
        loadLikedReels()
        loadReactions()
    }

    // Managed collection: only one reels collector writes to _reels at a time.
    private var reelsJob: Job? = null

    fun loadReels() {
        _isLoading.value = true
        reelsJob?.cancel()
        reelsJob = viewModelScope.launch {
            reelRepository.getAllReels().collect { reelList ->
                _reels.value = reelList
                _isLoading.value = false
            }
        }
    }

    fun loadReelsByMerchant(merchantId: String) {
        _isLoading.value = true
        reelsJob?.cancel()
        reelsJob = viewModelScope.launch {
            reelRepository.getReelsByMerchant(merchantId).collect { reelList ->
                _reels.value = reelList
                _isLoading.value = false
            }
        }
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
        viewModelScope.launch {
            reelRepository.addReelDirectly(productId, videoUri, description)
            loadReels()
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