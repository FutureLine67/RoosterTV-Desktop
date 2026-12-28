package com.nuvio.app.connect.receiver

import com.nuvio.app.core.storage.DesktopStorage

actual object ConnectReceiverStorage {
    private const val payloadKey = "receiver_payload"
    private val store = DesktopStorage.store("nuvio_connect_receiver")

    actual fun loadPayload(): String? = store.getString(payloadKey)

    actual fun savePayload(payload: String) {
        store.putString(payloadKey, payload)
    }
}
