package com.acutis.firewall.service

import java.nio.ByteBuffer

/**
 * Reads and writes the packets the tunnel sees.
 *
 * Only DNS to port 53 is understood — over UDP or TCP, IPv4 or IPv6 — because the
 * tunnel routes nothing else: everything the parser rejects is traffic the filter
 * cannot act on, and the caller drops it.
 *
 * Every response is built with real checksums. UDP over IPv4 tolerates a zero
 * checksum, but IPv6 UDP and all TCP require a correct one, so a builder that
 * skipped them would produce packets the kernel silently discards.
 */
internal object DnsPacket {

    const val DNS_PORT = 53

    const val TCP_FIN = 0x01
    const val TCP_SYN = 0x02
    const val TCP_RST = 0x04
    const val TCP_PSH = 0x08
    const val TCP_ACK = 0x10

    private const val IPV4_HEADER_LEN = 20
    private const val IPV6_HEADER_LEN = 40
    private const val UDP_HEADER_LEN = 8
    private const val TCP_HEADER_LEN = 20
    private const val PROTOCOL_TCP = 6
    private const val PROTOCOL_UDP = 17
    private const val HOP_LIMIT = 64

    /** TCP option kind 2: maximum segment size. Only meaningful on a SYN. */
    private const val OPTION_MSS = 2
    private const val OPTION_MSS_LEN = 4

    /**
     * One inbound packet that carries DNS to port 53.
     *
     * The TCP fields are meaningless for UDP and left at their defaults.
     */
    class Inbound(
        val isIpv6: Boolean,
        val sourceIp: ByteArray,
        val destIp: ByteArray,
        val sourcePort: Int,
        val destPort: Int,
        val isTcp: Boolean,
        val flags: Int = 0,
        /** Sequence number of the first payload byte, or of the SYN when there is no payload. */
        val sequence: Long = 0,
        val acknowledgement: Long = 0,
        val window: Int = 0,
        /** Raw transport payload: for TCP it still carries the two-byte length prefix. */
        val payload: ByteArray = ByteArray(0),
    )

    /**
     * Parses [length] bytes of [packet]. Returns null for anything that is not a
     * DNS packet this tunnel can answer: another destination port, another
     * protocol, a truncated header, or an IPv6 extension header (the tunnel does
     * not route DNS through one, and walking the chain would only add failure
     * modes).
     */
    fun parse(packet: ByteArray, length: Int = packet.size): Inbound? {
        if (length < IPV4_HEADER_LEN || length > packet.size) return null
        return when ((packet[0].toInt() and 0xF0) shr 4) {
            4 -> parseIpv4(packet, length)
            6 -> parseIpv6(packet, length)
            else -> null
        }
    }

    private fun parseIpv4(packet: ByteArray, length: Int): Inbound? {
        val headerLength = (packet[0].toInt() and 0x0F) * 4
        if (headerLength < IPV4_HEADER_LEN || length < headerLength + UDP_HEADER_LEN) return null
        return parseTransport(
            packet = packet,
            offset = headerLength,
            length = length,
            protocol = packet[9].toInt() and 0xFF,
            sourceIp = packet.copyOfRange(12, 16),
            destIp = packet.copyOfRange(16, 20),
            isIpv6 = false,
        )
    }

    private fun parseIpv6(packet: ByteArray, length: Int): Inbound? {
        if (length < IPV6_HEADER_LEN + UDP_HEADER_LEN) return null
        return parseTransport(
            packet = packet,
            offset = IPV6_HEADER_LEN,
            length = length,
            protocol = packet[6].toInt() and 0xFF,
            sourceIp = packet.copyOfRange(8, 24),
            destIp = packet.copyOfRange(24, 40),
            isIpv6 = true,
        )
    }

    private fun parseTransport(
        packet: ByteArray,
        offset: Int,
        length: Int,
        protocol: Int,
        sourceIp: ByteArray,
        destIp: ByteArray,
        isIpv6: Boolean,
    ): Inbound? {
        val sourcePort = u16(packet, offset)
        val destPort = u16(packet, offset + 2)
        if (destPort != DNS_PORT) return null

        return when (protocol) {
            PROTOCOL_UDP -> {
                // The UDP length field is authoritative; anything past it is padding.
                val declared = u16(packet, offset + 4)
                val end = if (declared >= UDP_HEADER_LEN) {
                    minOf(length, offset + declared)
                } else {
                    length
                }
                Inbound(
                    isIpv6 = isIpv6,
                    sourceIp = sourceIp,
                    destIp = destIp,
                    sourcePort = sourcePort,
                    destPort = destPort,
                    isTcp = false,
                    payload = packet.copyOfRange(offset + UDP_HEADER_LEN, end),
                )
            }

            PROTOCOL_TCP -> {
                if (length < offset + TCP_HEADER_LEN) return null
                val dataOffset = ((packet[offset + 12].toInt() and 0xF0) shr 4) * 4
                if (dataOffset < TCP_HEADER_LEN || length < offset + dataOffset) return null
                Inbound(
                    isIpv6 = isIpv6,
                    sourceIp = sourceIp,
                    destIp = destIp,
                    sourcePort = sourcePort,
                    destPort = destPort,
                    isTcp = true,
                    flags = packet[offset + 13].toInt() and 0xFF,
                    sequence = u32(packet, offset + 4),
                    acknowledgement = u32(packet, offset + 8),
                    window = u16(packet, offset + 14),
                    payload = packet.copyOfRange(offset + dataOffset, length),
                )
            }

            else -> null
        }
    }

