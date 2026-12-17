package com.nuvio.app.features.iptv

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.tvPreview
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.*

internal data class VodShelf(val label: String, val items: List<IptvVodItem>)
internal data class VodShelves(
    val rows: List<VodShelf>,
    val genres: List<VodShelf> = emptyList(),
    val directors: List<VodShelf> = emptyList(),
)

private val releaseSuffix = Regex("""\s*[\[(]((?:19|20)\d\d)[\])]\s*$""")
internal val IptvVodItem.displayTitle get() = OnDemandStreams.catalogName(name)
internal val IptvVodItem.displayYear get() = year?.takeUnless { it.isBlank() || it == "0000" }
    ?: releaseSuffix.find(name)?.groupValues?.get(1)

internal fun MetaPreview.matchesItem(item: IptvVodItem) =
    OnDemandStreams.matches(MetaDetails(id, type, name, releaseInfo = releaseInfo), item)

/** Preserve provider order, including when two playlists reuse the same category ID. */
internal fun vodShelves(
    items: List<IptvVodItem>, categories: List<IptvVodCategory>, tidy: Boolean,
    home: List<HomeCatalogSection> = emptyList(),
): VodShelves {
    if (items.isEmpty()) return VodShelves(emptyList())
    val names = categories.associate { (it.playlistId to it.id) to it.name }
    if (!tidy) {
        val groups = items.groupBy { it.playlistId to it.categoryId }
        return VodShelves((names.keys + groups.keys).mapNotNull { key ->
            val group = groups[key] ?: return@mapNotNull null
            VodShelf(names[key] ?: group.first().playlistName, group)
        })
    }

    val byName = items.groupBy { it.displayTitle.lowercase() }
    val rows = mutableListOf<VodShelf>()
    for (section in home) {
        if (listOf("trending", "popular", "top rated").none { section.title.contains(it, true) }) continue
        val available = section.items.mapNotNull { meta ->
            byName[meta.name.lowercase()]?.firstOrNull { meta.matchesItem(it) }
        }.distinctBy { it.key }
        if (available.isNotEmpty()) rows += VodShelf(section.title, available)
    }
    val latest = items.filter { it.added > 0 }.sortedByDescending { it.added }.take(60)
    if (latest.isNotEmpty()) rows += VodShelf("Recently added", latest)
    if (rows.none { it.label.contains("top rated", true) }) {
        val rated = items.filter { (it.rating?.toDoubleOrNull() ?: 0.0) > 0 }
            .sortedByDescending { it.rating?.toDoubleOrNull() }.take(60)
        if (rated.isNotEmpty()) rows += VodShelf("Top Rated", rated)
    }
    val masks = mutableMapOf<String, Int>()
    val genres = linkedMapOf<String, MutableList<IptvVodItem>>()
    val directors = linkedMapOf<String, MutableList<IptvVodItem>>()
    for (item in items) {
        val text = item.genres?.takeIf(String::isNotBlank) ?: names[item.playlistId to item.categoryId].orEmpty()
        val mask = masks.getOrPut(text) { TidyGenres.fromText(text) or TidyGenres.fromTmdbIds(text) }
        if (mask == 0) genres.getOrPut("Other") { mutableListOf() }.add(item)
        for (genre in TidyGenres.ALL) {
            if (mask and genre.mask != 0) genres.getOrPut(genre.en) { mutableListOf() }.add(item)
        }
        item.director?.split(',', ';')?.map { it.trim() }?.distinct()?.forEach { name ->
            if (name.length > 2 && name !in listOf("N/A", "Unknown", "null")) {
                directors.getOrPut(name) { mutableListOf() }.add(item)
            }
        }
    }
    return VodShelves(rows,
        (TidyGenres.ALL.map { it.en } + "Other").mapNotNull { name -> genres[name]?.let { VodShelf(name, it) } },
        directors.entries.filter { it.value.size > 1 }.sortedByDescending { it.value.size }.map { VodShelf(it.key, it.value) })
}

