package com.kidguard.app

import android.util.Log
import android.content.Context
import kidguard.core.MasterCodes
import kidguard.core.MasterTransfer
import kidguard.core.RemoteCrypto
import kidguard.core.RtdbClient

/**
 * 새 비상 코드를 인터넷 제어로 보호자 앱에 보낸다 (`MASTER NEW APP`). 자녀 폰에 메일 계정이 없어도 된다.
 * 코드는 연결 키로 암호화되고, 보호자 앱이 받아 보여 주며 보호자 폰의 메일·메모로 보관하게 한다.
 * 보내지 못하면 아무도 모르는 코드가 되므로 이전 코드를 그대로 둔다. 문자로는 보내지 않는다
 * (자녀 폰이 보낸 문자는 자녀의 메시지 앱에 남기 때문).
 */
object MasterToApp {
    fun renew(context: Context, from: String): String {
        val store = Store.get(context)
        val keep = "이전 비상 코드 ${store.masterRemaining}개 유지"
        if (from != Remote.FROM) return "인터넷 제어로 보낸 명령일 때만 보호자 앱으로 보낼 수 있습니다 (문자에는 코드를 담지 않음). $keep"
        val secret = store.secret ?: return "연결 키가 없습니다. $keep"
        val (codes, book) = MasterCodes.generate()
        val sent = runCatching {
            RtdbClient(Remote.url).push("ch/${RemoteCrypto.channelId(secret)}/toParent",
                RemoteCrypto.seal(secret, RemoteCrypto.Direction.TO_PARENT, MasterTransfer.message(codes), System.currentTimeMillis()))
        }.onFailure { Log.w("KidGuard", "codes to app failed: $it") }.isSuccess
        if (!sent) return "보호자 앱으로 보내지 못했습니다. $keep"
        store.saveNewMaster(book)
        return "새 비상 코드 ${codes.size}개를 보호자 앱으로 보냈습니다. 이전 코드는 무효"
    }
}
