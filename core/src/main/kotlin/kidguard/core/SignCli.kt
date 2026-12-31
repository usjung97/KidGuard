package kidguard.core

import kotlin.system.exitProcess

/**
 * 시험용: 지금의 OTP 코드를 출력한다 (실제로는 부모 폰의 OTP 앱을 쓴다).
 *   ./gradlew :core:run --args="<Base32 비밀키>"
 */
fun main(args: Array<String>) {
    val secret = args.singleOrNull()?.let { Base32.decode(it) }
    if (secret == null || secret.isEmpty()) {
        System.err.println("usage: <base32 secret>")
        exitProcess(2)
    }
    println(Totp.code(secret, Totp.step(System.currentTimeMillis())))
}
