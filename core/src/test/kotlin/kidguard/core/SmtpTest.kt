package kidguard.core

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.ZonedDateTime
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 대본대로 응답하는 가짜 메일 서버로 SMTP 대화를 확인한다. */
class SmtpTest {
    private class FakeServer(private val authOk: Boolean = true) {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val commands = mutableListOf<String>()
        val data = StringBuilder()
        val worker = thread {
            server.accept().use { s ->
                val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val w = s.getOutputStream()
                fun say(line: String) { w.write("$line\r\n".toByteArray()); w.flush() }
                say("220 fake ESMTP")
                while (true) {
                    val line = r.readLine() ?: break
                    commands += line
                    when {
                        line.startsWith("EHLO") -> { say("250-fake"); say("250-AUTH PLAIN LOGIN"); say("250 SIZE 1000") }
                        line.startsWith("AUTH") -> say(if (authOk) "235 ok" else "535 5.7.8 Username and Password not accepted")
                        line.startsWith("MAIL") || line.startsWith("RCPT") -> say("250 ok")
                        line == "DATA" -> {
                            say("354 go")
                            while (true) { val d = r.readLine() ?: break; if (d == ".") break; data.appendLine(d) }
                            say("250 queued")
                        }
                        line == "QUIT" -> { say("221 bye"); break }
                        else -> say("500 ?")
                    }
                }
            }
        }
        fun client() = SmtpClient { Socket(InetAddress.getLoopbackAddress(), server.localPort) }
    }

    private val codes = listOf("ABCDE-FGHJK", "23456-789AB")
    private val mail = MasterMail.compose("sender@gmail.com", "mom@example.com", codes, ZonedDateTime.parse("2026-12-19T14:00:00+09:00"))

    @Test fun `sends mail with auth and base64 korean body`() {
        val fake = FakeServer()
        fake.client().send("sender@gmail.com", "app pass word", mail)
        fake.worker.join(5000)
        val auth = fake.commands.first { it.startsWith("AUTH PLAIN ") }.removePrefix("AUTH PLAIN ")
        assertEquals("\u0000sender@gmail.com\u0000app pass word", String(Base64.getDecoder().decode(auth)))
        assertContains(fake.commands, "MAIL FROM:<sender@gmail.com>")
        assertContains(fake.commands, "RCPT TO:<mom@example.com>")
        val raw = fake.data.toString()
        assertTrue(raw.contains("Subject: =?UTF-8?B?"))
        val body = String(Base64.getMimeDecoder().decode(raw.substringAfter("\n\n").trim()), Charsets.UTF_8)
        assertTrue(body.contains("1. ABCDE-FGHJK") && body.contains("2. 23456-789AB"), body)
        assertTrue(body.contains("2026-12-19 14:00"))
    }

    @Test fun `bad password gives a clear error`() {
        val fake = FakeServer(authOk = false)
        val e = assertFailsWith<SmtpClient.SmtpException> { fake.client().send("a@gmail.com", "x", mail) }
        assertEquals(535, e.code)
        assertTrue(e.message!!.startsWith("로그인 실패"))
    }

    @Test fun `email format check`() {
        assertTrue(MasterMail.isEmail(" mom@example.com "))
        assertTrue(!MasterMail.isEmail("mom@example"))
        assertTrue(!MasterMail.isEmail("not an email"))
    }
}
