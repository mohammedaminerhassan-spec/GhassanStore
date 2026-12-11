package com.example.ui.viewmodel
import com.example.core.domain.AppError
import com.example.core.domain.Result
import com.example.core.localization.AppLanguage
import com.example.domain.usecase.ai.GetSalesCoachResponseUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    private var moderateJob: Job? = null
    private fun currentLanguageName(): String {
        val code = secureStorage.getString(com.example.core.security.StorageKeys.LANG_CODE, AppLanguage.ARABIC.code)
        return (AppLanguage.entries.find { it.code == code } ?: AppLanguage.ARABIC).displayName
    }
    /**
     * Single moderation pipeline behind both public entry points. Returns
     * the one sealed decision type; [inspectAndGenerateAd] adapts it to its
     * legacy (Boolean, error, description) callback for its existing caller.
     * Single-flight: a new inspection cancels the previous job (double-tap /
     * re-publish used to run two moderations concurrently and race callbacks).
     */
    private suspend fun moderate(
        title: String,
        category: String,
        desc: String
    ): ShopViewModel.PublishModerationDecision {
        val result = getSalesCoachResponse.moderateContent(
            title = title,
            description = desc,
            category = category,
            targetLanguageName = currentLanguageName()
        )
        return when (result) {
            is Result.Success -> {
                val moderationResult = result.data
                when {
                    moderationResult.is_safe ->
                        ShopViewModel.PublishModerationDecision.Accepted(moderationResult.generated_description)
                    moderationResult.providerUnavailable ->
                        ShopViewModel.PublishModerationDecision.OfflineSkipped
                    else ->
                        ShopViewModel.PublishModerationDecision.Rejected(moderationResult.reason)
                }
            }
            is Result.Error -> {
                if (isConnectivityError(result.error)) {
                    ShopViewModel.PublishModerationDecision.OfflineSkipped
                } else {
                    ShopViewModel.PublishModerationDecision.Rejected(
                        userErrorString(result.error, "تعذر التحقق من المحتوى، حاول مرة أخرى")
                    )
                }
            }
        }
    }
    fun inspectAndGenerateAd(
        title: String,
        category: String,
        desc: String,
        onEvaluationResult: (Boolean, String, String) -> Unit
    ) {
        moderateJob?.cancel()
        moderateJob = scope.launch {
            try {
                when (val decision = moderate(title, category, desc)) {
                    is ShopViewModel.PublishModerationDecision.Accepted ->
                        onEvaluationResult(true, "", decision.generatedDescription)
                    is ShopViewModel.PublishModerationDecision.OfflineSkipped ->
                        onEvaluationResult(false, "خدمة مراجعة المحتوى غير متاحة مؤقتًا، حاول مرة أخرى بعد قليل", "")
                    is ShopViewModel.PublishModerationDecision.Rejected ->
                        onEvaluationResult(false, decision.reason, "")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onEvaluationResult(false, userErrorString(AppError.Unknown(e), "تعذر التحقق من المحتوى، حاول مرة أخرى"), "")
            }
        }
    }
    fun inspectContentForPublish(
        title: String,
        category: String,
        desc: String,
        onDecision: (ShopViewModel.PublishModerationDecision) -> Unit
    ) {
        moderateJob?.cancel()
        moderateJob = scope.launch {
            try {
                onDecision(moderate(title, category, desc))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onDecision(
                    ShopViewModel.PublishModerationDecision.Rejected(
                        userErrorString(AppError.Unknown(e), "تعذر التحقق من المحتوى، حاول مرة أخرى")
                    )
                )
            }
        }
    }
    private fun isConnectivityError(error: AppError): Boolean {
        if (error is AppError.Network) return true
        var cause: Throwable? = (error as? AppError.Unknown)?.exception ?: return false
        while (cause != null) {
            if (cause is java.io.IOException) return true
            if (cause.message?.contains("Unable to resolve host", ignoreCase = true) == true) return true
            cause = cause.cause
        }
        return false
    }
}
