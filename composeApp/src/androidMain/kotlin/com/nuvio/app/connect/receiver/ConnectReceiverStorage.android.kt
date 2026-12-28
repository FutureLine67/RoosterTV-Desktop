package com.nuvio.app.connect.receiver

import android.content.Context
import android.content.SharedPreferences

actual object ConnectReceiverStorage {
    private const val preferencesName = "nuvio_connect_receiver"
    private const val payloadKey = "receiver_payload"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? = preferences?.getString(payloadKey, null)

    actual fun savePayload(payload: String) {
        preferences?.edit()?.putString(payloadKey, payload)?.apply()
    }
}
