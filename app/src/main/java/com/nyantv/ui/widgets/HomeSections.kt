package com.nyantv.ui.widgets

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil.compose.AsyncImage
import com.nyantv.data.Media
import com.nyantv.data.ServiceType
import com.nyantv.data.TrackedMedia
import com.nyantv.ui.utils.focusBorder
import com.nyantv.viewmodel.AppViewModel
import kotlinx.coroutines.delay

private data class Shelf(val key: String, val title: String, val titles: List<Media>)

@Composable
fun HomeSections(vm: AppViewModel, navController: NavController, detailOpen: Boolean, onDetailClick: (String) -> Unit) {
    val service         by vm.serviceType.collectAsStateWithLifecycle()
    val animeList       by vm.animeList.collectAsStateWithLifecycle()
    val trending        by vm.trending.collectAsStateWithLifecycle()
    val popular         by vm.popular.collectAsStateWithLifecycle()
    val upcoming        by vm.upcoming.collectAsStateWithLifecycle()

    val seasonal        by vm.seasonal.collectAsStateWithLifecycle()
    val seasonLabel     by vm.seasonLabel.collectAsStateWithLifecycle()

    val anilistContinue by vm.anilistShowContinue.collectAsStateWithLifecycle()
    val anilistPlanned  by vm.anilistShowPlanned.collectAsStateWithLifecycle()
    val anilistTrending by vm.anilistShowTrending.collectAsStateWithLifecycle()
    val anilistPopular  by vm.anilistShowPopular.collectAsStateWithLifecycle()
    val anilistUpcoming by vm.anilistShowUpcoming.collectAsStateWithLifecycle()
    val anilistAiring   by vm.anilistShowAiring.collectAsStateWithLifecycle()
    val anilistSeasonal by vm.anilistShowSeasonal.collectAsStateWithLifecycle()
    val anilistOrder    by vm.anilistHomeOrder.collectAsStateWithLifecycle()
    val anilistLocalCont by vm.anilistShowLocalContinue.collectAsStateWithLifecycle()
    val malLocalCont    by vm.malShowLocalContinue.collectAsStateWithLifecycle()
    val malContinue     by vm.malShowContinue.collectAsStateWithLifecycle()
    val malPlanned      by vm.malShowPlanned.collectAsStateWithLifecycle()
    val malTrending     by vm.malShowTrending.collectAsStateWithLifecycle()
    val malPopular      by vm.malShowPopular.collectAsStateWithLifecycle()
    val malSeasonal     by vm.malShowSeasonal.collectAsStateWithLifecycle()
    val malUpcoming     by vm.malShowUpcoming.collectAsStateWithLifecycle()
    val malOrder        by vm.malHomeOrder.collectAsStateWithLifecycle()

    val continueWatching by vm.continueWatching.collectAsStateWithLifecycle()
    val animePahePlan by vm.animePahePlan.collectAsStateWithLifecycle()
    val airing        by vm.airingThisWeek.collectAsStateWithLifecycle()
    val tracked = remember(animeList) { animeList.associateBy { it.id } }
    val watching = remember(animeList, service) { animeList.titles("CURRENT", service) }
    val planned = remember(animeList, service) { animeList.titles("PLANNING", service) }
    val ani = service == ServiceType.ANILIST
    val shelves = buildList {
        fun shelf(key: String, title: String, enabled: Boolean, entries: List<Media>) {
            if (enabled && entries.isNotEmpty()) add(Shelf(key, title, entries.distinctBy { it.id }))
        }
        val showRecent = if (ani) anilistLocalCont else malLocalCont
        val recent = if (showRecent) continueWatching.filter { it.serviceType == service } else emptyList()
        val recentIds = recent.mapTo(hashSetOf()) { it.id }
        for (key in if (ani) anilistOrder else malOrder) {
            when (key) {
                "local_continue" -> shelf(key, "Continue watching", true, recent)
                "continue" -> shelf(key, if (recent.isEmpty()) "Continue watching" else "Also watching",
                    if (ani) anilistContinue else malContinue, watching.filterNot { it.id in recentIds })
                "planned" -> shelf(key, "Watchlist", if (ani) anilistPlanned else malPlanned, planned + animePahePlan.filter { it.serviceType == service })
                "airing" -> shelf(key, "Airing this week", ani && anilistAiring,
                    airing.map { Media(it.id, it.title, poster = it.poster, serviceType = service) })
                "trending" -> shelf(key, "Trending now", if (ani) anilistTrending else malTrending, trending)
                "popular" -> shelf(key, "Popular", if (ani) anilistPopular else malPopular, popular)
                "seasonal" -> shelf(key, seasonLabel.ifBlank { "This season" }, if (ani) anilistSeasonal else malSeasonal, seasonal)
                "upcoming" -> shelf(key, "Coming soon", if (ani) anilistUpcoming else malUpcoming, upcoming)
            }
        }
    }
    if (shelves.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Button(onClick = { navController.navigate("anime") }) { Text("Browse titles") }
        }
        return
    }
    key(service) {
        Theater(shelves, tracked, vm, detailOpen, onDetailClick)
    }
}

