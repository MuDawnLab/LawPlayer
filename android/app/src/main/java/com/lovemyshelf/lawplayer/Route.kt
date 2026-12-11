package com.lovemyshelf.lawplayer

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** 판례보기 길의 답 하나(HTTP 상태, 내용 종류, 내용) */
class Res(val code: Int, val type: String, val body: ByteArray) {
    fun text(): String = String(body, Charsets.UTF_8)
    fun json(): JSONObject? = try { JSONObject(text().ifEmpty { "{}" }) } catch (e: Exception) { null }
    val ok get() = code in 200..299

    companion object {
        const val JSON = "application/json; charset=utf-8"
        fun of(o: Any, code: Int = 200): Res = Res(code, JSON, o.toString().toByteArray(Charsets.UTF_8))
        fun err(code: Int, msg: String): Res = of(JSONObject().put("error", msg), code)
    }
}

fun readAll(s: InputStream, max: Long = Long.MAX_VALUE): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16384)
    var total = 0L
    while (true) {
        val n = s.read(buf)
        if (n < 0) break
        total += n
        if (total > max) throw IOException("파일이 너무 커요.")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

fun queryParam(pathQ: String, name: String): String {
    val q = pathQ.substringAfter('?', "")
    for (part in q.split('&')) {
        val k = part.substringBefore('=')
        if (dec(k) == name) return dec(part.substringAfter('=', ""))
    }
    return ""
}

private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

/**
 * PC의 판례보기(Tailscale 주소)에 닿는지와, PC에 보내기.
 * 닿는지는 /ping으로 짧게 봐요. 바뀌면 듣는 쪽(화면의 'PC 기다리는 중' 줄, 맞추기)에 알려요.
 */
object Pc {
    @Volatile var up = false
        private set
    @Volatile private var checked = 0L
    private val probing = AtomicBoolean(false)
    private val waiting = AtomicInteger(0)
    /** 닿는지·기다리는 수가 바뀔 때(다른 스레드에서 불러요) */
    val listeners = CopyOnWriteArrayList<() -> Unit>()

    val waitingNow get() = waiting.get() > 0

    private fun tell() { for (l in listeners) try { l() } catch (e: Throwable) { } }

    /** /ping으로 지금 닿는지 봐요(최대 몇 초). */
    fun probe(): Boolean {
        if (BuildConfig.IS_PUBLIC || AppSet.base() == AppSet.DEFAULT_SERVER) {
            if (up) { up = false; tell() }
            checked = System.currentTimeMillis()
            return false
        }
        val ok = try {
            val c = URL(AppSet.base() + "/ping").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 3000; c.readTimeout = 5000; c.useCaches = false
                c.responseCode == 200
            } finally { c.disconnect() }
        } catch (e: Exception) { false }
        val was = up
        up = ok
        checked = System.currentTimeMillis()
        if (ok != was) {
            tell()
            if (ok) cameUp()
        }
        return ok
    }

    /**
     * PC 연결 감지 시 콜백(자동 동기화 및 자동 크래시 전송은 수행하지 않음).
     * 자료 옮기기는 ⋮ 설정의 [자료 보내기·받기]를 누를 때만, 튕김 기록은 앱 안 '튕김 기록'의 [보내기]로만 해요.
     */
    private fun cameUp() { }

    /** 방금(maxAgeMs 안에) 본 값이 있으면 그것을, 아니면 새로 봐요. */
    fun fresh(maxAgeMs: Long): Boolean = if (System.currentTimeMillis() - checked < maxAgeMs) up else probe()

    /** 마지막으로 닿는지 본 지 몇 ms 됐는지 */
    val sinceCheck get() = System.currentTimeMillis() - checked

    /** 뒤에서 한 번 봐요(이미 보는 중이면 건너뛰어요). */
    fun probeSoon() {
        if (BuildConfig.IS_PUBLIC || AppSet.base() == AppSet.DEFAULT_SERVER) return
        if (Guard.isOff(Guard.PC) || !probing.compareAndSet(false, true)) return
        try {
            Thread({
                try { probe() } catch (e: Throwable) { Guard.fail(Guard.PC, e) } finally { probing.set(false) }
            }, "pc-probe").apply { priority = Thread.MIN_PRIORITY }.start()
        } catch (e: Throwable) { probing.set(false); Guard.fail(Guard.PC, e) }
    }

    fun markDown() {
        if (up) { up = false; checked = System.currentTimeMillis(); tell() }
    }

    /**
     * PC에 보내요. 연결이 안 되면 IOException, 서버가 답했으면(오류 상태여도) Res.
     */
    fun call(method: String, pathQ: String, body: ByteArray?, readTimeoutMs: Int): Res {
        if (BuildConfig.IS_PUBLIC || AppSet.base() == AppSet.DEFAULT_SERVER) throw IOException("PC 서버 주소가 설정되지 않았어요.")
        val c = URL(AppSet.base() + pathQ).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 8000
            c.readTimeout = readTimeoutMs
            c.useCaches = false
            if (body != null && method != "GET") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val s = if (code in 200..299) c.inputStream else c.errorStream
            val bytes = s?.use { readAll(it) } ?: ByteArray(0)
            if (!up) { up = true; checked = System.currentTimeMillis(); tell(); cameUp() }
            return Res(code, c.contentType ?: "application/octet-stream", bytes)
        } finally {
            c.disconnect()
        }
    }

    /**
     * 'PC 통해서'일 때: PC에 닿을 때까지 3초마다 다시 봐요('PC 기다리는 중'). 실패로 끝내지 않아요.
     * 그사이 'PC 통해서'를 끄면 false를 돌려줘요. 멈추라고 하면(스레드 끊기) IOException.
     */
    fun waitUp(): Boolean {
        waiting.incrementAndGet(); tell()
        try {
            while (true) {
                if (AppSet.aiWhere != "pc") return false
                if (probe()) return true
                try { Thread.sleep(3000) } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("기다리는 것을 멈췄어요.")
                }
            }
        } finally {
            waiting.decrementAndGet(); tell()
        }
    }
}

