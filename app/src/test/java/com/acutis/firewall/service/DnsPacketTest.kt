package com.acutis.firewall.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.ByteBuffer

/**
 * The tunnel hands the kernel packets it builds itself, so a wrong length, port or
 * checksum is not a wrong answer — it is a packet the kernel drops, and DNS dies
 * silently. These tests therefore verify the built packets the way a receiver
 * would, by folding the checksum back in.
 */
class DnsPacketTest {

    private val clientV4 = byteArrayOf(10, 0, 0, 2)
    private val serverV4 = byteArrayOf(8, 8, 8, 8)
    private val clientV6 = ByteArray(16).also { it[0] = 0xfd.toByte(); it[15] = 2 }
    private val serverV6 = ByteArray(16).also { it[0] = 0x20; it[1] = 0x01; it[15] = 0x88.toByte() }

    private val dnsQuery = ByteArray(12) { if (it == 0) 0x12 else 0x34 }

    // ---- UDP over IPv4 -------------------------------------------------------

    @Test
    fun `an IPv4 UDP query is parsed`() {
        val inbound = DnsPacket.parse(udpV4Packet(payload = dnsQuery))!!

        assertThat(inbound.isIpv6).isFalse()
        assertThat(inbound.isTcp).isFalse()
        assertThat(inbound.sourceIp).isEqualTo(clientV4)
        assertThat(inbound.destIp).isEqualTo(serverV4)
        assertThat(inbound.sourcePort).isEqualTo(41234)
        assertThat(inbound.destPort).isEqualTo(DnsPacket.DNS_PORT)
        assertThat(inbound.payload).isEqualTo(dnsQuery)
    }

    @Test
    fun `an IPv4 UDP answer swaps the endpoints and carries the payload`() {
        val inbound = DnsPacket.parse(udpV4Packet(payload = dnsQuery))!!
        val answer = dnsQuery.copyOf().also { it[2] = 0x81.toByte() }

        val response = DnsPacket.buildUdpResponse(inbound, answer)

        val parsed = readPacket(response)
        assertThat(parsed.sourceIp).isEqualTo(serverV4)
        assertThat(parsed.destIp).isEqualTo(clientV4)
        assertThat(parsed.sourcePort).isEqualTo(DnsPacket.DNS_PORT)
        assertThat(parsed.destPort).isEqualTo(41234)
        assertThat(parsed.payload).isEqualTo(answer)
        assertIpv4HeaderChecksumValid(response)
        assertTransportChecksumValid(response, isIpv6 = false, isTcp = false)
    }

    // ---- UDP over IPv6 -------------------------------------------------------

    @Test
    fun `an IPv6 UDP query is parsed`() {
        val inbound = DnsPacket.parse(udpV6Packet(payload = dnsQuery))!!

        assertThat(inbound.isIpv6).isTrue()
        assertThat(inbound.isTcp).isFalse()
        assertThat(inbound.sourceIp).isEqualTo(clientV6)
        assertThat(inbound.destIp).isEqualTo(serverV6)
        assertThat(inbound.destPort).isEqualTo(DnsPacket.DNS_PORT)
        assertThat(inbound.payload).isEqualTo(dnsQuery)
    }

    /**
     * IPv6 has no header checksum and forbids a zero UDP checksum, so the builder
     * has to produce a real one or the packet never leaves the device.
     */
    @Test
    fun `an IPv6 UDP answer is a valid IPv6 packet with a real checksum`() {
        val inbound = DnsPacket.parse(udpV6Packet(payload = dnsQuery))!!

        val response = DnsPacket.buildUdpResponse(inbound, dnsQuery)

        assertThat((response[0].toInt() and 0xF0) shr 4).isEqualTo(6)
        assertThat(response[6].toInt() and 0xFF).isEqualTo(17)
        assertThat(payloadLength(response)).isEqualTo(response.size - 40)
        assertThat(u16(response, 40 + 6)).isNotEqualTo(0)
        assertTransportChecksumValid(response, isIpv6 = true, isTcp = false)

        val parsed = readPacket(response)
        assertThat(parsed.sourceIp).isEqualTo(serverV6)
        assertThat(parsed.destIp).isEqualTo(clientV6)
        assertThat(parsed.destPort).isEqualTo(41234)
    }

