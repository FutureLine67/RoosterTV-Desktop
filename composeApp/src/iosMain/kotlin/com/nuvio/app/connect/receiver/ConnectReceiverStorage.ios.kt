package com.nuvio.app.connect.receiver


actual object ConnectReceiverStorage {
    private const val payloadKey = "connect_receiver_payload"

    actual fun loadPayload(): String? =
        platform.Foundation.NSUserDefaults.standardUserDefaults.stringForKey(payloadKey)

    actual fun savePayload(payload: String) {
        platform.Foundation.NSUserDefaults.standardUserDefaults.setObject(payload, forKey = payloadKey)
    }
}
