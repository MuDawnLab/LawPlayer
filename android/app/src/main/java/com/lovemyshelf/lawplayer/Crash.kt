package com.lovemyshelf.lawplayer

import android.app.Application
import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** 앱이 켜질 때 화면보다 먼저 도는 곳. 튕김 기록 장치만 달아요. */
class NoteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Crash.install(this)
        AppFront.init(this)   // AI 묻는 동안 켜는 전경 서비스와 끊김 기록이 써요
    }
}

/**
 * 튕김 기록.
 * - 잡히지 않은 오류로 앱이 꺼지면 그 까닭(스택)을 앱 안 파일(files/crash/fatal.txt)에 남겨요. 그다음은 안드로이드가 평소처럼 앱을 닫아요.
 * - 새 기능이 실패해서 그 기능만 끈 때(Guard)도 까닭을 caught.txt에 남겨요. 이때 앱은 계속 돌아요.
 * - PC 연동이 활성화된 경우 다음 연결 시 /api/crash로 전송하며 이미 전송한 기록은 중복 전송하지 않습니다.
 * - ⋮ 설정 '자세히'에서 마지막 기록을 볼 수 있어요.
 * 키·토큰 값은 남기지 않아요: 열쇠 보관함에 든 값과, 키·토큰 모양의 글자를 지우고 남겨요.
 * 사용자의 PDF·필기 저장 길과는 따로예요(앱 안 files/crash만 써요).
 */
object Crash {
    const val FATAL = "fatal"
    const val CAUGHT = "caught"

    @Volatile private var dir: File? = null
    @Volatile private var version = ""
    private val sending = AtomicBoolean(false)