    // ---- TCP -----------------------------------------------------------------

    @Test
    fun `a TCP segment is parsed with its sequence numbers and raw payload`() {
        val payload = DnsPacket.frameDns(dnsQuery)

        val inbound = DnsPacket.parse(
            tcpV4Packet(payload = payload, sequence = 1000, acknowledgement = 500, flags = DnsPacket.TCP_PSH or DnsPacket.TCP_ACK)
        )!!

        assertThat(inbound.isTcp).isTrue()
        assertThat(inbound.sequence).isEqualTo(1000)
        assertThat(inbound.acknowledgement).isEqualTo(500)
        assertThat(inbound.window).isEqualTo(65535)
        assertThat(inbound.flags and DnsPacket.TCP_ACK).isNotEqualTo(0)
        // Still length-prefixed: DnsStreamBuffer owns the reassembly.
        assertThat(inbound.payload).isEqualTo(payload)
    }

    @Test
    fun `a TCP answer carries the sequence numbers and a valid checksum`() {
        val inbound = DnsPacket.parse(
            tcpV4Packet(payload = DnsPacket.frameDns(dnsQuery), sequence = 1000, acknowledgement = 500)
        )!!

        val response = DnsPacket.buildTcpSegment(
            isIpv6 = false,
            sourceIp = inbound.destIp,
            destIp = inbound.sourceIp,
            sourcePort = inbound.destPort,
            destPort = inbound.sourcePort,
            sequence = 501,
            acknowledgement = 1000L + inbound.payload.size,
            flags = DnsPacket.TCP_PSH or DnsPacket.TCP_ACK or DnsPacket.TCP_FIN,
            payload = DnsPacket.frameDns(dnsQuery),
        )

        val parsed = readPacket(response)
        assertThat(parsed.isTcp).isTrue()
        assertThat(parsed.sequence).isEqualTo(501)
        assertThat(parsed.acknowledgement).isEqualTo(1000L + inbound.payload.size)
        assertThat(parsed.flags and DnsPacket.TCP_FIN).isNotEqualTo(0)
        assertThat(parsed.sourcePort).isEqualTo(DnsPacket.DNS_PORT)
        assertThat(parsed.destPort).isEqualTo(41234)
        assertIpv4HeaderChecksumValid(response)
        assertTransportChecksumValid(response, isIpv6 = false, isTcp = true)
    }

    /** The client sizes its segments from the MSS we advertise on the SYN-ACK. */
    @Test
    fun `a SYN-ACK advertises the maximum segment size and keeps the option aligned`() {
        val response = DnsPacket.buildTcpSegment(
            isIpv6 = true,
            sourceIp = serverV6,
            destIp = clientV6,
            sourcePort = DnsPacket.DNS_PORT,
            destPort = 41234,
            sequence = 7,
            acknowledgement = 1001,
            flags = DnsPacket.TCP_SYN or DnsPacket.TCP_ACK,
            payload = ByteArray(0),
            mss = DnsPacket.maxTcpPayload(isIpv6 = true, mtu = 1500),
        )

        val dataOffset = ((response[40 + 12].toInt() and 0xF0) shr 4) * 4
        assertThat(dataOffset).isEqualTo(24)
        assertThat(response[40 + 20].toInt() and 0xFF).isEqualTo(2) // option kind: MSS
        assertThat(response[40 + 21].toInt() and 0xFF).isEqualTo(4) // option length
        assertThat(u16(response, 40 + 22)).isEqualTo(1440)
        assertTransportChecksumValid(response, isIpv6 = true, isTcp = true)
    }

    @Test
    fun `a segment's payload fits the MTU for both families`() {
        assertThat(DnsPacket.maxTcpPayload(isIpv6 = false, mtu = 1500)).isEqualTo(1460)
        assertThat(DnsPacket.maxTcpPayload(isIpv6 = true, mtu = 1500)).isEqualTo(1440)
    }

    // ---- rejected packets ----------------------------------------------------

    @Test
    fun `traffic that is not DNS to port 53 is rejected`() {
        val otherPort = udpV4Packet(payload = dnsQuery).also { it[22] = 0x01; it[23] = 0xBB.toByte() } // 443
        assertThat(DnsPacket.parse(otherPort)).isNull()

        val icmp = udpV4Packet(payload = dnsQuery).also { it[9] = 1 }
        assertThat(DnsPacket.parse(icmp)).isNull()

        assertThat(DnsPacket.parse(ByteArray(10))).isNull()
        assertThat(DnsPacket.parse(ByteArray(0))).isNull()
    }

