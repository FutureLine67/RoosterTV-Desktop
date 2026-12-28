package com.nuvio.app.connect.receiver

import androidx.compose.runtime.Composable

/** Native protocol receivers are separate from account-based RoosterTV Connect. */
@Composable
expect fun NativeReceiverPanel()