    /** Builds the UDP answer to [request]: addresses and ports swapped, payload as given. */
    fun buildUdpResponse(request: Inbound, payload: ByteArray): ByteArray = buildUdp(
        isIpv6 = request.isIpv6,
        sourceIp = request.destIp,
        destIp = request.sourceIp,
        sourcePort = request.destPort,
        destPort = request.sourcePort,
        payload = payload,
    )

    fun buildUdp(
        isIpv6: Boolean,
        sourceIp: ByteArray,
        destIp: ByteArray,
        sourcePort: Int,
        destPort: Int,
        payload: ByteArray,
    ): ByteArray {
        val ipHeaderLen = if (isIpv6) IPV6_HEADER_LEN else IPV4_HEADER_LEN
        val transportLen = UDP_HEADER_LEN + payload.size
        val buffer = ByteBuffer.allocate(ipHeaderLen + transportLen)

        putIpHeader(buffer, isIpv6, sourceIp, destIp, PROTOCOL_UDP, transportLen)

        buffer.putShort(sourcePort.toShort())
        buffer.putShort(destPort.toShort())
        buffer.putShort(transportLen.toShort())
        buffer.putShort(0) // checksum placeholder
        buffer.put(payload)

        val data = buffer.array()
        if (!isIpv6) writeIpv4HeaderChecksum(data)
        writeTransportChecksum(
            data = data,
            transportOffset = ipHeaderLen,
            transportLength = transportLen,
            checksumOffset = ipHeaderLen + 6,
            pseudoSum = pseudoHeaderSum(sourceIp, destIp, PROTOCOL_UDP, transportLen),
            // UDP may not carry a zero checksum: 0 means "not computed".
            zeroAsFFFF = true,
        )
        return data
    }

    /**
     * Builds one TCP segment. [mss] adds the maximum-segment-size option and is
     * only valid on a SYN; every other segment must leave it null.
     */
    fun buildTcpSegment(
        isIpv6: Boolean,
        sourceIp: ByteArray,
        destIp: ByteArray,
        sourcePort: Int,
        destPort: Int,
        sequence: Long,
        acknowledgement: Long,
        flags: Int,
        payload: ByteArray,
        window: Int = 65535,
        mss: Int? = null,
    ): ByteArray {
        val ipHeaderLen = if (isIpv6) IPV6_HEADER_LEN else IPV4_HEADER_LEN
        val optionsLen = if (mss != null) OPTION_MSS_LEN else 0
        val tcpHeaderLen = TCP_HEADER_LEN + optionsLen
        val transportLen = tcpHeaderLen + payload.size
        val buffer = ByteBuffer.allocate(ipHeaderLen + transportLen)

        putIpHeader(buffer, isIpv6, sourceIp, destIp, PROTOCOL_TCP, transportLen)

        buffer.putShort(sourcePort.toShort())
        buffer.putShort(destPort.toShort())
        // Truncating to Int keeps the low 32 bits, which is what wraps on the wire.
        buffer.putInt(sequence.toInt())
        buffer.putInt(acknowledgement.toInt())
        buffer.put(((tcpHeaderLen / 4) shl 4).toByte())
        buffer.put(flags.toByte())
        buffer.putShort(window.toShort())
        buffer.putShort(0) // checksum placeholder
        buffer.putShort(0) // urgent pointer
        if (mss != null) {
            buffer.put(OPTION_MSS.toByte())
            buffer.put(OPTION_MSS_LEN.toByte())
            buffer.putShort(mss.toShort())
        }
        buffer.put(payload)

        val data = buffer.array()
        if (!isIpv6) writeIpv4HeaderChecksum(data)
        writeTransportChecksum(
            data = data,
            transportOffset = ipHeaderLen,
            transportLength = transportLen,
            checksumOffset = ipHeaderLen + 16,
            pseudoSum = pseudoHeaderSum(sourceIp, destIp, PROTOCOL_TCP, transportLen),
            // A computed TCP checksum of 0 is legal and must be sent as 0: the
            // receiver folds the field back in, and 0xFFFF would fail that check.
            zeroAsFFFF = false,
        )
        return data
    }

    /** Largest TCP payload that still fits one [mtu]-sized packet. */
    fun maxTcpPayload(isIpv6: Boolean, mtu: Int): Int =
        mtu - (if (isIpv6) IPV6_HEADER_LEN else IPV4_HEADER_LEN) - TCP_HEADER_LEN

