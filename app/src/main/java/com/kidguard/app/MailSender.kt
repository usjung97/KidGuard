package com.kidguard.app

import android.content.Context
import kidguard.core.MasterCodes
import kidguard.core.MasterMail
import kidguard.core.SmtpClient
import java.net.InetSocketAddress
import java.net.Socket
import java.time.ZonedDateTime
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 마스터키를 부모 이메일로 보낸다.
 *
 * 이 앱은 자기 VPN 필터에서 빠져 있어서(FilterVpnService 참고) 폰에 Wi-Fi나 데이터 연결만 있으면 보낼 수 있다.
 * 문자만 되는 상태(데이터 없음)에서는 실패하고, 그때는 이전 마스터키가 그대로 유지된다.
 *
 * 보내는 계정은 부모의 주 계정이 아니라 이 용도로만 쓰는 Gmail 계정 + 앱 비밀번호를 권장한다
 * (아들 폰에 저장되므로, 새더라도 부모 메일함은 안전하게).
 */
object MailSender {
    private const val TIMEOUT_MS = 8000

    fun isConfigured(context: Context): Boolean {
        val s = Store.get(context)
        return MasterMail.isEmail(s.mailTo) && MasterMail.isEmail(s.smtpUser) && s.smtpPassword.isNotEmpty()
    }

    fun send(context: Context, mail: SmtpClient.Mail): Result<Unit> = runCatching {
        val s = Store.get(context)
        check(isConfigured(context)) { "이메일 설정이 없습니다 (보호자 설정 → 비상 마스터키 → 이메일 설정)" }
        SmtpClient { tlsSocket(s.smtpHost, s.smtpPort) }.send(s.smtpUser, s.smtpPassword, mail)
    }

    fun sendCodes(context: Context, codes: List<String>): Result<Unit> {
        val s = Store.get(context)
        return send(context, MasterMail.compose(s.smtpUser, s.mailTo, codes, ZonedDateTime.now()))
    }

    /**
     * 새 마스터키를 만들어 이메일로만 보낸다. 메일이 성공했을 때만 새 키로 바꾼다
     * (실패하면 아무도 모르는 키가 되어 버리므로 이전 키를 유지).
     * 네트워크를 쓰므로 메인 스레드에서 부르면 안 된다.
     */
    fun renewByEmail(context: Context): String {
        if (!isConfigured(context)) return "이메일 설정이 없어 만들지 않았습니다. 이전 마스터키 ${Store.get(context).masterRemaining}개 유지"
        val (codes, book) = MasterCodes.generate()
        return sendCodes(context, codes).fold(
            onSuccess = {
                Store.get(context).saveNewMaster(book)
                "새 마스터키 ${codes.size}개를 ${mask(Store.get(context).mailTo)} 로 보냈습니다. 이전 마스터키는 무효"
            },
            onFailure = { "메일을 보내지 못해 이전 마스터키를 유지합니다: ${it.message ?: it.javaClass.simpleName}" },
        )
    }

    /** 문자 답장에 주소 전체를 쓰지 않는다 (아이 메시지 앱에도 남으므로). */
    fun mask(email: String): String {
        val (name, domain) = email.split('@', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return name.take(2) + "***@" + domain
    }

    private fun tlsSocket(host: String, port: Int): Socket {
        val plain = Socket().apply { connect(InetSocketAddress(host, port), TIMEOUT_MS); soTimeout = TIMEOUT_MS }
        val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, port, true) as SSLSocket
        ssl.startHandshake()
        // SSLSocket 은 호스트 이름을 스스로 확인하지 않으므로 직접 확인한다.
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
            ssl.close()
            throw javax.net.ssl.SSLPeerUnverifiedException("인증서가 $host 와 맞지 않습니다")
        }
        return ssl
    }
}
