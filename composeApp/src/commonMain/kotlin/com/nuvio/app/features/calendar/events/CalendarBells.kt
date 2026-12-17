package com.nuvio.app.features.calendar.events

import androidx.compose.runtime.*
import com.nuvio.app.core.sync.LiveTvCloudSetupClient
import com.nuvio.app.core.sync.patchCalendarFollows
import com.nuvio.app.core.sync.readCalendarFollows
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.servers.ServerItemRef
import com.nuvio.app.features.sports.SportsTime
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class CalendarFollow(
    val id: String, val type: String, val name: String,
    val poster: String = "", val background: String = "", val imdb: String = "", val addedAt: Long = 0L,
) {
    fun matches(id: String, imdbId: String?) = this.id == id ||
        !imdbId.isNullOrBlank() && (imdb == imdbId || this.id == imdbId)
}

@Serializable
internal data class BellSnapshot(
    val profile: Int = 0,
    val owner: String? = null,
    val titles: List<CalendarFollow> = emptyList(),
    val pending: Map<String, CalendarFollow?> = emptyMap(),
) {
    fun change(follow: CalendarFollow, enabled: Boolean): BellSnapshot = copy(
        titles = if (enabled) (titles + follow).distinctBy { it.id } else titles.filterNot { it.id == follow.id },
        pending = if (owner == null) emptyMap() else pending + (follow.id to follow.takeIf { enabled }),
    )
}

/** Separate from the library and watched state. A bell never changes watch progress. */
internal object CalendarBells {
    internal var load: (Int) -> String? = { null }
    internal var save: (Int, String) -> Unit = { _, _ -> }
    private val lock = SynchronizedObject()
    private val network = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val state = MutableStateFlow(BellSnapshot())
    val snapshot = state.asStateFlow()

    private fun store(next: BellSnapshot) {
        state.value = next
        save(next.profile, Json.encodeToString(BellSnapshot.serializer(), next))
    }

    fun open(profile: Int) = synchronized(lock) {
        val owner = LiveTvCloudSetupClient.setupOwner()
        if (state.value.profile == profile && state.value.owner == owner) return@synchronized
        val disk = runCatching { load(profile)?.let { Json.decodeFromString(BellSnapshot.serializer(), it) } }.getOrNull()
        state.value = disk?.takeIf { it.profile == profile && it.owner == owner } ?: BellSnapshot(profile, owner)
    }

    fun toggle(follow: CalendarFollow, enabled: Boolean) {
        val profile = ProfileRepository.activeProfileId
        synchronized(lock) {
            open(profile)
            store(state.value.change(follow, enabled))
        }
        NuvioToastController.show(if (enabled) "Following ${follow.name} on Home and Calendar" else "Bell off for ${follow.name}")
        scope.launch { sync() }
    }

    suspend fun sync() = network.withLock {
        val before = state.value
        val owner = before.owner ?: return@withLock
        if (owner != LiveTvCloudSetupClient.setupOwner() || before.profile != ProfileRepository.activeProfileId) return@withLock
        val remote = try {
            if (before.pending.isEmpty()) LiveTvCloudSetupClient.readCalendar(before.profile)
            else {
                val data = LiveTvCloudSetupClient.saveProfileSettings(owner, before.profile) {
                    patchCalendarFollows(it, before.profile, before.pending)
                }
                readCalendarFollows(data, before.profile)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return@withLock
        synchronized(lock) {
            if (state.value === before && owner == LiveTvCloudSetupClient.setupOwner() &&
                before.profile == ProfileRepository.activeProfileId && (before.pending.isNotEmpty() || remote != before.titles)) {
                store(before.copy(titles = remote, pending = emptyMap()))
            }
        }
    }
}

internal data class CalendarBell(val enabled: Boolean, val toggle: () -> Unit) {
    val label get() = if (enabled) "Turn off the bell" else "Follow on Home and Calendar"
}

@Composable
internal fun rememberCalendarBell(
    id: String, type: String, name: String, poster: String?, background: String?,
    imdbId: String?, release: String?,
): CalendarBell? {
    if (id.isBlank() || ServerItemRef.isServerId(id) || type !in setOf("movie", "series", "tv")) return null
    val snapshot by CalendarBells.snapshot.collectAsState()
    val imdb = (imdbId?.takeIf { it.startsWith("tt") } ?: id.takeIf { it.startsWith("tt") }).orEmpty()
    val existing = snapshot.titles.firstOrNull { it.matches(id, imdb) }
    if (type == "movie" && existing == null) {
        val today = SportsTime.todayIso()
        val date = release?.take(10).orEmpty()
        if (today.isBlank() || date.length < 4 || date.take(4) < today.take(4) ||
            date.length == 10 && date <= today) return null
    }
    return CalendarBell(existing != null) {
        val follow = existing ?: CalendarFollow(imdb.ifBlank { id }, if (type == "tv") "series" else type, name,
            poster.orEmpty(), background.orEmpty(), imdb, SportsTime.nowMs())
        CalendarBells.toggle(follow, existing == null)
    }
}
