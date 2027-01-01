package kidguard.core

import java.io.File
import kotlin.system.exitProcess

/**
 * 릴리스 워크플로용: 자녀 폰 등록 QR 의 JSON 을 만든다 (Wi-Fi 없이).
 *   ./gradlew :core:provisioningJson -PqrUrl=<https 주소> -PqrCertSha256=<16진수> -PqrOut=<파일>
 */
fun main(args: Array<String>) {
    if (args.size != 3) { System.err.println("usage: <download url> <cert sha256 hex> <out file>"); exitProcess(2) }
    val checksum = ProvisioningQr.checksumFromHex(args[1])
        ?: run { System.err.println("not a SHA-256 hex: ${args[1]}"); exitProcess(2) }
    val json = ProvisioningQr.json(args[0], checksum)
    File(args[2]).writeText(json)
    println(json)
}
