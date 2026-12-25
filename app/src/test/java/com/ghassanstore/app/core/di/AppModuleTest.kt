package com.ghassanstore.app.core.di

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppModuleTest {
    @Test
    fun `failing child does not kill the application scope`() = runBlocking {
        val scope = AppModule.provideApplicationScope()
        val siblingFinished = CompletableDeferred<Unit>()

        val failing = scope.launch { throw IllegalStateException("offline database failure") }
        val healthy = scope.launch { siblingFinished.complete(Unit) }

        listOf(failing, healthy).joinAll()
        withTimeout(1_000) { siblingFinished.await() }

        assert(healthy.isCompleted)
        assert(!scope.coroutineContext[kotlinx.coroutines.Job]!!.isCancelled)
    }

    @Test
    fun `cancellation of one child is not reported as an application crash`() = runBlocking {
        val scope = AppModule.provideApplicationScope()
        val cancelled = scope.launch { throw CancellationException("screen left") }
        cancelled.join()
        assert(cancelled.isCancelled)
        assert(!scope.coroutineContext[kotlinx.coroutines.Job]!!.isCancelled)
    }
}
