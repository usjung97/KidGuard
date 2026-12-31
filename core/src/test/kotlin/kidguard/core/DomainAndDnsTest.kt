package kidguard.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DomainAndDnsTest {
    @Test fun `allowlist matches domain and subdomains only`() {
        val list = DomainAllowlist(listOf("ebs.co.kr", "EBSi.CO.KR."))
        assertTrue(list.isAllowed("ebs.co.kr"))
        assertTrue(list.isAllowed("www.ebs.co.kr."))
        assertTrue(list.isAllowed("cdn.ebsi.co.kr"))
        assertFalse(list.isAllowed("notebs.co.kr"))
        assertFalse(list.isAllowed("ebs.co.kr.evil.com"))
        assertFalse(list.isAllowed("youtube.com"))
    }

    @Test fun `invalid domains are refused`() {
        assertNull(Domains.normalize("localhost"))
        assertNull(Domains.normalize("bad_domain.com"))
        assertNull(Domains.normalize("-x.com"))
        assertNull(Domains.normalize("a..com"))
        assertEquals("ebs.co.kr", Domains.normalize(" EBS.co.kr. "))
    }

    private fun dnsQuery(name: String, id: Int = 0x1234): ByteArray {
        val out = mutableListOf<Byte>()
        out += listOf((id shr 8).toByte(), id.toByte(), 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0)
        name.split('.').forEach { l -> out += l.length.toByte(); out += l.toByteArray().toList() }
        out += listOf(0, 0, 1, 0, 1) // root, QTYPE=A, QCLASS=IN
        return out.toByteArray()
    }

    @Test fun `parses dns question`() {
        val q = assertNotNull(Dns.parseQuestion(dnsQuery("www.youtube.com")))
        assertEquals("www.youtube.com", q.name)
        assertEquals(1, q.type)
    }

    @Test fun `builds nxdomain response`() {
        val query = dnsQuery("youtube.com", id = 0xBEEF)
        val resp = assertNotNull(Dns.nxdomain(query))
        assertEquals(0xBE.toByte(), resp[0]); assertEquals(0xEF.toByte(), resp[1])
        assertEquals(0x81.toByte(), resp[2]) // QR=1, RD=1
        assertEquals(0x83.toByte(), resp[3]) // RA=1, NXDOMAIN
        assertEquals("youtube.com", Dns.parseQuestion(resp)?.name)
    }

    @Test fun `udp packet build and parse round trip`() {
        val payload = dnsQuery("ebs.co.kr")
        val pkt = UdpPacket.build(byteArrayOf(10, 111, 0, 1), byteArrayOf(10, 111, 0, 2), 53, 40000, payload)
        assertEquals(0, UdpPacket.ipChecksum(pkt, 0, 20)) // 올바른 헤더는 다시 계산하면 0
        val parsed = assertNotNull(UdpPacket.parse(pkt))
        assertEquals(53, parsed.srcPort)
        assertEquals(40000, parsed.dstPort)
        assertContentEquals(byteArrayOf(10, 111, 0, 2), parsed.dstIp)
        assertContentEquals(payload, parsed.payload)
    }

    @Test fun `non udp or truncated packets are ignored`() {
        val pkt = UdpPacket.build(byteArrayOf(1, 1, 1, 1), byteArrayOf(2, 2, 2, 2), 1, 2, ByteArray(4))
        assertNull(UdpPacket.parse(pkt, 20))
        val tcp = pkt.copyOf().also { it[9] = 6 }
        assertNull(UdpPacket.parse(tcp))
    }
}