    /**
     * An extension header means the transport header is not where the parser
     * expects it. Guessing would mean answering a query that was never read.
     */
    @Test
    fun `an IPv6 packet with an extension header is rejected`() {
        val packet = udpV6Packet(payload = dnsQuery)
        packet[6] = 0 // hop-by-hop options instead of UDP

        assertThat(DnsPacket.parse(packet)).isNull()
    }

    @Test
    fun `a truncated TCP header is rejected`() {
        val packet = tcpV4Packet(payload = dnsQuery)
        val truncated = packet.copyOf(20 + 12) // IP header plus half a TCP header

        assertThat(DnsPacket.parse(truncated)).isNull()
    }

    // ---- TCP reassembly ------------------------------------------------------

    @Test
    fun `a query split across segments is reassembled`() {
        val framed = DnsPacket.frameDns(dnsQuery)
        val buffer = DnsStreamBuffer()

        assertThat(buffer.append(framed.copyOfRange(0, 5))).isEmpty()
        assertThat(buffer.append(framed.copyOfRange(5, framed.size)).map { it.toList() })
            .containsExactly(dnsQuery.toList())
    }

    /** A pipelined second query must not wait for bytes the client already sent. */
    @Test
    fun `two queries in one segment are returned in order`() {
        val buffer = DnsStreamBuffer()
        val first = dnsQuery.copyOf().also { it[0] = 1 }
        val second = dnsQuery.copyOf().also { it[0] = 2 }

        val messages = buffer.append(DnsPacket.frameDns(first) + DnsPacket.frameDns(second))

        assertThat(messages.map { it.toList() })
            .containsExactly(first.toList(), second.toList())
            .inOrder()
    }

    /** A stream that never completes a length prefix must not grow without bound. */
    @Test
    fun `an oversized stream is dropped and leaves a usable buffer`() {
        val buffer = DnsStreamBuffer()

        assertThat(buffer.append(ByteArray(0xFFFF) { 0xFF.toByte() })).isEmpty()
        assertThat(buffer.append(ByteArray(0xFFFF) { 0xFF.toByte() })).isEmpty()
        // Dropped, not merely refused: a fresh message still parses.
        assertThat(buffer.append(DnsPacket.frameDns(dnsQuery)).map { it.toList() })
            .containsExactly(dnsQuery.toList())
    }

    // ---- helpers -------------------------------------------------------------

    private fun udpV4Packet(payload: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(20 + 8 + payload.size)
        buffer.put(0x45.toByte())
        buffer.put(0)
        buffer.putShort((20 + 8 + payload.size).toShort())
        buffer.putShort(0)
        buffer.putShort(0x4000.toShort())
        buffer.put(64)
        buffer.put(17)
        buffer.putShort(0)
        buffer.put(clientV4)
        buffer.put(serverV4)
        buffer.putShort(41234.toShort())
        buffer.putShort(DnsPacket.DNS_PORT.toShort())
        buffer.putShort((8 + payload.size).toShort())
        buffer.putShort(0)
        buffer.put(payload)
        return buffer.array()
    }

    private fun udpV6Packet(payload: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(40 + 8 + payload.size)
        buffer.putInt(0x60000000)
        buffer.putShort((8 + payload.size).toShort())
        buffer.put(17)
        buffer.put(64)
        buffer.put(clientV6)
        buffer.put(serverV6)
        buffer.putShort(41234.toShort())
        buffer.putShort(DnsPacket.DNS_PORT.toShort())
        buffer.putShort((8 + payload.size).toShort())
        buffer.putShort(0)
        buffer.put(payload)
        return buffer.array()
    }

