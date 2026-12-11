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
import com.example.ui.state.userErrorString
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
    private var fetchJob: kotlinx.coroutines.Job? = null
    init {
        // The drawer badge observes `notifications`, but no screen called the
        // public fetch path, so it stayed at zero. Load once at creation;
        // fetchNotifications() remains public for explicit UI refreshes.
        fetchNotifications()
    }
    fun fetchNotifications() {
        // Single-flight: a refresh cancels the previous fetch instead of
        // racing two writers into _notifications/_unreadCount.
        fetchJob?.cancel()
        _isLoading.value = true
        _error.value = null
        fetchJob = viewModelScope.launch {
            try {
                when (val result = notificationRepository.getNotifications()) {
                    is Result.Success -> {
                        _notifications.value = result.data
                        _unreadCount.value = result.data.count { !it.isRead }
                    }
                    is Result.Error -> _error.value = userErrorString(result.error, "تعذر تحميل الإشعارات")
                    else -> {}
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _error.value = "تعذر تحميل الإشعارات"
            } finally {
                _isLoading.value = false
            }
        }
    }
    fun markAsRead(notificationId: String) {
        viewModelScope.launch {
            operationMutex.withLock {
                try {
                    when (val result = notificationRepository.markAsRead(notificationId)) {
                        is Result.Success -> {
                            val updated = _notifications.value.map {
                                if (it.id == notificationId) it.copy(isRead = true) else it
                            }
                            _notifications.value = updated
                            _unreadCount.value = updated.count { !it.isRead }
                        }
                        is Result.Error -> _error.value = userErrorString(result.error, "تعذر تحديث الإشعار")
                        else -> {}
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _error.value = "تعذر تحديث الإشعار"
                }
            }
        }
    }
    fun markAllAsRead() {
        viewModelScope.launch {
            operationMutex.withLock {
                try {
                    when (val result = notificationRepository.markAllAsRead()) {
                        is Result.Success -> {
                            val updated = _notifications.value.map { it.copy(isRead = true) }
                            _notifications.value = updated
                            _unreadCount.value = 0
                        }
                        is Result.Error -> _error.value = userErrorString(result.error, "تعذر تحديد الإشعارات كمقروءة")
                        else -> {}
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _error.value = "تعذر تحديد الإشعارات كمقروءة"
                }
            }
        }
    }
    fun deleteNotification(notificationId: String, onResult: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch {
            // Same mutex as read/delete-all: serialized list mutations, no
            // lost updates against a concurrent mark-read.
            operationMutex.withLock {
                try {
                    when (val result = notificationRepository.deleteNotification(notificationId)) {
                        is Result.Success -> {
                            _notifications.value = _notifications.value.filter { it.id != notificationId }
                            _unreadCount.value = _notifications.value.count { !it.isRead }
                            onResult?.invoke(true)
                        }
                        is Result.Error -> {
                            _error.value = userErrorString(result.error, "تعذر حذف الإشعار")
                            onResult?.invoke(false)
                        }
                        else -> onResult?.invoke(false)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _error.value = "تعذر حذف الإشعار"
                    onResult?.invoke(false)
                }
            }
        }
    }
    fun clearError() { _error.value = null }
}
