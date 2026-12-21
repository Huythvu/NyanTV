package eu.kanade.tachiyomi.animesource.online

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerResultsTest {
    @Test fun keepsPreferredOrderWhenServersFailOrFinishLate() = runBlocking {
        val result = (1..5).toList().serverResults { id ->
            when (id) {
                1 -> delay(40)
                2 -> error("Offline")
                3 -> throw NoSuchMethodError()
                4 -> return@serverResults emptyList()
            }
            listOf(id)
        }
        assertEquals(listOf(1, 5), result)
    }

    @Test fun timeoutOnlyDropsSlowServer() = runBlocking {
        val result = listOf(1, 2).serverResults(timeoutMs = 100) {
            if (it == 1) delay(5000)
            listOf(it)
        }
        assertEquals(listOf(2), result)
    }

    @Test(expected = CancellationException::class)
    fun propagatesCancellation() {
        runBlocking { listOf(1).serverResults<Int, Int> { throw CancellationException() } }
    }
}
