package com.ghassanstore.app.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Moderation was removed: publishing is immediate.
 * These entry points are kept (same signatures) so existing call sites
 * continue to work and always accept content without any network call.
 */
class ShopAiCoachController(
    private val scope: CoroutineScope,
    @Suppress("UNUSED_PARAMETER") private val getSalesCoachResponse: com.ghassanstore.app.domain.usecase.ai.GetSalesCoachResponseUseCase,
    @Suppress("UNUSED_PARAMETER") private val secureStorage: com.ghassanstore.app.core.security.SecureStorage
) {
    private var moderateJob: Job? = null

    private fun accept(): ShopViewModel.PublishModerationDecision =
        ShopViewModel.PublishModerationDecision.Accepted("")

    fun inspectAndGenerateAd(
        title: String,
        category: String,
        desc: String,
        onEvaluationResult: (Boolean, String, String) -> Unit
    ) {
        moderateJob?.cancel()
        moderateJob = scope.launch {
            try {
                onEvaluationResult(true, "", "")
            } catch (ce: CancellationException) {
                throw ce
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
                onDecision(accept())
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }
}
