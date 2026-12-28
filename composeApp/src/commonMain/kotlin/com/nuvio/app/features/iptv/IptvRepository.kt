package com.nuvio.app.features.iptv

import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.sync.LiveTvCloudSetup
import com.nuvio.app.core.sync.LiveTvCloudSetupClient
import com.nuvio.app.core.sync.patchSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.shouldPushAddonsToServer
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// Credentials and guide URLs belong in the encrypted account setup, never the
// ordinary per-profile preferences blob.
@kotlinx.serialization.Serializable
internal data class IptvPreferences(
    val favorites: Set<String> = emptySet(),
    val hiddenGroups: Set<String> = emptySet(),
    val hiddenChannels: Set<String> = emptySet(),
    val streamFormat: IptvStreamFormat = IptvStreamFormat.AUTO,
    val searchResultsView: String = "cards",
    val searchPreview: Boolean = true,
    val bufferSeconds: Int = 60,
)

internal data class IptvUiState(
    val loaded: Boolean = false,
    val refreshing: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    val sourceErrors: Map<String, String> = emptyMap(),
    val playlists: List<IptvPlaylist> = emptyList(),
    val epgSources: List<IptvEpgSource> = emptyList(),
    val groups: List<IptvGroup> = emptyList(),
    val channels: List<IptvChannel> = emptyList(),
    val programmes: Map<String, List<IptvProgramme>> = emptyMap(),
    val vodCategories: List<IptvVodCategory> = emptyList(),
    val vodItems: List<IptvVodItem> = emptyList(),
    /** VODStack add-ons saved in the account; their movies and series are the primary catalogue. */
    val vodstackSources: List<VodStackSource> = emptyList(),
    val vodstackLoading: Boolean = false,
    /** Results of a VODStack search for the text in the On Demand search box. */
    val vodstackSearchItems: List<IptvVodItem> = emptyList(),
    val vodstackSearchKey: String = "",
    val favorites: Set<String> = emptySet(),
    val pendingFavoriteEdits: List<IptvPendingFavoriteEdit> = emptyList(),
    val favoriteReconciledScope: String? = null,
    val recent: List<String> = emptyList(),
    val hiddenGroups: Set<String> = emptySet(),
    val hiddenChannels: Set<String> = emptySet(),
    val streamFormat: IptvStreamFormat = IptvStreamFormat.AUTO,
    val searchResultsView: String = "cards",
    val searchPreview: Boolean = true,
    val bufferSeconds: Int = 60,
    val selectedPlaylistId: String? = null,
    val selectedGroupId: String = IptvGroup.ALL,
    // Selection within an expanded provider section is independent of the global source filter.
    val selectedGroupPlaylistId: String? = null,
    val selectedChannelKey: String? = null,
    val vodDetails: IptvVodDetails? = null,
    val loadingVodDetails: Boolean = false,
    val lastUpdatedMs: Long = 0L,
) {
    fun channelsIn(groupId: String, playlistFilter: String?): List<IptvChannel> {
        val scoped = if (playlistFilter.isNullOrBlank()) {
            channels
        } else {
            channels.filter { it.playlistId == playlistFilter }
        }
        val visible = scoped.filterNot { channel -> channel.key in hiddenChannels || channel.groupId in hiddenGroups }
        return when (groupId) {
            IptvGroup.ALL -> visible
            IptvGroup.FAVORITES -> visible.filter { it.key in favorites }
            IptvGroup.RECENT -> {
                val order = recent.withIndex().associate { (index, key) -> key to index }
                visible.filter { it.key in order }.sortedBy { order[it.key] }
            }
            else -> visible.filter {
                it.groupId == groupId && (groupId != selectedGroupId || selectedGroupPlaylistId == null ||
                    it.playlistId == selectedGroupPlaylistId)
            }
        }
    }

    fun programmesFor(channel: IptvChannel): List<IptvProgramme> =
        channel.epgChannelId?.let { programmes[it] }.orEmpty()

    fun nowAndNext(channel: IptvChannel, nowMs: Long): Pair<IptvProgramme?, IptvProgramme?> {
        val list = programmesFor(channel)
        if (list.isEmpty()) return null to null
        var current: IptvProgramme? = null
        var next: IptvProgramme? = null
        for (programme in list) {
            if (programme.isLive(nowMs)) {
                current = programme
            } else if (programme.startMs > nowMs) {
                next = programme
                break
            }
        }
        return current to next
    }
}

/**
 * The IPTV feature state. Built only from the user's own sources: nothing is bundled.
 * A refresh downloads the channels, guide and (for Xtream) the provider's movies and
 * series; the setup is kept in the app data folder between launches.
 */
internal object IptvRepository {
    private const val GUIDE_INTERVAL_MS = 12 * 60 * 60 * 1000L
    private const val RECENT_LIMIT = 24
    private const val VODSTACK_ITEM_LIMIT = 4000
    private const val VODSTACK_SEARCH_DEBOUNCE_MS = 300L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(IptvUiState())
    val uiState: StateFlow<IptvUiState> = _state.asStateFlow()

    private var initialized = false
    private var loadedProfile: Int? = null
    private var loadedOwner: String? = null
    private var loadedProfileIdentity: String? = null
    private var authWatcher: Job? = null
    private var profileWatcher: Job? = null
    private var refreshJob: Job? = null
    private var guideJob: Job? = null
    private var refreshQueued = false
    private var guideQueued = false
    private var guideQueuedForce = false
    private var detailsJob: Job? = null
    private var guideUpdatedMs: Map<String, Long> = emptyMap()
    private var vodstackWatcher: Job? = null
    private var vodstackJob: Job? = null
    private var vodstackSearchJob: Job? = null
    private var vodstackSignature: String? = null
    private var vodstackGeneration = 0
    private val favoriteSyncMutex = Mutex()
    private var favoriteSyncJob: Job? = null
    private val favoriteCursors = mutableMapOf<Pair<String, String>, Long>()
    private val favoriteRemote = mutableMapOf<Pair<String, String>, MutableMap<Pair<String, String>, Boolean>>()
    private val favoriteSignatures = mutableMapOf<Pair<String, String>, String>()
    private val favoriteRegisteredSources = mutableSetOf<Pair<String, String>>()
    private val favoriteUuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /** Replaced in tests so the account read can be checked without a network call. */
    internal var cloudSetupLoader: suspend (Int) -> LiveTvCloudSetup? = { LiveTvCloudSetupClient.load(it) }

    private fun storageOwner(): String? = when (val auth = AuthRepository.state.value) {
        AuthState.Loading -> null
        is AuthState.Authenticated -> if (auth.isAnonymous) "guest" else auth.userId
        AuthState.Unauthenticated -> "guest"
    }

    private fun storageProfileIdentity(): String? =
        ProfileRepository.state.value.activeProfile?.id?.takeIf { it.isNotBlank() }

    private fun watchAccount() {
        if (authWatcher?.isActive == true) return
        authWatcher = scope.launch {
            AuthRepository.state.collect {
                if (storageOwner() != loadedOwner) reloadForProfile()
            }
        }
    }

    private fun watchProfileIdentity() {
        if (profileWatcher?.isActive == true) return
        profileWatcher = scope.launch {
            ProfileRepository.state.collect {
                if (storageProfileIdentity() != loadedProfileIdentity) reloadForProfile()
            }
        }
    }

    fun ensureLoaded() {
        val owner = storageOwner()
        val profileIdentity = storageProfileIdentity()
        if (owner == null || profileIdentity == null) {
            if (initialized) reloadForProfile()
            watchAccount()
            watchProfileIdentity()
            return
        }
        if (initialized) {
            if (loadedProfile != ProfileRepository.activeProfileId || loadedOwner != owner ||
                loadedProfileIdentity != profileIdentity) reloadForProfile()
            return
        }
        loadedProfile = ProfileRepository.activeProfileId
        loadedOwner = owner
        loadedProfileIdentity = profileIdentity
        initialized = true
        watchAccount()
        watchProfileIdentity()
        if (favoriteSyncJob?.isActive != true) favoriteSyncJob = scope.launch {
            while (true) {
                try { syncProfileFavorites() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Keep local edits for the next sync attempt. */ }
                delay(30_000L)
            }
        }
        watchVodStack()
        val persisted = readPersisted()
        if (loadedOwner != storageOwner() || loadedProfileIdentity != storageProfileIdentity()) {
            reloadForProfile()
            return
        }
        if (persisted == null) {
            _state.update { it.copy(loaded = true) }
            // A new install has no local file. The account setup is then the only place
            // the sources can come from, so read it before showing the empty state.
            if (AuthRepository.state.value is AuthState.Authenticated) {
                scope.launch { pullCloudSetup() }
            }
            return
        }
        val catalog = runCatching {
            IptvStorage.loadCatalog(ProfileRepository.activeProfileId)
        }.getOrNull()
        if (loadedOwner != storageOwner() || loadedProfileIdentity != storageProfileIdentity()) {
            reloadForProfile()
            return
        }
        val enabledIds = persisted.playlists.filter { it.enabled }.map { it.id }.toSet()
        val channels = catalog?.channels.orEmpty().filter { it.playlistId in enabledIds }
        val guideIds = channels.mapNotNull { it.epgChannelId }.toSet()
        val programmes = catalog?.programmes.orEmpty().filterKeys { it in guideIds }
        guideUpdatedMs = if (programmes.isEmpty()) emptyMap() else persisted.guideUpdatedMs
        _state.update { state ->
            state.copy(
                loaded = true,
                playlists = persisted.playlists,
                epgSources = persisted.epgSources,
                favorites = persisted.favorites,
                pendingFavoriteEdits = persisted.pendingFavoriteEdits,
                favoriteReconciledScope = persisted.favoriteReconciledScope,
                recent = persisted.recent,
                hiddenGroups = persisted.hiddenGroups,
                hiddenChannels = persisted.hiddenChannels,
                streamFormat = persisted.streamFormat,
                searchResultsView = persisted.searchResultsView,
                searchPreview = persisted.searchPreview,
                bufferSeconds = persisted.bufferSeconds,
                selectedChannelKey = persisted.lastChannelKey,
                selectedPlaylistId = persisted.selectedPlaylistId,
                lastUpdatedMs = persisted.lastUpdatedMs,
                channels = channels,
                groups = groupsOf(channels, persisted.hiddenGroups, persisted.hiddenChannels),
                vodItems = catalog?.vodItems.orEmpty().filter { it.playlistId in enabledIds },
                vodCategories = catalog?.vodCategories.orEmpty().filter { it.playlistId in enabledIds },
                programmes = programmes,
            )
        }
        if (refreshJob?.isActive != true && persisted.playlists.any { it.enabled }) {
            // Refresh in the background while the last successful local catalog is visible.
            refreshAll(silent = true)
        }
        // Sources added through the account portal or another Rooster TV app are kept in
        // the backend. Read them here too, not only when the full profile sync runs.
        if (AuthRepository.state.value is AuthState.Authenticated) {
            scope.launch { pullCloudSetup() }
        }
    }

