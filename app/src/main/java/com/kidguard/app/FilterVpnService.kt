package com.kidguard.app

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import kidguard.core.Dns
import kidguard.core.UdpPacket
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

/**
 * 기기 안에서 도는 DNS 필터 VPN (기술 검증용).
 *
 * 가짜 DNS 서버(10.111.0.1)만 VPN으로 보내고, 허용 도메인의 질의만 실제 DNS로 전달한다.
 * 나머지는 NXDOMAIN(없는 도메인)으로 답한다.
 *
 * 이 앱 자신은 VPN에서 빠진다 (마스터키를 이메일로 보내기 위해).
 *
 * 한계: IP를 직접 쓰거나 DoH(DNS over HTTPS)를 쓰는 앱은 이것만으로는 못 막는다.
 * 그래서 락다운 모드에서 VPN 밖 트래픽이 어떻게 되는지가 핵심 검증 항목이다 (README 2-3).
 */
class FilterVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null
    private val pool = Executors.newFixedThreadPool(4)

    @Volatile private var rules = kidguard.core.SiteRules()
    @Volatile private var allowVersion = -1
    /** UID → 패키지 이름 (앱별 허용 판단용, 캐시). */
    private val uidPackages = java.util.concurrent.ConcurrentHashMap<Int, Set<String>>()

    override fun onCreate() { super.onCreate(); running = this; Remote.start(this); RemoteService.update(this) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Store.get(this).isOpen()) { shutdown(); return START_NOT_STICKY }
        if (tun == null) startTunnel()
        return START_STICKY
    }

    fun shutdown() { stopTunnel(); stopSelf() }

    /** 필터 제외 앱이 바뀌었을 때 터널을 다시 만든다. */
    fun rebuild() { stopTunnel(); startTunnel() }

    private fun startTunnel() {
        val fd = Builder()
            .setSession("KidGuard")
            .addAddress(TUN_ADDR, 32)
            .addDnsServer(FAKE_DNS)
            .addRoute(FAKE_DNS, 32)
            .setBlocking(true)
            .setMetered(false)
            // 이 앱(마스터키 메일 등)은 필터를 거치지 않는다. 아이가 이 앱으로 웹을 볼 수는 없다.
            .addDisallowedApplication(packageName)
            .also { b ->
                // 부모가 지정한 필터 제외 앱 (금융 앱, 삼성페이). 설치 안 된 앱은 건너뛴다.
                Store.get(this).exemptApps.forEach { pkg ->
                    runCatching { b.addDisallowedApplication(pkg) }
                        .onFailure { Log.w(TAG, "exempt skipped (not installed?): $pkg") }
                }
            }
            .establish()
        if (fd == null) {
            Log.w(TAG, "establish() returned null: VPN 동의가 없음")
            stopSelf()
            return
        }
        tun = fd
        worker = Thread({ loop(fd) }, "kidguard-tun").apply { start() }
        Log.i(TAG, "tunnel up")
    }

    private fun loop(fd: ParcelFileDescriptor) {
        val input = FileInputStream(fd.fileDescriptor)
        val output = FileOutputStream(fd.fileDescriptor)
        val buf = ByteArray(32767)
        try {
            while (!Thread.currentThread().isInterrupted) {
                val n = input.read(buf)
                if (n <= 0) continue
                val pkt = UdpPacket.parse(buf, n) ?: continue
                if (pkt.dstPort != 53) continue
                pool.execute { handleDns(pkt, output) }
            }
        } catch (e: Exception) {
            Log.i(TAG, "tunnel loop ended: $e")
        }
    }

    private fun handleDns(pkt: UdpPacket, output: FileOutputStream) {
        val question = Dns.parseQuestion(pkt.payload) ?: return
        val store = Store.get(this)
        if (allowVersion != Store.allowlistVersion) {
            rules = store.siteRules(); allowVersion = Store.allowlistVersion
        }
        // 어느 앱의 질의인지 (앱별 허용). 모르면 null: 공통 목록과 모든 앱별 목록으로 판단한다.
        val packages = if (rules.perApp.isEmpty() && !Stats.probe) null else ownerPackages(pkt)
        // OPEN(인터넷 전체 허용)이면 모두 통과, 시간제한으로 인터넷 차단 중이면 허용 도메인도 막음.
        val permitted = store.isOpen() || (!store.internetBlocked && rules.isAllowed(question.name, packages))
        Log.d(TAG, "dns ${question.name} app=${packages ?: "?"} -> ${if (permitted) "allow" else "block"}")
        if (!permitted) recordBlocked(question.name, packages?.minOrNull())

        val answer = if (permitted) forward(pkt.payload, store.upstreamDns) else Dns.nxdomain(pkt.payload)
        answer ?: return
        val reply = UdpPacket.build(pkt.dstIp, pkt.srcIp, pkt.dstPort, pkt.srcPort, answer)
        synchronized(output) { output.write(reply) }
    }

    /**
     * DNS 질의를 보낸 앱의 패키지들. Android 10+ 의 getConnectionOwnerUid 를 쓴다.
     * 시스템 DNS 리졸버가 대신 보낸 질의는 앱을 알 수 없어 null (검증 2-5 로 실기기에서 얼마나 되는지 본다).
     */
    private fun ownerPackages(pkt: UdpPacket): Set<String>? {
        val uid = runCatching {
            getSystemService(android.net.ConnectivityManager::class.java).getConnectionOwnerUid(
                android.system.OsConstants.IPPROTO_UDP,
                java.net.InetSocketAddress(InetAddress.getByAddress(pkt.srcIp), pkt.srcPort),
                java.net.InetSocketAddress(InetAddress.getByAddress(pkt.dstIp), pkt.dstPort),
            )
        }.getOrDefault(android.os.Process.INVALID_UID)
        // 0(root), 1000(system), 1051(dns) 등 앱이 아닌 UID는 "모름"으로 본다
        if (uid < android.os.Process.FIRST_APPLICATION_UID) { Stats.unknown++; Stats.lastUnknownUid = uid; return null }
        Stats.known++
        return uidPackages.getOrPut(uid) { packageManager.getPackagesForUid(uid)?.toSet().orEmpty() }
    }

    /** 앱 구분 시험 결과 (고급 설정에 보임). */
    object Stats {
        @Volatile var known = 0
        @Volatile var unknown = 0
        @Volatile var lastUnknownUid = 0
        /** 앱별 허용이 없어도 앱 구분을 시험한다 (고급 설정). */
        @Volatile var probe = false
        fun text() = if (known + unknown == 0) "아직 없음" else "앱을 알아낸 질의 $known · 모른 질의 $unknown" + (if (unknown > 0) " (UID $lastUnknownUid)" else "")
    }

    private fun forward(query: ByteArray, upstream: String): ByteArray? = try {
        DatagramSocket().use { s ->
            protect(s) // 이 소켓은 VPN을 거치지 않게 한다
            s.soTimeout = 3000
            s.send(DatagramPacket(query, query.size, InetAddress.getByName(upstream), 53))
            val resp = ByteArray(4096)
            val p = DatagramPacket(resp, resp.size)
            s.receive(p)
            resp.copyOf(p.length)
        }
    } catch (e: Exception) {
        Log.w(TAG, "upstream dns failed: $e")
        null
    }

    private fun stopTunnel() {
        worker?.interrupt(); worker = null
        runCatching { tun?.close() }; tun = null
        Log.i(TAG, "tunnel down")
    }

    /** 시스템이 VPN을 끊었다 (설정에서 끊음, 다른 VPN 앱). 가벼운 모드에서는 보호자에게 알린다. */
    override fun onRevoke() { stopTunnel(); super.onRevoke(); Watchdog.onVpnRevoked(this) }
    override fun onDestroy() {
        stopTunnel(); pool.shutdownNow()
        if (running === this) running = null
        RemoteService.update(this) // 필터가 꺼진 동안에는 인터넷 제어를 따로 이어 간다
        super.onDestroy()
    }

    companion object {
        @Volatile var running: FilterVpnService? = null

        /** 최근 차단된 (이름, 앱) 과 횟수 (BLOCKED 명령용, 메모리에만). 앱을 모르면 앱은 "". */
        private val blocked = object : LinkedHashMap<Pair<String, String>, Int>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, Int>?) = size > 40
        }

        private fun recordBlocked(name: String, pkg: String?) = synchronized(blocked) {
            val k = name to pkg.orEmpty(); blocked[k] = (blocked[k] ?: 0) + 1
        }

        fun recentBlocked(): List<Pair<String, Int>> = recentBlockedByApp().map { it.host to it.count }

        fun recentBlockedByApp(): List<kidguard.core.ReplyParser.Blocked> = synchronized(blocked) {
            blocked.entries.map { kidguard.core.ReplyParser.Blocked(it.key.first, it.key.second.ifEmpty { null }, it.value) }
        }.reversed()
        private const val TAG = "KidGuard"
        private const val TUN_ADDR = "10.111.0.2"
        private const val FAKE_DNS = "10.111.0.1"
    }
}
