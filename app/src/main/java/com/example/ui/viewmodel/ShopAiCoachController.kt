package com.example.ui.viewmodel
import com.example.core.domain.AppError
import com.example.core.domain.Result
import com.example.core.localization.AppLanguage
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.example.ui.state.userErrorString
class ShopAiCoachController(
    private val scope: CoroutineScope,
    private val getSalesCoachResponse: GetSalesCoachResponseUseCase,
    // Language is resolved from SecureStorage at call time: the previous
    // ShopViewModel-owned StateFlow was only written at init, so coach
    // prompts stayed in the old language after a settings switch (P1-27).
    private val secureStorage: com.example.core.security.SecureStorage
) {
    private fun currentLanguageName(): String {
        val code = secureStorage.getString(com.example.core.security.StorageKeys.LANG_CODE, AppLanguage.ARABIC.code)
        return (AppLanguage.entries.find { it.code == code } ?: AppLanguage.ARABIC).displayName
    }
    fun inspectAndGenerateAd(
        title: String,
        category: String,
        desc: String,
        onEvaluationResult: (Boolean, String, String) -> Unit
    ) {
        scope.launch {
            val result = getSalesCoachResponse.moderateContent(
                title = title,
                description = desc,
                category = category,
                targetLanguageName = currentLanguageName()
            )
            when (result) {
                is Result.Success -> {
                    val moderationResult = result.data
                    if (moderationResult.is_safe) {
                        onEvaluationResult(true, "", moderationResult.generated_description)
                    } else if (moderationResult.providerUnavailable) {
                        onEvaluationResult(false, "خدمة مراجعة المحتوى غير متاحة مؤقتًا، حاول مرة أخرى بعد قليل", "")
                    } else {
                        onEvaluationResult(false, moderationResult.reason, "")
                    }
                }
                is Result.Error -> {
                    onEvaluationResult(false, userErrorString(result.error, "تعذر التحقق من المحتوى، حاول مرة أخرى"), "")
                }
                is Result.Loading -> {}
            }
        }
    }
    fun inspectContentForPublish(
        title: String,
        category: String,
        desc: String,
        onDecision: (ShopViewModel.PublishModerationDecision) -> Unit
    ) {
        scope.launch {
            val result = getSalesCoachResponse.moderateContent(
                title = title,
                description = desc,
                category = category,
                targetLanguageName = currentLanguageName()
            )
            when (result) {
                is Result.Success -> {
                    val moderationResult = result.data
                    if (moderationResult.is_safe) {
                        onDecision(ShopViewModel.PublishModerationDecision.Accepted(moderationResult.generated_description))
                    } else if (moderationResult.providerUnavailable) {
                        onDecision(ShopViewModel.PublishModerationDecision.OfflineSkipped)
                    } else {
                        onDecision(ShopViewModel.PublishModerationDecision.Rejected(moderationResult.reason))
                    }
                }
                is Result.Error -> {
                    if (isConnectivityError(result.error)) {
                        onDecision(ShopViewModel.PublishModerationDecision.OfflineSkipped)
                    } else {
                        val msg = userErrorString(result.error, "تعذر التحقق من المحتوى، حاول مرة أخرى")
                        onDecision(ShopViewModel.PublishModerationDecision.Rejected(msg))
                    }
                }
                is Result.Loading -> {}
            }
        }
    }
    private fun isConnectivityError(error: AppError): Boolean {
        if (error is AppError.Network || error is AppError.NetworkError) return true
        var cause: Throwable? = (error as? AppError.Unknown)?.exception ?: return false
        while (cause != null) {
            if (cause is java.io.IOException) return true
            if (cause.message?.contains("Unable to resolve host", ignoreCase = true) == true) return true
            cause = cause.cause
        }
        return false
    }
}
