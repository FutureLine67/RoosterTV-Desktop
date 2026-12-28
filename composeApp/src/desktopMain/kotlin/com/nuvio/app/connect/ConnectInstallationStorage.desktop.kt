package com.nuvio.app.connect

import com.nuvio.app.core.storage.DesktopStorage
import java.security.SecureRandom

actual object ConnectInstallationStorage {
    private const val KEY_INSTALLATION_ID = "installation_id"
    private const val KEY_INSTALLATION_SECRET = "installation_secret"
    private const val KEY_CONTROLLER_ID = "controller_id"
    private const val KEY_DISPLAY_NAME = "display_name"
    private const val KEY_RECEIPTS = "anonymous_receipts"
    private const val KEY_RECEIPT_HISTORY = "anonymous_receipt_history"

    private val random = SecureRandom()
    private val store = DesktopStorage.store("nuvio_connect")

    private fun hex(bytes: Int): String {
        val data = ByteArray(bytes)
        random.nextBytes(data)
        return data.joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    private fun stringForKey(key: String, create: () -> String): String {
        store.getString(key)?.takeIf { it.isNotBlank() }?.let { return it }
        val created = create()
        store.putString(key, created)
        return created
    }

    actual fun loadOrCreateInstallationId(): String =
        stringForKey(KEY_INSTALLATION_ID) { "install-${hex(12)}" }

    actual fun loadOrCreateInstallationSecret(): String =
        stringForKey(KEY_INSTALLATION_SECRET) { "sec-${hex(24)}" }

    actual fun loadOrCreateControllerId(): String =
        stringForKey(KEY_CONTROLLER_ID) { "phone-${hex(8)}" }

    actual fun saveDisplayName(name: String) {
        store.putString(KEY_DISPLAY_NAME, name)
    }

    actual fun loadDisplayName(): String? = store.getString(KEY_DISPLAY_NAME)

    actual fun loadReceiptPayload(): String? = store.getString(KEY_RECEIPTS)

    actual fun saveReceiptPayload(payload: String): Boolean =
        runCatching { store.putString(KEY_RECEIPTS, payload); true }.getOrDefault(false)

    actual fun loadReceiptHistoryPayload(): String? = store.getString(KEY_RECEIPT_HISTORY)

    actual fun saveReceiptHistoryPayload(payload: String): Boolean =
        runCatching { store.putString(KEY_RECEIPT_HISTORY, payload); true }.getOrDefault(false)
}
