package com.nyantv.player

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nyantv.AniZipEpisodeMeta
import com.nyantv.AniZipService
import com.nyantv.AniskipService
import com.nyantv.EpisodeSkipTimes
import com.nyantv.JikanService
import com.nyantv.data.ServiceType
import com.nyantv.extensions.AniyomiExtensions
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val PROBE_CONCURRENCY = 5      // probe sources in parallel so the picker fills in quickly
private const val PROBE_TIMEOUT_MS  = 6_000L
private const val PROBE_TTL_MS      = 7L * 24 * 60 * 60 * 1000  // re-check matches after 7 days
private const val MATCH_THRESHOLD   = 0.60   // fuzzy title-match score needed to accept a source
private const val MATCH_CONFIDENT   = 0.85   // borderline-sure match → select now, don't wait for the rest
private const val PROBE_MAX_QUERIES = 2      // title variants to try per source before giving up (speed)

data class PlayerTabUiState(
    val sources:        List<SearchableSource>          = emptyList(),
    val matchedSources: Set<Long>                       = emptySet(),   // sources confirmed to have this anime
    val matchScores:    Map<Long, Double>               = emptyMap(),   // sourceId → fuzzy title-match score
    val probing:        Boolean                         = false,        // a source check is still in flight
    val selectedSource: SearchableSource?               = null,
    val searchQuery:    String                          = "",
    val isEditingQuery: Boolean                         = false,
    val searchState:    SearchState                     = SearchState.Idle,
    val selectedAnime:  SAnime?                         = null,
    val episodeState:   EpisodeState                    = EpisodeState.Idle,
    val selectedEpisode: SEpisode?                      = null,
    val streamState:    StreamState                     = StreamState.Idle,
    val skipTimes:      EpisodeSkipTimes?               = null,
    val episodeMeta:    Map<String, AniZipEpisodeMeta>  = emptyMap(),
)

