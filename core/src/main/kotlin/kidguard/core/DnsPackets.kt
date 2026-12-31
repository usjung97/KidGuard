package kidguard.core

import java.nio.ByteBuffer

/** IPv4 + UDP 패킷 하나. VPN(tun) 인터페이스에서 읽은 DNS 질의를 다룰 때 쓴다. */
data class UdpPacket(
    val srcIp: ByteArray,
    val dstIp: ByteArray,
    val srcPort: Int,
    val dstPort: Int,
    val payload: ByteArray,
) {
    companion object {
        private const val PROTO_UDP = 17

        /** IPv4/UDP가 아니거나 잘린 패킷이면 null. */
        fun parse(buf: ByteArray, length: Int = buf.size): UdpPacket? {
            if (length < 28) return null
            val version = (buf[0].toInt() ushr 4) and 0xF
            if (version != 4) return null
            val ihl = (buf[0].toInt() and 0xF) * 4
            if (ihl < 20 || length < ihl + 8) return null
            if ((buf[9].toInt() and 0xFF) != PROTO_UDP) return null
            val totalLen = u16(buf, 2).coerceAtMost(length)
            val udpLen = u16(buf, ihl + 4)
            if (udpLen < 8 || ihl + udpLen > totalLen) return null
            return UdpPacket(
                srcIp = buf.copyOfRange(12, 16),
                dstIp = buf.copyOfRange(16, 20),
                srcPort = u16(buf, ihl),
                dstPort = u16(buf, ihl + 2),
                payload = buf.copyOfRange(ihl + 8, ihl + udpLen),
            )
        }

        /** 응답용 IPv4/UDP 패킷을 만든다. (UDP 체크섬은 IPv4에서 선택이라 0으로 둔다.) */
        fun build(srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
            val total = 20 + 8 + payload.size
            val b = ByteBuffer.allocate(total)
            b.put(0x45.toByte()).put(0)
            b.putShort(total.toShort())
            b.putShort(0).putShort(0x4000.toShort()) // id, flags=DF
            b.put(64).put(PROTO_UDP.toByte())
            b.putShort(0) // header checksum, 아래에서 채움
            b.put(srcIp).put(dstIp)
            b.putShort(srcPort.toShort()).putShort(dstPort.toShort())
            b.putShort((8 + payload.size).toShort()).putShort(0)
            b.put(payload)
            val out = b.array()
            val sum = ipChecksum(out, 0, 20)
            out[10] = (sum ushr 8).toByte()
            out[11] = sum.toByte()
            return out
        }

        internal fun ipChecksum(buf: ByteArray, off: Int, len: Int): Int {
            var sum = 0L
            var i = off
            while (i < off + len - 1) { sum += u16(buf, i); i += 2 }
            if (len % 2 == 1) sum += (buf[off + len - 1].toInt() and 0xFF) shl 8
            while (sum ushr 16 != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
            return sum.inv().toInt() and 0xFFFF
        }

        private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    }

    override fun equals(other: Any?) = other is UdpPacket && srcIp.contentEquals(other.srcIp) &&
        dstIp.contentEquals(other.dstIp) && srcPort == other.srcPort && dstPort == other.dstPort &&
        payload.contentEquals(other.payload)

    override fun hashCode() = payload.contentHashCode()
}

/** DNS 메시지에서 필요한 만큼만 다룬다: 질의 이름 읽기, 차단 응답 만들기. */
object Dns {
    data class Question(val name: String, val type: Int, val endOffset: Int)

    fun parseQuestion(msg: ByteArray): Question? {
        if (msg.size < 12) return null
        val qdCount = ((msg[4].toInt() and 0xFF) shl 8) or (msg[5].toInt() and 0xFF)
        if (qdCount < 1) return null
        var i = 12
        val labels = mutableListOf<String>()
        while (true) {
            if (i >= msg.size) return null
            val len = msg[i].toInt() and 0xFF
            if (len == 0) { i++; break }
            if (len and 0xC0 != 0) return null // 질문 영역의 압축 포인터는 지원하지 않음
            if (i + 1 + len > msg.size) return null
            labels += String(msg, i + 1, len, Charsets.US_ASCII)
            i += 1 + len
        }
        if (i + 4 > msg.size) return null
        val type = ((msg[i].toInt() and 0xFF) shl 8) or (msg[i + 1].toInt() and 0xFF)
        return Question(labels.joinToString("."), type, i + 4)
    }

    /** 질의에 대한 NXDOMAIN 응답(질문 영역만 포함). */
    fun nxdomain(query: ByteArray): ByteArray? {
        val q = parseQuestion(query) ?: return null
        val out = query.copyOfRange(0, q.endOffset)
        val rd = out[2].toInt() and 0x01
        val opcode = out[2].toInt() and 0x78
        out[2] = (0x80 or opcode or rd).toByte() // QR=1
        out[3] = (0x80 or 0x03).toByte()          // RA=1, RCODE=3
        out[4] = 0; out[5] = 1                    // QDCOUNT=1
        for (k in 6 until 12) out[k] = 0          // AN/NS/AR = 0
        return out
    }
}
