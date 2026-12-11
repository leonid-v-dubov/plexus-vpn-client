package ing.plexus.vpn.net

import java.net.Socket

internal fun protectTcpSocketBeforeConnect(socket: Socket, protect: (Socket) -> Boolean): Boolean {
    socket.bind(null)
    return protect(socket)
}