/**
 * 'AI 묻는 곳': 판례보기 화면과 앱(AI 형광펜)이 부르는 /api/… 를 태블릿 안(Panrye)에서 답할지 PC로 보낼지 정해요.
 * - 태블릿에서 바로(기본값): 모두 태블릿 안에서 해요. 종이 묶음 창·미리 준비도 태블릿에서 해요.
 * - PC 통해서(⋮ 설정 '자세히'에서 켜요): 늘 PC. 닿지 않으면 'PC 기다리는 중'으로 3초마다 다시 보고, 판례보기가 다시 켜지는 중이면 기다렸다가 이어서 해요.
 * 기다리는 사이 'PC 통해서'를 끄면 태블릿에서 해요.
 * 자동 전환 모드는 제거되었습니다.
 * 뒤에서 도는 묻기의 열쇠는 이 길이 새로 붙인 이름(np…)으로 바꿔 줘요. 어느 쪽에서 돌고 있는지, 처음 보낸 요청이 무엇인지 기억해서
 * PC 서버가 다시 켜져 묻던 것이 사라지면 PC에 다시 보내고(이어서), 'PC 통해서'를 끄면 태블릿에서 다시 해요.
 * 노트앱이 뒤에 있으면(안드로이드 15+가 인터넷을 막아요) PC에 묻던 것의 상태를 못 봐도 태블릿에서 다시 묻지 않아요.
 * PC는 답을 계속 만들고 있으니, 앱이 다시 앞에 오면 그 답을 받아요.
 */
object Route {
    /** 'PC 통해서'일 때 PC에서만 하는 일(태블릿에서 바로일 때는 태블릿 안에서 해요) */
    private val PC_ONLY = setOf("/api/paperfile", "/api/prep", "/api/prep/next", "/api/prep/beat", "/api/prep/done", "/api/prep/redo")

    private class JobRef(@Volatile var pc: Boolean, @Volatile var key: String, val method: String, val pathQ: String, val body: ByteArray?)
    private val jobs = ConcurrentHashMap<String, JobRef>()
    private val jobN = AtomicLong(0)

    /** 지금 PC로 보낼지('PC 통해서'일 때만. 태블릿 사본이 꺼졌으면 PC로) */
    private fun usePc(): Boolean = !BuildConfig.IS_PUBLIC && (Guard.isOff(Guard.PANRYE) || AppSet.aiWhere == "pc")

    /**
     * fromPage: 판례보기 화면이 부름(PC 통해서일 때 PC에서만 하는 일도 기다려요). 앱이 부르면(미리 준비 등) 기다리지 않고 IOException.
     */
    fun call(method: String, pathQ: String, body: ByteArray?, readTimeoutMs: Int = 120_000, fromPage: Boolean = false): Res {
        val path = pathQ.substringBefore('?')
        if (path == "/api/job") return job(queryParam(pathQ, "key"), readTimeoutMs)
        if (path == "/api/feedback" && method == "POST") return Panrye.handle(method, pathQ, body)
        if (path in PC_ONLY && usePc()) return pcOnly(method, pathQ, body, readTimeoutMs, fromPage)
        if (path == "/api/prepset" && method == "POST" && !Guard.isOff(Guard.PANRYE)) {
            // 화면의 AI 설정: 태블릿에 두고(태블릿 AI 형광펜·미리 준비가 써요), 'PC 통해서'이고 PC에 닿으면 PC에도
            val r = Panrye.handle(method, pathQ, body)
            if (AppSet.aiWhere == "pc" && Pc.up) try { Pc.call(method, pathQ, body, 15_000) } catch (e: IOException) { }
            return r
        }
        while (true) {
            if (!usePc()) return wrap(false, Panrye.handle(method, pathQ, body), method, pathQ, body)
            try {
                return wrap(true, Pc.call(method, pathQ, body, readTimeoutMs), method, pathQ, body)
            } catch (e: IOException) {
                if (Thread.currentThread().isInterrupted) throw e
                if (AppSet.aiWhere == "pc" && Pc.waitUp()) continue
                Pc.markDown()
                if (Guard.isOff(Guard.PANRYE)) throw e   // 판례 사본이 꺼졌으면 태블릿에서 할 수 없어요
                // 'PC 통해서'를 껐어요: 태블릿에서
            }
        }
    }

