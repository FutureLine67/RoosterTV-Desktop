package com.nuvio.app.connect.receiver

import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide Desktop Connect receiver. The app calls [setForeground] when the window becomes
 * active or inactive. The player host registers open/close/navigation handlers on
 * [ConnectReceiverPlaybackBridge].
 */
object ConnectReceiverRuntime {
    val coordinator: ConnectReceiverCoordinator by lazy { ConnectReceiverCoordinator() }

    val state: StateFlow<ConnectUiState> get() = coordinator.state

    fun setForeground(active: Boolean) = coordinator.setForeground(active)

    fun retry() = coordinator.retry()

    fun requestPairingCode() = coordinator.requestPairingCode()

    fun cancelPairingCode() = coordinator.cancelPairingCode()

    fun armPrompt(promptId: String) = coordinator.armPrompt(promptId)

    fun approve(prompt: ConnectPrompt, localInputFresh: Boolean) =
        coordinator.approvePrompt(prompt, localInputFresh)

    fun decline(prompt: ConnectPrompt, localInputFresh: Boolean) =
        coordinator.declinePrompt(prompt, localInputFresh)

    fun endGuestSession() = coordinator.endGuestSession()

    fun chooseProfile() = coordinator.chooseProfile()

    fun dismissMessage() = coordinator.dismissMessage()
}
