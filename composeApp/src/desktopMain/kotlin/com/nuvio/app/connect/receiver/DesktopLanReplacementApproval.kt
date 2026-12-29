package com.nuvio.app.connect.receiver

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

internal object DesktopLanReplacementApproval {
    data class Request(val title: String, val answer: CompletableDeferred<Boolean> = CompletableDeferred())

    private val pending = MutableStateFlow<Request?>(null)
    val request = pending.asStateFlow()

    suspend fun ask(title: String): Boolean {
        val request = Request(title)
        if (!pending.compareAndSet(null, request)) return false
        return try {
            withTimeoutOrNull(15_000) { request.answer.await() } == true
        } finally {
            pending.compareAndSet(request, null)
        }
    }
}

@Composable
internal fun DesktopLanReplacementDialog() {
    val pending by DesktopLanReplacementApproval.request.collectAsState()
    val request = pending ?: return
    AlertDialog(
        onDismissRequest = { request.answer.complete(false) },
        title = { Text("Replace current playback?") },
        text = { Text("A paired local controller wants to play “${request.title}” on this device.") },
        confirmButton = {
            TextButton(onClick = { request.answer.complete(true) }) { Text("Replace playback") }
        },
        dismissButton = {
            TextButton(onClick = { request.answer.complete(false) }) { Text("Keep playing") }
        }
    )
}
