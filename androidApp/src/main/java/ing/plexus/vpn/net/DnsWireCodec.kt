package ing.plexus.vpn.net

import java.io.ByteArrayOutputStream

/** Minimal DNS wire-format support shared by the bounded resolver probes.
 * Hand-rolled rather than a library because the client deliberately ships no
 * DNS dependency. */
internal object DnsWireCodec {

    /** Random-id query with RD set and one A/IN question for [qname]. The
     * caller owns qname choice; probes use either constant operational names or
     * deliberately cache-busting random subdomains. */
    fun buildQuery(id: Int, qname: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id shr 8); out.write(id and 0xff)
        out.write(0x01); out.write(0x00) // RD
        out.write(0x00); out.write(0x01) // QDCOUNT=1
        out.write(0x00); out.write(0x00) // ANCOUNT
        out.write(0x00); out.write(0x00) // NSCOUNT
        out.write(0x00); out.write(0x00) // ARCOUNT
        for (label in qname.trimEnd('.').split('.')) {
            val bytes = label.encodeToByteArray()
            require(bytes.isNotEmpty() && bytes.size <= 63) { "dns label out of range" }
            out.write(bytes.size)
            bytes.forEach { out.write(it.toInt()) }
        }
        out.write(0x00) // root terminator
        out.write(0x00); out.write(0x01) // QTYPE=A
        out.write(0x00); out.write(0x01) // QCLASS=IN
        return out.toByteArray()
    }

    /** Accepts only ordinary positive/negative recursion outcomes. NXDOMAIN
     * proves the resolver path just as well as NOERROR for cache-busting probe
     * names; malformed, spoofed and server-failure packets do not. */
    fun validateResponse(buffer: ByteArray, length: Int, id: Int): Boolean {
        if (length < 12 || length > buffer.size) return false
        val responseId = ((buffer[0].toInt() and 0xff) shl 8) or (buffer[1].toInt() and 0xff)
        if (responseId != id) return false
        val flags = buffer[2].toInt() and 0xff
        if (flags and 0x80 == 0) return false // QR must be set
        val rcode = buffer[3].toInt() and 0x0f
        return rcode == 0 || rcode == 3 // NOERROR or NXDOMAIN both prove a live resolver path
    }
}
