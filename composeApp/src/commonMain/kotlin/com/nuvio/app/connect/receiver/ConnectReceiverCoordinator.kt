package com.nuvio.app.connect.receiver

import com.nuvio.app.isDesktop
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile

private const val FOREGROUND_RESYNC_MS = 15_000L

/**
 * Process-scoped Connect receiver coordinator for the Desktop app.
 *
 * Owns the receiver identity, one long-poll loop, prompt state and command ordering. The active
 * player registers a [ConnectPlaybackSink] through [ConnectReceiverPlaybackBridge].
 */
class ConnectReceiverCoordinator(
    private val store: ConnectReceiverStore = ConnectReceiverStore(),
    private val api: ConnectReceiverApi = ConnectReceiverApi(),
    private val sink: ConnectPlaybackSink = ConnectReceiverSinkImpl(),
    private val deviceName: String = ConnectReceiverPlatform.deviceName().ifBlank { "Desktop" },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val authorize: () -> String? = { currentAccessToken() },
) : ConnectPlaybackReporter {
    private val sinks = mutableListOf<ConnectPlaybackSink>()
    private val eventMutex = Mutex()
    private val advanceMutex = Mutex()
    private var promptArmJob: Job? = null
    private val handledCommands = LinkedHashMap<String, JsonObject>()
    private val handledCommandsLock = SynchronizedObject()
    private val sinksLock = SynchronizedObject()

    init {
        registerPlaybackSink(sink)
    }

    private val _state = MutableStateFlow(
        ConnectUiState(
            receiverName = deviceName,
            guestGate = store.loadGuestGate(),
        ),
    )
    val state: StateFlow<ConnectUiState> = _state.asStateFlow()

    @Volatile private var foreground = false
    private var loopJob: Job? = null
    private val capabilities = ConnectCapabilities()
    private val heartbeatMutex = Mutex()
    private val localPlaybackMutex = Mutex()
    private var lastLocalPlaybackId: String? = null

    /** Publish metadata only; local watch progress remains owned by the ordinary desktop player. */
    suspend fun publishLocalPlayback(playback: JsonObject) = localPlaybackMutex.withLock {
        if (!_state.value.accountConnected || _state.value.guestGate || _state.value.activeSession != null) return@withLock
        val registration = store.loadRegistration() ?: return@withLock
        try {
            api.post("receivers/local-playback", registration.receiverToken, buildJsonObject {
                put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                put("requestId", ConnectReceiverPolicy.newRequestId("local"))
                put("receiverId", registration.receiverId)
                put("generation", registration.generation)
                put("playback", playback)
            })
            lastLocalPlaybackId = playback.str("itemId")
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
            // Older backends and transient failures must never interrupt the local player.
        }
    }

    fun clearLocalPlayback(itemId: String) {
        scope.launch {
            localPlaybackMutex.withLock {
                if (lastLocalPlaybackId != itemId) return@withLock
                val registration = store.loadRegistration() ?: return@withLock
                lastLocalPlaybackId = null
                try {
                    api.post("receivers/local-playback", registration.receiverToken, buildJsonObject {
                        put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                        put("requestId", ConnectReceiverPolicy.newRequestId("local"))
                        put("receiverId", registration.receiverId)
                        put("generation", registration.generation)
                        put("playback", JsonNull)
                    })
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            }
        }
    }
    @Volatile private var foregroundPushedAtElapsedMs = 0L
    @Volatile private var foregroundPushedValue: Boolean? = null

    // ---- Lifecycle -------------------------------------------------------

    fun setForeground(active: Boolean) {
        if (isDesktop || foreground == active) return
        foreground = active
        if (active) {
            _state.update { it.copy(presence = ConnectPresence.CONNECTING, lastError = null) }
            launchForegroundPush()
            startLoop()
        } else {
            stopLoop()
            _state.update { it.copy(presence = ConnectPresence.BACKGROUND) }
            launchForegroundPush()
        }
    }

    fun isForeground(): Boolean = foreground

    private fun launchForegroundPush() {
        scope.launch { pushForeground() }
    }

    fun retry() {
        if (!foreground) return
        _state.update { it.copy(presence = ConnectPresence.CONNECTING, lastError = null, updateRequired = false) }
        startLoop()
    }

    fun registerPlaybackSink(sink: ConnectPlaybackSink) {
        synchronized(sinksLock) { if (!sinks.contains(sink)) sinks.add(sink) }
    }

    fun unregisterPlaybackSink(sink: ConnectPlaybackSink) {
        synchronized(sinksLock) { sinks.remove(sink) }
    }

    private fun firstSink(): ConnectPlaybackSink? = synchronized(sinksLock) { sinks.firstOrNull() }

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch { runReceiverLoop() }
    }

    private fun stopLoop() {
        loopJob?.cancel()
        loopJob = null
    }

    // ---- Receiver loop ---------------------------------------------------

    private suspend fun runReceiverLoop() {
        var attempt = 0
        while (scope.isActive && foreground) {
            try {
                val registration = ensureRegistration()
                val authed = AuthRepository.state.value.let { it is AuthState.Authenticated && !it.isAnonymous }
                _state.update {
                    it.copy(
                        presence = ConnectPresence.READY,
                        receiverId = registration.receiverId,
                        generation = registration.generation,
                        guestGate = registration.guestGate,
                        accountConnected = authed,
                        lastError = null,
                        updateRequired = false,
                    )
                }
                // Re-assert the foreground flag while the loop runs. A heartbeat lost on a
                // flaky network or a fast pause/resume would otherwise leave the service
                // thinking the app is in the background, which blocks pairing and phone control.
                val stalePush = foregroundPushedValue != true ||
                    ConnectReceiverPlatform.elapsedRealtimeMs() - foregroundPushedAtElapsedMs >= FOREGROUND_RESYNC_MS
                if (foreground && stalePush) pushForeground()
                val body = buildJsonObject {
                    put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                    put("receiverId", registration.receiverId)
                    put("generation", registration.generation)
                    put("cursor", store.loadCursor())
                    put("waitMs", ConnectReceiverPolicy.LONG_POLL_MS)
                }
                val response = api.post("inbox/wait", registration.receiverToken, body)
                attempt = 0
                val inbox = parseInbox(response.result, response.serverTimeMs)
                updatePrompt(inbox.prompts)
                inbox.devices?.let { devices ->
                    val previous = _state.value
                    val knownGuests = previous.connectedDevices
                        .filter { it.platform == "guest" }
                        .map { it.receiverId }
                        .toSet()
                    val guestJoined = devices.any { it.platform == "guest" && it.receiverId !in knownGuests }
                    if (previous.connectedDevices != devices || (guestJoined && previous.challenge != null)) {
                        _state.update { current ->
                            current.copy(
                                connectedDevices = devices,
                                // A guest code is single-use; once a guest is connected it is dead.
                                challenge = if (guestJoined) null else current.challenge,
                                guestPairingActive = if (guestJoined) false else current.guestPairingActive,
                            )
                        }
                    }
                }
                if (inbox.commands.isNotEmpty()) {
                    handleCommands(registration, inbox)
                }
                _state.value.activeSession?.let { active ->
                    resyncActiveSession(registration, active.sessionId, active.itemId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ConnectApiException) {
                if (error.code == "OCCUPIED") {
                    // A long poll cancelled by a quick move to the background can stay active on
                    // the service for a moment. Wait quietly for it to end; show no error.
                    delay((error.retryAfterMs ?: 1_000L).coerceIn(250L, 2_500L))
                } else {
                    handleLoopError(error)
                    if (error.updateRequired) {
                        _state.update { it.copy(updateRequired = true, presence = ConnectPresence.ERROR) }
                    }
                    if (error.authLost || error.code == "STALE_STATE") store.clearRegistration()
                    delay(error.retryAfterMs?.coerceAtLeast(500L) ?: ConnectReceiverPolicy.backoffMs(attempt++, 0.2))
                }
            } catch (error: Exception) {
                _state.update {
                    it.copy(presence = ConnectPresence.ERROR, lastError = "The TV could not reach the service. Retrying…")
                }
                delay(ConnectReceiverPolicy.backoffMs(attempt++, 0.2))
            }
        }
    }

    private fun handleLoopError(error: ConnectApiException) {
        val presence = when (error.code) {
            "AUTH_REQUIRED", "STALE_STATE" -> ConnectPresence.CONNECTING
            else -> ConnectPresence.ERROR
        }
        _state.update { it.copy(presence = presence, lastError = error.message) }
    }

    private fun authOwner(): String? {
        val state = AuthRepository.state.value
        return (state as? AuthState.Authenticated)?.takeIf { !it.isAnonymous }?.userId
    }

    private suspend fun ensureRegistration(force: Boolean = false): ConnectReceiverRegistration {
        val authState = AuthRepository.state.value
        val ownerId = authOwner()
        val stored = store.loadRegistration()
        val storedFresh = stored != null && stored.expiresAtMs > connectReceiverNowMs() + 60_000L
        if (!force && stored != null && storedFresh) {
            // Auth can pass through Loading during a token refresh. Reopening then would create
            // a new room generation and close the active playback session as superseded.
            if (authState is AuthState.Loading || stored.ownerId == ownerId) {
                return stored
            }
        }
        val (installationId, installationSecret) = store.ensureInstallation()
        val bearer = authorize()
        fun openBody(): JsonObject = buildJsonObject {
            put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
            put("requestId", ConnectReceiverPolicy.newRequestId("open"))
            put("installationId", installationId)
            put("installationSecret", installationSecret)
            put("buildId", ConnectReceiverPlatform.appVersionName())
            put("platform", ConnectReceiverPolicy.PLATFORM)
            put("product", ConnectReceiverPolicy.PRODUCT)
            put("edition", ConnectReceiverPolicy.EDITION)
            put("name", deviceName)
            put("foreground", foreground)
            put(
                "capabilities",
                buildJsonObject {
                    put("actions", connectJsonArray(ConnectReceiverPolicy.PLAYBACK_ACTIONS.toList()))
                    put("navigation", connectJsonArray(ConnectReceiverPolicy.NAVIGATION_ACTIONS.toList()))
                },
            )
        }

        val response = try {
            api.post("receivers/open", bearer, openBody())
        } catch (error: ConnectApiException) {
            if (error.authLost && bearer != null) api.post("receivers/open", null, openBody()) else throw error
        }
        val result = response.result
        val receiverId = result.str("receiverId")
            ?: throw ConnectApiException("INVALID_REQUEST", "The Connect service did not return a receiver.", httpStatus = 200)
        val generation = result.str("generation")
            ?: throw ConnectApiException("INVALID_REQUEST", "The Connect service did not return a generation.", httpStatus = 200)
        val receiverToken = result.str("receiverToken")
            ?: throw ConnectApiException("INVALID_REQUEST", "The Connect service did not return a token.", httpStatus = 200)
        val registration = ConnectReceiverRegistration(
            receiverId = receiverId,
            generation = generation,
            receiverToken = receiverToken,
            expiresAtMs = result.optLong("receiverTokenExpiresAtMs") ?: (response.serverTimeMs + 24 * 60 * 60_000L),
            guestGate = result.boolOr("guestGate", false),
            ownerId = ownerId,
        )
        store.saveRegistration(registration)
        return registration
    }

    /**
     * Tells the service whether the app is in front. The flag is read inside the lock, so a
     * fast pause/resume pair cannot reach the service out of order.
     */
    private suspend fun pushForeground(): Boolean = heartbeatMutex.withLock {
        val registration = store.loadRegistration() ?: return@withLock false
        if (registration.expiresAtMs <= connectReceiverNowMs()) return@withLock false
        val active = foreground
        try {
            api.post(
                "receivers/heartbeat",
                registration.receiverToken,
                buildJsonObject {
                    put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                    put("requestId", ConnectReceiverPolicy.newRequestId("hb"))
                    put("receiverId", registration.receiverId)
                    put("generation", registration.generation)
                    put("foreground", active)
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock false
        }
        foregroundPushedAtElapsedMs = ConnectReceiverPlatform.elapsedRealtimeMs()
        foregroundPushedValue = active
        true
    }

    // ---- Pairing and guest flow ------------------------------------------

    fun requestPairingCode() {
        scope.launch {
            val registration = try {
                ensureRegistration()
            } catch (error: ConnectApiException) {
                if (error.authLost || error.code == "STALE_STATE") store.clearRegistration()
                _state.update { it.copy(lastError = error.message) }
                return@launch
            } catch (_: Exception) {
                _state.update { it.copy(lastError = "Could not make a pairing code. Try again.") }
                return@launch
            }
            try {
                val response = api.post(
                    "challenges",
                    registration.receiverToken,
                    buildJsonObject {
                        put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                        put("requestId", ConnectReceiverPolicy.newRequestId("ch"))
                        put("receiverId", registration.receiverId)
                        put("generation", registration.generation)
                    },
                )
                val result = response.result
                val code = ConnectReceiverPolicy.normalizePairCode(result.str("code").orEmpty()) ?: return@launch
                val ttlMs = result.longOr("ttlMs", ConnectReceiverPolicy.PAIR_CODE_TTL_MS)
                val expiresAtMs = result.optLong("expiresAtMs") ?: (response.serverTimeMs + ttlMs)
                // Fix the local deadline now. A screen re-entry must not restart the countdown.
                val localDeadlineMs = ConnectReceiverPlatform.elapsedRealtimeMs() +
                    (expiresAtMs - response.serverTimeMs).coerceAtLeast(0L)
                val challenge = ConnectChallenge(
                    challengeId = result.str("challengeId").orEmpty(),
                    code = code,
                    qrHandle = result.str("qrHandle"),
                    expiresAtMs = expiresAtMs,
                    ttlMs = ttlMs,
                    issuedAtServerMs = response.serverTimeMs,
                    localExpiresAtElapsedMs = localDeadlineMs,
                )
                _state.update {
                    it.copy(
                        challenge = challenge,
                        guestPairingActive = true,
                        lastError = null,
                    )
                }
            } catch (error: ConnectApiException) {
                _state.update { it.copy(lastError = error.message) }
            } catch (_: Exception) {
                _state.update { it.copy(lastError = "Could not make a pairing code. Try again.") }
            }
        }
    }

    fun cancelPairingCode() {
        val registration = store.loadRegistration()
        _state.update { it.copy(challenge = null, guestPairingActive = false) }
        if (registration == null) return
        scope.launch {
            runCatching {
                api.post(
                    "challenges/cancel",
                    registration.receiverToken,
                    buildJsonObject {
                        put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                        put("requestId", ConnectReceiverPolicy.newRequestId("cancel"))
                        put("receiverId", registration.receiverId)
                        put("generation", registration.generation)
                    },
                )
            }
        }
    }

    fun armPrompt(promptId: String) {
        _state.update { current ->
            if (current.prompt?.promptId == promptId) current.copy(promptArmed = true) else current
        }
    }

    fun approvePrompt(prompt: ConnectPrompt, localInputFresh: Boolean) = decidePrompt(prompt, "approve", localInputFresh)
    fun declinePrompt(prompt: ConnectPrompt, localInputFresh: Boolean) = decidePrompt(prompt, "decline", localInputFresh)

    private fun decidePrompt(prompt: ConnectPrompt, decision: String, localInputFresh: Boolean) {
        scope.launch {
            val registration = store.loadRegistration() ?: return@launch
            val current = _state.value
            val check = ConnectReceiverPolicy.validateDecisionInput(
                prompt = current.prompt,
                pendingId = prompt.pendingId,
                purpose = prompt.purpose,
                promptNonce = prompt.promptNonce,
                occupancyRevision = prompt.occupancyRevision,
                localInputFresh = localInputFresh && current.promptArmed,
                activeGeneration = registration.generation,
                receiverGeneration = registration.generation,
            )
            if (check !is DecisionCheck.Ok) {
                _state.update { it.copy(lastError = "This prompt is no longer active.") }
                return@launch
            }
            try {
                api.post(
                    "decisions",
                    registration.receiverToken,
                    buildJsonObject {
                        put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                        put("requestId", ConnectReceiverPolicy.newRequestId("dec"))
                        put("receiverId", registration.receiverId)
                        put("generation", registration.generation)
                        put("pendingId", prompt.pendingId)
                        put("purpose", prompt.purpose)
                        put("decision", decision)
                        put("promptNonce", prompt.promptNonce)
                        put("occupancyRevision", prompt.occupancyRevision)
                    },
                )
                _state.update {
                    it.copy(
                        prompt = null,
                        promptArmed = false,
                        guestName = if (prompt.purpose == "hostSource" && decision == "decline") null else it.guestName,
                        lastError = null,
                    )
                }
            } catch (error: ConnectApiException) {
                _state.update {
                    it.copy(
                        prompt = if (error.code == "EXPIRED" || error.code == "STALE_STATE") null else it.prompt,
                        promptArmed = false,
                        lastError = error.message,
                    )
                }
            }
        }
    }

    fun endGuestSession() {
        val session = _state.value.activeSession
        scope.launch {
            runCatching {
                endPlaybackInternal(
                    sessionId = session?.sessionId,
                    itemId = session?.itemId,
                    reason = "guestExited",
                    positionMs = session?.positionMs ?: 0L,
                    durationMs = session?.durationMs,
                    state = session?.state ?: "playing",
                    forceGate = true,
                )
            }
            store.saveGuestGate(true)
            _state.update {
                it.copy(guestGate = true, guestName = null, prompt = null, promptArmed = false)
            }
        }
    }

    fun chooseProfile() {
        scope.launch {
            val registration = store.loadRegistration() ?: return@launch
            try {
                val response = api.post(
                    "sessions/end",
                    registration.receiverToken,
                    buildJsonObject {
                        put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                        put("requestId", ConnectReceiverPolicy.newRequestId("profile"))
                        put("receiverId", registration.receiverId)
                        put("generation", registration.generation)
                        put("reason", "profileSelected")
                    },
                )
                val gate = response.result.boolOr("guestGate", false)
                store.saveGuestGate(gate)
                _state.update {
                    it.copy(guestGate = gate, guestName = null, activeSession = null, pendingHandoffTitle = null)
                }
            } catch (error: ConnectApiException) {
                _state.update { it.copy(lastError = error.message) }
            }
        }
    }

    fun dismissMessage() {
        _state.update { it.copy(lastError = null) }
    }

    fun cancelAutomaticAdvance() {
        _state.update { it.copy(activeSession = it.activeSession?.copy(autoplaySuspended = true)) }
    }

    // ---- Inbox -----------------------------------------------------------

    private fun parseInbox(root: JsonObject, serverTimeMs: Long): ConnectInboxResult {
        val commands = root.arr("commands").mapNotNull { item ->
            ConnectCommand(
                seq = item.intOr("seq"),
                commandId = item.str("commandId").orEmpty(),
                action = item.str("action").orEmpty(),
                argsJson = (item.obj("args") ?: JsonObject(emptyMap())).toString(),
                expectedSessionId = item.str("expectedSessionId"),
                expectedItemId = item.str("expectedItemId"),
                expiresAtMs = item.longOr("expiresAtMs", 0L),
            )
        }
        val prompts = root.arr("prompts").mapNotNull { item ->
            val requester = item.obj("requester")
            ConnectPrompt(
                promptId = item.str("promptId").orEmpty(),
                pendingId = item.str("pendingId").orEmpty(),
                purpose = item.str("purpose").orEmpty(),
                promptNonce = item.str("promptNonce").orEmpty(),
                expiresAtMs = item.longOr("expiresAtMs", 0L),
                occupancyRevision = item.longOr("occupancyRevision", 0L),
                title = item.str("title"),
                subtitle = item.str("subtitle"),
                profileId = if (item.hasValue("profileId")) item.intOr("profileId") else null,
                scope = item.str("scope"),
                historyDestination = item.str("historyDestination"),
                requesterKind = requester?.str("kind"),
                requesterLabel = requester?.str("label"),
                hasCurrentPlayback = item.boolOr("hasCurrentPlayback", false),
            )
        }
        val devices = if (root.containsKey("devices") && root["devices"] !is JsonNull) {
            root.arr("devices").mapNotNull { item ->
                ConnectDeviceEntry(
                    receiverId = item.str("key").orEmpty(),
                    name = item.str("name") ?: "Device",
                    platform = item.str("platform") ?: "phone",
                    presence = "online",
                    status = item.str("status") ?: "connected",
                )
            }
        } else null
        return ConnectInboxResult(
            commands = commands,
            prompts = prompts,
            cursor = root.intOr("cursor", store.loadCursor()),
            stateRevision = root.longOr("stateRevision", 0L),
            unchanged = root.boolOr("unchanged", false),
            serverTimeMs = serverTimeMs,
            devices = devices,
        )
    }

    /** Runs one sink call and logs the failure instead of hiding it. */
    private suspend fun runSinkCall(label: String, block: suspend () -> String): String =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            println("RoosterConnect: Connect $label failed: ${error.message}")
            "rejected"
        }

    private fun updatePrompt(prompts: List<ConnectPrompt>) {
        val current = _state.value.prompt
        val next = prompts.firstOrNull()
        if (next == null) {
            promptArmJob?.cancel()
            if (current != null) _state.update { it.copy(prompt = null, promptArmed = false) }
            return
        }
        if (current?.promptId == next.promptId) {
            if (current.copy(expiresAtMs = next.expiresAtMs) != current) {
                _state.update { it.copy(prompt = next) }
            }
            return
        }
        promptArmJob?.cancel()
        _state.update {
            it.copy(
                prompt = next,
                promptArmed = false,
                guestName = if (next.purpose == "hostSource") next.requesterLabel ?: it.guestName else it.guestName,
            )
        }
        // Only the owner's local input can approve; arm after a short release delay.
        promptArmJob = scope.launch {
            delay(ConnectReceiverPolicy.PROMPT_ARM_DELAY_MS)
            _state.update { latest ->
                if (latest.prompt?.promptId == next.promptId) latest.copy(promptArmed = true) else latest
            }
        }
    }

    private fun cachedReceipt(command: ConnectCommand): JsonObject? = synchronized(handledCommandsLock) {
        handledCommands[command.commandId]
    }

    private fun cacheReceipt(command: ConnectCommand, receipt: JsonObject) {
        if (command.commandId.isBlank()) return
        synchronized(handledCommandsLock) {
            handledCommands[command.commandId] = receipt
            if (handledCommands.size > 128) {
                val oldest = handledCommands.keys.firstOrNull()
                if (oldest != null) handledCommands.remove(oldest)
            }
        }
    }

    private suspend fun handleCommands(registration: ConnectReceiverRegistration, inbox: ConnectInboxResult) {
        val results = mutableListOf<JsonObject>()
        val savedCursor = store.loadCursor()
        // The cursor to acknowledge is the last local command sequence, not the server's cursor
        // field: after a room reset that field can be ahead of the new generation's commands.
        var highestSeq = savedCursor
        for (command in inbox.commands) {
            highestSeq = maxOf(highestSeq, command.seq)
            val receipt = if (command.commandId.isNotBlank() && command.seq <= savedCursor) {
                // An ack lost on a flaky network must not replay an already handled openItem.
                cachedReceipt(command) ?: skippedReceipt(command, "already_processed")
            } else if (command.commandId.isNotBlank()) {
                cachedReceipt(command) ?: executeCommand(registration, command).also { cacheReceipt(command, it) }
            } else {
                executeCommand(registration, command)
            }
            results.add(receipt)
        }
        // Save only after the service accepts the ack. Saving before lets a failed or cancelled
        // ack leave the local cursor ahead of the service.
        val ackBody = buildJsonObject {
            put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
            put("requestId", ConnectReceiverPolicy.newRequestId("ack"))
            put("receiverId", registration.receiverId)
            put("generation", registration.generation)
            put("cursor", highestSeq)
            put("results", buildJsonArray { results.forEach { add(it) } })
        }
        try {
            api.post("inbox/ack", registration.receiverToken, ackBody)
            store.saveCursor(highestSeq)
        } catch (error: ConnectApiException) {
            // A bad ack must not drop the registration: reopening creates a new room generation
            // and closes the playing session. The next inbox poll detects a real stale token.
            if (error.authLost) store.clearRegistration()
        }
    }

    private fun failedReceipt(command: ConnectCommand, code: String, message: String): JsonObject =
        buildJsonObject {
            put("commandId", command.commandId)
            put("status", "failed")
            put(
                "error",
                buildJsonObject {
                    put("code", code)
                    put("message", message)
                },
            )
        }

    private fun skippedReceipt(command: ConnectCommand, reason: String): JsonObject =
        buildJsonObject {
            put("commandId", command.commandId)
            put("status", "skipped")
            put("result", buildJsonObject { put("reason", reason) })
        }

    private fun appliedReceipt(command: ConnectCommand, result: JsonObject? = null): JsonObject =
        buildJsonObject {
            put("commandId", command.commandId)
            put("status", "applied")
            if (result != null) put("result", result)
        }

    private suspend fun executeCommand(registration: ConnectReceiverRegistration, command: ConnectCommand): JsonObject {
        val args = runCatching { parseJsonObject(command.argsJson) }.getOrDefault(JsonObject(emptyMap()))
        val current = _state.value
        if (command.action == "openItem") return handleOpenItem(registration, command, args)
        if (command.action !in ConnectReceiverPolicy.SUPPORTED_ACTIONS) {
            return failedReceipt(command, "INVALID_REQUEST", "This action is not supported.")
        }
        if (command.action !in ConnectReceiverPolicy.NAVIGATION_ACTIONS) {
            val session = current.activeSession
            if (session == null) {
                // The backend authorizes local item commands for the same account only.
                val controls = ConnectReceiverPlaybackBridge.activeControls
                if (!current.accountConnected || current.guestGate || controls == null ||
                    !controls.sessionId.startsWith("local_") || command.expectedSessionId != controls.sessionId ||
                    command.expectedItemId != controls.itemId) {
                    return failedReceipt(command, "STALE_STATE", "Nothing is playing on the TV.")
                }
                val status = withContext(Dispatchers.Main) {
                    if (command.action == "stop") {
                        if (controls.navigate("back")) "applied" else "skipped"
                    } else firstSink()?.applyCommand(command) ?: "rejected"
                }
                return if (status == "applied") appliedReceipt(command) else skippedReceipt(command, "unsupported_or_not_ready")
            }
            if (ConnectReceiverPolicy.isStaleItem(command.expectedSessionId, command.expectedItemId, session.sessionId, session.itemId)) {
                return failedReceipt(command, "STALE_STATE", "The TV moved to another item.")
            }
            if (!ConnectReceiverPolicy.canApplyCommand(command.action, session.isGuest, capabilities)) {
                return failedReceipt(command, "NOT_ALLOWED", "This action is not allowed.")
            }
        }
        return when (command.action) {
            "stop" -> handleStopCommand(registration, command, args)
            else -> {
                val sink = firstSink()
                    ?: return failedReceipt(command, "UNAVAILABLE", "No player is ready on the TV.")
                val status = runSinkCall("command ${command.action}") { sink.applyCommand(command) }
                when (status) {
                    "applied" -> appliedReceipt(command)
                    "skipped" -> skippedReceipt(command, "unsupported_or_not_ready")
                    else -> failedReceipt(command, "UNAVAILABLE", "The TV could not do that.")
                }
            }
        }
    }

    private suspend fun handleOpenItem(
        registration: ConnectReceiverRegistration,
        command: ConnectCommand,
        args: JsonObject,
    ): JsonObject {
        val sessionId = args.str("sessionId").orEmpty()
        val itemId = args.str("itemId").orEmpty()
        if (sessionId.isBlank() || itemId.isBlank()) {
            return failedReceipt(command, "INVALID_REQUEST", "The item reference is not valid.")
        }
        val openActive = _state.value.activeSession
        if (openActive != null && openActive.sessionId == sessionId && openActive.itemId == itemId) {
            // Duplicate openItem for the item already on screen: do not reopen or restart it.
            return appliedReceipt(command)
        }
        val contentJson = args.obj("content") ?: JsonObject(emptyMap())
        val content = parseContent(contentJson)
        val mode = args.str("mode") ?: "handoff"
        val sourceMode = args.str("sourceMode") ?: if (mode == "handoff") "phone" else "tv"
        val ownerKind = args.str("ownerKind") ?: if (sourceMode == "host") "guest" else "member"
        val isGuest = ownerKind == "guest"
        val profileId = if (!isGuest && args.hasValue("profileId")) {
            args.intOr("profileId").takeIf { it > 0 }
        } else null
        val transferRef = args.str("transferRef")
        val preview = args.obj("preview")
        val next = args.obj("next")
        val nextRef = next?.str("ref") ?: args.str("nextRef")
        val nextContentJson = next?.obj("content")?.toString()
        val nextPreviewObject = next?.obj("preview")
        val nextPreviewTitle = nextPreviewObject?.str("title") ?: nextPreviewObject?.str("subtitle")
        val nextArtworkUrl = nextPreviewObject?.str("artworkUrl")?.takeIf { it.startsWith("https://", ignoreCase = true) }
        val previewTitle = preview?.str("title")
        val artworkUrl = preview?.str("artworkUrl")?.takeIf { it.startsWith("https://", ignoreCase = true) }
        val title = previewTitle ?: content.title ?: content.videoId ?: content.catalogId ?: content.stationId ?: "TV item"
        val positionMs = args.longOr("positionMs", 0L).coerceAtLeast(0L)
        var descriptor: ConnectDescriptor? = null
        if (mode == "handoff") {
            if (transferRef == null) {
                return failedReceipt(command, "INVALID_REQUEST", "The handoff has no media reference.")
            }
            try {
                descriptor = redeemMedia(registration, sessionId, itemId, transferRef, isGuest)
            } catch (error: ConnectApiException) {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                return failedReceipt(command, error.code, error.message)
            } catch (_: Exception) {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                return failedReceipt(command, "UNSUPPORTED_MEDIA", "This stream is not compatible with the TV.")
            }
        }
        val request = ConnectPlaybackRequest(
            sessionId = sessionId,
            itemId = itemId,
            mode = mode,
            sourceMode = sourceMode,
            content = content,
            descriptor = descriptor,
            transferRef = transferRef,
            positionMs = positionMs,
            audioLanguage = args.str("audioLanguage"),
            captionsJson = args.obj("captions")?.toString(),
            isGuest = isGuest,
            nextRef = nextRef,
            nextContentJson = nextContentJson,
            nextPreviewTitle = nextPreviewTitle,
            previewTitle = previewTitle,
            ownerKind = ownerKind,
            profileId = profileId,
        )
        val session = ConnectActiveSession(
            sessionId = sessionId,
            itemId = itemId,
            mode = mode,
            sourceMode = sourceMode,
            title = title,
            artworkUrl = artworkUrl,
            state = "opening",
            positionMs = positionMs,
            durationMs = null,
            isGuest = isGuest,
            watchConfirmed = false,
            profileId = profileId,
            nextRef = nextRef,
            nextContentJson = nextContentJson,
            nextPreviewTitle = nextPreviewTitle,
            nextArtworkUrl = nextArtworkUrl,
            contentKind = content.kind,
            stationKey = content.stationId,
        )
        ConnectReceiverPlaybackBridge.clearUpNext()
        ConnectReceiverPlaybackBridge.setPendingNext(
            if (nextRef != null && nextContentJson != null) {
                ConnectNextMeta(sessionId, itemId, nextRef, nextContentJson, nextPreviewTitle)
            } else null,
        )
        _state.update { it.copy(activeSession = session, pendingHandoffTitle = null, prompt = null, promptArmed = false) }
        val sink = firstSink()
        if (sink == null) {
            ConnectReceiverPlaybackBridge.setPendingNext(null)
            endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
            return failedReceipt(command, "UNAVAILABLE", "No player is ready on the TV.")
        }
        val status = runSinkCall("openItem") { sink.openItem(request) }
        if (status != "applied") {
            println("RoosterConnect: openItem gave '$status' for session $sessionId item $itemId")
            ConnectReceiverPlaybackBridge.setPendingNext(null)
        }
        return when (status) {
            "applied" -> appliedReceipt(command)
            "no_exact_match" -> {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                failedReceipt(command, "NO_EXACT_MATCH", "The TV has no exact source for this item.")
            }
            "unsupported_media" -> {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                failedReceipt(command, "UNSUPPORTED_MEDIA", "This stream is not compatible with the TV.")
            }
            else -> {
                endPlaybackInternal(sessionId, itemId, "error", positionMs, null, "ended", forceGate = false)
                failedReceipt(command, "UNAVAILABLE", "The TV player could not open the item.")
            }
        }
    }

    /**
     * Advance one Connect episode to the prepared next item after a local TV request.
     * Guest and host-source sessions require a fresh local consent press by the caller.
     */
    suspend fun advanceToNext(localConsent: Boolean): Boolean = advanceMutex.withLock {
        val registration = store.loadRegistration() ?: return@withLock false
        _state.value.activeSession?.let { active ->
            resyncActiveSession(registration, active.sessionId, active.itemId)
        }
        val session = _state.value.activeSession ?: return@withLock false
        if (!localConsent && session.autoplaySuspended) return@withLock false
        val nextRef = session.nextRef ?: return@withLock false
        val nextContentJson = session.nextContentJson ?: return@withLock false
        if (ConnectNextRules.requiresLocalConsent(session.sourceMode, session.isGuest) && !localConsent) {
            _state.update { it.copy(lastError = "Someone on the TV must approve the next item.") }
            return@withLock false
        }
        val successor = runCatching { parseJsonObject(nextContentJson) }.getOrNull() ?: return@withLock false
        if (!localConsent && _state.value.activeSession?.autoplaySuspended != false) return@withLock false
        if (successor.str("kind").orEmpty().isBlank()) return@withLock false
        if (session.mode == "local") {
            val probe = ConnectPlaybackRequest(
                sessionId = session.sessionId, itemId = session.itemId, mode = session.mode,
                sourceMode = session.sourceMode, content = parseContent(successor), descriptor = null,
                transferRef = null, positionMs = 0L, audioLanguage = null, captionsJson = null,
                isGuest = session.isGuest, nextRef = null, profileId = session.profileId,
            )
            val sink = firstSink() ?: return@withLock false
            if (sink.prepareItem(probe) != "applied") {
                _state.update { it.copy(lastError = "No exact next-episode source is available on this desktop.") }
                return@withLock false
            }
        }
        val intentId = if (localConsent) null else {
            if (session.state != "ended") return@withLock false
            try {
                val intent = api.post("sessions/advance-intent", registration.receiverToken, buildJsonObject {
                    put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                    put("receiverId", registration.receiverId)
                    put("generation", registration.generation)
                    put("sessionId", session.sessionId)
                    put("itemId", session.itemId)
                    put("nextRef", nextRef)
                }).result
                val id = intent.str("intentId") ?: return@withLock false
                val deadline = minOf(intent.optLong("expiresAtMs") ?: 0L, connectReceiverNowMs() + 5_000L)
                var confirmed = false
                while (connectReceiverNowMs() < deadline) {
                    if (_state.value.activeSession?.autoplaySuspended != false) break
                    val current = api.get("state/${registration.receiverId}", registration.receiverToken)
                        .result.obj("snapshot")?.obj("current") ?: break
                    if (current.str("itemId") != session.itemId || current.boolOr("autoplaySuspended", true)) break
                    val pending = current.obj("advanceIntent")
                    if (pending?.str("intentId") == id && pending.boolOr("confirmed", false)) {
                        confirmed = true
                        break
                    }
                    delay(200L)
                }
                if (!confirmed) return@withLock false
                id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withLock false
            }
        }
        // The service expects successor = { content, preview? }; never add fields to the content.
        val successorBody = buildJsonObject {
            put("content", successor)
            session.nextPreviewTitle?.takeIf { it.isNotBlank() }?.let { title ->
                put("preview", buildJsonObject { put("title", title.take(256)) })
            }
        }
        val body = buildJsonObject {
            put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
            put("requestId", ConnectReceiverPolicy.newRequestId("adv"))
            put("receiverId", registration.receiverId)
            put("generation", registration.generation)
            put("sessionId", session.sessionId)
            put("itemId", session.itemId)
            put("nextRef", nextRef)
            put("successor", successorBody)
            put("localConsent", localConsent)
            if (intentId != null) put("intentId", intentId)
        }
        val result = try {
            api.post("sessions/advance", registration.receiverToken, body).result
        } catch (error: ConnectApiException) {
            _state.update { it.copy(lastError = error.message) }
            if (error.authLost) store.clearRegistration()
            return@withLock false
        }
        val newItemId = result.str("itemId") ?: return@withLock false
        val newSessionId = result.str("sessionId") ?: session.sessionId
        val transferRef = result.str("transferRef")
        val content = parseContent(successor)
        var descriptor: ConnectDescriptor? = null
        if (session.mode == "handoff") {
            if (transferRef == null) {
                _state.update { it.copy(lastError = "The next stream is not ready.") }
                return@withLock false
            }
            descriptor = try {
                redeemMedia(registration, newSessionId, newItemId, transferRef, session.isGuest)
            } catch (error: ConnectApiException) {
                _state.update { it.copy(lastError = error.message) }
                try {
                    endPlaybackInternal(newSessionId, newItemId, "error", 0L, null, "ended", forceGate = false)
                } catch (_: Exception) {
                    // The advance failed after redemption; keep the local error visible.
                }
                return@withLock false
            } catch (_: Exception) {
                _state.update { it.copy(lastError = "This stream is not compatible with the TV.") }
                return@withLock false
            }
        }
        val newTitle = session.nextPreviewTitle
            ?: content.title ?: content.videoId ?: content.catalogId ?: session.title
        val nextSession = ConnectActiveSession(
            sessionId = newSessionId,
            itemId = newItemId,
            mode = session.mode,
            sourceMode = session.sourceMode,
            title = newTitle,
            artworkUrl = session.nextArtworkUrl,
            state = "opening",
            positionMs = 0L,
            durationMs = null,
            isGuest = session.isGuest,
            watchConfirmed = false,
            profileId = session.profileId,
            nextRef = null,
            nextContentJson = null,
            nextPreviewTitle = null,
            nextArtworkUrl = null,
            contentKind = content.kind,
            stationKey = content.stationId,
        )
        ConnectReceiverPlaybackBridge.clearUpNext()
        ConnectReceiverPlaybackBridge.setPendingNext(null)
        _state.update { it.copy(activeSession = nextSession, lastError = null) }
        val request = ConnectPlaybackRequest(
            sessionId = newSessionId,
            itemId = newItemId,
            mode = session.mode,
            sourceMode = session.sourceMode,
            content = content,
            descriptor = descriptor,
            transferRef = transferRef,
            positionMs = 0L,
            audioLanguage = null,
            captionsJson = null,
            isGuest = session.isGuest,
            nextRef = null,
            nextContentJson = null,
            nextPreviewTitle = null,
            previewTitle = newTitle,
            ownerKind = if (session.isGuest) "guest" else "member",
            profileId = session.profileId,
        )
        val sink = firstSink()
        if (sink == null) {
            endPlaybackInternal(newSessionId, newItemId, "error", 0L, null, "ended", forceGate = false)
            return@withLock false
        }
        val status = runSinkCall("openItem(next)") { sink.openItem(request) }
        if (status == "applied") return@withLock true
        println("RoosterConnect: next openItem gave '$status' for session $newSessionId")
        endPlaybackInternal(newSessionId, newItemId, "error", 0L, null, "ended", forceGate = false)
        _state.update { it.copy(lastError = "The TV player could not open the next item.") }
        false
    }

    private suspend fun handleStopCommand(
        registration: ConnectReceiverRegistration,
        command: ConnectCommand,
        args: JsonObject,
    ): JsonObject {
        val session = _state.value.activeSession
            ?: return appliedReceipt(command, buildJsonObject { put("alreadyClosed", true) })
        val sink = firstSink()
        val status = if (sink != null) runCatching { sink.applyCommand(command) }.getOrNull() else null
        if (status != "applied") {
            // The player can still be loading and have no controls yet. Close its screen so it
            // cannot keep playing behind the guest gate after the session ends.
            runCatching { ConnectReceiverPlaybackBridge.requestClose() }
        }
        val position = session.positionMs
        endPlaybackInternal(session.sessionId, session.itemId, "stopped", position, session.durationMs, "paused", forceGate = false)
        return appliedReceipt(command)
    }

    private fun parseContent(json: JsonObject): ConnectContentRef = ConnectContentRef(
        kind = json.str("kind") ?: "movie",
        catalogId = json.str("catalogId"),
        videoId = json.str("videoId"),
        stationId = json.str("stationId"),
        season = if (json.hasValue("season")) json.intOr("season") else null,
        episode = if (json.hasValue("episode")) json.intOr("episode") else null,
        title = json.str("title"),
        rawJson = json.toString(),
        edition = json.str("edition"),
    )

    private suspend fun redeemMedia(
        registration: ConnectReceiverRegistration,
        sessionId: String,
        itemId: String,
        transferRef: String,
        isGuest: Boolean,
    ): ConnectDescriptor {
        val response = api.post(
            "media/redeem",
            registration.receiverToken,
            buildJsonObject {
                put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                put("requestId", ConnectReceiverPolicy.newRequestId("redeem"))
                put("receiverId", registration.receiverId)
                put("generation", registration.generation)
                put("sessionId", sessionId)
                put("itemId", itemId)
                put("transferRef", transferRef)
            },
        )
        val result = response.result
        val descriptor = result.obj("descriptor")
            ?: throw ConnectApiException("UNSUPPORTED_MEDIA", "The stream link is not valid.", httpStatus = 422)
        val url = descriptor.str("url").orEmpty()
        if (!ConnectReceiverPolicy.isAllowedMediaUrl(url, allowHttp = !isGuest)) {
            throw ConnectApiException("UNSUPPORTED_MEDIA", "This stream link is not safe for the TV.", httpStatus = 422)
        }
        val headers = mutableMapOf<String, String>()
        descriptor.obj("headers")?.forEach { (name, value) ->
            if (!ConnectReceiverPolicy.isAllowedMediaHeader(name, isGuest)) return@forEach
            val headerValue = (value as? JsonPrimitive)?.content.orEmpty()
            if (headerValue.isNotEmpty() && headerValue.none { it.code < 0x20 }) headers[name] = headerValue
        }
        return ConnectDescriptor(
            mediaAccessId = result.str("mediaAccessId").orEmpty(),
            kind = descriptor.str("kind") ?: "hls",
            url = url,
            headers = headers,
            expiresAtMs = descriptor.optLong("expiresAtMs") ?: result.optLong("expiresAtMs") ?: 0L,
            refreshAfterMs = result.longOr("refreshAfterMs", 0L),
        )
    }

    // ---- Playback observations and finalization -------------------------

    override fun report(event: ConnectPlaybackEvent) {
        if (!ConnectEventValidation.shouldAcceptEvent(_state.value.activeSession, event)) return
        scope.launch {
            eventMutex.withLock {
                val registration = store.loadRegistration() ?: return@withLock
                try {
                    val activeBefore = _state.value.activeSession?.takeIf {
                        it.sessionId == event.sessionId && it.itemId == event.itemId
                    }
                    val reportProfileId = activeBefore?.let { session ->
                        ConnectOwnershipRules.eventProfileId(
                            isGuest = session.isGuest,
                            ownerKind = if (session.isGuest) "guest" else "member",
                            effectiveProfileId = event.profileId ?: session.profileId,
                        )
                    }
                    val nextSeq = store.loadEventSeq(event.sessionId, event.itemId) + 1
                    val body = buildJsonObject {
                        put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
                        put("requestId", ConnectReceiverPolicy.newRequestId("ev"))
                        put("receiverId", registration.receiverId)
                        put("generation", registration.generation)
                        put("sessionId", event.sessionId)
                        put("itemId", event.itemId)
                        put("eventSeq", nextSeq)
                        put("state", event.state)
                        put("event", event.event)
                        put("observedAtMs", connectReceiverNowMs())
                        put("positionMs", event.positionMs.coerceAtLeast(0L))
                        if (event.durationMs != null) put("durationMs", event.durationMs)
                        if (event.appliedCommandId != null) put("appliedCommandId", event.appliedCommandId)
                        if (event.seekable != null) put("seekable", event.seekable)
                        if (reportProfileId != null) put("profileId", reportProfileId)
                        put("audioTrackId", event.audioTrackId?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("subtitleTrackId", event.subtitleTrackId?.let { JsonPrimitive(it) } ?: JsonNull)
                        if (event.trackRevision != null) put("trackRevision", event.trackRevision)
                        event.tracks?.let { tracks ->
                            put(
                                "tracks",
                                buildJsonObject {
                                    put("audio", tracksJson(tracks.audio))
                                    put("subtitles", tracksJson(tracks.subtitles))
                                },
                            )
                        }
                    }
                    val response = api.post("events", registration.receiverToken, body)
                    store.saveEventSeq(event.sessionId, event.itemId, nextSeq)
                    val confirmed = response.result.boolOr(
                        "watchConfirmed",
                        _state.value.activeSession?.watchConfirmed == true || event.event == "firstFrame",
                    )
                    _state.update { current ->
                        val session = current.activeSession
                        if (session == null || session.sessionId != event.sessionId || session.itemId != event.itemId) current
                        else current.copy(
                            activeSession = session.copy(
                                state = event.state,
                                positionMs = event.positionMs.coerceAtLeast(0L),
                                durationMs = event.durationMs ?: session.durationMs,
                                watchConfirmed = confirmed,
                                profileId = if (session.isGuest) null else (reportProfileId ?: session.profileId),
                            ),
                        )
                    }
                    if (event.event == "ended" &&
                        com.nuvio.app.features.player.PlayerSettingsRepository.uiState.value.streamAutoPlayNextEpisodeEnabled
                    ) {
                        scope.launch { advanceToNext(localConsent = false) }
                    }
                } catch (error: ConnectApiException) {
                    if (error.code == "STALE_STATE") {
                        // The POST may have committed while its response was lost, so the next
                        // report reuses the same sequence and is refused. Move the local sequence
                        // past it, then re-read the snapshot instead of dropping a session that
                        // may still be playing.
                        val attemptedSeq = store.loadEventSeq(event.sessionId, event.itemId) + 1
                        store.saveEventSeq(event.sessionId, event.itemId, attemptedSeq)
                        resyncActiveSession(registration, event.sessionId, event.itemId)
                    }
                } catch (_: Exception) {
                    // A failed telemetry call never interrupts local playback or input.
                }
            }
        }
    }

    /** Re-reads the TV snapshot after an ambiguous event reply and keeps or clears the session. */
    private suspend fun resyncActiveSession(
        registration: ConnectReceiverRegistration,
        sessionId: String,
        itemId: String,
    ) {
        val result = try {
            api.get("state/${registration.receiverId}", registration.receiverToken).result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The service did not answer; keep the local session so controls keep working.
            return
        }
        val snapshot = result.obj("snapshot")
        val current = snapshot?.obj("current")
        val matches = current != null &&
            current.str("sessionId") == sessionId &&
            current.str("itemId") == itemId
        if (!matches) {
            _state.update { state ->
                val active = state.activeSession
                if (active != null && active.sessionId == sessionId && active.itemId == itemId) {
                    state.copy(activeSession = null, pendingHandoffTitle = null)
                } else state
            }
            return
        }
        val live = current ?: return
        val next = live.obj("next")
        _state.update { state ->
            val active = state.activeSession
            if (active == null || active.sessionId != sessionId || active.itemId != itemId) state
            else state.copy(
                activeSession = active.copy(
                    state = live.str("state") ?: active.state,
                    positionMs = live.optLong("positionMs") ?: active.positionMs,
                    watchConfirmed = active.watchConfirmed || live.boolOr("watchConfirmed", false),
                    autoplaySuspended = active.autoplaySuspended || live.boolOr("autoplaySuspended", true),
                    nextRef = next?.str("ref"),
                    nextContentJson = next?.obj("content")?.toString(),
                    nextPreviewTitle = next?.obj("preview")?.str("title"),
                ),
            )
        }
    }

    override fun endPlayback(
        sessionId: String,
        itemId: String,
        reason: String,
        positionMs: Long,
        durationMs: Long?,
        state: String,
    ) {
        scope.launch {
            endPlaybackInternal(sessionId, itemId, reason, positionMs, durationMs, state, forceGate = false)
        }
    }

    private suspend fun endPlaybackInternal(
        sessionId: String?,
        itemId: String?,
        reason: String,
        positionMs: Long,
        durationMs: Long?,
        state: String,
        forceGate: Boolean,
    ) {
        val registration = store.loadRegistration() ?: return
        val active = _state.value.activeSession
        if (
            active != null &&
            sessionId != null && itemId != null &&
            (active.sessionId != sessionId || active.itemId != itemId)
        ) {
            // A late callback from an old player cannot close the current session or item.
            return
        }
        val body = buildJsonObject {
            put("v", ConnectReceiverPolicy.PROTOCOL_VERSION)
            put("requestId", ConnectReceiverPolicy.newRequestId("end"))
            put("receiverId", registration.receiverId)
            put("generation", registration.generation)
            put("reason", reason)
            if (!sessionId.isNullOrBlank()) put("sessionId", sessionId)
            if (!itemId.isNullOrBlank()) put("itemId", itemId)
            if (positionMs >= 0L && reason != "profileSelected") {
                put(
                    "final",
                    buildJsonObject {
                        put("positionMs", positionMs.coerceAtLeast(0L))
                        put("observedAtMs", connectReceiverNowMs())
                        put(
                            "state",
                            if (state in setOf("playing", "paused", "buffering", "ended", "recovering")) state else "paused",
                        )
                        if (durationMs != null && durationMs >= 0L) put("durationMs", durationMs)
                    },
                )
            }
        }
        try {
            val response = api.post("sessions/end", registration.receiverToken, body)
            val latest = _state.value.activeSession
            if (latest != null && sessionId != null && itemId != null &&
                (latest.sessionId != sessionId || latest.itemId != itemId)
            ) return
            val gate = if (forceGate) true else response.result.boolOr("guestGate", false)
            if (reason != "profileSelected" || !gate) store.saveGuestGate(gate)
            ConnectReceiverPlaybackBridge.clearUpNext()
            ConnectReceiverPlaybackBridge.setPendingNext(null)
            _state.update {
                it.copy(
                    guestGate = gate,
                    guestName = if (gate) it.guestName else null,
                    activeSession = null,
                    pendingHandoffTitle = null,
                )
            }
        } catch (error: ConnectApiException) {
            if (forceGate) {
                store.saveGuestGate(true)
                ConnectReceiverPlaybackBridge.clearUpNext()
                ConnectReceiverPlaybackBridge.setPendingNext(null)
                _state.update { it.copy(guestGate = true, activeSession = null) }
            } else {
                _state.update { it.copy(lastError = error.message) }
            }
        }
    }

    private fun tracksJson(items: List<ConnectTrackItem>): JsonArray = buildJsonArray {
        items.take(32).forEach { item ->
            add(
                buildJsonObject {
                    put("id", item.id)
                    item.label?.takeIf { it.isNotBlank() }?.let { put("label", it.take(64)) }
                    item.language?.takeIf { it.isNotBlank() }?.let { put("language", it.take(32)) }
                    put("selected", item.selected)
                },
            )
        }
    }
}

private val receiverArgsJson = kotlinx.serialization.json.Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    isLenient = false
}

private fun parseJsonObject(text: String): JsonObject =
    receiverArgsJson.parseToJsonElement(text) as JsonObject

private fun currentAccessToken(): String? =
    runCatching { SupabaseProvider.client.auth.currentSessionOrNull()?.accessToken }.getOrNull()