    /** Reloads the local setup after the active profile changes. */
    fun reloadForProfile() {
        refreshJob?.cancel()
        guideJob?.cancel()
        detailsJob?.cancel()
        vodstackJob?.cancel()
        vodstackSearchJob?.cancel()
        refreshJob = null
        guideJob = null
        detailsJob = null
        vodstackJob = null
        vodstackSearchJob = null
        vodstackGeneration += 1
        guideUpdatedMs = emptyMap()
        vodstackWatcher?.cancel()
        vodstackWatcher = null
        vodstackSignature = null
        initialized = false
        loadedOwner = null
        loadedProfileIdentity = null
        _state.value = IptvUiState()
        ensureLoaded()
    }

    /**
     * Reads the account's saved Live TV setup from the backend. The other apps keep the
     * same account copy, so a source or guide added there appears here too.
     */
    internal suspend fun pullCloudSetup(profileId: Int = ProfileRepository.activeProfileId) {
        val owner = storageOwner() ?: return
        val profileIdentity = storageProfileIdentity() ?: return
        if (owner == "guest" || loadedOwner != owner || loadedProfileIdentity != profileIdentity) return
        val showLoading = _state.value.playlists.isEmpty() && _state.value.epgSources.isEmpty()
        if (showLoading) {
            _state.update { it.copy(status = "Loading your IPTV setup from the server…") }
        }
        val setup = try {
            cloudSetupLoader(profileId)
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            if (storageOwner() != owner || loadedOwner != owner ||
                storageProfileIdentity() != profileIdentity || loadedProfileIdentity != profileIdentity) return
            if (showLoading) {
                _state.update {
                    it.copy(
                        status = null,
                        error = "Could not load your IPTV setup from the server. Check your connection.",
                    )
                }
            }
            return
        }
        if (setup == null || ProfileRepository.activeProfileId != profileId ||
            storageOwner() != owner || loadedOwner != owner ||
            storageProfileIdentity() != profileIdentity || loadedProfileIdentity != profileIdentity) {
            if (showLoading) _state.update { it.copy(status = null) }
            return
        }
        applyCloudSetup(setup.playlists, setup.guides)
    }

    /** Cloud sources win; a source this computer added and the account does not have is kept. */
    private fun sameFavoriteProvider(a: IptvPlaylist, b: IptvPlaylist): Boolean =
        a.kind == b.kind && if (a.isXtream) {
            a.server == b.server && a.username == b.username
        } else a.m3uUrl == b.m3uUrl

    private fun applyCloudSetup(cloudPlaylists: List<IptvPlaylist>, cloudGuides: List<IptvEpgSource>) {
        val current = _state.value
        if (cloudPlaylists.isEmpty() && cloudGuides.isEmpty()) {
            if (current.playlists.isEmpty() && current.epgSources.isEmpty()) {
                _state.update { it.copy(status = null) }
            }
            return
        }
        val localById = current.playlists.associateBy { it.id }
        val mergedPlaylists = buildList {
            addAll(
                cloudPlaylists.map { cloud ->
                    localById[cloud.id]?.let { local ->
                        cloud.copy(
                            favoriteSourceId = cloud.favoriteSourceId.ifBlank {
                                local.favoriteSourceId.takeIf { sameFavoriteProvider(local, cloud) }.orEmpty()
                            },
                            expiryMs = local.expiryMs,
                            maxConnections = local.maxConnections,
                            activeConnections = local.activeConnections,
                        )
                    } ?: cloud
                },
            )
            addAll(current.playlists.filterNot { local -> cloudPlaylists.any { it.id == local.id } })
        }
        val mergedGuides = cloudGuides + current.epgSources.filterNot { local ->
            cloudGuides.any { it.id == local.id }
        }
        val changed = mergedPlaylists != current.playlists || mergedGuides != current.epgSources
        _state.update { state ->
            state.copy(
                playlists = mergedPlaylists,
                epgSources = mergedGuides,
                selectedPlaylistId = state.selectedPlaylistId
                    ?.takeIf { id -> mergedPlaylists.any { it.id == id } }
                    ?: mergedPlaylists.firstOrNull()?.id,
                status = null,
            )
        }
        if (!changed) return
        persist()
        refreshAll(silent = true)
    }

    // ----- VODStack --------------------------------------------------------------------

    /**
     * Follows the account's add-ons. The VODStack add-on holds the account's movies and series,
     * so its catalogue is loaded automatically and shown first on On Demand.
     */
    private fun watchVodStack() {
        if (vodstackWatcher?.isActive == true) return
        vodstackWatcher = scope.launch {
            AddonRepository.initialize()
            // Read the account's add-ons from the server only for a real signed-in session, so
            // an anonymous launch cannot replace the local add-on list with an empty answer.
            if (AddonRepository.uiState.value.addons.isEmpty() && shouldPushAddonsToServer(AuthRepository.state.value)) {
                runCatching { AddonRepository.pullFromServer(ProfileRepository.activeProfileId) }
            }
            AddonRepository.awaitManifestsLoaded()
            AddonRepository.uiState.collect { addons ->
                val sources = vodStackSources(addons.addons)
                if (sources != _state.value.vodstackSources) {
                    _state.update { it.copy(vodstackSources = sources) }
                }
                val signature = sources.joinToString("|") { it.key }
                if (signature != vodstackSignature) {
                    vodstackSignature = signature
                    loadVodStack(sources)
                }
            }
        }
    }

    /** Reads every VODStack row of the account. Only the add-on link is stored; rows are read again. */
    private fun loadVodStack(sources: List<VodStackSource>) {
        vodstackJob?.cancel()
        vodstackSearchJob?.cancel()
        vodstackJob = null
        vodstackSearchJob = null
        val generation = ++vodstackGeneration
        _state.update { state ->
            state.copy(
                vodstackLoading = sources.isNotEmpty(),
                vodstackSearchItems = emptyList(),
                vodstackSearchKey = "",
                vodItems = state.vodItems.filterNot { it.source == IptvVodSource.VODSTACK },
                vodCategories = state.vodCategories.filterNot { it.source == IptvVodSource.VODSTACK },
            )
        }
        if (sources.isEmpty()) return
        vodstackJob = scope.launch {
            val items = mutableListOf<IptvVodItem>()
            val categories = mutableListOf<IptvVodCategory>()
            var failure: String? = null
            for (source in sources) {
                for (catalog in source.catalogs) {
                    if (items.size >= VODSTACK_ITEM_LIMIT) break
                    val result = runCatching { vodStackCatalog(source, catalog) }
                    result.onSuccess { metas ->
                        if (metas.isEmpty()) return@onSuccess
                        items += vodStackItems(source, catalog.kind, catalog.id, metas)
                        categories += IptvVodCategory(
                            id = catalog.id,
                            name = catalog.name,
                            kind = catalog.kind,
                            playlistId = source.key,
                            playlistName = source.name,
                            source = IptvVodSource.VODSTACK,
                        )
                    }
                    result.onFailure { error ->
                        if (failure == null) failure = "VODStack: ${friendly(error)}"
                    }
                }
            }
            if (generation != vodstackGeneration) return@launch
            _state.update { state ->
                state.copy(
                    vodstackLoading = false,
                    vodItems = (state.vodItems + items).distinctBy { it.key },
                    vodCategories = (state.vodCategories + categories)
                        .distinctBy { "${it.playlistId}|${it.source}|${it.kind}|${it.id}" },
                    error = state.error ?: failure,
                )
            }
        }
    }

