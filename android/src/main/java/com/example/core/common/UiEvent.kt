package com.example.core.common

sealed interface UiEvent {
    data class Success(val message: String) : UiEvent
    data class Error(val message: String, val cause: Throwable? = null) : UiEvent
    data object NavigateBack : UiEvent
}