    private fun pcOnly(method: String, pathQ: String, body: ByteArray?, readTimeoutMs: Int, fromPage: Boolean): Res {
        while (true) {
            try {
                return wrap(true, Pc.call(method, pathQ, body, readTimeoutMs), method, pathQ, body)
            } catch (e: IOException) {
                if (Thread.currentThread().isInterrupted) throw e
                Pc.markDown()
                if (fromPage && AppSet.aiWhere == "pc" && Pc.waitUp()) continue
                // 'PC 통해서'를 껐으면 태블릿에서
                if (!usePc()) return wrap(false, Panrye.handle(method, pathQ, body), method, pathQ, body)
                if (!fromPage) throw e
                val p = pathQ.substringBefore('?')
                return Res.err(503, if (p == "/api/paperfile") "PC의 판례보기에 닿지 않아요. 종이 묶음 창은 PC에 닿을 때 열려요."
                    else "PC의 판례보기에 닿지 않아요. 미리 준비는 PC에 닿을 때 보여요.")
            }
        }
    }

    /** 뒤에서 돌기 시작한 묻기면 열쇠를 이 길의 이름으로 바꿔 기억해요. */
    private fun wrap(pc: Boolean, r: Res, method: String, pathQ: String, body: ByteArray?): Res {
        if (!r.ok || r.body.size > 4096) return r
        val j = r.json() ?: return r
        val key = j.optString("job", "")
        if (key.isEmpty() || j.optString("state") != "running") return r
        val id = "np" + jobN.incrementAndGet()
        jobs[id] = JobRef(pc, key, method, pathQ, body)
        return Res.of(JSONObject().put("state", "running").put("job", id))
    }

    private fun running() = Res.of(JSONObject().put("state", "running"))

    /** 이 길이 붙인 묻기 이름(np…)이고 아직 기다리는 중인지 */
    fun hasJob(id: String): Boolean = jobs.containsKey(id)

    /** 다시 보낸 요청의 답을 /api/job 모양으로 */
    private fun asJob(ref: JobRef, pc: Boolean, r: Res): Res {
        val j = r.json()
        if (!r.ok) return Res.of(JSONObject().put("state", "error").put("error", j?.optString("error")?.ifEmpty { null } ?: "HTTP ${r.code}"))
        val key = j?.optString("job", "") ?: ""
        if (key.isNotEmpty() && j?.optString("state") == "running") {
            ref.pc = pc; ref.key = key
            return running()
        }
        return Res.of(JSONObject().put("state", "done").put("r", j ?: JSONObject()))
    }

    private fun job(id: String, readTimeoutMs: Int): Res {
        val ref = jobs[id]
        if (ref == null) {   // 이 길이 붙인 이름이 아니에요(예전 화면 등): 그대로 PC에
            return try { Pc.call("GET", "/api/job?key=" + URLEncoder.encode(id, "UTF-8"), null, 30_000) }
            catch (e: IOException) { Res.of(JSONObject().put("state", "none")) }
        }
        while (true) {
            if (!ref.pc) {
                val r = Panrye.job(ref.key)
                val st = r.json()?.optString("state") ?: ""
                if (st == "done" || st == "error") jobs.remove(id)
                return r
            }
            try {
                val r = Pc.call("GET", "/api/job?key=" + URLEncoder.encode(ref.key, "UTF-8"), null, 30_000)
                val st = r.json()?.optString("state") ?: ""
                if (st == "none") {
                    // PC의 판례보기가 다시 켜져 묻던 것이 사라졌어요: 처음 보낸 요청을 다시 보내 이어서 해요(답이 남아 있으면 바로 와요)
                    return asJob(ref, true, Pc.call(ref.method, ref.pathQ, ref.body, readTimeoutMs))
                }
                if (st == "done" || st == "error") jobs.remove(id)
                return r
            } catch (e: IOException) {
                if (Thread.currentThread().isInterrupted) throw e
                // 노트앱이 뒤에 있거나 막 앞에 왔어요: 안드로이드가 인터넷을 막아 못 닿은 것일 수 있어요.
                // PC는 답을 계속 만들고 있으니 태블릿에서 다시 묻지 않고 기다려요(앱이 앞에 오면 그 답을 받아요).
                if (!AppFront.steady(5_000)) return running()
                if (AppSet.aiWhere == "pc") {
                    if (Pc.waitUp()) continue
                }
                Pc.markDown()
                // 'PC 통해서'를 껐어요: 태블릿에서 같은 요청을 다시 해요.
                return asJob(ref, false, Panrye.handle(ref.method, ref.pathQ, ref.body))
            }
        }
    }
}