private fun List<TrackedMedia>.titles(status: String, service: ServiceType) =
    filter { it.watchingStatus == status }.map {
        Media(it.id, it.title, poster = it.poster, episodes = it.totalEpisodes, serviceType = service)
    }

@Composable
private fun Theater(shelves: List<Shelf>, tracked: Map<String, TrackedMedia>, vm: AppViewModel, detailOpen: Boolean, open: (String) -> Unit) {
    var selection by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    var opened by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    val shelf = shelves.find { it.key == selection?.first } ?: shelves.first()
    val title = shelf.titles.find { it.id == selection?.second } ?: shelf.titles.first()
    val art = remember(shelves) {
        shelves.flatMap { it.titles }.filter { !it.cover.isNullOrBlank() }.associateBy { it.id }
    }
    val featured = art[title.id] ?: title
    var banner by remember(featured.id) { mutableStateOf(vm.getAnilistBanner(featured)) }
    LaunchedEffect(featured.id) {
        if (featured.serviceType == ServiceType.MAL && featured.cover == null && banner == null) {
            delay(300)
            banner = vm.resolveAnilistBanner(featured)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Spotlight(featured.copy(cover = featured.cover ?: tracked[title.id]?.banner ?: banner), tracked[title.id], Modifier.fillMaxWidth().fillMaxHeight(0.47f))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 20.dp)) {
            items(shelves, key = { it.key }) { row ->
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (row.key == shelf.key) {
                            val position = row.titles.indexOfFirst { it.id == title.id } + 1
                            Text("$position  /  ${row.titles.size}", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(13.dp),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp)) {
                        items(row.titles, key = { it.id }) { item ->
                            val focus = remember { FocusRequester() }
                            val target = row.key to item.id
                            if (!detailOpen && opened == target) {
                                LaunchedEffect(target) {
                                    withFrameNanos { }
                                    focus.requestFocus()
                                    opened = null
                                }
                            }
                            Poster(item, tracked[item.id], focus, { selection = target }) {
                                opened = target
                                open(item.id)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Spotlight(media: Media, entry: TrackedMedia?, modifier: Modifier) {
    val bg = MaterialTheme.colorScheme.background
    val accent = MaterialTheme.colorScheme.primary
    var image by remember { mutableStateOf(media) }
    // Avoid starting new image requests for every title during a held remote key.
    LaunchedEffect(media) { delay(100); image = media }
    Box(modifier.background(bg)) {
        Crossfade(image, modifier = Modifier.fillMaxSize(), animationSpec = tween(220), label = "Backdrop") { item ->
            Box(Modifier.fillMaxSize()) {
                AsyncImage(item.cover ?: item.poster, null, contentScale = ContentScale.Crop,
                    alignment = androidx.compose.ui.BiasAlignment(0f, -0.46f),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(if (item.cover == null) 0.55f else 0.88f))
            }
        }
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            0f to bg, 0.33f to bg, 0.48f to bg, 0.78f to Color.Transparent
        )).background(Brush.verticalGradient(0.58f to Color.Transparent, 1f to bg)))
        Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(0.56f).padding(start = 24.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("NYAN TV", fontSize = 12.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Black, color = accent)
            Text(media.title, fontSize = 32.sp, lineHeight = 35.sp, letterSpacing = (-0.9).sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val facts = buildList {
                val total = entry?.totalEpisodes ?: media.episodes
                val seen = entry?.episodeCount ?: 0
                if (seen > 0) add(if (total != null && total > 0) "$seen of $total watched" else "$seen watched")
                else if (total != null && total > 1) add("$total episodes")
                media.seasonYear?.let { add(it.toString()) }
                addAll(media.genres.take(2))
            }
            if (facts.isNotEmpty()) Text(facts.joinToString("   •   "), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("OK   ·   View episodes", style = MaterialTheme.typography.labelLarge, color = accent)
        }
    }
}

@Composable
private fun Poster(media: Media, entry: TrackedMedia?, focus: FocusRequester, select: () -> Unit, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val zoom by animateFloatAsState(if (focused) 1.045f else 1f, tween(140), label = "Poster focus")
    val shape = RoundedCornerShape(9.dp)
    Box(Modifier.width(110.dp).height(160.dp)
        .graphicsLayer { scaleX = zoom; scaleY = zoom }
        .focusRequester(focus)
        .onFocusChanged { focused = it.isFocused; if (focused) select() }
        .focusBorder(shape, isFocused = focused)
        .clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)
        .clickable(interactionSource = null, indication = null, onClick = open)) {
        Text(media.title, Modifier.align(Alignment.Center).padding(10.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
        AsyncImage(media.poster ?: media.cover, media.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        val total = entry?.totalEpisodes ?: 0
        val seen = entry?.episodeCount ?: 0
        if (seen in 1 until total) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.6f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(seen.toFloat() / total).background(MaterialTheme.colorScheme.primary))
            }
        }
    }
}
