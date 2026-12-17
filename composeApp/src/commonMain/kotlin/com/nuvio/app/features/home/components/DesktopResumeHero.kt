package com.nuvio.app.features.home.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.iptv.providerProgress
import com.nuvio.app.features.watchprogress.ContinueWatchingItem
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.watchprogress.computeAirDateBadgeText
import com.nuvio.app.features.watchprogress.computePremiereBadgeText
import kotlinx.coroutines.delay

internal sealed interface HomeSelection {
    data class Resume(val item: ContinueWatchingItem) : HomeSelection
    data class Poster(val item: MetaPreview) : HomeSelection
}

internal val LocalHomePreview = staticCompositionLocalOf<((HomeSelection) -> Unit)?> { null }

// Keyboard focus is immediate. A short dwell keeps the hero stable as the mouse crosses a row.
@Composable
internal fun Modifier.tvPreview(onHighlight: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val highlight by rememberUpdatedState(onHighlight)
    LaunchedEffect(hovered) {
        if (hovered) {
            delay(130)
            highlight()
        }
    }
    return hoverable(source).onFocusChanged { if (it.hasFocus) highlight() }
}

@Composable
internal fun Modifier.homePreview(selection: HomeSelection): Modifier {
    val update = LocalHomePreview.current ?: return this
    return tvPreview { update(selection) }
}

@Composable
internal fun DesktopResumeHero(
    selection: HomeSelection,
    height: Dp,
    horizontalPadding: Dp,
    onResume: ((ContinueWatchingItem) -> Unit)?,
    onOpen: ((MetaPreview) -> Unit)?,
) {
    when (selection) {
        is HomeSelection.Resume -> {
            val item = selection.item
            val episode = item.seasonNumber?.let { s -> item.episodeNumber?.let { "S$s E$it" } }
            val home by HomeRepository.uiState.collectAsState()
            val catalog = remember(item.parentMetaId, item.parentMetaType, home) {
                home.sections.asSequence().flatMap { it.items.asSequence() }.firstOrNull {
                    it.type == item.parentMetaType && it.id == item.parentMetaId
                }
            }
            val details = remember(item.parentMetaId, item.parentMetaType) {
                if (item.providerProgress) null else MetaDetailsRepository.peek(item.parentMetaType, item.parentMetaId)
            }
            val today = CurrentDateProvider.todayIsoDate()
            val airDate = if (item.isPremiere) computePremiereBadgeText(item.released, today)
                else computeAirDateBadgeText(item.released, today)
            TvArtworkHero(
                title = item.title, logo = item.logo ?: details?.logo ?: catalog?.logo,
                backdrop = listOf(item.background, item.rawBackgroundUrl, details?.background, catalog?.banner, item.imageUrl, item.poster)
                    .firstOrNull { !it.isNullOrBlank() },
                metadata = if (episode != null) listOfNotNull(episode, item.episodeTitle?.takeIf(String::isNotBlank))
                    .joinToString(" · ") else listOfNotNull(
                    item.parentMetaType.takeIf { it == "series" || it == "movie" }?.replaceFirstChar { it.uppercase() },
                    details?.genres?.firstOrNull() ?: catalog?.genres?.firstOrNull(),
                    details?.releaseInfo ?: catalog?.releaseInfo,
                ).joinToString("  •  ").ifBlank { item.subtitle },
                imdbRating = details?.imdbRating ?: catalog?.imdbRating,
                badge = continueWatchingCardBadgeText(item, airDate),
                description = item.pauseDescription ?: details?.description ?: catalog?.description,
                height = height, horizontalPadding = horizontalPadding,
                onClick = onResume?.let { action -> { action(item) } },
            )
        }
        is HomeSelection.Poster -> {
            val item = selection.item
            TvArtworkHero(
                title = item.name, logo = item.logo,
                backdrop = item.banner ?: item.landscapePoster ?: item.poster,
                metadata = listOfNotNull(item.type.replaceFirstChar { it.uppercase() }, item.genres.firstOrNull(),
                    item.releaseInfo).joinToString("   •   "),
                imdbRating = item.imdbRating,
                description = item.description, height = height, horizontalPadding = horizontalPadding,
                onClick = onOpen?.let { action -> { action(item) } },
            )
        }
    }
}

@Composable
internal fun TvArtworkHero(
    title: String,
    backdrop: String?,
    metadata: String,
    description: String?,
    height: Dp,
    horizontalPadding: Dp,
    logo: String? = null,
    badge: String? = null,
    imdbRating: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().height(height).background(background)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        if (!backdrop.isNullOrBlank()) {
            NuvioAsyncImage(model = backdrop, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.77f).fillMaxHeight())
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
            0.23f to background, 0.40f to background.copy(alpha = 0.62f), 0.76f to Color.Transparent,
        )).background(Brush.verticalGradient(0.72f to Color.Transparent, 1f to background)))
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth(0.49f).widthIn(max = 680.dp)
                .padding(horizontal = horizontalPadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (!logo.isNullOrBlank()) {
                NuvioAsyncImage(model = logo, contentDescription = title, contentScale = ContentScale.Fit,
                    alignment = Alignment.BottomStart, modifier = Modifier.fillMaxWidth(0.66f).height(height * 0.41f))
            } else {
                Text(title, style = MaterialTheme.typography.headlineLarge, color = Color.White,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(metadata, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(0.83f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!badge.isNullOrBlank() || !imdbRating.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (!badge.isNullOrBlank()) Text(badge.uppercase(), color = Color.White,
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                    if (!imdbRating.isNullOrBlank()) {
                        if (!badge.isNullOrBlank()) Text("•", color = Color.White.copy(.55f))
                        Text("IMDb", Modifier.background(Color(0xFFFFCC16), RoundedCornerShape(2.dp)).padding(horizontal = 3.dp),
                            color = Color.Black, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        Text(imdbRating, color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (!description.isNullOrBlank()) Text(description, style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(0.9f), maxLines = if (height < 260.dp) 2 else 4, overflow = TextOverflow.Ellipsis)
        }
    }
}
