package com.kakario.homecctv

import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** Realtime Database REST. 경로는 항상 users/{uid}/ 아래만 쓴다 (보안 규칙으로 본인만 접근). */
object Rtdb {
    private fun url(path: String) = "${Config.DB_URL}/users/${Auth.uid}/$path.json?auth=${Auth.token()}"

    /** 시험 화면용 가짜 저장소. 배포판에서는 항상 null. */
    interface Fake {
        fun get(path: String): Any?
        fun put(path: String, value: Any)
        fun patch(path: String, value: JSONObject)
        fun delete(path: String)
        fun listen(path: String, cb: () -> Unit): () -> Unit
    }
    @Volatile var fake: Fake? = null

    fun get(path: String): Any? {
        fake?.let { return it.get(path) }
        val t = Http.request(url(path))
        return if (t.isBlank() || t == "null") null else JSONTokener(t).nextValue()
    }

    /** 내용은 받지 않고 이름만 */
    fun keys(path: String): List<String> {
        val o = fake?.get(path) ?: if (fake != null) null else JSONTokener(Http.request(url(path) + "&shallow=true")).nextValue()
        return (o as? JSONObject)?.keys()?.asSequence()?.toList() ?: emptyList()
    }

    fun put(path: String, value: JSONObject) { fake?.let { it.put(path, value); return }; Http.request(url(path), "PUT", value.toString()) }
    fun putText(path: String, value: String) { fake?.let { it.put(path, value); return }; Http.request(url(path), "PUT", JSONObject.quote(value)) }
    fun patch(path: String, value: JSONObject) { fake?.let { it.patch(path, value); return }; Http.request(url(path), "PATCH", value.toString()) }
    fun delete(path: String) { fake?.let { it.delete(path); return }; Http.request(url(path), "DELETE") }

    /** 서버 이벤트 스트림으로 해당 경로가 바뀔 때마다 onChange 호출. 끊기면 자동 재연결. */
    class Listener(private val path: String, private val onChange: () -> Unit) {
        @Volatile private var stopped = false
        @Volatile private var conn: HttpURLConnection? = null

        private var stopFake: (() -> Unit)? = null

        fun start(): Listener {
            fake?.let { stopFake = it.listen(path) { if (!stopped) try { onChange() } catch (_: Exception) {} }; return this }
            Thread({ loop() }, "rtdb-$path").start()
            return this
        }

        fun stop() {
            stopped = true
            stopFake?.invoke()
            // 연결 끊기는 네트워크 작업이라 화면 스레드에서 하지 않는다
            val c = conn
            Thread { try { c?.disconnect() } catch (_: Exception) {} }.start()
        }

        private fun loop() {
            var backoff = 500L
            while (!stopped) {
                try {
                    val c = URL(url(path)).openConnection() as HttpURLConnection
                    conn = c
                    c.setRequestProperty("Accept", "text/event-stream")
                    c.connectTimeout = 15000
                    c.readTimeout = 90000
                    if (c.responseCode != 200) throw Exception("sse ${c.responseCode}")
                    backoff = 500L
                    val opened = System.currentTimeMillis()
                    BufferedReader(InputStreamReader(c.inputStream)).use { r ->
                        var event = ""
                        while (!stopped) {
                            val line = r.readLine() ?: break
                            if (line.startsWith("event:")) event = line.substring(6).trim()
                            else if (line.startsWith("data:")) {
                                when (event) {
                                    "put", "patch" -> try { onChange() } catch (_: Exception) {}
                                    "auth_revoked", "cancel" -> break
                                }
                            }
                            // 토큰 만료 전에 새로 연결
                            if (System.currentTimeMillis() - opened > 45 * 60_000L) break
                        }
                    }
                    c.disconnect()
                    if (!stopped) Thread.sleep(300)
                } catch (_: Exception) {
                    if (stopped) return
                    try { Thread.sleep(backoff) } catch (_: InterruptedException) {}
                    backoff = (backoff * 2).coerceAtMost(3_000L)
                }
            }
        }
    }
}
