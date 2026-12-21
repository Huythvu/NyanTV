package eu.kanade.tachiyomi.animesource.online

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

// Keep extension preference order regardless of which server finishes first.
internal suspend fun <T, R> List<T>.serverResults(
    timeoutMs: Long = 15_000,
    fetch: suspend (T) -> List<R>,
): List<R> = coroutineScope {
    val slots = Semaphore(3)
    map { item ->
        async(Dispatchers.IO) {
            slots.withPermit {
                try {
                    withTimeoutOrNull(timeoutMs) { fetch(item) }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                } catch (_: LinkageError) {
                    // One extractor can depend on a missing extension-library method.
                    emptyList()
                }
            }
        }
    }.awaitAll().flatten()
}
