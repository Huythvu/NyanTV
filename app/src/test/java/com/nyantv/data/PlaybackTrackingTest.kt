package com.nyantv.data

import com.nyantv.player.WatchedEntry

import org.junit.Assert.*
import org.junit.Test
import com.nyantv.ui.player.initialServer

class PlaybackTrackingTest {
    @Test fun explicitServerOverridesSavedQuality() {
        assertEquals(2, initialServer(2, 4) { 0 })
        assertEquals(1, initialServer(-1, 4) { 1 })
        assertEquals(1, initialServer(4, 4) { 1 })
    }

    @Test fun usesOnlyTheSelectedCatalogId() {
        val history = WatchedEntry("10", "Example", anilistId = "10", malId = "45")
        assertEquals("10", history.idFor(ServiceType.ANILIST))
        assertEquals("45", history.idFor(ServiceType.MAL))
        assertNull(history.copy(malId = null).idFor(ServiceType.MAL))
    }

    @Test fun replayDoesNotRollBackAList() {
        assertNull(watchedProgress(4f, 6, 12))
        assertNull(watchedProgress(6f, 6, 12))
        assertEquals(7, watchedProgress(7f, 6, 12))
    }

    @Test fun replayCanCatchUpOnlyTheAccountBehind() {
        val accounts = listOf(PlaybackProgress(3, 12), PlaybackProgress(1, 12))
        assertEquals(listOf(null, PlaybackUpdate(2, "CURRENT")), accounts.map { it.updateFor(2, null, true) })
        assertNull(accounts.last().updateFor(2, TrackedMedia(episodeCount = 4), false))
    }

    @Test fun completionUsesEachCatalogsEpisodeCountAndPreference() {
        val remote = PlaybackProgress(11, 12)
        assertEquals("COMPLETED", remote.updateFor(12, null, true)?.status)
        assertEquals("CURRENT", remote.updateFor(12, null, false)?.status)
        assertNull(remote.updateFor(14, null, true))
        assertEquals("CURRENT", PlaybackProgress(11, 13).updateFor(12, null, true)?.status)
    }

    @Test fun skipsSpecialsAndInvalidNumbers() {
        for (number in listOf(0f, -1f, 2.5f, Float.NaN, 13f)) {
            assertNull(watchedProgress(number, null, 12))
        }
        assertEquals(1, watchedProgress(1f, null, null))
        assertEquals(12, watchedProgress(12f, 11, 12))
    }
}