// Use only enabled metadata catalogs. The playable item and all stream credentials stay with the provider.
internal suspend fun vodArtwork(item: IptvVodItem): MetaPreview? {
    val type = if (item.kind == IptvVodKind.MOVIE) "movie" else "series"
    val local = HomeRepository.uiState.value.sections.asSequence().flatMap { it.items.asSequence() }
        .firstOrNull { it.type == type && it.matchesItem(item) }
    if (local != null) return local
    for (addon in AddonRepository.uiState.value.addons.enabledAddons()) {
        val manifest = addon.manifest ?: continue
        val catalog = manifest.catalogs.firstOrNull { catalog ->
            catalog.type == type && catalog.extra.any { it.name == "search" } &&
                catalog.extra.none { it.isRequired && it.name != "search" }
        } ?: continue
        try {
            val match = fetchCatalogPage(manifest.transportUrl, type, catalog.id, search = item.displayTitle)
                .items.firstOrNull { it.matchesItem(item) } ?: continue
            if (!match.banner.isNullOrBlank() && !match.logo.isNullOrBlank()) return match
            val meta = MetaDetailsRepository.fetch(type, match.id) ?: return match
            return match.copy(banner = meta.background ?: match.banner, logo = meta.logo ?: match.logo,
                description = meta.description ?: match.description, genres = meta.genres.ifEmpty { match.genres },
                imdbRating = meta.imdbRating ?: match.imdbRating, status = meta.status ?: match.status,
                runtime = meta.runtime ?: match.runtime, ageRating = meta.ageRating ?: match.ageRating,
                language = meta.language ?: match.language)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline or unavailable catalog. Keep the provider artwork and try the next configured catalog.
        }
    }
    return null
}

@Composable
private fun VodPill(label: String, selected: Boolean, onClick: () -> Unit, extra: @Composable (() -> Unit)? = null) {
    Surface(onClick = onClick, shape = RoundedCornerShape(50),
        color = if (selected) Color.White else Color.Black.copy(alpha = 0.54f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = if (selected) Color.Black else Color.White, maxLines = 1,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            extra?.invoke()
        }
    }
}