    /** Search inside the VODStack library, so a title outside the loaded rows is still found. */
    fun searchVodStack(kind: IptvVodKind, query: String, playlistId: String? = null) {
        val text = query.trim()
        val source = _state.value.vodstackSources.firstOrNull { playlistId == null || it.key == playlistId }
        if (source == null || text.length < 2) {
            vodstackSearchJob?.cancel()
            vodstackSearchJob = null
            if (_state.value.vodstackSearchItems.isNotEmpty() || _state.value.vodstackSearchKey.isNotEmpty()) {
                _state.update { it.copy(vodstackSearchItems = emptyList(), vodstackSearchKey = "") }
            }
            return
        }
        val searchKey = "${source.key}|${kind.name}|${text.lowercase()}"
        if (searchKey == _state.value.vodstackSearchKey) return
        vodstackSearchJob?.cancel()
        vodstackSearchJob = scope.launch {
            delay(VODSTACK_SEARCH_DEBOUNCE_MS)
            val result = runCatching { vodStackSearch(source, kind, text) }
            result.onSuccess { metas ->
                _state.update {
                    it.copy(
                        vodstackSearchItems = vodStackItems(source, kind, VODSTACK_SEARCH_CATALOG, metas),
                        vodstackSearchKey = searchKey,
                    )
                }
            }
        }
    }

    /**
     * The setup saved in the account's profile settings. It contains the same playlists and
     * guides as the local file, so another signed-in device can use them without adding them
     * again. Credentials are part of the account payload and are never written to logs.
     */
    fun exportForSync(): String? {
        if (!initialized) ensureLoaded()
        if (loadedOwner == null || loadedOwner != storageOwner() ||
            loadedProfileIdentity == null || loadedProfileIdentity != storageProfileIdentity()) return null
        val state = _state.value
        if (state.playlists.isEmpty() && state.epgSources.isEmpty()) {
            return IptvStorage.read()?.let { raw ->
                runCatching {
                    json.encodeToString(json.decodeFromString<IptvPersistedState>(raw).copy(
                        pendingFavoriteEdits = emptyList(), favoriteReconciledScope = null,
                    ))
                }.getOrNull()
            }
        }
        return runCatching { json.encodeToString(persistedSnapshot(state).copy(
            pendingFavoriteEdits = emptyList(), favoriteReconciledScope = null,
        )) }.getOrNull()
    }

    /**
     * Applies the setup pulled from the account. A payload with both lists empty is an explicit
     * account clear; a payload with only one kind of source keeps the local copy of the other
     * kind, so an older or partial payload cannot delete playlists by accident.
     */
    fun applyAccountSetup(payload: String) {
        if (!initialized || loadedOwner != storageOwner() || loadedProfileIdentity != storageProfileIdentity()) ensureLoaded()
        if (loadedOwner == null || loadedOwner != storageOwner() ||
            loadedProfileIdentity == null || loadedProfileIdentity != storageProfileIdentity()) return
        val restored = runCatching {
            json.decodeFromString<IptvPersistedState>(payload)
        }.getOrNull() ?: return
        val current = _state.value
        val favoriteOwner = favoriteScope()
        val reconciled = favoriteOwner != null && current.favoriteReconciledScope == "${favoriteOwner.first}/${favoriteOwner.second}"
        val effectiveFavorites = if (reconciled) current.favorites else restored.favorites.toMutableSet().also { favorites ->
            favoriteOwner?.let { owner ->
                current.pendingFavoriteEdits.filter { it.ownerId == owner.first && it.profileId == owner.second }.forEach { edit ->
                    if (edit.favorite) favorites += edit.localChannelKey else favorites -= edit.localChannelKey
                }
            }
        }
        val remoteHasPlaylists = restored.playlists.isNotEmpty()
        val remoteHasGuides = restored.epgSources.isNotEmpty()
        val effectivePlaylists = when {
            remoteHasPlaylists -> restored.playlists.map { incoming ->
                val previous = current.playlists.firstOrNull { it.id == incoming.id }
                if (incoming.favoriteSourceId.isBlank() && previous != null && sameFavoriteProvider(previous, incoming))
                    incoming.copy(favoriteSourceId = previous.favoriteSourceId)
                else incoming
            }
            remoteHasGuides -> current.playlists
            else -> emptyList()
        }
        val effectiveGuides = when {
            remoteHasGuides -> restored.epgSources
            remoteHasPlaylists -> current.epgSources
            else -> emptyList()
        }
        if (
            current.playlists == effectivePlaylists &&
            current.epgSources == effectiveGuides &&
            current.favorites == effectiveFavorites &&
            current.hiddenGroups == restored.hiddenGroups &&
            current.hiddenChannels == restored.hiddenChannels &&
            current.streamFormat == restored.streamFormat
        ) {
            return
        }
        val vodstackSources = current.vodstackSources
        val retainedIds = effectivePlaylists.filter { playlist ->
            playlist.enabled && current.playlists.any { previous ->
                previous.copy(
                    expiryMs = playlist.expiryMs,
                    maxConnections = playlist.maxConnections,
                    activeConnections = playlist.activeConnections,
                ) == playlist
            }
        }.map { it.id }.toSet()
        val retainedChannels = current.channels.filter { it.playlistId in retainedIds }
        val retainedGuideIds = retainedChannels.mapNotNull { it.epgChannelId }.toSet()
        refreshJob?.cancel()
        guideJob?.cancel()
        detailsJob?.cancel()
        refreshJob = null
        guideJob = null
        detailsJob = null
        initialized = true
        val guidesUnchanged = current.epgSources == effectiveGuides
        val retainedGuideSources = if (guidesUnchanged) effectiveGuides.map { it.id }.toSet() else emptySet()
        guideUpdatedMs = guideUpdatedMs.filterKeys { it in retainedIds || it in retainedGuideSources }
        _state.value = IptvUiState(
            loaded = true,
            playlists = effectivePlaylists,
            epgSources = effectiveGuides,
            favorites = effectiveFavorites,
            // Outbound edits are local delivery state, not part of a remote setup snapshot.
            pendingFavoriteEdits = current.pendingFavoriteEdits,
            favoriteReconciledScope = current.favoriteReconciledScope,
            recent = restored.recent,
            hiddenGroups = restored.hiddenGroups,
            hiddenChannels = restored.hiddenChannels,
            streamFormat = restored.streamFormat,
            searchResultsView = current.searchResultsView,
            searchPreview = current.searchPreview,
            bufferSeconds = current.bufferSeconds,
            selectedPlaylistId = restored.selectedPlaylistId
                ?.takeIf { id -> effectivePlaylists.any { it.id == id } }
                ?: effectivePlaylists.firstOrNull()?.id,
            selectedChannelKey = restored.lastChannelKey,
            lastUpdatedMs = restored.lastUpdatedMs,
            vodstackSources = vodstackSources,
            channels = retainedChannels,
            groups = groupsOf(retainedChannels, restored.hiddenGroups, restored.hiddenChannels),
            vodItems = current.vodItems.filter { it.playlistId in retainedIds },
            vodCategories = current.vodCategories.filter { it.playlistId in retainedIds },
            programmes = if (guidesUnchanged) current.programmes.filterKeys { it in retainedGuideIds } else emptyMap(),
        )
        persist()
        persistCatalog()
        if (effectivePlaylists.any { it.enabled }) refreshAll(silent = true)
        if (vodstackSources.isNotEmpty()) loadVodStack(vodstackSources)
    }

    // ----- sources ---------------------------------------------------------------------

    fun addXtream(
        server: String,
        username: String,
        password: String,
        name: String,
        importLive: Boolean,
        importVod: Boolean,
    ) {
        val cleanServer = IptvLinks.cleanServer(server)
        val user = username.trim()
        val pass = password.trim()
        if (cleanServer.isBlank() || user.isBlank() || pass.isBlank()) {
            showError("Enter the panel server, username and password.")
            return
        }
        addXtreamPlaylist(
            server = cleanServer,
            username = user,
            password = pass,
            name = name.trim().ifBlank { serverLabel(cleanServer) },
            importLive = importLive,
            importVod = importVod,
        )
    }

    /** Adds a login from a pasted get.php / player_api.php link. */
    fun addXtreamLink(link: String, importLive: Boolean, importVod: Boolean) {
        val parsed = IptvLinks.parseXtreamLink(link)
        if (parsed == null) {
            showError("Paste an Xtream link that includes ?username=…&password=…")
            return
        }
        val (server, username, password) = parsed
        addXtreamPlaylist(
            server = server,
            username = username,
            password = password,
            name = serverLabel(server),
            importLive = importLive,
            importVod = importVod,
        )
    }

