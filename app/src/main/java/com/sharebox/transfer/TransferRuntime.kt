package com.sharebox.transfer

import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Process-wide transfer state; jobs are not cancelled when the Compose screen is recreated. */
object TransferRuntime {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val activeSendSocket = AtomicReference<Socket?>(null)
    val activeReceiveSocket = AtomicReference<Socket?>(null)
    @Volatile var serverSocket: ServerSocket? = null
    @Volatile var receiverPin: String = ""
    @Volatile var receiverIp: String = ""
}