    /** Prefixes a DNS message with its two-byte length, as DNS over TCP requires. */
    fun frameDns(payload: ByteArray): ByteArray =
        ByteBuffer.allocate(2 + payload.size)
            .putShort(payload.size.toShort())
            .put(payload)
            .array()

    private fun putIpHeader(
        buffer: ByteBuffer,
        isIpv6: Boolean,
        sourceIp: ByteArray,
        destIp: ByteArray,
        protocol: Int,
        transportLength: Int,
    ) {
        if (isIpv6) {
            buffer.putInt(0x60000000) // version 6, no traffic class or flow label
            buffer.putShort(transportLength.toShort())
            buffer.put(protocol.toByte())
            buffer.put(HOP_LIMIT.toByte())
        } else {
            buffer.put(0x45.toByte()) // version 4, header length 5
            buffer.put(0) // DSCP/ECN
            buffer.putShort((IPV4_HEADER_LEN + transportLength).toShort())
            buffer.putShort(0) // identification
            buffer.putShort(0x4000.toShort()) // don't fragment
            buffer.put(HOP_LIMIT.toByte())
            buffer.put(protocol.toByte())
            buffer.putShort(0) // checksum placeholder
        }
        buffer.put(sourceIp)
        buffer.put(destIp)
    }

    private fun pseudoHeaderSum(
        sourceIp: ByteArray,
        destIp: ByteArray,
        protocol: Int,
        transportLength: Int,
    ): Int {
        var sum = 0
        var i = 0
        while (i + 1 < sourceIp.size) {
            sum += u16(sourceIp, i)
            i += 2
        }
        i = 0
        while (i + 1 < destIp.size) {
            sum += u16(destIp, i)
            i += 2
        }
        return sum + protocol + transportLength
    }

    private fun writeIpv4HeaderChecksum(data: ByteArray) {
        data[10] = 0
        data[11] = 0
        var sum = 0
        var i = 0
        while (i < IPV4_HEADER_LEN) {
            sum += u16(data, i)
            i += 2
        }
        putFolded(data, 10, sum)
    }

    private fun writeTransportChecksum(
        data: ByteArray,
        transportOffset: Int,
        transportLength: Int,
        checksumOffset: Int,
        pseudoSum: Int,
        zeroAsFFFF: Boolean,
    ) {
        data[checksumOffset] = 0
        data[checksumOffset + 1] = 0
        var sum = pseudoSum
        val end = transportOffset + transportLength
        var i = transportOffset
        while (i + 1 < end) {
            sum += u16(data, i)
            i += 2
        }
        if (i < end) sum += (data[i].toInt() and 0xFF) shl 8
        var checksum = fold(sum).inv() and 0xFFFF
        if (zeroAsFFFF && checksum == 0) checksum = 0xFFFF
        data[checksumOffset] = (checksum shr 8).toByte()
        data[checksumOffset + 1] = (checksum and 0xFF).toByte()
    }

    private fun putFolded(data: ByteArray, offset: Int, sum: Int) {
        val checksum = fold(sum).inv() and 0xFFFF
        data[offset] = (checksum shr 8).toByte()
        data[offset + 1] = (checksum and 0xFF).toByte()
    }

    private fun fold(sum: Int): Int {
        var folded = sum
        while ((folded shr 16) != 0) {
            folded = (folded and 0xFFFF) + (folded shr 16)
        }
        return folded
    }

    private fun u16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun u32(data: ByteArray, offset: Int): Long =
        (u16(data, offset).toLong() shl 16) or u16(data, offset + 2).toLong()
}

/**
 * Reassembles DNS over TCP, whose messages are length-prefixed and may arrive
 * split across segments.
 *
 * [append] returns every message that is now complete, in arrival order, so a
 * client that pipelines two queries on one connection is not left waiting for
 * bytes it has already sent. A buffer that cannot hold a legal message is reset
 * rather than grown without bound: a stream that never completes a length prefix
 * is not something the filter can answer.
 */
internal class DnsStreamBuffer {

    private companion object {
        /** Longest DNS message the two-byte prefix can describe, plus the prefix. */
        const val MAX_BUFFERED = 0xFFFF + 2
    }

    private var buffer = ByteArray(0)

    fun append(bytes: ByteArray): List<ByteArray> {
        if (bytes.isEmpty()) return emptyList()
        if (buffer.size + bytes.size > MAX_BUFFERED) {
            reset()
            return emptyList()
        }
        buffer += bytes

        val messages = mutableListOf<ByteArray>()
        while (buffer.size >= 2) {
            val expected = ((buffer[0].toInt() and 0xFF) shl 8) or (buffer[1].toInt() and 0xFF)
            if (buffer.size < 2 + expected) break
            messages += buffer.copyOfRange(2, 2 + expected)
            buffer = buffer.copyOfRange(2 + expected, buffer.size)
        }
        return messages
    }

    fun reset() {
        buffer = ByteArray(0)
    }
}
