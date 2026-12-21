package com.nyantv.player

import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.serverResults

class AniyomiSearchableSource(
    private val httpSource: AnimeHttpSource,
    override val iconUrl: String?,
) : SearchableSource {

    override val id: Long get() = httpSource.id
    override val name: String get() = httpSource.name
    override val lang: String get() = httpSource.lang
    override val type: SearchableSource.SourceType get() = SearchableSource.SourceType.ANIYOMI

    override suspend fun search(query: String, page: Int): AnimesPage =
        httpSource.getSearchAnime(page, query, httpSource.getFilterList())
        //fetchSearchAnime(page, query, httpSource.getFilterList()).awaitSingle()

    override suspend fun getEpisodes(anime: SAnime): List<SEpisode> =
        httpSource.getEpisodeList(anime)

    override suspend fun getVideoList(episode: SEpisode): List<Video> {
        val videos = httpSource.getVideoList(episode).serverResults { video ->
            val direct = video.videoUrl.trim().takeUnless { it.isEmpty() || it.equals("null", true) }
            val page = video.videoPageUrl.trim()
            val mediaPage = page.takeIf {
                it.substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase() in
                    setOf("m3u8", "mpd", "mp4", "mkv", "webm", "ism")
            }
            val resolved = direct ?: mediaPage ?: if (page.isBlank()) null else {
                try {
                    httpSource.getVideoUrl(video).trim()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } catch (_: AbstractMethodError) {
                    null
                }
            }
            val url = resolved?.takeUnless { it.isBlank() || it.equals("null", true) }
                ?: return@serverResults emptyList()
            video.videoUrl = url
            listOf(video)
        }
        check(videos.isNotEmpty()) { "No playable servers. Retry or choose another extension." }
        return videos
    }

    /** Expose raw source for video fetching (needed when building PlayerArgs) */
    fun rawSource(): AnimeHttpSource = httpSource
}