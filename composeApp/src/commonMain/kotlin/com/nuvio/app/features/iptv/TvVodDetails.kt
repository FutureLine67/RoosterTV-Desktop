package com.nuvio.app.features.iptv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.details.*
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.toContinueWatchingItem
import kotlinx.coroutines.*

@Composable
internal fun VodDetailsOverlay(
    details: IptvVodDetails,
    loading: Boolean,
    onClose: () -> Unit,
    onPlay: (PlayerLaunch) -> Unit,
    onOpenCatalog: ((MetaPreview) -> Unit)? = null,
) {
    key(details.item.key) {
        val item = details.item
        val preview by produceState<MetaPreview?>(null, item) {
            value = withContext(Dispatchers.Default) {
                withTimeoutOrNull(8000L) { vodArtwork(item) }?.takeIf { it.matchesItem(item) }
            }
        }
        val meta by produceState<MetaDetails?>(null, preview) {
            val match = preview ?: return@produceState
            value = withContext(Dispatchers.Default) {
                try {
                    withTimeoutOrNull(8000L) { MetaDetailsRepository.fetch(match.type, match.id) }
                        ?.takeIf { it.id == match.id && it.type == match.type }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
        TvVodDetails(details, loading, preview, meta, onClose, onOpenCatalog) { episode ->
            IptvRepository.requestVodPlayback(item, episode) { launch ->
                val catalog = preview ?: withTimeoutOrNull(2500) { vodArtwork(item) }?.takeIf { it.matchesItem(item) }
                val metadata = meta ?: catalog?.let { withTimeoutOrNull(2500) { it.resumeMeta(episode != null) } }
                if (launch.profileId != com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) return@requestVodPlayback
                val video = episode?.let { selected ->
                    metadata?.videos?.firstOrNull { it.season == selected.season && it.episode == selected.episode }
                }
                val saved = launch.videoId?.let { WatchProgressRepository.progressForVideo(it, launch.parentMetaId) }
                val target = launch.copy(
                    title = meta?.name ?: preview?.name ?: item.displayTitle,
                    poster = meta?.poster ?: preview?.poster ?: item.logo,
                    background = meta?.background ?: preview?.banner ?: item.backdrop,
                    logo = meta?.logo ?: preview?.logo,
                    seasonNumber = episode?.season, episodeNumber = episode?.episode,
                    episodeTitle = video?.title ?: episode?.title, episodeThumbnail = video?.thumbnail,
                    pauseDescription = video?.overview ?: meta?.description ?: details.plot,
                ).withCatalogIdentity(item, catalog, metadata)
                val progress = target.videoId?.let {
                    WatchProgressRepository.progressForVideo(it, target.parentMetaId, target.seasonNumber, target.episodeNumber)
                } ?: saved
                val resume = progress?.takeUnless { it.isEffectivelyCompleted }?.toContinueWatchingItem()
                val playback = if (target.parentMetaId != launch.parentMetaId) target
                    else target.copy(parentMetaId = "", videoId = null)
                onPlay(playback.copy(
                    initialPositionMs = resume?.resumePositionMs ?: 0L,
                    initialProgressFraction = resume?.resumeProgressFraction,
                ))
            }
        }
    }
}

private val muted = Color(0xFFCBCBCB)
private val shade = Color(0xFF101010)

@Composable
internal fun TvVodDetails(
    details: IptvVodDetails,
    loading: Boolean,
    preview: MetaPreview?,
    meta: MetaDetails?,
    onClose: () -> Unit,
    onOpenCatalog: ((MetaPreview) -> Unit)?,
    onEpisode: (IptvEpisode?) -> Unit,
) {
    val item = details.item
    val movie = item.kind == IptvVodKind.MOVIE
    val seasons = remember(details.seasons) {
        details.seasons.filter { it.episodes.isNotEmpty() }.sortedBy { if (it.season == 0) Int.MAX_VALUE else it.season }
    }
    var selected by remember(item.key) { mutableStateOf<Int?>(null) }
    val season = seasons.firstOrNull { it.season == selected } ?: seasons.firstOrNull()
    val first = season?.episodes?.firstOrNull()
    val background = meta?.background ?: preview?.banner ?: preview?.landscapePoster ?: item.backdrop ?: item.logo
    val logo = meta?.logo ?: preview?.logo
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val canPlay = movie || first != null
    LaunchedEffect(canPlay) { if (canPlay) focus.requestFocus() }
    Surface(Modifier.fillMaxSize(), color = shade, contentColor = Color.White) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val screen = maxHeight
            val inset = (maxWidth * .05f).coerceIn(16.dp, 96.dp)
            val heroWidth = if (maxWidth > 800.dp) .65f else 1f
            val button = (screen * .09f).coerceIn(44.dp, 78.dp)
            if (background != null) NuvioAsyncImage(background, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                0f to shade, .42f to shade.copy(.65f), 1f to Color.Transparent
            )).background(Brush.verticalGradient(.4f to Color.Transparent, 1f to shade.copy(.54f))))
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                Column(Modifier.fillMaxWidth().heightIn(min = screen).padding(horizontal = inset, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom)) {
                    Spacer(Modifier.height(46.dp))
                    var failed by remember(logo) { mutableStateOf(false) }
                    if (logo != null && !failed) {
                        NuvioAsyncImage(logo, preview?.name ?: item.displayTitle,
                            Modifier.fillMaxWidth(.4f).height(screen * .18f), alignment = Alignment.BottomStart,
                            onError = { failed = true })
                    } else Text(preview?.name ?: item.displayTitle, style = MaterialTheme.typography.displayMedium,
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (canPlay) {
                            Button(onClick = { onEpisode(first) }, modifier = Modifier.height(button).focusRequester(focus)
                                .onFocusChanged { if (it.isFocused) scope.launch { scroll.animateScrollTo(0) } },
                                contentPadding = PaddingValues(horizontal = 32.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                                Icon(Icons.Filled.PlayArrow, null, Modifier.size(32.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (first == null) "Play" else "Play S${first.season} E${first.episode}", fontSize = 20.sp)
                            }
                            if (movie) VodIcon(Icons.Filled.Download, "Download", Modifier.size(button)) {
                                IptvRepository.requestVodPlayback(item) { downloadVod(item, null, it) }
                            }
                        } else if (loading) CircularProgressIndicator(Modifier.size(30.dp), color = Color.White)
                        if (preview != null) {
                            VodLibraryActions(preview, Modifier.size(button))
                            val uri = LocalUriHandler.current
                            val trailer = meta?.let { selectHeroTrailer(it.trailers) }
                            val url = trailer?.url ?: trailer?.youtubePlaybackUrl()
                            if (url != null && url.startsWith("https://")) {
                                VodIcon(Icons.Filled.SmartDisplay, "Trailer", Modifier.size(button)) {
                                    runCatching { uri.openUri(url) }.onFailure { NuvioToastController.show("Could not open the trailer") }
                                }
                            }
                            if (onOpenCatalog != null) OutlinedButton(onClick = { onOpenCatalog(preview) },
                                modifier = Modifier.height(button), colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                border = BorderStroke(1.dp, muted)) { Text("More ways to watch") }
                        }
                    }
                    if (!loading && !canPlay && details.note == null) Text("This provider has no episodes available.", color = muted)
                    details.note?.let { Text(it, color = muted) }
                    val director = details.director ?: item.director ?: meta?.director?.joinToString()?.ifBlank { null }
                    val writer = meta?.writer?.joinToString()?.ifBlank { null }
                    if (director != null || writer != null) Text(if (director != null) "Director: $director" else "Writer: $writer",
                        color = muted, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val plot = meta?.description ?: preview?.description ?: details.plot ?: item.description
                    if (!plot.isNullOrBlank()) Text(plot, Modifier.fillMaxWidth(heroWidth), fontSize = 19.sp, lineHeight = 27.sp,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    val genres = meta?.genres?.takeIf { it.isNotEmpty() } ?: preview?.genres?.takeIf { it.isNotEmpty() }
                    val rating = meta?.imdbRating ?: preview?.imdbRating
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(listOfNotNull(genres?.joinToString(" • ") ?: details.genres ?: item.genres,
                            if (movie) details.releaseDate ?: preview?.releaseInfo ?: item.displayYear else item.displayYear ?: preview?.releaseInfo ?: details.releaseDate?.take(4),
                            item.rating?.takeIf { rating == null && it.isNotBlank() }?.let { "★ $it" }
                        ).joinToString("    •    "), Modifier.weight(1f, fill = false), color = muted, fontSize = 18.sp, maxLines = 1)
                        if (!rating.isNullOrBlank()) {
                            Text("IMDb", Modifier.background(Color(0xFFFFCC16), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp),
                                color = Color.Black, fontWeight = FontWeight.Black)
                            Text(rating, color = muted, fontSize = 18.sp)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val badge = listOfNotNull(meta?.ageRating ?: preview?.ageRating, meta?.status ?: preview?.status)
                            .filter(String::isNotBlank).joinToString("  |  ").uppercase()
                        if (badge.isNotBlank()) Text(badge, Modifier.border(1.dp, muted, RoundedCornerShape(6.dp))
                            .padding(horizontal = 10.dp, vertical = 3.dp), maxLines = 1)
                        Text(listOfNotNull(meta?.runtime ?: preview?.runtime ?: details.duration, meta?.country,
                            meta?.language ?: preview?.language, item.playlistName).filter(String::isNotBlank).joinToString("    •    "),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Column(Modifier.fillMaxWidth().background(shade.copy(.65f)).padding(start = inset, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(26.dp)) {
                    if (season != null) {
                        LazyRow(contentPadding = PaddingValues(top = 20.dp, end = inset),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(seasons) { entry ->
                                val active = season == entry
                                Surface(onClick = { selected = entry.season }, shape = CircleShape,
                                    modifier = Modifier.onFocusChanged {
                                        if (it.isFocused) scope.launch { delay(150L); scroll.animateScrollTo(scroll.maxValue) }
                                    },
                                    color = if (active) Color.White else Color(0xFF272727),
                                    contentColor = if (active) Color.Black else muted) {
                                    Text(if (entry.season == 0) "Specials" else "Season ${entry.season}",
                                        Modifier.padding(horizontal = 26.dp, vertical = 15.dp), fontSize = 20.sp)
                                }
                            }
                        }
                        key(season.season) {
                            val videos = remember(meta, season.season) {
                                meta?.videos?.filter { it.season == season.season }?.associateBy { it.episode }.orEmpty()
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(end = inset)) {
                                items(season.episodes) { episode ->
                                    EpisodeCard(item, episode, videos[episode.episode], { onEpisode(episode) })
                                }
                            }
                        }
                    }
                    val cast = meta?.cast?.takeIf { it.isNotEmpty() } ?: details.cast?.split(",")?.map { MetaPerson(it.trim()) }.orEmpty()
                    if (cast.isNotEmpty()) {
                        Text("Creator and Cast", style = MaterialTheme.typography.headlineSmall)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp), contentPadding = PaddingValues(end = inset)) {
                            items(cast) { person ->
                                Column(Modifier.width(142.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(Modifier.size(118.dp).clip(CircleShape).background(Color(0xFF353535)), contentAlignment = Alignment.Center) {
                                        Text(person.name.take(1), fontSize = 25.sp)
                                        person.photo?.let { NuvioAsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                    }
                                    Text(person.name, Modifier.padding(top = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    person.role?.let { Text(it, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        }
                    }
                }
            }
            VodIcon(Icons.Filled.Close, "Close", Modifier.align(Alignment.TopEnd).padding(18.dp).size(46.dp), onClose)
        }
    }
}

@Composable
internal fun VodIcon(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(onClick = onClick, shape = CircleShape, modifier = modifier.onFocusChanged { focused = it.isFocused },
        color = if (focused) Color.White else Color(0xF0242424), contentColor = if (focused) Color.Black else Color.White) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(27.dp)) }
    }
}

@Composable
private fun EpisodeCard(item: IptvVodItem, episode: IptvEpisode, video: MetaVideo?, onPlay: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(onClick = onPlay, modifier = Modifier.width(380.dp).height(245.dp).onFocusChanged { focused = it.isFocused },
        color = Color(0xFF252525), contentColor = Color.White, shape = RoundedCornerShape(16.dp),
        border = BorderStroke(if (focused) 3.dp else 1.dp, Color.White.copy(if (focused) 1f else .2f))) {
        Box {
            (video?.thumbnail ?: item.backdrop ?: item.logo)?.let {
                NuvioAsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.9f))))
                .padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)) {
                Text("EPISODE ${episode.episode}", Modifier.background(Color.Black.copy(.55f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp), fontSize = 12.sp)
                Text(video?.title ?: episode.title, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                video?.overview?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, color = muted) }
                video?.released?.let { Text(it.take(10), Modifier.align(Alignment.End), color = muted, fontSize = 13.sp) }
            }
            VodIcon(Icons.Filled.Download, "Download episode ${episode.episode}",
                Modifier.align(Alignment.TopEnd).padding(10.dp).size(42.dp)) {
                IptvRepository.requestVodPlayback(item, episode) { downloadVod(item, episode, it) }
            }
        }
    }
}