    // Only explicit source edits leave the device. Never upload the entire local
    // playlist cache on sign-in, since it may belong to a guest or another user.
    private fun changeSource(collection: String, id: String, fields: JsonObject?, apply: () -> Unit) {
        val owner = LiveTvCloudSetupClient.setupOwner() ?: return apply()
        val profile = ProfileRepository.activeProfileId
        scope.launch {
            try {
                LiveTvCloudSetupClient.saveProfileSettings(owner, profile) {
                    patchSource(it, collection, id, fields)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                if (owner == LiveTvCloudSetupClient.setupOwner() && profile == ProfileRepository.activeProfileId) {
                    _state.update { it.copy(status = null, error = "Could not save the source to RoosterTV. Try again.") }
                }
                return@launch
            }
            if (owner == LiveTvCloudSetupClient.setupOwner() && profile == ProfileRepository.activeProfileId) apply()
        }
    }

    private fun playlistCloudFields(playlist: IptvPlaylist): JsonObject = buildJsonObject {
        put("id", playlist.id)
        put("name", playlist.name)
        put("enabled", playlist.enabled)
        put("importLive", playlist.importLive)
        put("importVod", playlist.importVod)
        if (playlist.favoriteSourceId.isNotBlank()) put("favoriteSourceId", playlist.favoriteSourceId)
        put("userAgent", playlist.userAgent)
        put("url", playlist.m3uUrl)
        if (playlist.isXtream) {
            put("xtreamServer", playlist.server)
            put("xtreamUsername", playlist.username)
            put("xtreamPassword", playlist.password)
        }
    }

    private fun savePlaylist(playlist: IptvPlaylist, apply: () -> Unit) {
        changeSource("playlists", playlist.id, playlistCloudFields(playlist), apply)
    }

    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    private fun addXtreamPlaylist(
        server: String,
        username: String,
        password: String,
        name: String,
        importLive: Boolean,
        importVod: Boolean,
    ) {
        val user = AuthRepository.state.value
        val profile = ProfileRepository.activeProfileId
        scope.launch {
            _state.update { it.copy(status = "Checking the provider…", error = null) }
            val playlist = IptvPlaylist(
                id = newId(),
                name = name,
                kind = IptvSourceKind.XTREAM,
                server = server,
                username = username,
                password = password,
                importLive = importLive,
                importVod = importVod,
                favoriteSourceId = kotlin.uuid.Uuid.random().toString(),
            )
            val bundle = runCatching { IptvApi.loadPlaylist(playlist) }
            bundle.onFailure { error ->
                _state.update {
                    it.copy(
                        status = null,
                        error = "Could not add the playlist: ${friendly(error)}",
                    )
                }
            }
            bundle.onSuccess { result ->
                val account = result.account
                val saved = playlist.copy(
                    expiryMs = account?.expiresAtMs ?: 0L,
                    maxConnections = account?.maxConnections ?: 0,
                    activeConnections = account?.activeConnections ?: 0,
                )
                if (user != AuthRepository.state.value || profile != ProfileRepository.activeProfileId) return@onSuccess
                savePlaylist(saved) {
                    _state.update { state ->
                        state.copy(
                            status = null,
                            error = null,
                            playlists = state.playlists.filterNot { it.id == saved.id } + saved,
                            selectedPlaylistId = saved.id,
                        )
                    }
                    guideUpdatedMs = guideUpdatedMs + (saved.id to 0L)
                    persist()
                    refreshAll()
                }
            }
        }
    }

    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    fun addM3u(name: String, url: String, userAgent: String) {
        val link = IptvLinks.tidy(url)
        if (link.isBlank()) {
            showError("Enter the playlist's M3U link.")
            return
        }
        val playlist = IptvPlaylist(
            id = newId(),
            name = name.trim().ifBlank { serverLabel(link) },
            kind = IptvSourceKind.M3U,
            m3uUrl = link,
            userAgent = userAgent.trim(),
            importLive = true,
            importVod = true,
            favoriteSourceId = kotlin.uuid.Uuid.random().toString(),
        )
        savePlaylist(playlist) {
            _state.update { state ->
                state.copy(
                    playlists = state.playlists.filterNot { it.id == playlist.id } + playlist,
                    selectedPlaylistId = playlist.id,
                    error = null,
                )
            }
            persist()
            refreshAll()
        }
    }

    fun addEpg(name: String, url: String) {
        val link = IptvLinks.tidy(url)
        if (link.isBlank()) {
            showError("Enter the guide's XMLTV link.")
            return
        }
        val source = IptvEpgSource(
            id = newId(),
            name = name.trim().ifBlank { "XMLTV guide" },
            url = link,
        )
        val fields = buildJsonObject {
            put("id", source.id)
            put("name", source.name)
            put("url", source.url)
            put("enabled", source.enabled)
        }
        changeSource("epg_sources", source.id, fields) {
            _state.update { state ->
                state.copy(epgSources = state.epgSources.filterNot { it.id == source.id } + source, error = null)
            }
            persist()
            refreshGuides()
        }
    }

    fun removePlaylist(id: String) {
        changeSource("playlists", id, null) { removePlaylistLocally(id) }
    }

    private fun removePlaylistLocally(id: String) {
        _state.update { state ->
            val channels = state.channels.filterNot { it.playlistId == id }
            val playlists = state.playlists.filterNot { it.id == id }
            val liveGuideIds = channels.mapNotNull { it.epgChannelId }.toSet()
            state.copy(
                playlists = playlists,
                channels = channels,
                groups = groupsOf(channels, state.hiddenGroups, state.hiddenChannels),
                programmes = state.programmes.filterKeys { it in liveGuideIds },
                vodItems = state.vodItems.filterNot { it.playlistId == id },
                vodCategories = state.vodCategories.filterNot { it.playlistId == id },
                selectedPlaylistId = state.selectedPlaylistId?.takeIf { it != id },
                selectedGroupPlaylistId = state.selectedGroupPlaylistId?.takeUnless { it == id },
                selectedGroupId = state.selectedGroupId.takeIf { group ->
                    group == IptvGroup.ALL || group == IptvGroup.FAVORITES || group == IptvGroup.RECENT ||
                        channels.any { it.groupId == group }
                } ?: IptvGroup.ALL,
                selectedChannelKey = state.selectedChannelKey?.takeIf { key ->
                    channels.any { it.key == key && it.key !in state.hiddenChannels }
                },
            )
        }
        guideUpdatedMs = guideUpdatedMs - id
        persist()
    }

    fun removeEpg(id: String) {
        changeSource("epg_sources", id, null) { removeEpgLocally(id) }
    }

    private fun removeEpgLocally(id: String) {
        _state.update { state ->
            // Programmes are keyed by guide channel, not by guide source; drop them and reload the
            // remaining guides so a removed source cannot leave stale rows on screen.
            state.copy(
                epgSources = state.epgSources.filterNot { it.id == id },
                programmes = emptyMap(),
            )
        }
        guideUpdatedMs = guideUpdatedMs - id
        persist()
        refreshGuides(force = true)
    }

    fun editPlaylist(playlist: IptvPlaylist) {
        if (_state.value.refreshing) return
        val profile = ProfileRepository.activeProfileId
        scope.launch {
            _state.update { it.copy(status = "Saving source…", error = null) }
            try {
                LiveTvCloudSetupClient.editSavedPlaylist(playlist)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (ProfileRepository.activeProfileId == profile) {
                    _state.update { it.copy(status = null, error = friendly(error)) }
                }
                return@launch
            }
            if (ProfileRepository.activeProfileId != profile) return@launch
            _state.update { state ->
                val channels = state.channels.filterNot { it.playlistId == playlist.id }
                state.copy(
                    status = null,
                    playlists = state.playlists.map { if (it.id == playlist.id) playlist else it },
                    channels = channels,
                    groups = groupsOf(channels, state.hiddenGroups, state.hiddenChannels),
                    vodItems = state.vodItems.filterNot { it.playlistId == playlist.id },
                    vodCategories = state.vodCategories.filterNot { it.playlistId == playlist.id },
                    sourceErrors = state.sourceErrors - playlist.id,
                )
            }
            guideUpdatedMs = guideUpdatedMs - playlist.id
            persist()
            persistCatalog()
            refreshAll()
        }
    }

    fun refreshAll(silent: Boolean = false) {
        if (refreshJob?.isActive == true) {
            // A source was added or a setup restored while the startup refresh ran; run once
            // more when it finishes instead of silently dropping the change.
            refreshQueued = true
            return
        }
        val before = _state.value
        val loadedIds = before.channels.mapTo(mutableSetOf()) { it.playlistId }
        val playlists = before.playlists.filter { it.enabled }.sortedBy { it.id in loadedIds }
        if (playlists.isEmpty()) {
            if (before.vodstackSources.isNotEmpty()) loadVodStack(before.vodstackSources)
            if (!silent) {
                _state.update { it.copy(status = "Add an Xtream login or an M3U playlist first.") }
            }
            return
        }
        refreshJob = scope.launch {
            _state.update {
                it.copy(
                    refreshing = true,
                    error = null,
                    status = if (silent) null else "Refreshing playlists…",
                )
            }
            val channels = mutableListOf<IptvChannel>()
            val vodCategories = mutableListOf<IptvVodCategory>()
            val vodItems = mutableListOf<IptvVodItem>()
            val updatedPlaylists = mutableListOf<IptvPlaylist>()
            val failures = mutableListOf<String>()
            val failedPlaylistIds = mutableSetOf<String>()
            val sourceErrors = mutableMapOf<String, String>()
            val vodstackItems = _state.value.vodItems.filter { it.source == IptvVodSource.VODSTACK }
            val vodstackCategories = _state.value.vodCategories.filter { it.source == IptvVodSource.VODSTACK }
            for (playlist in playlists) {
                _state.update { it.copy(status = "Loading ${playlist.name}…") }
                val result = runCatching { IptvApi.loadPlaylist(playlist) }
                result.onSuccess { bundle ->
                    channels += bundle.channels.map { channel ->
                        channel.copy(groupId = groupKey(channel.groupName))
                    }
                    vodCategories += bundle.vodCategories
                    vodItems += bundle.vodItems
                    updatedPlaylists += playlist.copy(
                        expiryMs = bundle.account?.expiresAtMs ?: playlist.expiryMs,
                        maxConnections = bundle.account?.maxConnections ?: playlist.maxConnections,
                        activeConnections = bundle.account?.activeConnections ?: playlist.activeConnections,
                    )
                }
                result.onFailure { error ->
                    if (error is CancellationException) throw error
                    failures += "${playlist.name}: ${friendly(error)}"
                    sourceErrors[playlist.id] = friendly(error)
                    failedPlaylistIds += playlist.id
                    updatedPlaylists += playlist
                }
            }
            val mergedPlaylists = _state.value.playlists.map { existing ->
                updatedPlaylists.firstOrNull { it.id == existing.id } ?: existing
            }
            val existingState = _state.value
            // A failed provider must not erase the channels and catalog it loaded last time;
            // otherwise one transient error leaves the tab empty until the next success.
            val retainedChannels = existingState.channels.filter { it.playlistId in failedPlaylistIds }
            val retainedCategories = existingState.vodCategories.filter { it.playlistId in failedPlaylistIds }
            val retainedVod = existingState.vodItems.filter { it.playlistId in failedPlaylistIds }
            val dedupedChannels = (channels + retainedChannels).distinctBy { it.key }
            val dedupedVod = (vodItems + retainedVod).distinctBy { it.key }
            val livePlaylistIds = existingState.playlists.map { it.id }.toSet()
            val currentChannels = dedupedChannels.filter { it.playlistId in livePlaylistIds }
            val groups = groupsOf(currentChannels, existingState.hiddenGroups, existingState.hiddenChannels)
            val selectable = currentChannels.filterNot {
                it.key in existingState.hiddenChannels || it.groupId in existingState.hiddenGroups
            }
            val selected = existingState.selectedChannelKey
                ?.takeIf { key -> selectable.any { it.key == key } }
                ?: selectable.firstOrNull()?.key
            _state.update {
                it.copy(
                    refreshing = false,
                    status = null,
                    error = if (failures.isEmpty()) null else failures.joinToString("\n"),
                    sourceErrors = sourceErrors,
                    playlists = mergedPlaylists,
                    channels = currentChannels,
                    groups = groups,
                    vodCategories = (vodCategories + retainedCategories + vodstackCategories)
                        .distinctBy { "${it.playlistId}|${it.source}|${it.kind}|${it.id}|${it.name}" },
                    vodItems = (dedupedVod + vodstackItems).distinctBy { it.key },
                    selectedChannelKey = selected,
                    lastUpdatedMs = if (failures.isEmpty()) now() else it.lastUpdatedMs,
                )
            }
            persist()
            persistCatalog()
            refreshJob = null
            if (refreshQueued) {
                refreshQueued = false
                refreshAll(silent = true)
            } else {
                // Prioritize new playlists before starting lower priority metadata refreshes.
                refreshGuides()
                val sources = _state.value.vodstackSources
                if (sources.isNotEmpty()) loadVodStack(sources)
            }
        }
    }

    fun refreshGuides(force: Boolean = false) {
        if (guideJob?.isActive == true) {
            // Queue every request, not only forced ones: a guide added while another guide
            // load is running must still be fetched when that load finishes.
            guideQueued = true
            guideQueuedForce = guideQueuedForce || force
            return
        }
        guideJob = scope.launch {
            try {
                val state = _state.value
                val allowed = state.channels.mapNotNull { it.epgChannelId?.takeIf { id -> id.isNotBlank() } }.toSet()
                if (allowed.isEmpty()) return@launch
                val merged = HashMap<String, List<IptvProgramme>>()
                val failures = mutableListOf<String>()
            for (playlist in state.playlists.filter { it.loadsXtreamGuide() }) {
                val playlistIds = state.channels
                    .filter { it.playlistId == playlist.id }
                    .mapNotNull { it.epgChannelId?.takeIf { id -> id.isNotBlank() } }
                    .toSet()
                if (playlistIds.isEmpty()) continue
                val last = guideUpdatedMs[playlist.id] ?: 0L
                if (!force && now() - last < GUIDE_INTERVAL_MS) continue
                _state.update { it.copy(status = "Loading the guide for ${playlist.name}…") }
                val result = runCatching {
                    IptvApi.loadGuide(playlist.xmltvUrl(), playlistIds)
                }
                result.onSuccess { bundle ->
                    bundle.programmes.forEach { (id, list) -> merged[id] = list }
                    guideUpdatedMs = guideUpdatedMs + (playlist.id to now())
                }
                result.onFailure { error ->
                    if (error is CancellationException) throw error
                    failures += "Guide (${playlist.name}): ${friendly(error)}"
                }
            }
            for (source in state.epgSources.filter { it.enabled }) {
                val last = guideUpdatedMs[source.id] ?: 0L
                if (!force && now() - last < GUIDE_INTERVAL_MS) continue
                _state.update { it.copy(status = "Loading ${source.name}…") }
                val result = runCatching { IptvApi.loadGuide(source.url, allowed) }
                result.onSuccess { bundle ->
                    bundle.programmes.forEach { (id, list) -> merged[id] = list }
                    guideUpdatedMs = guideUpdatedMs + (source.id to now())
                }
                result.onFailure { error ->
                    if (error is CancellationException) throw error
                    failures += "${source.name}: ${friendly(error)}"
                }
            }
            _state.update {
                it.copy(
                    status = null,
                    programmes = if (merged.isEmpty()) it.programmes else it.programmes + merged,
                    error = if (failures.isEmpty()) it.error else {
                        listOfNotNull(it.error, failures.joinToString("\n")).joinToString("\n")
                    },
                )
            }
                persist()
                if (merged.isNotEmpty()) persistCatalog()
            } finally {
                guideJob = null
                if (guideQueued) {
                    val nextForce = guideQueuedForce
                    guideQueued = false
                    guideQueuedForce = false
                    refreshGuides(force = nextForce)
                }
            }
        }
    }

    // ----- selection -------------------------------------------------------------------

    fun selectGroup(groupId: String, providerId: String? = null) {
        _state.update { it.copy(selectedGroupId = groupId, selectedGroupPlaylistId = providerId) }
    }

    fun selectPlaylistFilter(playlistId: String?) {
        // A group from another source may not exist in the newly picked one; the group list
        // only offers groups with channels, so restart from All channels.
        _state.update { it.copy(selectedPlaylistId = playlistId, selectedGroupId = IptvGroup.ALL, selectedGroupPlaylistId = null) }
    }

    fun selectChannel(channel: IptvChannel) {
        _state.update { it.copy(selectedChannelKey = channel.key) }
    }

    private fun favoriteScope(): Pair<String, String>? {
        val account = (AuthRepository.state.value as? AuthState.Authenticated)?.takeUnless { it.isAnonymous }
            ?: return null
        if (loadedProfile != ProfileRepository.activeProfileId || loadedOwner != storageOwner() ||
            loadedProfileIdentity != storageProfileIdentity() || !_state.value.loaded) return null
        val profileId = ProfileRepository.state.value.activeProfile?.id?.takeIf { it.isNotBlank() }
            ?: return null
        return account.userId to profileId
    }

    private fun removeFavoriteEdit(operationId: String, ownerScope: Pair<String, String>): Boolean {
        if (favoriteScope() != ownerScope) return false
        val removed = _state.value.pendingFavoriteEdits.firstOrNull {
            it.operationId == operationId && it.ownerId == ownerScope.first && it.profileId == ownerScope.second
        } ?: return false
        _state.update { it.copy(pendingFavoriteEdits = it.pendingFavoriteEdits.filterNot { row -> row.operationId == operationId }) }
        if (persist()) return true
        _state.update { state ->
            if (favoriteScope() != ownerScope || state.pendingFavoriteEdits.any { it.localChannelKey == removed.localChannelKey }) state
            else state.copy(pendingFavoriteEdits = state.pendingFavoriteEdits + removed)
        }
        return false
    }

    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    private fun rebaseFavoriteEdit(operationId: String, ownerScope: Pair<String, String>): String? {
        if (favoriteScope() != ownerScope) return null
        val replacement = kotlin.uuid.Uuid.random().toString()
        var original: IptvPendingFavoriteEdit? = null
        _state.update { state ->
            state.copy(pendingFavoriteEdits = state.pendingFavoriteEdits.map { row ->
                if (row.operationId == operationId && row.ownerId == ownerScope.first && row.profileId == ownerScope.second) {
                    original = row
                    row.copy(operationId = replacement)
                } else row
            })
        }
        if (original == null) return null
        if (persist()) return replacement
        _state.update { state ->
            state.copy(pendingFavoriteEdits = state.pendingFavoriteEdits.map { row ->
                if (row.operationId == replacement) original!! else row
            })
        }
        return null
    }

    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    private suspend fun syncProfileFavorites() = favoriteSyncMutex.withLock {
        val ownerScope = favoriteScope() ?: return@withLock
        val snapshot = _state.value
        if (snapshot.channels.isEmpty()) return@withLock
        val sources = snapshot.playlists.associateBy { it.id }
        val bindings = mutableMapOf<String, String>()
        for ((localId, source) in sources) {
            if (!source.importLive) continue
            val fallback = PortableFavoriteIdentity.sourceId(ownerScope.first, localId)
            val preferred = source.favoriteSourceId.takeIf { favoriteUuid.matches(it) } ?: fallback
            val accepted = if ((ownerScope.first to preferred) in favoriteRegisteredSources) true else try { ProfileFavoriteApi.registerSource(preferred, source.name) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            if (accepted) {
                favoriteRegisteredSources += (ownerScope.first to preferred)
                bindings[localId] = preferred
            } else if (preferred != fallback) {
                val fallbackAccepted = if ((ownerScope.first to fallback) in favoriteRegisteredSources) true else try { ProfileFavoriteApi.registerSource(fallback, source.name) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                if (fallbackAccepted) {
                    favoriteRegisteredSources += (ownerScope.first to fallback)
                    bindings[localId] = fallback
                }
            }
        }
        if (bindings.isEmpty()) return@withLock
        val digests = PortableFavoriteIdentity.channelDigests(snapshot.channels)
        val bound = snapshot.channels.mapNotNull { channel ->
            val sourceId = bindings[channel.playlistId] ?: return@mapNotNull null
            val digest = digests[channel.key] ?: return@mapNotNull null
            channel.key to (sourceId to digest)
        }.toMap()
        if (bound.isEmpty()) return@withLock
        val cursorKey = ownerScope
        val signature = bound.toSortedMap().entries.joinToString("\n") { (key, identity) ->
            "$key:${identity.first}:${identity.second}"
        }
        if (favoriteSignatures[cursorKey] != signature) {
            favoriteCursors.remove(cursorKey)
            favoriteRemote.remove(cursorKey)
            favoriteSignatures[cursorKey] = signature
        }
        val registered = bindings.values.toSet()
        val pending = _state.value.pendingFavoriteEdits.filter {
            it.ownerId == ownerScope.first && it.profileId == ownerScope.second
        }
        for (edit in pending) {
            if (favoriteScope() != ownerScope) return@withLock
            val (sourceId, digest) = bound[edit.localChannelKey] ?: continue
            if (sourceId !in registered) continue
            var current = try { ProfileFavoriteApi.readItem(ownerScope.second, sourceId, digest) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: continue
            if (current.first == edit.favorite) {
                if (!removeFavoriteEdit(edit.operationId, ownerScope)) return@withLock
                continue
            }
            var saved = false
            var operationId = edit.operationId
            repeat(2) {
                if (saved || favoriteScope() != ownerScope) return@repeat
                val result = try { ProfileFavoriteApi.write(ownerScope.second, operationId, sourceId, digest, edit.favorite, current.second) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                when (result) {
                    is ProfileFavoriteWrite.Saved -> saved = true
                    ProfileFavoriteWrite.Conflict -> {
                        current = try { ProfileFavoriteApi.readItem(ownerScope.second, sourceId, digest) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null } ?: return@repeat
                        if (current.first == edit.favorite) saved = true
                        else operationId = rebaseFavoriteEdit(operationId, ownerScope) ?: return@withLock
                    }
                    else -> Unit
                }
            }
            if (saved && !removeFavoriteEdit(operationId, ownerScope)) return@withLock
        }
        if (favoriteScope() != ownerScope) return@withLock
        val startingCursor = favoriteCursors[cursorKey] ?: 0L
        var cursor = startingCursor
        val remote = favoriteRemote.getOrPut(cursorKey) { mutableMapOf() }
        var hasMore: Boolean
        do {
            val page = try { ProfileFavoriteApi.readState(ownerScope.second, cursor) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } ?: return@withLock
            page.rows.forEach { row -> if (row.sourceId in registered) remote[row.sourceId to row.channelDigest] = row.favorite }
            if (page.hasMore && page.nextCursor <= cursor) return@withLock
            cursor = page.nextCursor
            hasMore = page.hasMore
        } while (hasMore)
        if (favoriteScope() != ownerScope) return@withLock
        if (startingCursor == 0L) {
            val pendingKeys = _state.value.pendingFavoriteEdits.filter {
                it.ownerId == ownerScope.first && it.profileId == ownerScope.second
            }.mapTo(HashSet()) { it.localChannelKey }
            for (key in _state.value.favorites) {
                val identity = bound[key] ?: continue
                if (identity.first !in registered || identity in remote || key in pendingKeys) continue
                if (_state.value.pendingFavoriteEdits.size >= 5000) return@withLock
                _state.update { state ->
                    state.copy(pendingFavoriteEdits = state.pendingFavoriteEdits + IptvPendingFavoriteEdit(
                        operationId = kotlin.uuid.Uuid.random().toString(), ownerId = ownerScope.first,
                        profileId = ownerScope.second, localChannelKey = key, favorite = true,
                    ))
                }
                pendingKeys += key
                if (!persist()) return@withLock
            }
        }
        if (favoriteScope() != ownerScope) return@withLock
        var favoriteChanged = false
        _state.update { state ->
            val pendingKeys = state.pendingFavoriteEdits.filter {
                it.ownerId == ownerScope.first && it.profileId == ownerScope.second
            }.mapTo(HashSet()) { it.localChannelKey }
            val next = state.favorites.toMutableSet()
            bound.forEach { (key, identity) ->
                if (key !in pendingKeys && identity.first in registered) when (remote[identity]) {
                    true -> next += key
                    false -> next -= key
                    null -> Unit
                }
            }
            if (next == state.favorites) state else {
                favoriteChanged = true
                state.copy(favorites = next)
            }
        }
        if (favoriteChanged && !persist()) return@withLock
        if (favoriteScope() != ownerScope) return@withLock
        _state.update { it.copy(favoriteReconciledScope = "${ownerScope.first}/${ownerScope.second}") }
        if (!persist()) return@withLock
        favoriteCursors[cursorKey] = cursor
    }

    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    fun toggleFavorite(channel: IptvChannel) {
        if (!initialized || loadedOwner != storageOwner() || loadedProfileIdentity != storageProfileIdentity()) ensureLoaded()
        val signedIn = (AuthRepository.state.value as? AuthState.Authenticated)?.isAnonymous == false
        val scope = favoriteScope()
        if (signedIn && scope == null) {
            showError("Live TV is changing profiles. Try favoriting this channel again.")
            return
        }
        _state.update { state ->
            var queueFull = false
            val desired = channel.key !in state.favorites
            val favorites = if (!desired) {
                state.favorites - channel.key
            } else {
                state.favorites + channel.key
            }
            val pending = if (scope == null) state.pendingFavoriteEdits else {
                val (owner, profileId) = scope
                val remaining = state.pendingFavoriteEdits.filterNot {
                    it.ownerId == owner && it.profileId == profileId && it.localChannelKey == channel.key
                }
                if (remaining.size >= 5000) {
                    queueFull = true
                    state.pendingFavoriteEdits
                } else remaining + IptvPendingFavoriteEdit(
                    operationId = kotlin.uuid.Uuid.random().toString(), ownerId = owner,
                    profileId = profileId, localChannelKey = channel.key, favorite = desired,
                )
            }
            state.copy(
                favorites = favorites,
                pendingFavoriteEdits = pending,
                error = if (queueFull) "Channel favorite sync is full on this device. Try again after reconnecting." else state.error,
            )
        }
        persist()
    }

    fun hideGroup(groupId: String) {
        _state.update { state ->
            val hidden = state.hiddenGroups + groupId
            val selectable = state.channels.filterNot {
                it.groupId == groupId || it.groupId in hidden || it.key in state.hiddenChannels
            }
            state.copy(
                hiddenGroups = hidden,
                groups = state.groups.filterNot { it.id == groupId },
                selectedGroupId = if (state.selectedGroupId == groupId) IptvGroup.ALL else state.selectedGroupId,
                selectedChannelKey = state.selectedChannelKey
                    ?.takeIf { key -> selectable.any { it.key == key } }
                    ?: selectable.firstOrNull()?.key,
            )
        }
        persist()
    }

    fun unhideGroup(groupId: String) {
        _state.update { state ->
            val hidden = state.hiddenGroups - groupId
            state.copy(
                hiddenGroups = hidden,
                groups = groupsOf(state.channels, hidden, state.hiddenChannels),
            )
        }
        persist()
    }

    fun hideChannel(channel: IptvChannel) {
        _state.update { state ->
            val selectable = state.channels.filterNot {
                it.key == channel.key || it.key in state.hiddenChannels || it.groupId in state.hiddenGroups
            }
            state.copy(
                hiddenChannels = state.hiddenChannels + channel.key,
                selectedChannelKey = state.selectedChannelKey
                    ?.takeIf { it != channel.key }
                    ?: selectable.firstOrNull()?.key,
            )
        }
        persist()
    }

    fun unhideChannel(key: String) {
        _state.update { it.copy(hiddenChannels = it.hiddenChannels - key) }
        persist()
    }

    fun profilePreferences(): IptvPreferences = with(_state.value) {
        IptvPreferences(favorites, hiddenGroups, hiddenChannels, streamFormat, searchResultsView, searchPreview, bufferSeconds)
    }

    fun applyProfilePreferences(settings: IptvPreferences) {
        if (settings == profilePreferences()) return
        _state.update { state ->
            state.copy(
                favorites = settings.favorites,
                hiddenGroups = settings.hiddenGroups,
                hiddenChannels = settings.hiddenChannels,
                groups = groupsOf(state.channels, settings.hiddenGroups, settings.hiddenChannels),
                streamFormat = settings.streamFormat,
                searchResultsView = settings.searchResultsView,
                searchPreview = settings.searchPreview,
                bufferSeconds = settings.bufferSeconds.takeIf { it in listOf(4, 30, 60, 90, 150) } ?: 60,
            )
        }
        persist()
    }

    fun setSearchResultsView(view: String) {
        _state.update { it.copy(searchResultsView = view) }
        persist()
    }

    fun setBufferSeconds(seconds: Int) {
        require(seconds in listOf(4, 30, 60, 90, 150))
        _state.update { it.copy(bufferSeconds = seconds) }
        persist()
    }

    fun setSearchPreview(enabled: Boolean) {
        _state.update { it.copy(searchPreview = enabled) }
        persist()
    }

    fun setStreamFormat(format: IptvStreamFormat) {
        _state.update { it.copy(streamFormat = format) }
        persist()
    }

    /** Restores a setup copied from another install (or from this one before a reset). */
    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    fun importSetup(payload: String) {
        if (!initialized || loadedOwner != storageOwner() || loadedProfileIdentity != storageProfileIdentity()) ensureLoaded()
        if (loadedOwner == null || loadedOwner != storageOwner() ||
            loadedProfileIdentity == null || loadedProfileIdentity != storageProfileIdentity()) {
            showError("Choose a profile before restoring Live TV.")
            return
        }
        val restored = runCatching { json.decodeFromString<IptvPersistedState>(payload) }.getOrNull()
        if (restored == null) {
            showError("That text is not a Rooster TV setup.")
            return
        }
        val before = _state.value
        val oldGuideUpdated = guideUpdatedMs
        val favoriteScope = favoriteScope()
        val signedIn = (AuthRepository.state.value as? AuthState.Authenticated)?.isAnonymous == false
        if (signedIn && favoriteScope == null) {
            showError("Live TV is changing profiles. Try restoring the setup again.")
            return
        }
        val desired = (restored.favorites.filter(String::isNotBlank).map { it to true } +
            (before.favorites - restored.favorites).filter(String::isNotBlank).map { it to false }).toMap()
        val pending = if (favoriteScope == null) before.pendingFavoriteEdits else {
            val (owner, profile) = favoriteScope
            val retained = before.pendingFavoriteEdits.filterNot { row ->
                row.ownerId == owner && row.profileId == profile && row.localChannelKey in desired
            }
            if (retained.size + desired.size > 5000) {
                showError("There are too many favorites to sync from this setup. Try again after pending changes finish.")
                return
            }
            retained + desired.map { (key, favorite) -> IptvPendingFavoriteEdit(
                operationId = kotlin.uuid.Uuid.random().toString(), ownerId = owner,
                profileId = profile, localChannelKey = key, favorite = favorite,
            ) }
        }
        guideUpdatedMs = restored.guideUpdatedMs
        _state.update { state ->
            state.copy(
                playlists = restored.playlists,
                epgSources = restored.epgSources,
                favorites = restored.favorites,
                pendingFavoriteEdits = pending,
                recent = restored.recent,
                hiddenGroups = restored.hiddenGroups,
                hiddenChannels = restored.hiddenChannels,
                streamFormat = restored.streamFormat,
                searchResultsView = restored.searchResultsView,
                searchPreview = restored.searchPreview,
                bufferSeconds = restored.bufferSeconds,
                selectedPlaylistId = restored.selectedPlaylistId,
                selectedChannelKey = restored.lastChannelKey,
                error = null,
            )
        }
        if (!persist()) {
            guideUpdatedMs = oldGuideUpdated
            _state.value = before.copy(error = "Could not save this Live TV setup on the device. Try again.")
            return
        }
        val cloudOwner = LiveTvCloudSetupClient.setupOwner()
        if (cloudOwner != null && (restored.playlists.isNotEmpty() || restored.epgSources.isNotEmpty())) {
            val profile = ProfileRepository.activeProfileId
            val profileIdentity = loadedProfileIdentity
            scope.launch {
                try {
                    LiveTvCloudSetupClient.saveProfileSettings(cloudOwner, profile) { data ->
                        var patched = data
                        restored.playlists.forEach { playlist ->
                            patched = patchSource(patched, "playlists", playlist.id, playlistCloudFields(playlist))
                        }
                        restored.epgSources.forEach { guide ->
                            patched = patchSource(patched, "epg_sources", guide.id, buildJsonObject {
                                put("id", guide.id); put("name", guide.name); put("url", guide.url); put("enabled", guide.enabled)
                            })
                        }
                        patched
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (cloudOwner == LiveTvCloudSetupClient.setupOwner() &&
                        profileIdentity == storageProfileIdentity()) {
                        showError("The setup is saved on this device, but its sources could not sync to RoosterTV. Try restoring it again when connected.")
                    }
                }
            }
        }
        refreshAll()
    }

    // ----- details ---------------------------------------------------------------------

    fun openVodDetails(item: IptvVodItem) {
        detailsJob?.cancel()
        // Show the overlay straight away with what the provider list already knew, then fill
        // in the plot, cast and episodes when the details call answers.
        _state.update { it.copy(loadingVodDetails = true, vodDetails = IptvVodDetails(item = item)) }
        detailsJob = scope.launch {
            if (item.source == IptvVodSource.VODSTACK) {
                val source = _state.value.vodstackSources.firstOrNull { it.key == item.playlistId }
                if (source == null) {
                    _state.update {
                        it.copy(
                            loadingVodDetails = false,
                            vodDetails = IptvVodDetails(
                                item = item,
                                note = "The VODStack add-on is not loaded for this profile.",
                            ),
                        )
                    }
                    return@launch
                }
                val vodstackResult = runCatching { vodStackDetails(source, item) }
                ensureActive()
                vodstackResult.onSuccess { details ->
                    _state.update {
                        it.copy(
                            loadingVodDetails = false,
                            vodDetails = IptvVodDetails(
                                item = item,
                                plot = details.plot,
                                seasons = details.seasons,
                                note = details.note,
                            ),
                        )
                    }
                }
                vodstackResult.onFailure { error ->
                    _state.update {
                        it.copy(
                            loadingVodDetails = false,
                            vodDetails = IptvVodDetails(
                                item = item,
                                note = "Could not load the details from VODStack: ${friendly(error)}",
                            ),
                        )
                    }
                }
                return@launch
            }
            val playlist = _state.value.playlists.firstOrNull { it.id == item.playlistId }
            if (playlist == null) {
                _state.update { it.copy(loadingVodDetails = false) }
                return@launch
            }
            val result = runCatching {
                if (item.kind == IptvVodKind.SERIES) {
                    IptvApi.seriesInfo(playlist, item.id)
                } else {
                    IptvApi.movieInfo(playlist, item.id)
                }
            }
            ensureActive()
            result.onSuccess { info ->
                _state.update {
                    it.copy(
                        loadingVodDetails = false,
                        vodDetails = IptvVodDetails(
                            item = item,
                            plot = info.plot,
                            cast = info.cast,
                            director = info.director,
                            genres = info.genres,
                            releaseDate = info.releaseDate,
                            duration = info.duration,
                            seasons = info.seasons,
                        ),
                    )
                }
            }
            result.onFailure { error ->
                _state.update {
                    it.copy(
                        loadingVodDetails = false,
                        vodDetails = IptvVodDetails(item = item),
                        error = "Could not load the details: ${friendly(error)}",
                    )
                }
            }
        }
    }

    fun closeVodDetails() {
        detailsJob?.cancel()
        _state.update { it.copy(vodDetails = null, loadingVodDetails = false) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    // ----- playback --------------------------------------------------------------------

    fun channelLaunch(channel: IptvChannel): PlayerLaunch? {
        val playlist = _state.value.playlists.firstOrNull { it.id == channel.playlistId } ?: return null
        val extension = when (_state.value.streamFormat) {
            IptvStreamFormat.HLS -> "m3u8"
            else -> "ts"
        }
        val url = channel.directUrl
            ?: if (playlist.isXtream) playlist.liveStreamUrl(channel.streamId, extension) else return null
        return playerLaunch(
            title = channel.name,
            url = url,
            logo = channel.logo,
            subtitle = channel.groupName,
            provider = playlist.name,
            parentKey = "iptv:channel:${channel.key}",
            parentType = "channel",
            videoId = null,
            contentType = "channel",
            headers = headersFor(playlist),
        )
    }

    fun archiveLaunch(channel: IptvChannel, programme: IptvProgramme, nowMs: Long): PlayerLaunch? {
        val archive = channel.catchup ?: return null
        val live = channelLaunch(channel) ?: return null
        val replay = IptvArchive.address(live.sourceUrl, archive, programme, nowMs,
            preferHls = _state.value.streamFormat == IptvStreamFormat.HLS) ?: return null
        return live.copy(
            title = programme.title,
            sourceUrl = replay,
            streamTitle = programme.title,
            streamSubtitle = channel.name,
            parentMetaId = "iptv:archive:${channel.key}:${programme.startMs}",
            parentMetaType = "iptv",
            contentType = "iptv",
        )
    }

    /**
     * Starts a movie or episode. VODStack titles ask the add-on for the stream first, so this
     * runs in the background and hands the launch to the player when the link is ready.
     */
    fun requestVodPlayback(
        item: IptvVodItem,
        episode: IptvEpisode? = null,
        onLaunch: suspend (PlayerLaunch) -> Unit,
    ) {
        val profile = ProfileRepository.activeProfileId
        scope.launch {
            val launch = try {
                if (item.source == IptvVodSource.PROVIDER) vodLaunch(item, episode) else vodStackLaunch(item, episode)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (ProfileRepository.activeProfileId != profile) return@launch
            if (launch == null) {
                val message = if (item.source == IptvVodSource.VODSTACK) {
                    "VODStack did not return a stream for this title."
                } else {
                    "This provider could not open the title. Check that the playlist is enabled and saved to your account."
                }
                showError(message)
                com.nuvio.app.core.ui.NuvioToastController.show(message)
            } else {
                onLaunch(launch)
            }
        }
    }

    internal suspend fun vodStackLaunch(item: IptvVodItem, episode: IptvEpisode?): PlayerLaunch? {
        val source = _state.value.vodstackSources.firstOrNull { it.key == item.playlistId } ?: return null
        val playingId = episode?.externalId?.takeIf { it.isNotBlank() } ?: item.externalId
        val url = vodStackStream(source, item.kind, playingId) ?: return null
        val title = episode?.let { "${item.name} • S${it.season} E${it.episode}" } ?: item.name
        return playerLaunch(
            title = title,
            url = url,
            logo = item.logo,
            subtitle = episode?.title ?: item.name,
            provider = source.name,
            parentKey = "vodstack:${item.externalId}",
            parentType = if (item.kind == IptvVodKind.MOVIE) "movie" else "series",
            videoId = "vodstack:${item.externalId}" + (episode?.let { ":${it.season}:${it.episode}" } ?: ""),
            contentType = "iptv",
            headers = emptyMap(),
        )
    }

    suspend fun vodLaunch(item: IptvVodItem, episode: IptvEpisode? = null): PlayerLaunch? {
        val profile = ProfileRepository.activeProfileId
        val playlist = _state.value.playlists.firstOrNull { it.id == item.playlistId && it.enabled && it.importVod }
            ?: return null
        val url = if (playlist.isXtream) {
            when (item.kind) {
                IptvVodKind.MOVIE -> LiveTvCloudSetupClient.vodPlaybackUrl(playlist.id, "movie", item.id, item.containerExtension)
                IptvVodKind.SERIES -> episode?.let {
                    LiveTvCloudSetupClient.vodPlaybackUrl(playlist.id, "series", it.id, it.containerExtension)
                }
            }
        } else item.directUrl
        if (url == null || ProfileRepository.activeProfileId != profile ||
            _state.value.playlists.none { it == playlist }) return null
        val title = episode?.let { "${item.name} • S${it.season} E${it.episode}" } ?: item.name
        return playerLaunch(
            title = title,
            url = url,
            logo = item.logo,
            subtitle = episode?.title ?: item.name,
            provider = playlist.name,
            parentKey = "iptv:${item.key}",
            parentType = if (item.kind == IptvVodKind.MOVIE) "movie" else "series",
            videoId = "iptv:${item.key}${episode?.let { ":${it.season}:${it.episode}" } ?: ""}",
            contentType = "iptv",
            headers = if (playlist.isXtream) emptyMap() else headersFor(playlist),
        )
    }

    private fun playerLaunch(
        title: String,
        url: String,
        logo: String?,
        subtitle: String?,
        provider: String,
        parentKey: String,
        parentType: String,
        videoId: String?,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
    ): PlayerLaunch = PlayerLaunch(
        profileId = ProfileRepository.activeProfileId,
        title = title,
        sourceUrl = url,
        sourceHeaders = headers,
        sourceResponseHeaders = emptyMap(),
        externalSubtitles = emptyList(),
        streamType = null,
        logo = logo,
        poster = null,
        background = null,
        streamTitle = title,
        streamSubtitle = subtitle,
        providerName = provider,
        providerAddonId = "iptv",
        contentType = contentType,
        videoId = videoId,
        parentMetaId = parentKey,
        parentMetaType = parentType,
    )

    /** Called when the user actually starts a channel, not while the list is drawn. */
    fun markRecent(channel: IptvChannel) {
        _state.update { state ->
            val recent = (listOf(channel.key) + state.recent.filterNot { it == channel.key })
                .take(RECENT_LIMIT)
            state.copy(recent = recent, selectedChannelKey = channel.key)
        }
        persist()
    }

    /** Bring recognized TV history into Recent without changing the desktop's selected channel. */
    fun mergeConnectRecentDurably(profileId: Int, keysNewestFirst: List<String>): Boolean {
        if (loadedProfile != profileId || profileId != ProfileRepository.activeProfileId ||
            loadedOwner != storageOwner() || loadedProfileIdentity != storageProfileIdentity() ||
            !_state.value.loaded) return false
        val state = _state.value
        val visible = state.channelsIn(IptvGroup.ALL, null).mapTo(HashSet()) { it.key }
        val remote = keysNewestFirst.filter { it in visible }.distinct()
        if (remote.isEmpty()) return keysNewestFirst.isEmpty()
        val unseen = remote.filterNot { it in state.recent }
        if (unseen.isEmpty()) return true
        _state.update { current ->
            current.copy(recent = (unseen + current.recent).distinct().take(RECENT_LIMIT))
        }
        return persist()
    }

    private fun headersFor(playlist: IptvPlaylist): Map<String, String> =
        if (playlist.kind == IptvSourceKind.M3U && playlist.userAgent.isNotBlank()) {
            mapOf("User-Agent" to playlist.userAgent)
        } else {
            emptyMap()
        }

    // ----- persistence -----------------------------------------------------------------

    private fun readPersisted(): IptvPersistedState? {
        val payload = IptvStorage.read() ?: return null
        return runCatching { json.decodeFromString<IptvPersistedState>(payload) }.getOrNull()
    }

    private fun persist(): Boolean {
        if (loadedProfile != ProfileRepository.activeProfileId || loadedOwner != storageOwner() ||
            loadedProfileIdentity != storageProfileIdentity()) return false
        val encoded = runCatching { json.encodeToString(persistedSnapshot(_state.value)) }.getOrNull() ?: return false
        val saved = IptvStorage.write(encoded)
        if (!saved) {
            _state.update { it.copy(error = "Could not save IPTV changes on this device. Please retry.") }
        }
        return saved
    }

    private fun persistCatalog() {
        val profile = loadedProfile ?: return
        if (profile != ProfileRepository.activeProfileId || loadedOwner != storageOwner() ||
            loadedProfileIdentity != storageProfileIdentity()) return
        val state = _state.value
        val catalog = IptvLocalCatalog(
            channels = state.channels,
            vodItems = state.vodItems.filter { it.source != IptvVodSource.VODSTACK },
            vodCategories = state.vodCategories.filter { it.source != IptvVodSource.VODSTACK },
            programmes = state.programmes,
        )
        if (profile != loadedProfile || profile != ProfileRepository.activeProfileId || loadedOwner != storageOwner() ||
            loadedProfileIdentity != storageProfileIdentity()) return
        try {
            IptvStorage.saveCatalog(profile, catalog)
        } catch (_: Exception) {
            if (profile == loadedProfile) showError("Could not save the TV guide and On Demand catalog on this device.")
        }
    }

    private fun persistedSnapshot(state: IptvUiState): IptvPersistedState = IptvPersistedState(
        playlists = state.playlists,
        epgSources = state.epgSources,
        favorites = state.favorites,
        pendingFavoriteEdits = state.pendingFavoriteEdits,
        favoriteReconciledScope = state.favoriteReconciledScope,
        recent = state.recent,
        hiddenGroups = state.hiddenGroups,
        hiddenChannels = state.hiddenChannels,
        streamFormat = state.streamFormat,
        searchResultsView = state.searchResultsView,
        searchPreview = state.searchPreview,
        bufferSeconds = state.bufferSeconds,
        selectedPlaylistId = state.selectedPlaylistId,
        lastChannelKey = state.selectedChannelKey,
        lastUpdatedMs = state.lastUpdatedMs,
        guideUpdatedMs = guideUpdatedMs,
    )

    // ----- helpers ---------------------------------------------------------------------

    private fun groupsOf(
        channels: List<IptvChannel>,
        hiddenGroups: Set<String>,
        hiddenChannels: Set<String>,
    ): List<IptvGroup> =
        channels
            .filterNot { it.key in hiddenChannels }
            .groupBy { it.groupId }
            .filterKeys { it !in hiddenGroups }
            .map { (id, list) -> IptvGroup(id = id, name = list.first().groupName, channelCount = list.size) }

    private fun groupKey(name: String): String = "g:" + name.trim().lowercase()

    private fun newId(): String =
        "iptv-${now()}-${(0..0xFFFF).random().toString(16)}"

    private fun serverLabel(server: String): String =
        server.substringAfter("://", server).substringBefore('/').ifBlank { "IPTV" }

    private fun showError(message: String) {
        _state.update { it.copy(error = message) }
    }

    private fun friendly(error: Throwable): String {
        val raw = when (error) {
            is IptvHttpException -> error.message ?: "The provider answered with an error."
            else -> error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName ?: "Unknown error"
        }
        // Provider links can carry ?username=…&password=…; never render those in the UI.
        return raw
            .replace(Regex("(?i)(username|password|token)=[^&\\s]+"), "$1=…")
            .replace(Regex("https?://\\S+"), "the provider link")
    }

    private fun IptvPlaylist.loadsXtreamGuide(): Boolean = isXtream && importLive

    private fun now(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
}