    fun install(ctx: Context) {
        try {
            val app = ctx.applicationContext
            dir = File(app.filesDir, "crash")
            version = try {
                val pi = app.packageManager.getPackageInfo(app.packageName, 0)
                "${pi.versionName} (${if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else 0L})"
            } catch (e: Throwable) { "" }
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                try { save(FATAL, "", t.name, e) } catch (x: Throwable) { }
                if (prev != null) prev.uncaughtException(t, e)
                else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    System.exit(10)
                }
            }
        } catch (e: Throwable) { }
    }

    /** 튕기지 않게 막은 오류(그 기능만 껐어요). where: 기능 이름 */
    fun caught(where: String, e: Throwable) {
        try { save(CAUGHT, where, Thread.currentThread().name, e) } catch (x: Throwable) { }
    }

    /** 기능은 끄지 않고 까닭만 남겨요(ChatGPT 로그인 실패 등). where: 기능 이름 */
    fun noted(where: String, e: Throwable) {
        try { save(CAUGHT, where, Thread.currentThread().name, e, false) } catch (x: Throwable) { }
    }

    private fun save(kind: String, where: String, thread: String, e: Throwable, off: Boolean = true) {
        val d = dir ?: return
        val sw = StringWriter()
        PrintWriter(sw).use { e.printStackTrace(it) }
        val head = StringBuilder()
        head.append(BuildConfig.APP_NAME_HINT).append(' ').append(if (kind == FATAL) "튕김" else "튕기지 않게 막은 오류").append(" 기록\n")
        head.append("때: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
        head.append("판: ").append(version).append('\n')
        head.append("기기: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(", Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        head.append("스레드: ").append(thread).append('\n')
        if (where.isNotEmpty()) head.append("기능: ").append(where).append(if (off) " (이번 실행 동안 껐어요)" else " (끄지 않고 기록만 남겼어요)").append('\n')
        head.append('\n')
        val text = scrub(head.toString() + sw.toString())
        d.mkdirs()
        val f = File(d, "$kind.txt")
        val tmp = File(d, "$kind.txt.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        File(d, "$kind.sent").delete()
    }

    // 키·토큰 모양: OpenAI·클로드 키(sk-…), 로그인 토큰(JWT, eyJ….….…), Bearer 뒤, 주소·글의 key=값
    private val SECRET = listOf(
        Regex("sk-[A-Za-z0-9_\\-]{8,}"),
        Regex("eyJ[A-Za-z0-9_\\-]{6,}\\.[A-Za-z0-9_\\-]{6,}\\.[A-Za-z0-9_\\-]*")
    )
    private val SECRET_KV = Regex("(?i)(bearer\\s+|x-api-key\\s*[:=]\\s*|\\b(?:oc|api_?key|key|token|access_token|refresh_token|id_token|code|code_verifier|client_secret)=)[^&\\s\"',;]+")

    private fun scrub(s: String): String {
        var t = s
        val vals = ArrayList<String>()
        for (v in Keys.valuesForScrub()) {
            // ChatGPT 로그인 기록(JSON)은 안의 글자(토큰)를 하나하나
            val j = try { if (v.startsWith("{")) JSONObject(v) else null } catch (e: Throwable) { null }
            if (j != null) collect(j, vals) else vals.add(v)
        }
        for (v in vals.filter { it.length >= 4 }.sortedByDescending { it.length }) t = t.replace(v, "(가림)")
        for (r in SECRET) t = r.replace(t, "(가림)")
        t = SECRET_KV.replace(t, "\$1(가림)")
        return t
    }

    private fun collect(v: Any?, out: MutableList<String>) {
        when (v) {
            is JSONObject -> { val it = v.keys(); while (it.hasNext()) collect(v.opt(it.next()), out) }
            is JSONArray -> for (i in 0 until v.length()) collect(v.opt(i), out)
            is String -> if (v.length >= 12) out.add(v)
        }
    }

    /** 설정 화면에 보일 기록 하나 */
    class Rec(val kind: String, val text: String, val at: Long, val sent: Boolean) {
        val title get() = if (kind == FATAL) "마지막 튕김" else "막은 오류(앱은 계속 돌았어요)"
        val whenText: String get() = SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(Date(at))
    }

    fun records(): List<Rec> {
        val d = dir ?: return emptyList()
        val out = ArrayList<Rec>()
        for (k in listOf(FATAL, CAUGHT)) {
            val f = File(d, "$k.txt")
            if (!f.exists()) continue
            val text = try { f.readText(Charsets.UTF_8) } catch (e: Throwable) { continue }
            out.add(Rec(k, text, f.lastModified(), File(d, "$k.sent").exists()))
        }
        return out
    }

    /**
     * (비활성) 미전송 크래시 로그 업로드 함수. 로그는 앱 내부에서만 조회하며 공유 기능으로만 내보냅니다.
     * 예전 판으로 되돌릴 때를 위해 코드만 남겨 둬요.
     */
    fun kick() {
        val d = dir ?: return
        if (!sending.compareAndSet(false, true)) return
        try {
            Thread({
                try {
                    for (k in listOf(FATAL, CAUGHT)) {
                        val f = File(d, "$k.txt")
                        val mark = File(d, "$k.sent")
                        if (!f.exists() || mark.exists()) continue
                        val body = JSONObject().put("kind", k).put("at", f.lastModified()).put("text", f.readText(Charsets.UTF_8))
                        val r = Pc.call("POST", "/api/crash", body.toString().toByteArray(Charsets.UTF_8), 15_000)
                        if (r.ok) mark.writeText(r.json()?.optString("file") ?: "", Charsets.UTF_8)
                    }
                } catch (e: Throwable) {
                } finally { sending.set(false) }
            }, "crash-send").apply { priority = Thread.MIN_PRIORITY }.start()
        } catch (e: Throwable) { sending.set(false) }
    }
}

/**
 * 새 기능(키 보관함, 판례 사본, PC 확인, PC와 맞추기, ChatGPT 로그인, 태블릿 AI)이 실패해도 앱 전체가 꺼지지 않게.
 * 실패하면 그 기능만 이번 실행 동안 끄고, 화면에 한 줄로 알리고, 까닭을 튕김 기록(caught)에 남겨요.
 * 필기·PDF 저장 길은 여기에 넣지 않아요(예전 그대로).
 */
object Guard {
    const val KEYS = "키 보관함"
    const val PANRYE = "판례 사본"
    const val PC = "PC 확인"
    const val SYNC = "PC와 맞추기"
    const val GPT = "ChatGPT 로그인"
    const val AI = "태블릿 AI"
    const val WEB = "판례 탭"

    private val off = ConcurrentHashMap<String, Boolean>()
    private val pending = CopyOnWriteArrayList<String>()
    @Volatile private var show: ((String) -> Unit)? = null

    fun isOff(f: String) = off.containsKey(f)

    /** f 기능을 이번 실행 동안 꺼요(처음 한 번만 알려요). */
    fun fail(f: String, e: Throwable) {
        Crash.caught(f, e)
        if (off.putIfAbsent(f, true) != null) return
        val m = line(f)
        val s = show
        if (s != null) try { s(m) } catch (x: Throwable) { } else pending.add(m)
    }

    /** 켤 때 하는 일 하나를 감싸요. 실패하면 그 기능만 꺼요. */
    inline fun run(f: String, block: () -> Unit) {
        if (isOff(f)) return
        try { block() } catch (e: Throwable) { fail(f, e) }
    }

    /** 화면이 준비되면 알림을 받을 곳을 달아요(그 전에 꺼진 기능도 이때 알려요). */
    fun attach(s: ((String) -> Unit)?) {
        show = s
        if (s == null) return
        while (pending.isNotEmpty()) {
            val m = pending.removeAt(0)
            try { s(m) } catch (x: Throwable) { }
        }
    }

    private fun line(f: String) = when (f) {
        KEYS -> "키 보관함을 열지 못해 이번에는 API 키·법제처 키·ChatGPT 로그인을 쓰지 않아요. 필기는 그대로 돼요."
        PANRYE -> "태블릿의 판례 사본을 준비하지 못해 이번에는 판례·AI를 PC로만 물어요."
        PC -> "PC에 닿는지 보는 일에 문제가 생겨 이번에는 껐어요."
        SYNC -> "PC와 맞추기에 문제가 생겨 이번에는 껐어요. 다음에 앱을 켜면 다시 해요."
        GPT -> "ChatGPT 로그인 기능에 문제가 생겨 이번에는 껐어요."
        AI -> "태블릿에서 바로 묻는 AI에 문제가 생겨 이번에는 껐어요."
        else -> "$f 기능에 문제가 생겨 이번에는 껐어요."
    }
}
