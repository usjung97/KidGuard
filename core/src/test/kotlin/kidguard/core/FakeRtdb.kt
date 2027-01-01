package kidguard.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** 시험용: Firebase 실시간 데이터베이스 REST 를 흉내 내는 작은 서버 (문자열 항목만). */
class FakeRtdb : AutoCloseable {
    val data = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, String>>()
    private val watchers = java.util.concurrent.CopyOnWriteArrayList<Pair<String, LinkedBlockingQueue<String>>>()
    private var seq = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/") { ex ->
            val path = ex.requestURI.path.trim('/').removeSuffix(".json")
            fun reply(code: Int, body: String) {
                val b = body.toByteArray(); ex.sendResponseHeaders(code, b.size.toLong()); ex.responseBody.use { it.write(b) }
            }
            fun json(m: Map<String, String>?) = if (m.isNullOrEmpty()) "null" else m.entries.joinToString(",", "{", "}") { "${MiniJson.quote(it.key)}:${MiniJson.quote(it.value)}" }
            when (ex.requestMethod) {
                "POST" -> {
                    val v = MiniJson.parse(ex.requestBody.readBytes().toString(Charsets.UTF_8)) as String
                    val key = synchronized(this@FakeRtdb) { "-k${seq++}" }
                    data.getOrPut(path) { java.util.concurrent.ConcurrentHashMap() }[key] = v
                    watchers.filter { it.first == path }.forEach { it.second.put("event: put\ndata: {\"path\":\"/$key\",\"data\":${MiniJson.quote(v)}}\n\n") }
                    reply(200, "{\"name\":\"$key\"}")
                }
                "DELETE" -> { val parent = path.substringBeforeLast('/'); data[parent]?.remove(path.substringAfterLast('/')); reply(200, "null") }
                "GET" -> if (ex.requestHeaders.getFirst("Accept") == "text/event-stream") {
                    ex.responseHeaders.add("Content-Type", "text/event-stream")
                    ex.sendResponseHeaders(200, 0)
                    val q = LinkedBlockingQueue<String>()
                    val w = path to q
                    watchers += w
                    try {
                        ex.responseBody.use { out ->
                            out.write("event: put\ndata: {\"path\":\"/\",\"data\":${json(data[path])}}\n\n".toByteArray()); out.flush()
                            while (true) {
                                val e = q.poll(200, TimeUnit.MILLISECONDS) ?: "event: keep-alive\ndata: null\n\n"
                                out.write(e.toByteArray()); out.flush()
                            }
                        }
                    } catch (_: Exception) { } finally { watchers -= w }
                } else reply(200, json(data[path]))
                else -> reply(405, "")
            }
        }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}"
    override fun close() = server.stop(0)
}
