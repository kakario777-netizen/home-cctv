package com.kakario.homecctv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import org.json.JSONObject
import java.util.concurrent.Executors

/** 자동 점검 전용(배포판에 없음). 서버 없이 한 폰 안에서 카메라와 보기를 서로 연결한다. */
class DemoActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Prefs.init(this)
        if (Rtdb.fake == null) {
            Rtdb.fake = FakeDb()
            Prefs.uid = "demo"; Prefs.email = "demo@example.com"; Prefs.refreshToken = "demo"
            Prefs.cameraName = "거실"
            Rtdb.put("cameras/old1", JSONObject().put("name", "현관").put("lastSeen", 1))
        }
        Rtc.noAudio = intent.getBooleanExtra("noaudio", false)
        val m = intent.getIntExtra("motion", -1)
        if (m >= 0) Rtdb.patch("settings/${Prefs.cameraId}", JSONObject().put("motion", m))
        CameraService.start(this)
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}

class FakeDb : Rtdb.Fake {
    private val root = JSONObject()
    private val subs = HashMap<Any, Pair<String, () -> Unit>>()
    private val ex = Executors.newCachedThreadPool()

    private fun stamp(v: Any?): Any? = when {
        v is JSONObject && v.has(".sv") -> System.currentTimeMillis()
        v is JSONObject -> JSONObject().also { o -> v.keys().forEach { k -> o.put(k, stamp(v.get(k))) } }
        else -> v
    }

    @Synchronized override fun get(path: String): Any? {
        var n: Any? = root
        for (p in path.split("/")) n = (n as? JSONObject)?.opt(p)
        return if (n is JSONObject) (if (n.length() == 0) null else JSONObject(n.toString())) else n
    }

    @Synchronized private fun set(path: String, v: Any?) {
        val ps = path.split("/")
        var n = root
        for (p in ps.dropLast(1)) n = n.optJSONObject(p) ?: JSONObject().also { c -> n.put(p, c) }
        if (v == null) n.remove(ps.last()) else n.put(ps.last(), v)
    }

    private fun fire(path: String) {
        val l = synchronized(this) { subs.values.filter { (path + "/").startsWith(it.first + "/") || (it.first + "/").startsWith(path + "/") } }
        l.forEach { s -> ex.execute { s.second() } }
    }

    override fun put(path: String, value: Any) { set(path, stamp(value)); fire(path) }
    override fun patch(path: String, value: JSONObject) { value.keys().forEach { set("$path/$it", stamp(value.get(it))) }; fire(path) }
    override fun delete(path: String) { set(path, null); fire(path) }
    override fun listen(path: String, cb: () -> Unit): () -> Unit {
        val k = Any()
        synchronized(this) { subs[k] = path to cb }
        ex.execute(cb)
        return { synchronized(this) { subs.remove(k) } }
    }
}
