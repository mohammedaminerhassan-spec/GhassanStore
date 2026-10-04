package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.domain.Result
import com.example.domain.repository.NotificationRepositoryInterface
import com.example.data.ai.dto.NotificationDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import dagger.hilt.android.lifecycle.HiltViewModel

@HiltViewModel
class NotificationViewModel @Inject constructor(
    private val notificationRepository: NotificationRepositoryInterface
) : ViewModel() {

    private val _notifications = MutableStateFlow<List<NotificationDto>>(emptyList())
    val notifications: StateFlow<List<NotificationDto>> = _notifications.asStateFlow()

    private val _unreadCount = MutableStateFlow(0)
    val unreadCount: StateFlow<Int> = _unreadCount.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val operationMutex = Mutex()

    fun fetchNotifications() {
        _isLoading.value = true
        viewModelScope.launch {
            val result = notificationRepository.getNotifications()
            _isLoading.value = false
            when (result) {
                is Result.Success -> {
                    _notifications.value = result.data
                    _unreadCount.value = result.data.count { !it.isRead }
                }
                is Result.Error -> _error.value = result.error.message
                else -> {}
            }
        }
    }

    fun markAsRead(notificationId: String) {
        viewModelScope.launch {
            operationMutex.withLock {
                val result = notificationRepository.markAsRead(notificationId)
                if (result is Result.Success) {
                    val updated = _notifications.value.map {
                        if (it.id == notificationId) it.copy(isRead = true) else it
                    }
                    _notifications.value = updated
                    _unreadCount.value = updated.count { !it.isRead }
                }
            }
        }
    }

    fun markAllAsRead() {
        viewModelScope.launch {
            operationMutex.withLock {
                val result = notificationRepository.markAllAsRead()
                if (result is Result.Success) {
                    val updated = _notifications.value.map { it.copy(isRead = true) }
                    _notifications.value = updated
                    _unreadCount.value = 0
                }
            }
        }
    }

    fun deleteNotification(notificationId: String) {
        viewModelScope.launch {
            val result = notificationRepository.deleteNotification(notificationId)
            if (result is Result.Success) {
                _notifications.value = _notifications.value.filter { it.id != notificationId }
                _unreadCount.value = _notifications.value.count { !it.isRead }
            }
        }
    }

    fun clearError() { _error.value = null }
}
