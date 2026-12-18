package com.nuvio.app.features.search

import nuvio.composeapp.generated.resources.restricted_source_setup
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.core.build.AppFeaturePolicy
import androidx.compose.ui.input.key.*
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.ui.graphics.Color
import com.nuvio.app.features.iptv.IptvRepository
import com.nuvio.app.features.iptv.VodDetailsOverlay
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.nuvio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.controller.ControllerFocusZone
import com.nuvio.app.controller.ControllerManager
import com.nuvio.app.controller.controllerFocusable
import com.nuvio.app.controller.ControllerFocusEngine
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioNetworkOfflineCard
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.nuvioConsumePointerEvents
import com.nuvio.app.core.ui.rememberPosterCardStyleUiState
import com.nuvio.app.core.ui.withDuplicateSafeLazyKeys
import com.nuvio.app.core.ui.ScreenActivityEffect
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.firstEnabledManifestError
import com.nuvio.app.features.addons.hasPendingEnabledManifests
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.buildAddonCatalogRefreshSignature
import com.nuvio.app.features.home.components.HomeCatalogRowSection
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.home.components.homeSectionHorizontalPaddingForWidth
import com.nuvio.app.features.home.components.HomeSkeletonRow
import com.nuvio.app.core.ui.posterGridColumnCountForCatalogWidth
import com.nuvio.app.features.home.components.posterGridColumnCountForWidth
import com.nuvio.app.isDesktop
import com.nuvio.app.features.watched.WatchedRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_nav_search
import nuvio.composeapp.generated.resources.home_empty_no_sources_title
import nuvio.composeapp.generated.resources.search_empty_no_sources_message
import nuvio.composeapp.generated.resources.compose_search_clear
import nuvio.composeapp.generated.resources.compose_search_discover_title
import nuvio.composeapp.generated.resources.compose_search_empty_failed_message
import nuvio.composeapp.generated.resources.compose_search_empty_failed_title
import nuvio.composeapp.generated.resources.compose_search_empty_no_results_message
import nuvio.composeapp.generated.resources.compose_search_empty_no_results_title
import nuvio.composeapp.generated.resources.compose_search_empty_no_search_catalogs_message
import nuvio.composeapp.generated.resources.compose_search_empty_no_search_catalogs_title
import nuvio.composeapp.generated.resources.compose_search_placeholder
import nuvio.composeapp.generated.resources.compose_search_recent_searches
import nuvio.composeapp.generated.resources.compose_search_remove_recent_search
import org.jetbrains.compose.resources.stringResource