    private fun tcpV4Packet(
        payload: ByteArray,
        sequence: Long = 1,
        acknowledgement: Long = 0,
        flags: Int = DnsPacket.TCP_PSH or DnsPacket.TCP_ACK,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(20 + 20 + payload.size)
        buffer.put(0x45.toByte())
        buffer.put(0)
        buffer.putShort((20 + 20 + payload.size).toShort())
        buffer.putShort(0)
        buffer.putShort(0x4000.toShort())
        buffer.put(64)
        buffer.put(6)
        buffer.putShort(0)
        buffer.put(clientV4)
        buffer.put(serverV4)
        buffer.putShort(41234.toShort())
        buffer.putShort(DnsPacket.DNS_PORT.toShort())
        buffer.putInt(sequence.toInt())
        buffer.putInt(acknowledgement.toInt())
        buffer.put((5 shl 4).toByte())
        buffer.put(flags.toByte())
        buffer.putShort(65535.toShort())
        buffer.putShort(0)
        buffer.putShort(0)
        buffer.put(payload)
        return buffer.array()
    }

    /**
     * Reads a packet the way a receiver would. [DnsPacket.parse] only accepts what
     * the tunnel answers — DNS to port 53 — so it cannot read our own answers,
     * whose destination port is the client's ephemeral one.
     */
    private class ReadPacket(
        val isTcp: Boolean,
        val sourceIp: ByteArray,
        val destIp: ByteArray,
        val sourcePort: Int,
        val destPort: Int,
        val flags: Int,
        val sequence: Long,
        val acknowledgement: Long,
        val payload: ByteArray,
    )

    private fun readPacket(packet: ByteArray): ReadPacket {
        val isIpv6 = ((packet[0].toInt() and 0xF0) shr 4) == 6
        val ipHeaderLen = if (isIpv6) 40 else 20
        val sourceIp = if (isIpv6) packet.copyOfRange(8, 24) else packet.copyOfRange(12, 16)
        val destIp = if (isIpv6) packet.copyOfRange(24, 40) else packet.copyOfRange(16, 20)
        val sourcePort = u16(packet, ipHeaderLen)
        val destPort = u16(packet, ipHeaderLen + 2)
        val isTcp = (packet[if (isIpv6) 6 else 9].toInt() and 0xFF) == 6

        val payload: ByteArray
        val flags: Int
        val sequence: Long
        val acknowledgement: Long
        if (isTcp) {
            val dataOffset = ((packet[ipHeaderLen + 12].toInt() and 0xF0) shr 4) * 4
            payload = packet.copyOfRange(ipHeaderLen + dataOffset, packet.size)
            flags = packet[ipHeaderLen + 13].toInt() and 0xFF
            sequence = u32(packet, ipHeaderLen + 4)
            acknowledgement = u32(packet, ipHeaderLen + 8)
        } else {
            // The UDP length field is authoritative; anything past it is padding.
            payload = packet.copyOfRange(ipHeaderLen + 8, ipHeaderLen + u16(packet, ipHeaderLen + 4))
            flags = 0
            sequence = 0
            acknowledgement = 0
        }

        return ReadPacket(
            isTcp = isTcp,
            sourceIp = sourceIp,
            destIp = destIp,
            sourcePort = sourcePort,
            destPort = destPort,
            flags = flags,
            sequence = sequence,
            acknowledgement = acknowledgement,
            payload = payload,
        )
    }

    private fun assertIpv4HeaderChecksumValid(packet: ByteArray) {
        assertThat(fold(onesComplementSum(packet, 0, 20))).isEqualTo(0xFFFF)
    }

    private fun assertTransportChecksumValid(packet: ByteArray, isIpv6: Boolean, isTcp: Boolean) {
        val ipHeaderLen = if (isIpv6) 40 else 20
        val addressOffset = if (isIpv6) 8 else 12
        val addressLength = if (isIpv6) 16 else 4
        val transportLength = packet.size - ipHeaderLen

        val sum = onesComplementSum(packet, addressOffset, addressLength) +
            onesComplementSum(packet, addressOffset + addressLength, addressLength) +
            (if (isTcp) 6 else 17) +
            transportLength +
            onesComplementSum(packet, ipHeaderLen, transportLength)

        assertThat(fold(sum)).isEqualTo(0xFFFF)
    }

    private fun payloadLength(packet: ByteArray): Int = u16(packet, 4)

    private fun onesComplementSum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        val end = offset + length
        var i = offset
        while (i + 1 < end) {
            sum += u16(data, i)
            i += 2
        }
        if (i < end) sum += (data[i].toInt() and 0xFF) shl 8
        return sum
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
