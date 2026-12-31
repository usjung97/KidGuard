package kidguard.core

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Socket
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * 최소한의 SMTP 클라이언트 (마스터키를 부모 이메일로 보내는 용도).
 * 연결(TLS 포함)은 호출자가 만들어 넘긴다. Gmail은 smtp.gmail.com:465 (TLS) + 앱 비밀번호.
 */
class SmtpClient(private val connect: () -> Socket) {
    data class Mail(val from: String, val to: String, val subject: String, val body: String)

    class SmtpException(val code: Int, message: String) : Exception(message)

    fun send(user: String, password: String, mail: Mail) {
        connect().use { socket ->
            val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
            val out = socket.getOutputStream()

            fun reply(vararg ok: Int): Int {
                var line: String
                do {
                    line = input.readLine() ?: throw SmtpException(-1, "서버가 연결을 끊었습니다")
                } while (line.length > 3 && line[3] == '-') // 여러 줄 응답
                val code = line.take(3).toIntOrNull() ?: throw SmtpException(-1, "잘못된 응답: $line")
                if (code !in ok) throw SmtpException(code, explain(code, line))
                return code
            }
            fun cmd(text: String, vararg ok: Int) { out.writeLine(text); reply(*ok) }

            reply(220)
            cmd("EHLO kidguard", 250)
            val token = Base64.getEncoder().encodeToString("\u0000$user\u0000$password".toByteArray(Charsets.UTF_8))
            cmd("AUTH PLAIN $token", 235)
            cmd("MAIL FROM:<${mail.from}>", 250)
            cmd("RCPT TO:<${mail.to}>", 250, 251)
            cmd("DATA", 354)
            out.write(message(mail).toByteArray(Charsets.US_ASCII))
            cmd(".", 250)
            runCatching { cmd("QUIT", 221) }
        }
    }

    companion object {
        /** 본문은 base64 로 보내서 한글과 줄 시작의 "." 문제를 피한다. */
        fun message(mail: Mail, now: ZonedDateTime = ZonedDateTime.now()): String {
            fun header(s: String) = "=?UTF-8?B?" + Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8)) + "?="
            val body = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(mail.body.toByteArray(Charsets.UTF_8))
            return listOf(
                "From: ${mail.from}",
                "To: ${mail.to}",
                "Subject: ${header(mail.subject)}",
                "Date: ${DateTimeFormatter.RFC_1123_DATE_TIME.format(now)}",
                "MIME-Version: 1.0",
                "Content-Type: text/plain; charset=UTF-8",
                "Content-Transfer-Encoding: base64",
                "",
                body,
                "",
            ).joinToString("\r\n")
        }

        private fun explain(code: Int, line: String) = when (code) {
            535, 534 -> "로그인 실패: 보내는 Gmail 주소와 앱 비밀번호를 확인하세요 ($line)"
            550, 553 -> "받는 주소가 거부됨 ($line)"
            else -> "메일 서버 오류 $line"
        }

        private fun OutputStream.writeLine(s: String) { write("$s\r\n".toByteArray(Charsets.UTF_8)); flush() }
    }
}

object MasterMail {
    private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

    fun isEmail(s: String) = EMAIL.matches(s.trim())

    fun compose(from: String, to: String, codes: List<String>, createdAt: ZonedDateTime): SmtpClient.Mail {
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(createdAt)
        val body = buildString {
            appendLine("KidGuard 비상 마스터키가 새로 만들어졌습니다 ($stamp).")
            appendLine("이전 비상 마스터키는 모두 쓸 수 없게 되었습니다.")
            appendLine()
            codes.forEachIndexed { i, c -> appendLine("${i + 1}. $c") }
            appendLine()
            appendLine("쓰는 법 (각 코드는 한 번만 쓸 수 있습니다)")
            appendLine("- 빌린 휴대폰에서 자녀 폰으로 문자: KG ${codes.firstOrNull() ?: "ABCDE-FGHJK"}")
            appendLine("  → 15분 동안 문자 관리 모드 (KG HELP 로 명령 보기)")
            appendLine("- 자녀에게 코드 하나를 불러 주고 자녀 폰 화면(잠금 화면 포함)에 넣게 하기")
            appendLine("  → 정한 시간 동안만 제한 해제")
            appendLine()
            appendLine("이 메일은 자녀가 볼 수 없는 곳에 보관하세요.")
        }
        return SmtpClient.Mail(from, to, "KidGuard 마스터키 ($stamp)", body)
    }
}
