package com.nyantv.data

import com.nyantv.player.WatchedEntry

// IDs are scoped to a catalog. An identical number can identify a different series.
internal fun WatchedEntry.idFor(service: ServiceType): String? = when {
    id.isExternalMediaId() -> id
    service == ServiceType.ANILIST -> anilistId
    else -> malId
}

data class PlaybackProgress(val current: Int, val total: Int?) {
    internal fun updateFor(episode: Int, cached: TrackedMedia?, autoComplete: Boolean): PlaybackUpdate? {
        val count = total?.takeIf { it > 0 } ?: cached?.totalEpisodes
        val previous = maxOf(current, cached?.episodeCount ?: 0)
        val next = watchedProgress(episode.toFloat(), previous, count) ?: return null
        return PlaybackUpdate(next, if (autoComplete && next == count) "COMPLETED" else "CURRENT")
    }
}

internal data class PlaybackUpdate(val progress: Int, val status: String)

internal fun watchedProgress(episode: Float, current: Int?, total: Int?): Int? {
    if (!episode.isFinite() || episode < 1f || episode % 1f != 0f) return null
    val next = episode.toInt()
    if (next <= (current ?: 0)) return null
    if (total != null && total > 0 && next > total) return null
    return next
}
