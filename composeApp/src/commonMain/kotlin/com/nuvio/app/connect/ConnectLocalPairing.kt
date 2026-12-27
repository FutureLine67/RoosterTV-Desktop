package com.nuvio.app.connect

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process link between the desktop remote and the desktop receiver. When the remote taps
 * Connect on this desktop's own receiver, the receiver UI opens and shows a fresh pairing code.
 */
object ConnectLocalPairing {
    private val _incomingRequest = MutableStateFlow(false)
    val incomingRequest: StateFlow<Boolean> = _incomingRequest.asStateFlow()

    fun notifyIncomingRequest() {
        _incomingRequest.value = true
    }

    fun clearIncomingRequest() {
        _incomingRequest.value = false
    }
}
