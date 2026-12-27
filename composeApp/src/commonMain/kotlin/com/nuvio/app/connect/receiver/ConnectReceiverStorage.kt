package com.nuvio.app.connect.receiver

/**
 * App-private persistence for the Connect receiver: installation proof, receiver registration,
 * inbox cursor, event sequence numbers and the guest gate. Media URLs and guest tokens are never
 * stored here.
 */
expect object ConnectReceiverStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
}
