package kidguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateManifestTest {
    private val sha = "a".repeat(64)
    private val text = """
        tag=v0.4-poc
        versionName=0.4-poc
        versionCode=7
        child.file=kidguard-child-v0.4-poc.apk
        child.sha256=${sha.uppercase()}
        parent.file=kidguard-parent-v0.4-poc.apk
        parent.sha256=$sha
    """.trimIndent()

    @Test fun `parses a release manifest`() {
        val m = UpdateManifest.parse(text)!!
        assertEquals("0.4-poc", m.versionName)
        assertEquals(7, m.versionCode)
        assertEquals(sha, m.child.sha256)
        assertTrue(m.isNewerThan(6))
        assertFalse(m.isNewerThan(7))
        assertEquals("https://github.com/me/KidGuard/releases/download/v0.4-poc/kidguard-child-v0.4-poc.apk",
            m.downloadUrl("me/KidGuard", UpdateManifest.App.CHILD))
        assertEquals("https://github.com/me/KidGuard/releases/latest/download/kidguard-version.properties",
            UpdateManifest.latestUrl("me/KidGuard"))
    }

    @Test fun `signing key kind`() {
        assertNull(UpdateManifest.parse(text)!!.signing)
        val t = UpdateManifest.parse(text + "\nsigning=temporary")!!
        assertTrue(t.temporaryKey)
        assertEquals(t, UpdateManifest.parse(t.toText()))
        assertNull(UpdateManifest.parse(text + "\nsigning=weird")!!.signing)
    }

    @Test fun `rejects bad or unsafe values`() {
        assertNull(UpdateManifest.parse(text.replace("versionCode=7", "versionCode=x")))
        assertNull(UpdateManifest.parse(text.replace("child.sha256=${sha.uppercase()}", "child.sha256=abc")))
        assertNull(UpdateManifest.parse(text.replace("kidguard-child-v0.4-poc.apk", "../evil.apk")))
        assertNull(UpdateManifest.parse(text.replace("tag=v0.4-poc", "tag=v0.4/../x")))
        assertNull(UpdateManifest.parse(text.lines().filterNot { it.startsWith("parent.") }.joinToString("\n")))
        assertNull(UpdateManifest.parse("<html>Not Found</html>"))
        assertTrue(UpdateManifest.validRepo("me/KidGuard-releases"))
        assertFalse(UpdateManifest.validRepo("me/Kid Guard"))
        assertFalse(UpdateManifest.validRepo(""))
    }

    @Test fun `sha256 of known input`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", UpdateManifest.sha256Hex("abc".toByteArray()))
    }
}