@Composable
internal fun TvVodBrowser(
    state: IptvUiState, kind: IptvVodKind, onKind: (IptvVodKind) -> Unit,
    onDownloads: () -> Unit, onSettings: () -> Unit, onGrid: () -> Unit,
    onDetails: (IptvVodItem) -> Unit = IptvRepository::openVodDetails,
    artworkFor: suspend (IptvVodItem) -> MetaPreview? = ::vodArtwork,
) {
    val profile = ProfileRepository.activeProfileId
    var tidy by rememberSaveable(profile) { mutableStateOf(false) }
    var playlist by rememberSaveable(profile) { mutableStateOf<String?>(null) }
    var searching by rememberSaveable(profile) { mutableStateOf(false) }
    var query by rememberSaveable(profile) { mutableStateOf("") }
    var sourceMenu by remember { mutableStateOf(false) }
    var settingsMenu by remember { mutableStateOf(false) }
    var folder by remember(kind, playlist, tidy) { mutableStateOf<String?>(null) }
    val sources: Map<String, String> = remember(state.playlists, state.vodstackSources, state.vodCategories) {
        buildMap {
            state.playlists.filter { it.enabled && it.importVod }.forEach { put(it.id, it.name) }
            state.vodstackSources.forEach { put(it.key, it.name) }
            state.vodCategories.forEach { if (it.playlistId !in this) put(it.playlistId, it.playlistName) }
        }
    }
    val selected = playlist?.takeIf { it in sources }
    val home by HomeRepository.uiState.collectAsState()
    val catalogs = if (tidy) home.sections else emptyList()
    val categories = remember(state.vodCategories, selected, kind) {
        state.vodCategories.filter { it.kind == kind && (selected == null || it.playlistId == selected) }
    }
    val scoped by produceState<List<IptvVodItem>?>(null, state.vodItems, categories, kind, selected) {
        value = null
        value = withContext(Dispatchers.Default) {
            val groups = categories.associateBy { "${it.playlistId}|${it.id}" }
            state.vodItems.filter {
                it.kind == kind && (selected == null || selected == it.playlistId) && providerVodCategoryAllowed(groups, it)
            }
        }
    }
    val shelves by produceState<VodShelves?>(null, scoped, categories, tidy, catalogs) {
        value = null
        val list = scoped ?: return@produceState
        value = withContext(Dispatchers.Default) { vodShelves(list, categories, tidy, catalogs) }
    }
    val current = shelves
    val openFolder = folder?.let { entry -> current?.let { (it.genres + it.directors).firstOrNull { f -> f.label == entry } } }
    val rows = openFolder?.let { listOf(it) } ?: current?.rows.orEmpty()
    var highlighted by remember(rows) { mutableStateOf(rows.firstOrNull()?.items?.firstOrNull()) }
    val item = highlighted
    val metadata by produceState<MetaPreview?>(null, item, searching, profile, state.vodDetails != null) {
        value = null
        if (item == null || searching || state.vodDetails != null) return@produceState
        delay(450L)
        value = withContext(Dispatchers.Default) { withTimeoutOrNull(6000L) { artworkFor(item) } }
    }
    val artwork = metadata?.takeIf { item != null && it.matchesItem(item) }
    val landscape = artwork?.banner ?: artwork?.landscapePoster ?: item?.backdrop
    fun closeSearch() { searching = false; query = "" }
    if (searching || openFolder != null) PlatformBackHandler(enabled = state.vodDetails == null) {
        if (searching) closeSearch() else folder = null
    }
    LaunchedEffect(searching, query, kind, selected, state.vodstackSources) {
        IptvRepository.searchVodStack(kind, if (searching) query else "", selected)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF0D0D0D))) {
        val inset = (maxWidth * 0.04f).coerceIn(18.dp, 62.dp)
        val posterHeight = minOf(maxHeight * 0.326f, maxWidth * 0.23f).coerceIn(130.dp, 360.dp)
        val heroHeight = maxHeight * 0.47f
        if (!searching && item != null) {
            val image = landscape ?: item.logo
            Box(Modifier.fillMaxWidth().height(heroHeight + 80.dp)) {
                if (image != null) NuvioAsyncImage(model = image, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxHeight().fillMaxWidth(0.79f).align(Alignment.CenterEnd))
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                    0.23f to Color(0xFF0D0D0D), 0.47f to Color.Black.copy(0.57f), 1f to Color.Transparent))
                    .background(Brush.verticalGradient(0f to Color.Black.copy(0.5f), 0.45f to Color.Transparent, 1f to Color(0xFF0D0D0D))))
            }
        }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = inset, end = inset, top = (this@BoxWithConstraints.maxHeight * 0.04f).coerceAtMost(42.dp)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (openFolder != null) VodPill("‹  Back", false, { folder = null })
                    Box {
                        VodPill(selected?.let { sources[it] } ?: "All playlists", false, { sourceMenu = true }) {
                            Icon(Icons.Filled.KeyboardArrowDown, null, tint = Color.White)
                        }
                        DropdownMenu(sourceMenu, onDismissRequest = { sourceMenu = false }) {
                            DropdownMenuItem(text = { Text("All playlists") }, onClick = { playlist = null; sourceMenu = false })
                            sources.forEach { (id, name) ->
                                DropdownMenuItem(text = { Text(name) }, onClick = { playlist = id; sourceMenu = false })
                            }
                        }
                    }
                    VodPill("Tidy View", false, { tidy = !tidy }) {
                        Switch(checked = tidy, onCheckedChange = null, colors = SwitchDefaults.colors(
                            checkedTrackColor = Color.White, checkedThumbColor = Color.Black,
                            uncheckedTrackColor = Color(0xFF464646), uncheckedThumbColor = Color.White))
                    }
                    VodPill("Movies", kind == IptvVodKind.MOVIE, { onKind(IptvVodKind.MOVIE) })
                    VodPill("Series", kind == IptvVodKind.SERIES, { onKind(IptvVodKind.SERIES) })
                    VodPill("Downloads", false, onDownloads)
                }
                IconButton(onClick = { if (searching) closeSearch() else searching = true },
                    modifier = Modifier.size(58.dp).background(Color.Black.copy(0.5f), RoundedCornerShape(14.dp))) {
                    Icon(if (searching) Icons.Filled.Close else Icons.Filled.Search,
                        if (searching) "Close search" else "Search On Demand", tint = Color.White, modifier = Modifier.size(30.dp))
                }
                Box {
                    IconButton(onClick = { settingsMenu = true },
                        modifier = Modifier.size(58.dp).background(Color.Black.copy(0.5f), RoundedCornerShape(14.dp))) {
                        Icon(Icons.Filled.Tune, "On Demand options", tint = Color.White, modifier = Modifier.size(30.dp))
                    }
                    DropdownMenu(settingsMenu, onDismissRequest = { settingsMenu = false }) {
                        DropdownMenuItem(text = { Text("Browse by category") }, onClick = { settingsMenu = false; onGrid() })
                        DropdownMenuItem(text = { Text("Refresh playlists") }, enabled = !state.refreshing,
                            onClick = { settingsMenu = false; IptvRepository.refreshAll() })
                        DropdownMenuItem(text = { Text("Playlist settings") }, onClick = { settingsMenu = false; onSettings() })
                    }
                }
            }
            when {
                searching -> {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    val results by produceState<List<IptvVodItem>>(emptyList(), query, scoped, state.vodstackSearchItems, kind, selected, categories) {
                        value = emptyList()
                        if (query.trim().length < 2) return@produceState
                        delay(180)
                        value = withContext(Dispatchers.Default) {
                            val remote = state.vodstackSearchItems.filter { it.kind == kind && (selected == null || it.playlistId == selected) }
                            OnDemandStreams.search(remote + scoped.orEmpty(), categories, query, 240)
                        }
                    }
                    Column(Modifier.fillMaxSize().padding(horizontal = inset, vertical = 18.dp)) {
                        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                            placeholder = { Text(if (kind == IptvVodKind.MOVIE) "Search movies" else "Search series") },
                            modifier = Modifier.fillMaxWidth().focusRequester(focus), shape = RoundedCornerShape(16.dp))
                        Spacer(Modifier.height(16.dp))
                        if (results.isEmpty()) Text(if (query.trim().length < 2) "Enter at least 2 characters" else "No matches",
                            color = Color.LightGray)
                        LazyVerticalGrid(columns = GridCells.Adaptive(155.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            items(results, key = { it.key }) { result ->
                                Column {
                                    IptvVodCard(result) { onDetails(result) }
                                    Text(result.playlistName, color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                current == null || (scoped.isNullOrEmpty() && (state.refreshing || state.vodstackLoading)) ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                rows.isEmpty() && current.genres.isEmpty() ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Nothing here yet.", color = Color.White) }
                else -> {
                    Column(Modifier.fillMaxWidth(0.49f).height((heroHeight - 92.dp).coerceAtLeast(80.dp))
                        .padding(start = inset, bottom = 14.dp), verticalArrangement = Arrangement.Bottom) {
                        if (item != null) {
                            val title = artwork?.name ?: item.displayTitle
                            if (artwork?.logo != null) NuvioAsyncImage(model = artwork.logo, contentDescription = title,
                                alignment = Alignment.BottomStart, contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth(0.74f).height((heroHeight * 0.30f).coerceAtMost(140.dp)))
                            else Text(title, color = Color.White, style = MaterialTheme.typography.headlineLarge,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(10.dp))
                            Text(listOfNotNull(if (kind == IptvVodKind.MOVIE) "Movie" else "Series",
                                artwork?.genres?.firstOrNull() ?: item.genres?.substringBefore(','),
                                item.displayYear ?: artwork?.releaseInfo, artwork?.imdbRating?.let { "IMDb $it" }
                                    ?: item.rating?.takeIf { (it.toDoubleOrNull() ?: 0.0) > 0 }?.let { "★ $it" })
                                .joinToString("  •  "), color = Color.LightGray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val plot = artwork?.description ?: item.description
                            if (!plot.isNullOrBlank() && heroHeight >= 265.dp) {
                                Spacer(Modifier.height(10.dp))
                                Text(plot, color = Color.White, maxLines = if (heroHeight > 335.dp) 3 else 2,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        } else Text("Tidy View", color = Color.White, style = MaterialTheme.typography.headlineLarge)
                    }
                    key(kind, selected, tidy, openFolder?.label) {
                        LazyColumn(Modifier.fillMaxSize().padding(start = inset), verticalArrangement = Arrangement.spacedBy(26.dp)) {
                            items(rows) { shelf ->
                                Text(shelf.label, color = Color.White, style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.padding(bottom = 14.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    items(shelf.items, key = { it.key }) { entry ->
                                        val active = entry.key == item?.key
                                        val expanded = tidy && active && !landscape.isNullOrBlank()
                                        val width by animateDpAsState(if (expanded) posterHeight * (16f / 9f) else posterHeight * (2f / 3f))
                                        val model = if (expanded) landscape else if (active) artwork?.poster ?: entry.logo else entry.logo
                                        Surface(onClick = { highlighted = entry; onDetails(entry) },
                                            modifier = Modifier.height(posterHeight).width(width).tvPreview { highlighted = entry },
                                            shape = RoundedCornerShape(16.dp), color = Color(0xFF222222),
                                            border = if (active) BorderStroke(3.dp, Color.White) else null) {
                                            Box(contentAlignment = Alignment.Center) {
                                                if (!model.isNullOrBlank()) NuvioAsyncImage(model = model, contentDescription = entry.name,
                                                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                                else Text(entry.name, Modifier.padding(12.dp), color = Color.White, maxLines = 4)
                                                if (expanded && artwork?.logo != null) NuvioAsyncImage(model = artwork.logo, contentDescription = null,
                                                    modifier = Modifier.align(Alignment.BottomStart).padding(16.dp).fillMaxWidth(0.58f).fillMaxHeight(0.35f),
                                                    alignment = Alignment.BottomStart, contentScale = ContentScale.Fit)
                                            }
                                        }
                                    }
                                }
                            }
                            if (openFolder == null) for ((label, folders) in listOf("Genres" to current.genres, "Directors" to current.directors)) {
                                if (folders.isNotEmpty()) item {
                                    Text(label, color = Color.White, style = MaterialTheme.typography.titleLarge)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                        items(folders, key = { it.label }) { entry ->
                                            Surface(onClick = { folder = entry.label }, color = Color(0xFF272834),
                                                shape = RoundedCornerShape(16.dp), modifier = Modifier.padding(top = 14.dp).width(225.dp).height(126.dp)) {
                                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.Bottom) {
                                                    Text(entry.label, color = Color.White, fontWeight = FontWeight.Bold)
                                                    Text("${entry.items.size} titles", color = Color.LightGray)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
