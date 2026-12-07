package com.nuvio.app.features.linkfinder

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Datagram
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.aSocket
import io.ktor.utils.io.core.buildPacket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import kotlinx.io.write

/** [UdpTransport] on ktor-network (JVM/Android: NIO; iOS: POSIX sockets). No server, no extra permissions. */
object KtorUdpTransport : UdpTransport {

    private val selector: SelectorManager by lazy { SelectorManager(Dispatchers.Default) }

    override suspend fun <T> open(host: String, port: Int, block: suspend (UdpLink) -> T): T {
        val remote = InetSocketAddress(host, port)
        val socket = aSocket(selector).udp().connect(remote)
        try {
            return block(object : UdpLink {
                override suspend fun send(data: ByteArray) {
                    socket.send(Datagram(buildPacket { write(data) }, remote))
                }

                override suspend fun receive(timeoutMs: Long): ByteArray? =
                    withTimeoutOrNull(timeoutMs) { socket.receive().packet.readByteArray() }
            })
        } finally {
            socket.close()
        }
    }
}