class PlayerTabViewModel(
    app: Application,
    val mediaId:      String,
    mediaTitle:   String,
    val serviceKey:   String,
    private val serviceType:  ServiceType,
    private val malId:        String?,
    preferredSourceArg: Triple<Long, String, String>? = null,  // (sourceId, url, source title) from an extension filter
) : AndroidViewModel(app) {

    private val cache             = PlayerCache(app)
    private val aniyomi           = AniyomiExtensions(app)
    private val orderStore        = com.nyantv.extensions.ExtensionOrderStore(app)
    private val watchHistoryStore = WatchHistoryStore(app)

    // ── Watch progress ─────────────────────────────────────────────────────────

    private val _resumeProgress = MutableStateFlow<EpisodeProgress?>(null)
    val resumeProgress: StateFlow<EpisodeProgress?> = _resumeProgress.asStateFlow()

    private val _episodeProgressMap = MutableStateFlow<Map<Int, EpisodeProgress>>(emptyMap())
    val episodeProgressMap: StateFlow<Map<Int, EpisodeProgress>> = _episodeProgressMap.asStateFlow()

    private val _watchedEpisodes = MutableStateFlow<Set<Int>>(emptySet())
    val watchedEpisodes: StateFlow<Set<Int>> = _watchedEpisodes.asStateFlow()

    val anilistId:    String? get() = if (serviceType == ServiceType.ANILIST) mediaId else null
    val currentMalId: String? get() = _malId

    val mediaBannerUrl: String get() = _mediaBannerUrl
    val mediaPosterUrl: String get() = _mediaPosterUrl
    private var _mediaBannerUrl: String = ""
    private var _mediaPosterUrl: String = ""

    var mediaTitle: String = mediaTitle
        private set

    fun setMediaImages(banner: String?, poster: String?) {
        _mediaBannerUrl = banner ?: ""
        _mediaPosterUrl = poster ?: ""
    }

    fun refreshWatchProgress() {
        _episodeProgressMap.value = emptyMap()
        _resumeProgress.value = watchHistoryStore.loadAnilistMal(anilistId, _malId)
        _watchedEpisodes.value = watchHistoryStore.getWatchedAnilistMal(anilistId, _malId)
    }

    fun episodeProgressFor(episodeNumber: Float): EpisodeProgress? {
        val cached = _episodeProgressMap.value[episodeNumber.toInt()]
        if (cached != null) return cached
        val loaded = watchHistoryStore.loadEpisodeProgressAnilistMal(anilistId, _malId, episodeNumber)
        if (loaded != null) {
            _episodeProgressMap.update { it + (episodeNumber.toInt() to loaded) }
        }
        return loaded
    }

    private val _state = MutableStateFlow(PlayerTabUiState())
    val state: StateFlow<PlayerTabUiState> = _state.asStateFlow()
    private var _malId: String? = malId

    private val _fillerEpisodes = MutableStateFlow<Set<Int>>(emptySet())
    val fillerEpisodes: StateFlow<Set<Int>> = _fillerEpisodes

    private var searchJob:      Job? = null
    private var episodeMetaJob: Job? = null
    private var episodeMetaKey: String? = null
    private var probeJob:       Job? = null
    private var probeStartedQuery: String? = null
    private var searchTitles: List<String> = emptyList()

    // Probe-driven source auto-selection.
    private val probeLock       = Any()
    private val probedSourceIds = mutableSetOf<Long>()   // sources whose probe has finished (matched or not)
    private var userSelectedSource = false               // true once the user picks a source by hand

    // When opened straight from an extension catalog, the mediaId encodes the exact source + entry
    // (ext:<sourceId>:<url>). We open that entry directly instead of re-probing every source by title.
    private val preferredSource: Triple<Long, String, String>? = preferredSourceArg ?: run {
        // Fallback: an entry opened straight as an external id (ext:<sourceId>:<url>); here mediaTitle
        // is already the source's own title (external media), so it's a fine search default.
        if (!mediaId.startsWith("ext:")) return@run null
        val rest = mediaId.removePrefix("ext:")
        val sourceId = rest.substringBefore(":").toLongOrNull() ?: return@run null   // e.g. AnimePahe ext ids aren't numeric
        val url = rest.substringAfter(":", "")
        if (url.isNotBlank()) Triple(sourceId, url, mediaTitle) else null
    }

    /** When off (default), an entry opened from a specific extension uses only that extension. */
    private val searchAllExtensions: Boolean
        get() = getApplication<Application>()
            .getSharedPreferences("nyantv_prefs", android.content.Context.MODE_PRIVATE)
            .getBoolean("search_all_extensions", false)

    private var defaultQuery: String = mediaTitle   // what the "change" search box resets to (source title for direct opens)

    init {
        refreshWatchProgress()
        loadEpisodeMetadata()

        viewModelScope.launch(Dispatchers.IO) {
            runCatching { aniyomi.extensionManager.refresh() }
        }

        var initialised = false

        viewModelScope.launch {
            aniyomi.installedExtensions.collect { _ ->
                val newSources      = buildSources()
                val currentSourceId = _state.value.selectedSource?.id

                if (!initialised && newSources.isNotEmpty()) {
                    initialised = true

                    // Start with NO source selected. The probe decides which extension to open:
                    // the first one (in list order) confirmed to actually have this anime. This
                    // avoids sticking on a previously-used extension that has no entry for the
                    // current title. The search query starts from the app's default (the title);
                    // a manually typed query is session-only and not restored on reopen.
                    _state.update {
                        it.copy(
                            sources        = newSources,
                            // Prefer titles already supplied by the screen (setSearchTitles), so this
                            // doesn't clobber the current anime's title when the two race.
                            searchQuery    = searchTitles.firstOrNull() ?: mediaTitle,
                            selectedSource = null,
                        )
                    }

                    val pref = preferredSource
                    if (pref != null) {
                        openPreferredSource(newSources, pref)          // exact entry, no probe
                        if (searchAllExtensions) startProbe()          // also offer other servers
                    } else {
                        startProbe()
                    }

                } else if (initialised) {
                    _state.update { s ->
                        s.copy(
                            sources        = newSources,
                            selectedSource = newSources.firstOrNull { it.id == currentSourceId }
                                ?: s.selectedSource,
                        )
                    }
                    maybeAutoSelectMatched()
                }
            }
        }

        if (malId != null) {
            viewModelScope.launch {
                _fillerEpisodes.value = JikanService.getFillerEpisodes(malId)
            }
        }
        if (malId != null) {
            loadEpisodeMetadata()
        }
    }

    /**
     * Open the exact entry the extension catalog handed us (ext:<sourceId>:<url>) with no probe:
     * select that source and load its episodes straight from the URL. Falls back to a normal probe
     * if that extension is no longer installed.
     */
    private fun openPreferredSource(sources: List<SearchableSource>, pref: Triple<Long, String, String>) {
        val (sourceId, url, title) = pref
        val source = sources.firstOrNull { it.id == sourceId } ?: run { startProbe(); return }
        userSelectedSource = true   // lock the exact entry; a background probe won't switch away from it
        // Use the source's own title so "change result" shows the right name and actually finds results
        // (the AniList title often doesn't match how the source names the show).
        if (title.isNotBlank()) defaultQuery = title
        val anime = SAnime.create().apply {
            this.url   = url
            this.title = title.ifBlank { mediaTitle }
        }
        _state.update { it.copy(selectedSource = source, selectedAnime = anime, searchQuery = defaultQuery) }
        loadEpisodes(source, anime)
    }

    private fun applySource(source: SearchableSource) {
        _state.update { it.copy(selectedSource = source) }
        viewModelScope.launch {
            val cached = cache.loadSelectedResult(source.id, mediaId)
                ?: cache.loadProbe(source.id, mediaId)?.takeIf { it.matched }?.result
            if (cached != null) {
                val anime = SAnime.create().apply {
                    url           = cached.url
                    title         = cached.title
                    thumbnail_url = cached.thumbnail
                }
                _state.update { it.copy(selectedAnime = anime) }
                loadEpisodes(source, anime)
            } else {
                _state.update { it.copy(selectedAnime = null, episodeState = EpisodeState.Idle) }
                val q = _state.value.searchQuery
                if (q.isNotBlank()) autoSearch(source, q)
            }
        }
    }

    /** True if [source]'s extension is on the user's tracking-exclusion list. */
    fun isSourceTrackingExcluded(source: SearchableSource?): Boolean {
        source ?: return false
        val excluded = getApplication<Application>()
            .getSharedPreferences("nyantv_prefs", android.content.Context.MODE_PRIVATE)
            .getString("excluded_tracking_exts", "")?.split("\n")?.filter { it.isNotBlank() }?.toSet()
            ?: emptySet()
        if (excluded.isEmpty()) return false
        val pkg = aniyomi.installedExtensions.value
            .firstOrNull { ext -> ext.sources.any { it.id == source.id } }?.pkgName ?: return false
        return pkg in excluded
    }

    private fun buildSources(): List<SearchableSource> {
        return orderStore.sort(aniyomi.installedExtensions.value)
            .flatMap { ext ->
                ext.sources.filterIsInstance<AnimeHttpSource>().map { httpSource ->
                    AniyomiSearchableSource(httpSource = httpSource, iconUrl = ext.iconUrl)
                }
            }
    }

    /** Extra title variants (romaji / English / synonyms) to widen the source probe. */
    fun setSearchTitles(titles: List<String>) {
        val cleaned = titles.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleaned == searchTitles) return
        searchTitles = cleaned
        // Keep the "change result" box in sync with the current anime. The VM can be built with a
        // stale title (e.g. when navigating between related shows), so refresh it here for normal
        // (probe) entries — but never override a direct-opened entry's source title, a query the
        // user is editing, or an active manual search.
        val primary = cleaned.firstOrNull()
        if (primary != null && preferredSource == null &&
            !_state.value.isEditingQuery && _state.value.searchState is SearchState.Idle
        ) {
            defaultQuery = primary
            _state.update { it.copy(searchQuery = primary) }
        }
        if (_state.value.sources.isNotEmpty()) startProbe()
    }

    /** Forget cached probe results for this anime and re-check every source from scratch. */
    fun recheckSources() {
        viewModelScope.launch {
            _state.value.sources.forEach { cache.clearProbe(it.id, mediaId) }
            probeStartedQuery = null
            startProbe(force = true)
        }
    }

    /** Searches every installed source for the current title and records which ones have it. */
    private fun startProbe(force: Boolean = false) {
        val sources = _state.value.sources
        val primary = _state.value.searchQuery.ifBlank { mediaTitle }.trim()
        // Send sources a punctuation-cleaned query (":", "!", "-" break many site searches), like a
        // human would type — scoring still runs against the real titles via normalizeTitle.
        val queries = (listOf(primary) + searchTitles)
            .map { cleanQuery(it) }.filter { it.isNotBlank() }.distinct()
        if (sources.isEmpty() || queries.isEmpty()) return
        val key = queries.joinToString("|")
        if (!force && probeStartedQuery == key) return
        probeStartedQuery = key

        synchronized(probeLock) { probedSourceIds.clear() }

        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            _state.update { it.copy(probing = true, matchedSources = emptySet(), matchScores = emptyMap()) }
            val gate = Semaphore(PROBE_CONCURRENCY)
            // Freshly-probed results, persisted in one batched write at the end instead of one disk
            // write per source (cache hits are already stored and don't need re-writing).
            val pendingWrites = java.util.Collections.synchronizedList(mutableListOf<PlayerCache.ProbeWrite>())
            coroutineScope {
                sources.forEach { source ->
                    launch(Dispatchers.IO) {
                        gate.withPermit {
                            val outcome = probeSource(source, queries, force)
                            if (outcome.matched) {
                                _state.update {
                                    it.copy(
                                        matchedSources = it.matchedSources + source.id,
                                        matchScores    = it.matchScores + (source.id to outcome.score),
                                    )
                                }
                            }
                            if (!outcome.fromCache) {
                                pendingWrites.add(
                                    PlayerCache.ProbeWrite(source.id, outcome.matched, outcome.anime, outcome.score)
                                )
                            }
                            // A borderline-sure hit is auto-selected immediately (see maybeAutoSelectMatched),
                            // so the player opens fast — but we let every source finish probing so all valid
                            // extensions still populate the picker and the user can switch servers by hand.
                            onSourceProbed(source.id)
                        }
                    }
                }
            }
            cache.saveProbes(mediaId, pendingWrites.toList())
            _state.update { it.copy(probing = false) }
            maybeAutoSelectMatched()
        }
    }

    private fun onSourceProbed(sourceId: Long) {
        synchronized(probeLock) { probedSourceIds.add(sourceId) }
        maybeAutoSelectMatched()
    }

    /**
     * Auto-select a source as the probe runs:
     *  • A borderline-sure match (score ≥ confident) is picked immediately, so a clear hit shows in
     *    a second or two instead of waiting on slow/unmatched sources.
     *  • Otherwise, once the probe fully settles, the highest-scoring accepted source wins (extension
     *    order breaks ties) — so ambiguous cases still compare all servers.
     * No-op once the user has picked a source by hand.
     */
    private fun maybeAutoSelectMatched() {
        synchronized(probeLock) {
            if (userSelectedSource) return
            val s = _state.value
            fun scoreOf(id: Long) = s.matchScores[id] ?: 0.0
            val selected = s.selectedSource

            // Order-first: prefer the highest-ranked source (extension order) that is a confident
            // match. s.sources is already sorted by the user's extension order.
            val confidentInOrder = s.sources.firstOrNull {
                it.id in s.matchedSources && scoreOf(it.id) >= MATCH_CONFIDENT
            }
            if (confidentInOrder != null) {
                // Don't jump onto it until every higher-ranked source has finished probing, so a
                // top-of-order match still gets its chance to win.
                val idx = s.sources.indexOf(confidentInOrder)
                val higherPending = s.sources.take(idx).any { it.id !in probedSourceIds }
                if (!higherPending) {
                    if (selected?.id != confidentInOrder.id) applySource(confidentInOrder)
                    return
                }
                return   // a higher-ranked source is still probing — wait for it
            }

            // No confident match yet → wait for the probe to settle, then take the best available
            // (order breaks ties, since sources are already in order).
            if (s.probing) return
            val best = s.sources.filter { it.id in s.matchedSources }.maxByOrNull { scoreOf(it.id) } ?: return
            if (selected?.id != best.id) applySource(best)
        }
    }

    private data class ProbeOutcome(
        val matched:   Boolean,
        val score:     Double,
        val anime:     SAnime? = null,
        val fromCache: Boolean = false,   // already persisted; excluded from the batched write
    )

    /**
     * Scores how well [source] matches the anime: across every title variant it searches the source
     * and keeps the best-scoring result. A source is accepted only if its best score clears the
     * threshold. The caller persists fresh results in one batched write; cache hits are returned with
     * [ProbeOutcome.fromCache] so they aren't re-written. Uses the cache unless forced/stale.
     */
    private suspend fun probeSource(source: SearchableSource, queries: List<String>, force: Boolean): ProbeOutcome {
        if (!force) {
            cache.loadProbe(source.id, mediaId)?.let { cached ->
                val fresh = System.currentTimeMillis() - cached.ts < PROBE_TTL_MS
                // Ignore pre-scoring cache entries (matched with score 0) so they get re-scored once.
                if (fresh && !(cached.matched && cached.score <= 0.0)) {
                    return ProbeOutcome(cached.matched, cached.score, fromCache = true)
                }
            }
        }
        var bestAnime: SAnime? = null
        var bestScore = 0.0
        // Try the primary title first, then a fallback variant only if needed (alternate naming).
        // Stop as soon as we have an acceptable hit — searching every variant for every source is
        // what made probing crawl.
        for (q in queries.take(PROBE_MAX_QUERIES)) {
            val page = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                try {
                    source.search(q)
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (e: Throwable) {
                    null
                }
            }
            page?.animes?.forEach { anime ->
                val score = bestTitleScore(anime.title, queries)
                if (score > bestScore) { bestScore = score; bestAnime = anime }
            }
            if (bestScore >= MATCH_THRESHOLD) break   // good enough; don't keep searching variants
        }
        val matched = bestScore >= MATCH_THRESHOLD && bestAnime != null
        return ProbeOutcome(matched, bestScore, anime = bestAnime, fromCache = false)
    }

    // ── Fuzzy title matching ────────────────────────────────────────────────────

    /**
     * Query cleaner for the search REQUEST sent to a source. Strips punctuation that trips up site
     * search (":", "!", "'", "-", …) while keeping words and non-latin (CJK) characters. Case is
     * preserved; scoring is unaffected since [normalizeTitle] re-normalizes both sides.
     */
    private fun cleanQuery(s: String): String =
        s.replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun normalizeTitle(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun bestTitleScore(candidate: String, knownTitles: List<String>): Double =
        knownTitles.maxOfOrNull { titleSimilarity(candidate, it) } ?: 0.0

    /** Combined similarity in 0..1 (max of edit-distance ratio, token overlap, containment). */
    private fun titleSimilarity(a: String, b: String): Double {
        val na = normalizeTitle(a)
        val nb = normalizeTitle(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val maxLen  = maxOf(na.length, nb.length)
        val lev     = 1.0 - levenshtein(na, nb).toDouble() / maxLen
        val ta      = na.split(" ").toSet()
        val tb      = nb.split(" ").toSet()
        val jaccard = (ta intersect tb).size.toDouble() / (ta union tb).size
        val contain = if (na.contains(nb) || nb.contains(na))
            0.85 + 0.15 * (minOf(na.length, nb.length).toDouble() / maxLen) else 0.0
        return maxOf(lev, jaccard, contain)
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) prev else 1 + minOf(prev, dp[j], dp[j - 1])
                prev = tmp
            }
        }
        return dp[b.length]
    }

    fun updateMediaTitle(title: String) {
        if (title.isBlank()) return
        if (mediaTitle.isBlank()) mediaTitle = title
        val s = _state.value
        if (s.searchQuery.isNotBlank()) return
        _state.update { it.copy(searchQuery = title) }
        startProbe()
        if (s.selectedAnime == null && s.searchState is SearchState.Idle) {
            val source = s.selectedSource ?: return
            autoSearch(source, title)
        }
    }

    fun updateMalId(id: String) {
        if (_malId != null) return
        _malId = id
        viewModelScope.launch {
            _fillerEpisodes.value = JikanService.getFillerEpisodes(id)
            state.value.selectedEpisode?.let { loadSkipTimes(it.episode_number) }
        }
        loadEpisodeMetadata()
    }


    private fun loadEpisodeMetadata() {
        val anilistId = anilistId
        val malId     = _malId
        val key = when (serviceType) {
            ServiceType.ANILIST -> anilistId?.let { "anilist:$it" }
            ServiceType.MAL     -> malId?.let     { "mal:$it" }
        } ?: return

        if (episodeMetaKey == key && _state.value.episodeMeta.isNotEmpty()) return
        episodeMetaKey = key
        episodeMetaJob?.cancel()
        _state.update { it.copy(episodeMeta = emptyMap()) }
        episodeMetaJob = viewModelScope.launch {
            val result = when (serviceType) {
                ServiceType.ANILIST -> AniZipService.getEpisodesByAnilistId(anilistId!!)
                ServiceType.MAL     -> AniZipService.getEpisodesByMalId(malId!!)
            }
            _state.update { it.copy(episodeMeta = result) }
        }
    }

    fun loadSkipTimes(episodeNumber: Float) {
        viewModelScope.launch {
            _state.update { it.copy(skipTimes = null) }
            val result: EpisodeSkipTimes? = when {
                _malId != null -> AniskipService.getSkipTimes(
                    malId         = _malId!!,
                    episodeNumber = episodeNumber.toInt().toString(),
                )
                else -> null
            }
            _state.update { it.copy(skipTimes = result) }
        }
    }


    fun selectSource(source: SearchableSource) {
        if (source.id == _state.value.selectedSource?.id) return
        episodeJob?.cancel()
        clearStreams()
        userSelectedSource = true
        _state.update {
            it.copy(
                selectedSource = source,
                selectedAnime  = null,
                episodeState   = EpisodeState.Idle,
                searchState    = SearchState.Idle,
            )
        }
        viewModelScope.launch {
            cache.saveSelectedSource(serviceKey, source.id)
            val cached = cache.loadSelectedResult(source.id, mediaId)
                ?: cache.loadProbe(source.id, mediaId)?.takeIf { it.matched }?.result
            if (cached != null) {
                val anime = SAnime.create().apply {
                    url           = cached.url
                    title         = cached.title
                    thumbnail_url = cached.thumbnail
                }
                _state.update { it.copy(selectedAnime = anime) }
                loadEpisodes(source, anime)
            } else {
                autoSearch(source, _state.value.searchQuery)
            }
        }
    }

    fun setSearchQuery(query: String)    { _state.update { it.copy(searchQuery = query) } }
    fun setEditingQuery(editing: Boolean){ _state.update { it.copy(isEditingQuery = editing) } }

    /**
     * Reset the in-entry "change result" search box back to the app default (the title). The player
     * view-model is cached per anime (scoped to the tab, not the detail screen), so this is called
     * when the detail screen is left — otherwise a previously-typed query would linger on reopen.
     */
    fun resetSessionSearch() {
        _state.update { it.copy(searchQuery = defaultQuery, searchState = SearchState.Idle, isEditingQuery = false) }
    }

    fun submitSearch() {
        val source = _state.value.selectedSource ?: return
        val query  = _state.value.searchQuery.trim()
        if (query.isEmpty()) return
        _state.update { it.copy(isEditingQuery = false) }
        viewModelScope.launch {
            // The typed query is session-only: it lives in state while you're in this entry and
            // resets to the app's default (the title) once you leave, rather than being saved.
            cache.clearResult(source.id, mediaId)
            _state.update { it.copy(selectedAnime = null, episodeState = EpisodeState.Idle) }
            doSearch(source, query)
        }
    }

    private fun autoSearch(source: SearchableSource, query: String) {
        viewModelScope.launch { doSearch(source, query) }
    }

    fun ensureSearched() {
        if (_state.value.searchState !is SearchState.Idle) return
        val source = _state.value.selectedSource ?: return
        val q = _state.value.searchQuery.trim()
        if (q.isNotBlank()) autoSearch(source, q)
    }

    private suspend fun doSearch(source: SearchableSource, query: String) {
        searchJob?.cancel()
        val job = viewModelScope.launch {
            _state.update { it.copy(searchState = SearchState.Loading) }
            runCatching { withContext(Dispatchers.IO) { source.search(cleanQuery(query).ifBlank { query }) } }
                .onSuccess { page ->
                    if (page.animes.isEmpty()) {
                        _state.update { it.copy(searchState = SearchState.Error("No results found")) }
                        return@onSuccess
                    }
                    _state.update { it.copy(searchState = SearchState.Results(page.animes)) }
                    if (_state.value.selectedAnime == null) {
                        // Pick the best title match, not blindly the first result (a source's own
                        // search can rank a wrong title first, e.g. "…Stone Ocean" → "…Sorcerer's
                        // Stone"). If nothing clears the threshold, leave it for the user to choose.
                        val queries = (listOf(query) + searchTitles)
                            .map { it.trim() }.filter { it.isNotBlank() }.distinct()
                        val best = page.animes.maxByOrNull { bestTitleScore(it.title, queries) }
                        if (best != null && bestTitleScore(best.title, queries) >= MATCH_THRESHOLD) {
                            selectAnimeResult(best, autoSelected = true)
                        }
                    }
                }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _state.update { it.copy(searchState = SearchState.Error(e.message ?: "Search failed")) }
                }
        }
        searchJob = job
        job.join()
    }

    fun selectAnimeResult(anime: SAnime, autoSelected: Boolean = false) {
        val source = _state.value.selectedSource ?: return
        _state.update { it.copy(selectedAnime = anime) }
        viewModelScope.launch {
            if (!autoSelected) cache.saveSelectedResult(source.id, mediaId, anime)
            loadEpisodes(source, anime)
        }
    }

    fun confirmAnimeResult(anime: SAnime) {
        val source = _state.value.selectedSource ?: return
        _state.update { it.copy(selectedAnime = anime) }
        viewModelScope.launch {
            cache.saveSelectedResult(source.id, mediaId, anime)
            loadEpisodes(source, anime)
        }
    }

    private var episodeJob: Job? = null

    private fun loadEpisodes(source: SearchableSource, anime: SAnime) {
        episodeJob?.cancel()
        episodeJob = viewModelScope.launch {
            _state.update { it.copy(episodeState = EpisodeState.Loading) }
            repeat(3) { attempt ->
                try {
                    val episodes = withContext(Dispatchers.IO) { source.getEpisodes(anime) }
                    _state.update {
                        it.copy(episodeState = EpisodeState.Success(episodes.sortedBy { ep -> ep.episode_number }))
                    }
                    return@launch
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val code = (e as? eu.kanade.tachiyomi.network.HttpException)?.code
                    val message = when (code) {
                        403 -> "${source.name} denied the episode request (403). Choose another extension."
                        429 -> "${source.name} is rate limiting requests (429). Try later or switch extensions."
                        else -> null
                    }
                    if (message != null || attempt == 2) {
                        _state.update { it.copy(episodeState = EpisodeState.Error(message ?: e.message ?: "Failed to load episodes")) }
                        return@launch
                    }
                    kotlinx.coroutines.delay(500L * (attempt + 1))
                } catch (_: LinkageError) {
                    _state.update { it.copy(episodeState = EpisodeState.Error("Update ${source.name} or choose another extension.")) }
                    return@launch
                }
            }
        }
    }

    fun retryEpisodes() {
        val source = _state.value.selectedSource ?: return
        val anime  = _state.value.selectedAnime  ?: return
        loadEpisodes(source, anime)
    }

    suspend fun getVideosForEpisode(episode: SEpisode): List<Video> {
        val source = _state.value.selectedSource
            ?: throw IllegalStateException("No source selected")
        return withContext(Dispatchers.IO) { source.getVideoList(episode) }
    }

    private var streamJob: Job? = null

    fun selectEpisode(episode: SEpisode) {
        streamJob?.cancel()
        val source = _state.value.selectedSource ?: return
        _state.update { it.copy(selectedEpisode = episode, streamState = StreamState.Loading) }
        loadSkipTimes(episode.episode_number)
        streamJob = viewModelScope.launch {
            val result = try {
                StreamState.Ready(withContext(Dispatchers.IO) { source.getVideoList(episode) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                StreamState.Error("Couldn’t load servers. Retry or choose another extension.")
            } catch (_: LinkageError) {
                StreamState.Error("Incompatible extension. Update it or choose another.")
            }
            _state.update {
                if (it.selectedSource === source && it.selectedEpisode == episode) it.copy(streamState = result)
                else it
            }
        }
    }

    fun clearStreams() {
        streamJob?.cancel()
        _state.update { it.copy(streamState = StreamState.Idle) }
    }

    class Factory(
        private val app:         Application,
        private val mediaId:     String,
        private val mediaTitle:  String,
        private val serviceKey:  String,
        private val serviceType: ServiceType,
        private val malId:       String? = null,
        private val preferredSource: Triple<Long, String, String>? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
            PlayerTabViewModel(app, mediaId, mediaTitle, serviceKey, serviceType, malId, preferredSource) as T
    }
}
