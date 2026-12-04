package org.hisn.core.engine.vpn

/**
 * Extracts the plaintext Server Name Indication (SNI) hostname from a TLS ClientHello packet.
 * Strictly passive metadata inspection — NEVER decrypts HTTPS traffic (No MITM invariant, ADR-004).
 */
object TlsSniExtractor {
    private const val CONTENT_TYPE_HANDSHAKE = 0x16
    private const val HANDSHAKE_CLIENT_HELLO = 0x01
    private const val EXTENSION_SERVER_NAME = 0x0000
    private const val NAME_TYPE_HOST_NAME = 0x00

    fun extractSni(payload: ByteArray, offset: Int = 0, length: Int = payload.size - offset): String? {
        // Minimum TLS record header (5) + handshake header (4) + version (2) + random (32) = 43 bytes
        if (offset < 0 || length < 43 || offset > payload.size || length > payload.size - offset) {
            return null
        }
        val end = offset + length
        if ((payload[offset].toInt() and 0xFF) != CONTENT_TYPE_HANDSHAKE) return null

        val recordLength = readUint16(payload, offset + 3)
        val recordEnd = minOf(end, offset + 5 + recordLength)
        var pos = offset + 5

        if (pos + 4 > recordEnd) return null
        if ((payload[pos].toInt() and 0xFF) != HANDSHAKE_CLIENT_HELLO) return null
        pos += 4 // Handshake type (1) + length (3)

        // ClientVersion (2) + Random (32)
        pos += 34
        if (pos + 1 > recordEnd) return null

        // Session ID
        val sessionIdLen = payload[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > recordEnd) return null

        // Cipher Suites
        val cipherSuitesLen = readUint16(payload, pos)
        pos += 2 + cipherSuitesLen
        if (pos + 1 > recordEnd) return null

        // Compression Methods
        val compressionLen = payload[pos].toInt() and 0xFF
        pos += 1 + compressionLen
        if (pos + 2 > recordEnd) return null

        // Extensions
        val extensionsLen = readUint16(payload, pos)
        pos += 2
        val extensionsEnd = minOf(recordEnd, pos + extensionsLen)

        while (pos + 4 <= extensionsEnd) {
            val extType = readUint16(payload, pos)
            val extLen = readUint16(payload, pos + 2)
            pos += 4
            if (pos + extLen > extensionsEnd) return null

            if (extType == EXTENSION_SERVER_NAME) {
                return parseServerNameExtension(payload, pos, extLen)
            }
            pos += extLen
        }
        return null
    }

    private fun parseServerNameExtension(payload: ByteArray, offset: Int, length: Int): String? {
        if (length < 5) return null
        val listLen = readUint16(payload, offset)
        var pos = offset + 2
        val listEnd = minOf(offset + length, pos + listLen)

        while (pos + 3 <= listEnd) {
            val nameType = payload[pos].toInt() and 0xFF
            val nameLen = readUint16(payload, pos + 1)
            pos += 3
            if (pos + nameLen > listEnd) return null
            if (nameType == NAME_TYPE_HOST_NAME && nameLen > 0) {
                val host = String(payload, pos, nameLen, Charsets.US_ASCII)
                return DomainFilterEngine.normalizeDomain(host)
            }
            pos += nameLen
        }
        return null
    }

    private fun readUint16(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
}
