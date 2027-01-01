package kidguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProvisioningQrTest {
    // SHA-256("abc") = ba7816bf...15ad
    private val abcHex = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val abcChecksum = "ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0"

    @Test fun `checksum is url-safe base64 of sha256 without padding`() {
        assertEquals(abcChecksum, ProvisioningQr.signatureChecksum("abc".toByteArray()))
        assertEquals(43, abcChecksum.length)
        assertTrue(ProvisioningQr.validChecksum(abcChecksum))
        assertFalse(ProvisioningQr.validChecksum("$abcChecksum="))
        assertFalse(ProvisioningQr.validChecksum(abcChecksum.replace('-', '+')))
    }

    @Test fun `hex from apksigner or keytool converts to the same checksum`() {
        assertEquals(abcChecksum, ProvisioningQr.checksumFromHex(abcHex))
        assertEquals(abcChecksum, ProvisioningQr.checksumFromHex(abcHex.uppercase().chunked(2).joinToString(":")))
        assertNull(ProvisioningQr.checksumFromHex("abcd"))
        assertNull(ProvisioningQr.checksumFromHex(abcHex.dropLast(1) + "g"))
    }

    @Test fun `json without wifi`() {
        val url = ProvisioningQr.latestChildUrl("me/KidGuard")
        assertEquals("https://github.com/me/KidGuard/releases/latest/download/kidguard-child.apk", url)
        assertEquals(
            "{\"android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME\":\"com.kidguard.app/.KidGuardAdminReceiver\"," +
                "\"android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION\":\"$url\"," +
                "\"android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM\":\"$abcChecksum\"," +
                "\"android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED\":true," +
                "\"android.app.extra.PROVISIONING_SKIP_ENCRYPTION\":false}",
            ProvisioningQr.json(url, abcChecksum),
        )
    }

    @Test fun `json with wifi escapes names and passwords`() {
        val json = ProvisioningQr.json("https://x.example/a.apk", abcChecksum,
            ProvisioningQr.Wifi("우리집 \"5G\"", "p\\ss\"word", ProvisioningQr.Security.WPA))
        assertTrue(json.contains("\"android.app.extra.PROVISIONING_WIFI_SSID\":\"우리집 \\\"5G\\\"\""), json)
        assertTrue(json.contains("\"android.app.extra.PROVISIONING_WIFI_PASSWORD\":\"p\\\\ss\\\"word\""), json)
        assertTrue(json.contains("\"android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE\":\"WPA\""), json)
    }

    @Test fun `open wifi has no password and empty ssid means no wifi`() {
        val open = ProvisioningQr.json("https://x.example/a.apk", abcChecksum, ProvisioningQr.Wifi("cafe", "ignored", ProvisioningQr.Security.NONE))
        assertTrue(open.contains("\"NONE\""))
        assertFalse(open.contains("PROVISIONING_WIFI_PASSWORD"))
        val none = ProvisioningQr.json("https://x.example/a.apk", abcChecksum, ProvisioningQr.Wifi("", "pw", ProvisioningQr.Security.WPA))
        assertFalse(none.contains("WIFI"))
    }

    @Test fun `rejects unsafe values`() {
        assertFailsWith<IllegalArgumentException> { ProvisioningQr.json("http://x.example/a.apk", abcChecksum) }
        assertFailsWith<IllegalArgumentException> { ProvisioningQr.json("https://x.example/a b.apk", abcChecksum) }
        assertFailsWith<IllegalArgumentException> { ProvisioningQr.json("https://x.example/a.apk", abcHex) }
    }

    @Test fun `control characters are escaped`() {
        assertEquals("\"a\\nb\\u0001\"", ProvisioningQr.quote("a\nb\u0001"))
    }

    @Test fun `manifest carries the optional child signature`() {
        val base = """
            tag=v0.8-poc
            versionName=0.8-poc
            versionCode=9
            child.file=kidguard-child-v0.8-poc.apk
            child.sha256=${"a".repeat(64)}
            parent.file=kidguard-parent-v0.8-poc.apk
            parent.sha256=${"b".repeat(64)}
        """.trimIndent()
        assertNull(UpdateManifest.parse(base)!!.childSignature)
        val m = UpdateManifest.parse("$base\nchild.signature=$abcChecksum")!!
        assertEquals(abcChecksum, m.childSignature)
        assertEquals(m, UpdateManifest.parse(m.toText()))
        // 형식이 틀리면 무시하고 업데이트 정보는 그대로 읽는다
        assertNull(UpdateManifest.parse("$base\nchild.signature=nope")!!.childSignature)
    }
}