@Composable
fun SearchScreen(
    modifier: Modifier = Modifier,
    topChromePadding: Dp? = null,
    listState: LazyListState = rememberLazyListState(),
    onPosterClick: ((MetaPreview) -> Unit)? = null,
    onPosterLongClick: ((MetaPreview) -> Unit)? = null,
    searchFocusRequestCount: Int = 0,
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
    onPlay: ((PlayerLaunch) -> Unit)? = null,
) {
    val focusRequester = remember { FocusRequester() }
    var isSearchFocused by remember { mutableStateOf(false) }
    // Desktop transfers focus on mouse-down. Keep the list mounted until the click completes.
    var recentOpen by remember { mutableStateOf(false) }

    ScreenActivityEffect(listState) { screenActive ->
        if (!screenActive) {
            recentOpen = false
            isSearchFocused = false
            if (!isDesktop) focusRequester.freeFocus()
            listState.stopScroll()
        }
    }

    var handledFocusRequests by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        AddonRepository.initialize()
        WatchedRepository.ensureLoaded()
        SearchHistoryRepository.ensureLoaded()
    }

    val serversUiState by remember {
        ServerRepository.ensureLoaded()
        ServerRepository.uiState
    }.collectAsStateWithLifecycle()
    val addonsUiState by AddonRepository.uiState.collectAsStateWithLifecycle()
    val uiState by SearchRepository.uiState.collectAsStateWithLifecycle()
    val discoverUiState by SearchRepository.discoverUiState.collectAsStateWithLifecycle()
    val homeCatalogSettingsUiState by remember {
        HomeCatalogSettingsRepository.snapshot()
        HomeCatalogSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val recentSearches by SearchHistoryRepository.uiState.collectAsStateWithLifecycle()
    val watchedUiState by WatchedRepository.uiState.collectAsStateWithLifecycle()
    val fullyWatchedSeriesKeys by WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()
    val networkStatusUiState by NetworkStatusRepository.uiState.collectAsStateWithLifecycle()
    val iptv by IptvRepository.uiState.collectAsStateWithLifecycle()
    var showingVod by remember { mutableStateOf(false) }
    var voiceHint by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val active = com.nuvio.app.core.ui.LocalScreenActive.current
    val liveEnabled = isDesktop && active && onPlay != null && !showingVod
    val live = rememberLiveResults(iptv, query, liveEnabled)
    val preview = remember(query, liveEnabled, iptv.playlists, iptv.streamFormat, iptv.searchPreview) { SearchPreview() }
    val previewChannel = preview.channel?.takeIf { channel -> live.hits.any { it.channel == channel } }
    LaunchedEffect(previewChannel) {
        if (previewChannel == null) preview.select(null)
    }
    val firstLive = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    var liveLimit by remember(query, iptv.searchResultsView) { mutableStateOf(12) }
    val vodResults by androidx.compose.runtime.produceState(
        emptyList<com.nuvio.app.features.iptv.IptvVodItem>(), query, iptv.vodItems, iptv.vodCategories, onPlay != null,
    ) {
        value = emptyList()
        val text = query.trim()
        if (onPlay == null || text.length < 2) return@produceState
        delay(160)
        value = withContext(Dispatchers.Default) {
            com.nuvio.app.features.iptv.OnDemandStreams.search(iptv.vodItems, iptv.vodCategories, text)
        }
    }
    fun focusFirstMatch(): Boolean {
        val id = live.hits.firstOrNull()?.let { "live_search_${it.channel.key}" }
            ?: vodResults.firstOrNull()?.let { "vod_search_${it.key}" }
            ?: return false
        return ControllerFocusEngine.requestFocus(id)
    }
    var discoverOpen by rememberSaveable { mutableStateOf(false) }
    var lastRequestedQuery by rememberSaveable { mutableStateOf<String?>(null) }
    var observedOfflineState by remember { mutableStateOf(false) }
    val discoverInFocus by remember(query, listState) {
        derivedStateOf {
            query.isBlank() && listState.firstVisibleItemIndex > 0
        }
    }

    ScreenActivityEffect(scrollToTopRequests) { screenActive ->
        if (!screenActive) return@ScreenActivityEffect
        scrollToTopRequests.collect {
            listState.animateScrollToItem(0)
        }
    }

    val addonRefreshKey = remember(addonsUiState.addons) {
        buildAddonCatalogRefreshSignature(addonsUiState.addons)
    }
    val addonManifestsLoading = addonsUiState.addons.hasPendingEnabledManifests()

    ScreenActivityEffect(serversUiState.revision, addonRefreshKey, homeCatalogSettingsUiState.hideUnreleasedContent) { screenActive ->
        if (!screenActive) return@ScreenActivityEffect
        SearchRepository.refreshDiscover(addonsUiState.addons)
    }

    ScreenActivityEffect(query, serversUiState.revision, addonRefreshKey, homeCatalogSettingsUiState.hideUnreleasedContent) { screenActive ->
        if (!screenActive) return@ScreenActivityEffect
        val normalizedQuery = query.trim()
        if (normalizedQuery.isBlank() || (isDesktop && normalizedQuery.length < 2)) {
            lastRequestedQuery = null
            SearchRepository.clear()
        } else {
            delay(350)
            if (isDesktop) listState.scrollToItem(0)
            lastRequestedQuery = normalizedQuery
            SearchRepository.search(
                query = normalizedQuery,
                addons = addonsUiState.addons,
            )
        }
    }

    ScreenActivityEffect(listState, query, discoverOpen, discoverUiState.canLoadMore, discoverUiState.isLoading) { screenActive ->
        if (!screenActive || query.isNotBlank() || (isDesktop && !discoverOpen)) return@ScreenActivityEffect

        snapshotFlow { listState.layoutInfo }
            .map { layoutInfo ->
                val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                lastVisible >= layoutInfo.totalItemsCount - 4
            }
            .distinctUntilChanged()
            .filter { it && discoverUiState.canLoadMore && !discoverUiState.isLoading }
            .collect {
                SearchRepository.loadMoreDiscover()
            }
    }

    ScreenActivityEffect(query, lastRequestedQuery, uiState.isLoading, uiState.sections, vodResults.isNotEmpty(), live.hits.isNotEmpty()) { screenActive ->
        if (!screenActive) return@ScreenActivityEffect
        val normalizedQuery = query.trim()
        if (normalizedQuery.isBlank()) return@ScreenActivityEffect
        if (lastRequestedQuery != normalizedQuery) return@ScreenActivityEffect
        if (live.hits.isEmpty() && vodResults.isEmpty() && (uiState.isLoading || uiState.sections.isEmpty())) return@ScreenActivityEffect
        if (isDesktop) delay(1200)
        SearchHistoryRepository.recordSearch(normalizedQuery)
    }

    ScreenActivityEffect(networkStatusUiState.condition, query, addonRefreshKey) { screenActive ->
        if (!screenActive) return@ScreenActivityEffect
        when (networkStatusUiState.condition) {
            NetworkCondition.NoInternet,
            NetworkCondition.ServersUnreachable,
            -> {
                observedOfflineState = true
            }

            NetworkCondition.Online -> {
                if (!observedOfflineState) return@ScreenActivityEffect
                observedOfflineState = false

                val normalizedQuery = query.trim()
                if (normalizedQuery.isBlank()) {
                    SearchRepository.refreshDiscover(
                        addons = addonsUiState.addons,
                        forceRefresh = true,
                    )
                } else if (!isDesktop || normalizedQuery.length >= 2) {
                    SearchRepository.search(
                        query = normalizedQuery,
                        addons = addonsUiState.addons,
                        forceRefresh = true,
                    )
                }
            }

            NetworkCondition.Unknown,
            NetworkCondition.Checking,
            -> Unit
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
    ) {
        val posterCardStyle = rememberPosterCardStyleUiState()
        val discoverColumns = remember(maxWidth, maxHeight, posterCardStyle.widthDp, isDesktop) {
            if (isDesktop) {
                posterGridColumnCountForCatalogWidth(
                    screenWidth = maxWidth,
                    basePosterWidthDp = posterCardStyle.widthDp,
                )
            } else {
                posterGridColumnCountForWidth(maxWidth)
            }
        }
        val homeSectionPadding = remember(maxWidth) {
            homeSectionHorizontalPaddingForWidth(maxWidth.value)
        }
        val headerTitle = when {
            query.isNotBlank() -> stringResource(Res.string.compose_nav_search)
            discoverInFocus -> stringResource(Res.string.compose_search_discover_title)
            else -> stringResource(Res.string.compose_nav_search)
        }

        NuvioScreen(
            horizontalPadding = 0.dp,
            topPadding = if (topChromePadding != null) 0.dp else null,
            listState = listState,
            modifier = Modifier.fillMaxSize(),
        ) {
        stickyHeader {
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(MaterialTheme.colorScheme.background)
                        .nuvioConsumePointerEvents(),
                )
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (!isDesktop) NuvioScreenHeader(
                        title = headerTitle,
                        modifier = Modifier.padding(horizontal = 16.dp),
                        topPadding = topChromePadding,
                    )
                    androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = if (isDesktop) 52.dp else 20.dp)
                        .padding(top = if (isDesktop) topChromePadding ?: 10.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (isDesktop) IconButton(modifier = Modifier.size(68.dp).background(Color(0xFF242424), RoundedCornerShape(16.dp)), onClick = {
                            recentOpen = false
                            voiceHint = false
                            discoverOpen = !discoverOpen
                            query = ""
                            focusRequester.freeFocus()
                        }) {
                            Icon(if (discoverOpen) Icons.Rounded.Search else Icons.Rounded.Explore,
                                if (discoverOpen) "Search" else "Open discover", tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                        if (isDesktop) IconButton(
                            modifier = Modifier.size(68.dp).background(Color(0xFF242424), RoundedCornerShape(16.dp)),
                            onClick = {
                                discoverOpen = false
                                focusRequester.requestFocus()
                                voiceHint = true
                            },
                        ) {
                            Icon(Icons.Rounded.Mic, "Voice typing instructions", tint = Color.White, modifier = Modifier.size(30.dp))
                    }
                        ScreenActivityEffect(searchFocusRequestCount) { screenActive ->
                            if (screenActive && (isDesktop || searchFocusRequestCount > 0)) {
                                val fresh = searchFocusRequestCount > handledFocusRequests
                                handledFocusRequests = searchFocusRequestCount
                                if (fresh || !ControllerManager.isNavigationActive.value) {
                                    focusRequester.requestFocus()
                                }
                            }
                        }
                        NuvioInputField(
                            value = query,
                            onValueChange = {
                                if (!isDesktop) focusRequester.captureFocus()
                                discoverOpen = false
                                voiceHint = false
                                if (isDesktop) ControllerFocusEngine.requestFocus("search_input_field", triggerScroll = false)
                                query = it
                            },
                            placeholder = when {
                                !isDesktop -> stringResource(Res.string.compose_search_placeholder)
                                iptv.channels.isNotEmpty() && onPlay != null -> "Search channels, programs, movies & series"
                                else -> "Search movies & series"
                            },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                            shape = RoundedCornerShape(if (isDesktop) 16.dp else NuvioTokens.Radius.xl),
                            tvSearch = isDesktop,
                            modifier = Modifier.then(if (isDesktop) Modifier.height(68.dp) else Modifier)
                                .onPreviewKeyEvent { event ->
                                    if (live.hits.isNotEmpty() && event.type == KeyEventType.KeyDown &&
                                        (event.key == Key.DirectionDown || event.key == Key.Enter)) {
                                        scope.launch {
                                            listState.scrollToItem(0)
                                            androidx.compose.runtime.withFrameNanos { }
                                            runCatching { firstLive.requestFocus() }
                                        }
                                        true
                                    } else false
                                }
                                .focusRequester(focusRequester)
                                .controllerFocusable(
                                    id = "search_input_field",
                                    zone = ControllerFocusZone.Content,
                                    groupKey = "search_header",
                                    isTextInput = true,
                                    selectLabel = "Search",
                                    hideFocusRing = isDesktop,
                                    onMoveDown = { isDesktop && focusFirstMatch() },
                                    onFocused = { if (isDesktop) focusRequester.requestFocus() },
                                    secondaryActionLabel = stringResource(Res.string.compose_search_clear),
                                    onSecondaryAction = if (isDesktop && query.isNotEmpty()) {
                                        { query = "" }
                                    } else null,
                                    onSelect = { focusRequester.requestFocus() },
                                )
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        recentOpen = true
                                        if (isDesktop) ControllerFocusEngine.requestFocus("search_input_field", triggerScroll = false)
                                    }
                                    isSearchFocused = it.isFocused
                                    if (!isDesktop && query.isNotBlank()) focusRequester.captureFocus()
                                },
                            trailingContent = if (query.isNotBlank()) {
                                {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(Res.string.compose_search_clear),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                    if (previewChannel != null && onPlay != null) SearchPreviewBar(preview, previewChannel, onPlay)
                    if (voiceHint) Text("Press Windows + H to start voice typing.", color = Color.White,
                        modifier = Modifier.padding(start = 52.dp, top = 8.dp))
                    androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(14.dp))
                }
            }
        }

        if (query.isBlank() || (isDesktop && query.trim().length < 2)) {
            if ((if (isDesktop) recentOpen else isSearchFocused) && recentSearches.isNotEmpty() && !discoverOpen) {
                if (!isDesktop) focusRequester.captureFocus()
                item(key = "recent_searches") {
                    SearchRecentSection(
                        recentSearches = recentSearches,
                        onSearchPress = { recentQuery -> recentOpen = false; query = recentQuery },
                        onRemoveSearch = SearchHistoryRepository::removeSearch,
                    )
                }
            }
                if (isDesktop && !discoverOpen && (!recentOpen || recentSearches.isEmpty())) {
                    item(key = "search_prompt") {
                        Column(Modifier.fillMaxWidth().padding(top = this@BoxWithConstraints.maxHeight * 0.30f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.Search, null, tint = Color(0xFF888888), modifier = Modifier.size(86.dp))
                            Spacer(Modifier.height(16.dp))
                            Text("Start Searching", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                            Text("Enter at least 2 characters", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else if (!isDesktop || discoverOpen) discoverContent(
                    state = discoverUiState,
                    isSourceLoading = addonManifestsLoading,
                    columns = discoverColumns,
                    networkCondition = networkStatusUiState.condition,
                    onTypeSelected = SearchRepository::selectDiscoverType,
                    onCatalogSelected = SearchRepository::selectDiscoverCatalog,
                    onGenreSelected = SearchRepository::selectDiscoverGenre,
                    onRetry = {
                        NetworkStatusRepository.requestRefresh(force = true)
                        if (addonsUiState.addons.firstEnabledManifestError() != null) {
                            AddonRepository.refreshAll()
                        } else {
                            SearchRepository.refreshDiscover(
                                addons = addonsUiState.addons,
                                forceRefresh = true,
                            )
                        }
                    },
                    watchedKeys = watchedUiState.watchedKeys,
                    fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                    onPosterClick = onPosterClick,
                    onPosterLongClick = onPosterLongClick,
                )
            } else {
                val normalizedQuery = query.trim()
                if (onPlay != null && live.hits.isNotEmpty()) liveSearchRows(
                    results = live, view = iptv.searchResultsView, padding = homeSectionPadding,
                    columns = (this@BoxWithConstraints.maxWidth.value / 390).toInt().coerceIn(1, 3),
                    limit = liveLimit, favorites = iptv.favorites, playing = previewChannel?.key,
                    first = firstLive, onView = IptvRepository::setSearchResultsView, onMore = { liveLimit += 24 },
                    onSelect = { channel ->
                        if (!iptv.searchPreview || previewChannel == channel) preview.watch(channel, onPlay)
                        else preview.select(channel)
                    },
                    onWatch = { preview.watch(it, onPlay) },
                )
                if (vodResults.isNotEmpty()) item(key = "on-demand-results") {
                    Column(Modifier.padding(horizontal = homeSectionPadding, vertical = 10.dp)) {
                        Text("On Demand", color = Color.White, style = MaterialTheme.typography.titleLarge)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(vodResults, key = { it.key }) { item ->
                                val openDetails = {
                                    showingVod = true
                                    IptvRepository.openVodDetails(item)
                                }
                                Column(Modifier.width(156.dp)
                                    .controllerFocusable("vod_search_${item.key}", ControllerFocusZone.Content,
                                        groupKey = "vod_search", onSelect = openDetails)
                                    .clickable(onClick = openDetails).padding(5.dp)) {
                                    NuvioAsyncImage(model = item.logo, contentDescription = item.name,
                                        modifier = Modifier.fillMaxWidth().height(196.dp))
                                    Text(item.name, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(listOf(if (item.kind == com.nuvio.app.features.iptv.IptvVodKind.SERIES) "Series" else "Movie",
                                        item.year, item.playlistName).filterNotNull().joinToString(" · "),
                                        color = MaterialTheme.nuvio.colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                val isWaitingForSearch = normalizedQuery.isNotBlank() && lastRequestedQuery != normalizedQuery
                when {
                    isWaitingForSearch -> {
                        items(2) {
                            HomeSkeletonRow(
                                horizontalPadding = homeSectionPadding,
                            )
                        }
                    }

                    (uiState.isLoading || addonManifestsLoading) && uiState.sections.isEmpty() -> {
                        items(2) {
                            HomeSkeletonRow(
                                horizontalPadding = homeSectionPadding,
                            )
                        }
                    }

                    uiState.sections.isEmpty() && vodResults.isEmpty() && live.hits.isEmpty() -> {
                        item {
                            SearchEmptyStateCard(
                                reason = uiState.emptyStateReason,
                                errorMessage = uiState.errorMessage,
                                networkCondition = networkStatusUiState.condition,
                                onRetry = {
                                    if (normalizedQuery.isNotBlank()) {
                                        NetworkStatusRepository.requestRefresh(force = true)
                                        if (addonsUiState.addons.firstEnabledManifestError() != null) {
                                            AddonRepository.refreshAll()
                                        } else {
                                            SearchRepository.search(
                                                query = normalizedQuery,
                                                addons = addonsUiState.addons,
                                                forceRefresh = true,
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.padding(horizontal = homeSectionPadding),
                            )
                        }
                    }

                    else -> {
                        items(
                            items = uiState.sections.withDuplicateSafeLazyKeys { section -> section.key },
                            key = { section -> section.lazyKey },
                        ) { keyedSection ->
                            val section = keyedSection.value
                            HomeCatalogRowSection(
                                section = section,
                                modifier = Modifier.padding(bottom = 12.dp),
                                watchedKeys = watchedUiState.watchedKeys,
                                fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                                onPosterClick = onPosterClick,
                                onPosterLongClick = onPosterLongClick,
                            )
                        }
                        if (uiState.isLoading) {
                            item(key = "search_loading_more") {
                                HomeSkeletonRow(
                                    horizontalPadding = homeSectionPadding,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (showingVod && onPlay != null && com.nuvio.app.core.ui.LocalScreenActive.current) iptv.vodDetails?.let { details ->
            val close = { showingVod = false; IptvRepository.closeVodDetails() }
            PlatformBackHandler(enabled = true, onBack = close)
            VodDetailsOverlay(details, iptv.loadingVodDetails, onClose = close, onPlay = onPlay, onOpenCatalog = onPosterClick)
        }
    }
}

@Composable
private fun SearchEmptyStateCard(
    reason: SearchEmptyStateReason?,
    errorMessage: String?,
    networkCondition: NetworkCondition,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (
        reason == SearchEmptyStateReason.RequestFailed &&
        (networkCondition == NetworkCondition.NoInternet || networkCondition == NetworkCondition.ServersUnreachable)
    ) {
        NuvioNetworkOfflineCard(
            condition = networkCondition,
            modifier = modifier,
            onRetry = onRetry,
        )
        return
    }

    val title: String
    val message: String

    when (reason) {
        SearchEmptyStateReason.NoActiveAddons -> {
            title = stringResource(Res.string.home_empty_no_sources_title)
            message = stringResource(if (AppFeaturePolicy.sourceLibraryOnly) Res.string.restricted_source_setup else Res.string.search_empty_no_sources_message)
        }

        SearchEmptyStateReason.NoSearchCatalogs -> {
            title = stringResource(Res.string.compose_search_empty_no_search_catalogs_title)
            message = stringResource(Res.string.compose_search_empty_no_search_catalogs_message)
        }

        SearchEmptyStateReason.RequestFailed -> {
            title = stringResource(Res.string.compose_search_empty_failed_title)
            message = errorMessage ?: stringResource(Res.string.compose_search_empty_failed_message)
        }

        SearchEmptyStateReason.NoResults, null -> {
            title = stringResource(Res.string.compose_search_empty_no_results_title)
            message = stringResource(Res.string.compose_search_empty_no_results_message)
        }
    }

    HomeEmptyStateCard(
        modifier = modifier,
        title = title,
        message = message,
        actionLabel = if (reason == SearchEmptyStateReason.RequestFailed) {
            stringResource(Res.string.action_retry)
        } else {
            null
        },
        onActionClick = if (reason == SearchEmptyStateReason.RequestFailed) onRetry else null,
    )
}

@Composable
private fun SearchRecentSection(
    recentSearches: List<String>,
    onSearchPress: (String) -> Unit,
    onRemoveSearch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(Res.string.compose_search_recent_searches),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(modifier = Modifier.height(4.dp))
        recentSearches.forEach { recentQuery ->
            SearchRecentRow(
                query = recentQuery,
                onSearchPress = { onSearchPress(recentQuery) },
                onRemovePress = { onRemoveSearch(recentQuery) },
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
    }
}

@Composable
internal fun SearchRecentRow(
    query: String,
    onSearchPress: () -> Unit,
    onRemovePress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusProperties { canFocus = !isDesktop }
            .clickable(onClick = onSearchPress)
            .padding(vertical = 2.dp)
            .background(
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(16.dp),
            )
            .padding(start = 2.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = query,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(
            onClick = onRemovePress,
            modifier = Modifier.focusProperties { canFocus = !isDesktop },
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(Res.string.compose_search_remove_recent_search),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
