package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * AI 형광펜: 보는 쪽부터 몇 쪽 뒤까지, 가까운 쪽부터 AI가 칠해요.
 *
 * 1. 쪽을 그림으로 그려(앱 안, 주석 없이) 글줄과 글자 덩어리 자리를 찾아요(TextFinder).
 * 2. 글줄 왼쪽에 번호를 붙인 그림을 판례보기 서버(/api/pagemark)에 보내면, 서버가 사용자 구독 AI(ai_call 한 곳)로
 * 줄마다 글을 읽고 판례보기 AI 표시와 같은 기준으로 어구를 나눠 역할(주제·예외·결론·논거)을 정해 돌려줘요.
 * 3. 어구의 글자 차례를 그림의 글자 덩어리 자리에 맞춰 띠를 만들고, 사용자가 이미 칠한 곳은 비워 둔 채 표준 Highlight 주석(/T AI)으로 넣어요.
 *
 * 한 번 칠한 쪽은 다시 묻지 않아요(기기에 적어 둠, 쪽에 AI 표시가 이미 있어도 칠한 쪽으로 봄).
 * PC가 꺼져 있거나 답이 없으면 아무 말 없이 넘어가요. 필기는 막지 않아요(그림 그리기·묻기는 다른 스레드, 화면 스레드는 주석 넣기만).
 *
 * 
 * - 띠는 AI가 나눈 어구마다 하나씩이에요(같은 색이 이어져도 끊고, 어구 사이 빈칸은 칠하지 않아요).
 * - 구버전 방식(어구 연결 띠)으로 칠해진 쪽은 재호출 없이 캐시 응답(cache_only)으로 어구 단위 재렌더링합니다.
 * 사용자가 고친 띠(만든 이가 AI가 아님)와 지운 띠는 건드리지 않아요.
 * - 판례 번호가 든 줄도 받아 와서 판례 번호 자리를 CaseFinder에 넘겨요. 예전에 칠한 쪽은 볼 때 한 번 새로 물어요.
 *
 * AI ▾ 전역 스위치(모든 문서 공통):
 * - 'AI 형광펜 긋기'(처음 값 끔)를 켜면 지금처럼 칠해요. 칠하려면 읽어야 해서 읽기를 꺼 둔 종류의 쪽도 읽어요.
 * - 긋기를 끄면 'AI가 PDF 읽기'만 해요(LOOK): 같은 물음(/api/pagemark)을 보내 판례 번호 자리와 글만 받고 칠하지 않아요.
 * 같은 물음이라 서버가 답을 남겨 두고, 나중에 긋기를 켜면 AI에게 다시 묻지 않고 그 답으로 칠해요.
 * 쪽마다 글자 층이 있으면 '글자 고를 수 있는 PDF'(처음 값 끔), 없으면 '글자 고를 수 없는 PDF'(처음 값 켬) 스위치를 따라요.
 * 끈 종류의 쪽은 AI를 부르지 않아요(skipped. 스위치를 바꾸면 다시 봐요). 이미 칠한 띠는 그대로예요.
 */
class AiMarker(private val ctx: Context, private val session: DocSession) {

    /** 띠 하나(쪽 display pt) */
    class Piece(val rect: RectF, val role: String, val lite: Boolean)

    private class Result(val pieces: List<Piece>, val text: String, val hadTextLayer: Boolean,
                         val cases: List<CaseFinder.AiCase>, val v: Int)

    /** 서버에 보낼 쪽 그림·줄(서버는 이것으로 둔 답을 찾아요. 그리는 법을 바꾸면 둔 답을 못 찾아요) */
    private class Prepared(val lines: List<TextLine>, val images: JSONArray, val lineArr: JSONArray, val hadText: Boolean, val glyphs: PageGlyphs? = null)

    /** 쪽마다 할 일. LOOK: 긋기를 끈 때의 읽기만(그 쪽 종류의 읽기가 켜져 있을 때만, 일하는 스레드에서 봐요) */
    private enum class Job { PAINT, FIX, READ, FIX_READ, LOOK }

    private val prefs = ctx.getSharedPreferences("aidone", Context.MODE_PRIVATE)
    /** 어구 단위로 분리 완료된 쪽 인덱스 */
    private val segPrefs = ctx.getSharedPreferences("aiseg", Context.MODE_PRIVATE)
    private val key = session.uri.toString()
    private val seg = HashSet<Int>()
    /** 이번에 판례 번호 읽기를 못 한 쪽(PC의 판례보기가 아직 예전 것) — 다시 열 때까지 묻지 않아요 */
    private val readTried = HashSet<Int>()
    private val ui = Handler(Looper.getMainLooper())
    private val done = HashSet<Int>()
    private val running = HashSet<Int>()
    private val queue = ArrayDeque<Int>()
    private val forced = HashSet<Int>()
    private val rerun = HashSet<Int>()
    private val waitLoad = HashSet<Int>()
    private val failedAt = HashMap<Int, Long>()
    /** 읽기를 꺼 둔 종류라 건너뛴 쪽(스위치를 바꾸면 비워요) */
    private val skipped = HashSet<Int>()
    private var waitUntil = 0L
    private var cur = 0
    @Volatile private var closed = false

    /** 판례 미리 준비에 AI가 읽은 글을 넘겨요(글자 층이 빈 쪽만) */
    var prep: PrepSender? = null

    private val pool = Executors.newFixedThreadPool(PARALLEL) { r -> Thread(r, "aimark") }
    private val renderLock = Any()
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    companion object {
        /** 한 번에 서버에 묻는 쪽 수. 가까운 쪽이 먼저 끝나고, 다음 쪽도 기다리지 않게 둘. */
        const val PARALLEL = 2
        private const val RENDER_PPT = 3f          // 쪽 그림: 1pt에 3칸(10pt 글자가 30칸 높이)
        private const val MAX_PIXELS = 12_000_000f // 아주 큰 쪽은 줄여서
        private const val IMG_MAX = 1568           // 그림 한 장의 긴 변(클로드가 줄이지 않고 읽는 크기)
        private const val MAX_IMAGES = 8
        private const val MAX_LINES = 160
        /** 이웃한 AI 띠 사이에 늘 남기는 틈(줄 높이에 대한 비율) */
        private const val MIN_GAP = 0.15f
    }

    init {
        prefs.getString(key, null)?.split(',')?.forEach { it.toIntOrNull()?.let { p -> done.add(p) } }
        segPrefs.getString(key, null)?.split(',')?.forEach { it.toIntOrNull()?.let { p -> seg.add(p) } }
    }

    private fun save() {
        prefs.edit().putString(key, done.sorted().joinToString(",")).apply()
    }

    private fun saveSeg() {
        segPrefs.edit().putString(key, seg.sorted().joinToString(",")).apply()
    }

    private fun cases() = session.cases

    /** 칠한 쪽인데 할 일이 남았는지(주석을 읽은 뒤에만 정확해요) */
    private fun needsMore(p: Int): Boolean =
        p !in seg || (AppSet.caseMarks && cases()?.aiRead(p) == false && p !in readTried)

    // ───────────────────────── 화면 스레드 ─────────────────────────

    fun onPage(p: Int) {
        cur = p
        if (closed || !AppSet.aiAny()) return
        rebuild()
        pump()
    }

    /** AI ▾·⋮의 스위치를 바꿨을 때: 건너뛴 쪽도 다시 봐요 */
    fun settingsChanged() {
        if (closed) return
        skipped.clear()
        waitUntil = 0L
        if (!AppSet.aiAny()) { queue.clear(); return }
        rebuild()
        pump()
    }

    /** 이 쪽에 할 일이 남았는지(긋기 켬: 칠하기·고치기·판례 번호 읽기, 긋기 끔: 판례 번호 읽기만) */
    private fun wanted(p: Int): Boolean =
        if (AppSet.aiPaint) p !in done || needsMore(p)
        else cases()?.aiRead(p) == false && p !in readTried

    /** 쪽 주석을 읽었을 때(DocSession이 불러요). AI 표시가 이미 있으면 칠한 쪽. */
    fun noteLoaded(p: Int, hasAi: Boolean) {
        if (hasAi && p !in forced && done.add(p)) save()
        if (waitLoad.remove(p)) pump()
    }

    fun isDone(p: Int) = p in done

    /** [이 쪽 다시 칠하기]: 화면이 이 쪽 AI 표시를 지운 뒤 불러요. */
    fun repaint(p: Int) {
        if (closed) return
        done.remove(p); save()
        failedAt.remove(p)
        waitUntil = 0L
        forced.add(p)
        if (p in running) { rerun.add(p); return }
        queue.remove(p)
        queue.addFirst(p)
        pump()
    }

    private fun rebuild() {
        queue.clear()
        val n = session.pages.size
        val last = min(n - 1, cur + AppSet.aiN)
        val now = SystemClock.uptimeMillis()
        for (p in forced) if (p !in running && p !in queue) queue.addLast(p)
        for (p in cur..last) {
            if (p in skipped || !wanted(p) || p in running || p in queue) continue
            val f = failedAt[p]
            if (f != null && now - f < 120_000) continue
            queue.addLast(p)
        }
    }

    private fun pump() {
        if (closed) return
        if (SystemClock.uptimeMillis() < waitUntil) return
        val it = queue.iterator()
        while (running.size < PARALLEL && it.hasNext()) {
            val p = it.next()
            if (session.annots(p) == null) {   // 이미 칠한 쪽인지 주석부터 봐요
                waitLoad.add(p)
                session.requestPage(p)
                continue
            }
            it.remove()
            val force = forced.remove(p)
            val job: Job
            if (force || (AppSet.aiPaint && p !in done)) job = Job.PAINT   // [이 쪽 다시 칠하기]는 긋기를 꺼 둬도 해요
            else if (!AppSet.aiPaint) {
                if (p in skipped || !wanted(p)) continue
                job = Job.LOOK
            } else {
                val list = session.annots(p) ?: emptyList()
                val fix = p !in seg && list.any { a -> a.isAi && a.kind == Kind.HIGHLIGHT }
                if (!fix && p !in seg) { seg.add(p); saveSeg() }   // 고칠 띠가 없어요
                val read = AppSet.caseMarks && cases()?.aiRead(p) == false && p !in readTried
                job = when {
                    fix && read -> Job.FIX_READ
                    fix -> Job.FIX
                    read -> Job.READ
                    else -> continue
                }
            }
            running.add(p)
            pool.execute { work(p, force, job) }
        }
    }

    private fun finish(p: Int, job: Job, r: Result?, failed: Boolean, pcOff: Boolean, skip: Boolean = false) {
        running.remove(p)
        if (closed) return
        if (rerun.remove(p)) {
            forced.add(p); queue.addFirst(p); pump(); return
        }
        if (skip) { skipped.add(p); pump(); return }
        if (failed) {
            failedAt[p] = SystemClock.uptimeMillis()
            if (pcOff) waitUntil = SystemClock.uptimeMillis() + 30_000
            pump()
            return
        }
        when (job) {
            Job.PAINT -> {
                if (r != null) apply(p, r, 0)
                else {   // 칠할 글줄이 없는 쪽
                    done.add(p); save()
                    seg.add(p); saveSeg()
                    if (AppSet.caseMarks) cases()?.setAi(p, emptyList())
                    pump()
                }
            }
            else -> {
                if (job != Job.FIX) {
                    if (r == null) cases()?.setAi(p, emptyList())
                    else takeCases(p, r)
                }
                // 읽기만 한 스캔 쪽의 글도 판례 미리 준비에 넘겨요(칠할 때와 같아요)
                if (job == Job.LOOK && r != null && !r.hadTextLayer) prep?.offerText(p, r.text, cur)
                pump()
            }
        }
    }

    /** AI가 읽은 판례 번호를 넘겨요(PC의 판례보기가 예전 것이면 판례 번호 줄이 빠져 있어 쓰지 않아요) */
    private fun takeCases(p: Int, r: Result) {
        if (r.v >= 2) cases()?.setAi(p, r.cases) else readTried.add(p)
    }

    private fun apply(p: Int, r: Result, tries: Int) {
        if (closed) return
        val list = session.annots(p)
        if (list == null) {
            session.requestPage(p)
            if (tries < 40) ui.postDelayed({ apply(p, r, tries + 1) }, 250)
            return
        }
        takeCases(p, r)
        if (list.any { it.isAi }) {   // 그사이 칠해졌으면 겹쳐 넣지 않아요
            done.add(p); save(); pump(); return
        }
        // 사용자가 칠해 둔 곳(다른 표준 PDF 앱 것도)은 가리지 않아요
        val user = userRects(list)
        val marks = MarkPrefs.load(ctx)
        val k = AppSet.liteK
        val out = ArrayList<Annot>()
        for (pc in r.pieces) {
            for (rect in subtract(pc.rect, user)) {
                val tool = marks.firstOrNull { !it.underline && it.cat == pc.role }
                var color = tool?.color ?: Cats.defaultColor(pc.role)
                if (pc.lite) color = Lite.of(color, k)
                val a = Annot(session.newId(), p, Kind.HIGHLIGHT)
                a.color = color
                a.opacity = (tool?.opacity ?: 1f).coerceIn(0.05f, 1f)
                a.multiply = true
                a.author = Annot.AI
                a.quads = arrayOf(Annot.quadOf(rect))
                a.rebuild()
                out.add(a)
            }
        }
        if (out.isNotEmpty()) session.addAi(out)
        done.add(p); save()
        seg.add(p); saveSeg()
        if (!r.hadTextLayer) prep?.offerText(p, r.text, cur)
        pump()
    }

    /** 사용자가 칠한 곳(띠에서 비워 둘 곳) */
    private fun userRects(list: List<Annot>): List<RectF> {
        val user = ArrayList<RectF>()
        val tmp = RectF()
        for (a in list) {
            if (a.isAi) continue
            when (a.kind) {
                Kind.HIGHLIGHT, Kind.SQUIGGLY -> for (q in a.quads) user.add(RectF(Annot.quadRect(q, tmp)))
                Kind.INK -> if (a.multiply || a.opacity < 0.999f) user.add(RectF(a.rect))
                else -> {}
            }
        }
        return user
    }

    /**
     * 구버전 연속 띠 마이그레이션: 캐시 응답으로 어구별 띠를 생성해 기존 AI 띠 영역과 겹치는 항목만
     * 그 띠의 색·진하기로 바꿔 넣어요. 바꿀 것이 생긴 띠만 지우고, 사용자가 고치거나 지운 띠 자리는 그대로 둬요.
     */
    private fun applyFix(p: Int, pieces: List<Piece>?, tries: Int) {
        if (closed) return
        if (pieces == null) { seg.add(p); saveSeg(); return }   // 서버에 둔 답이 없어요: 옛 띠를 그대로 둬요
        val list = session.annots(p)
        if (list == null) {
            session.requestPage(p)
            if (tries < 40) ui.postDelayed({ applyFix(p, pieces, tries + 1) }, 250)
            return
        }
        val user = userRects(list)
        val tmp = RectF()
        val olds = list.filter { a ->
            a.isAi && a.kind == Kind.HIGHLIGHT && a.quads.size == 1 && a.id != session.bandSelId && !session.inUndo(a.id)
        }
        val remove = ArrayList<Int>()
        val add = ArrayList<Annot>()
        for (old in olds) {
            val box = Annot.quadRect(old.quads[0], tmp)
            val tol = box.height() * 0.15f
            val mine = ArrayList<RectF>()
            for (pc in pieces) {
                val cx = pc.rect.centerX(); val cy = pc.rect.centerY()
                if (cx < box.left - tol || cx > box.right + tol || cy < box.top - tol || cy > box.bottom + tol) continue
                for (rect in subtract(pc.rect, user)) {
                    // 옛 띠 밖으로 나가지 않게
                    val l = max(rect.left, box.left - tol); val r = min(rect.right, box.right + tol)
                    if (r - l >= rect.height() * 0.3f) mine.add(RectF(l, rect.top, r, rect.bottom))
                }
            }
            if (mine.isEmpty()) continue
            // 옛 띠와 같으면(어구 하나짜리) 바꾸지 않아요
            if (mine.size == 1 && kotlin.math.abs(mine[0].left - box.left) < tol && kotlin.math.abs(mine[0].right - box.right) < tol) continue
            remove.add(old.id)
            for (rect in mine) {
                val a = Annot(session.newId(), p, Kind.HIGHLIGHT)
                a.color = old.color
                a.opacity = old.opacity
                a.multiply = true
                a.author = Annot.AI
                a.quads = arrayOf(Annot.quadOf(rect))
                a.rebuild()
                add.add(a)
            }
        }
        if (remove.isNotEmpty()) session.replaceAi(remove, add)
        seg.add(p); saveSeg()
    }

    /** 띠에서 사용자 표시와 겹치는 가로 구간을 빼요(세로로 40% 넘게 겹칠 때). */
    private fun subtract(r: RectF, user: List<RectF>): List<RectF> {
        var parts = listOf(floatArrayOf(r.left, r.right))
        val h = r.height()
        for (u in user) {
            val ov = min(r.bottom, u.bottom) - max(r.top, u.top)
            if (ov < h * 0.4f) continue
            val next = ArrayList<FloatArray>()
            for (seg in parts) {
                if (u.right <= seg[0] || u.left >= seg[1]) { next.add(seg); continue }
                if (u.left > seg[0]) next.add(floatArrayOf(seg[0], u.left))
                if (u.right < seg[1]) next.add(floatArrayOf(u.right, seg[1]))
            }
            parts = next
        }
        return parts.filter { it[1] - it[0] >= h * 0.4f }.map { RectF(it[0], r.top, it[1], r.bottom) }
    }

    fun close() {
        closed = true
        pool.shutdownNow()
        readPool.shutdownNow()
        Thread { closeRenderer() }.start()
    }

    /** '이 법리만 정리'의 글 읽기: 칠하기(묻는 데 몇 분 걸릴 수 있음)를 기다리지 않게 따로 하나 */
    private val readPool = Executors.newSingleThreadExecutor { r -> Thread(r, "aimark-read") }

    /**
     * '이 법리만 정리': 글자 층이 없는 쪽(스캔한 책)에서 띠 안 글을, 이 쪽을 칠할 때 AI가 읽은 글(PC 판례보기에 남은 답)에서 찾아요.
     * AI에게 새로 묻지 않아요(cache_only). 아직 칠하지 않은 쪽이거나 PC에 닿지 않으면 "". done은 화면 스레드에서 불러요.
     */
    fun readMarks(p: Int, marks: List<LoneMark>, done: (String) -> Unit) {
        if (closed) { done(""); return }
        try {
            readPool.execute {
                var out = ""
                try {
                    val pr = prepare(p)
                    if (pr != null) {
                        val body = JSONObject().put("page", p + 1).put("force", false).put("images", pr.images).put("lines", pr.lineArr)
                            .put("cache_only", true)
                        val res = Net.postJson("/api/pagemark", body, 60_000)
                        val arr = if (res.optBoolean("miss", false)) null else res.optJSONArray("lines")
                        if (arr != null) out = LoneText.fromLines(pr.lines, arr, marks)
                    }
                } catch (e: Throwable) { }
                if (!closed) ui.post { done(out) }
            }
        } catch (e: Throwable) { done("") }
    }

    /**
     * 글자 층이 없는 스캔 PDF에서 일반 글자 길게 누르기.
     * 이미 AI가 읽은 쪽(cache_only)의 줄 정보를 PdfStore.TextLayer 모양(글자+네모)으로 돌려줘요.
     * done(layer, hasCache): hasCache가 false면 아직 AI가 읽지 않은 쪽이에요.
     */
    fun readLayer(p: Int, done: (PdfStore.TextLayer?, Boolean) -> Unit) {
        if (closed) { done(null, false); return }
        try {
            readPool.execute {
                var layer: PdfStore.TextLayer? = null
                var hasCache = false
                try {
                    val pr = prepare(p)
                    if (pr != null) {
                        val body = JSONObject().put("page", p + 1).put("force", false).put("images", pr.images).put("lines", pr.lineArr)
                            .put("cache_only", true)
                        val res = Net.postJson("/api/pagemark", body, 60_000)
                        val arr = if (res.optBoolean("miss", false)) null else res.optJSONArray("lines")
                        if (arr != null) {
                            hasCache = true
                            val sb = StringBuilder()
                            val bx = ArrayList<Float>()
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                val ln = pr.lines.getOrNull(o.optInt("n", -1) - 1) ?: continue
                                val ch = o.optJSONArray("chunks") ?: continue
                                val tb = StringBuilder()
                                for (j in 0 until ch.length()) tb.append(ch.optJSONObject(j)?.optString("text") ?: "")
                                val text = tb.toString()
                                val spans = TextFinder.charSpans(ln, text) ?: continue
                                for (k in text.indices) {
                                    if (k >= spans.size) break
                                    sb.append(text[k])
                                    bx.add(spans[k][0]); bx.add(ln.top); bx.add(spans[k][1]); bx.add(ln.bottom)
                                }
                                sb.append('\n')
                                bx.add(Float.NaN); bx.add(Float.NaN); bx.add(Float.NaN); bx.add(Float.NaN)
                            }
                            if (sb.isNotEmpty()) {
                                val arrF = FloatArray(bx.size) { bx[it] }
                                layer = PdfStore.TextLayer(emptyList(), sb.toString(), arrF)
                            }
                        }
                    }
                } catch (e: Throwable) { }
                if (!closed) ui.post { done(layer, hasCache) }
            }
        } catch (e: Throwable) { done(null, false) }
    }

    // ───────────────────────── 일하는 스레드 ─────────────────────────

    private fun work(p: Int, force: Boolean, job: Job) {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (e: Throwable) { }
        var result: Result? = null
        var failed = false
        var pcOff = false
        if (job == Job.LOOK) {
            // 쪽 그림을 그리기 전에 이 쪽 종류의 읽기가 켜져 있는지 봐요(글자 층이 있으면 '글자 고를 수 있는 PDF')
            val hasText = session.docSync({ st -> st.pageWords(p).isNotEmpty() }, 6000)
            if (closed) { closeRenderer(); return }
            if (hasText == null) { ui.post { finish(p, job, null, true, false) }; return }
            if (!(if (hasText) AppSet.aiReadText else AppSet.aiReadScan)) { ui.post { finish(p, job, null, false, false, true) }; return }
        }
        try {
            val pr = prepare(p)
            if (job == Job.FIX || job == Job.FIX_READ) {
                val fixed = if (pr == null) null else askStored(p, pr)
                if (!closed) ui.post { applyFix(p, fixed, 0) }   // 판례 번호 읽기를 기다리지 않고 먼저 그려요
            }
            if (job != Job.FIX && pr != null) result = askAi(p, force, pr)
        } catch (e: ConnectException) { failed = true; pcOff = true
        } catch (e: UnknownHostException) { failed = true; pcOff = true
        } catch (e: SocketTimeoutException) { failed = true
        } catch (e: Throwable) { failed = true }
        if (closed) { closeRenderer(); return }
        val r = result
        ui.post { finish(p, job, r, failed, pcOff) }
    }

    private fun closeRenderer() {
        synchronized(renderLock) {
            try { renderer?.close() } catch (e: Throwable) { }
            try { pfd?.close() } catch (e: Throwable) { }
            renderer = null; pfd = null
        }
    }

    private fun renderPage(p: Int, pi: PageInfo): Bitmap? = synchronized(renderLock) {
        if (closed) return null
        val r = renderer ?: run {
            val f = ctx.contentResolver.openFileDescriptor(session.uri, "r") ?: return null
            pfd = f
            PdfRenderer(f).also { renderer = it }
        }
        if (p >= r.pageCount) return null
        var s = RENDER_PPT
        val px = pi.w * s * pi.h * s
        if (px > MAX_PIXELS) s *= sqrt(MAX_PIXELS / px)
        val bw = max(1, (pi.w * s).roundToInt())
        val bh = max(1, (pi.h * s).roundToInt())
        val bmp = try { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) } catch (e: OutOfMemoryError) { return null }
        bmp.eraseColor(Color.WHITE)
        r.openPage(p).use { page ->
            val m = Matrix()
            m.setScale(bw / page.width.toFloat(), bh / page.height.toFloat())
            PageDraw.render(page, bmp, m)
        }
        bmp
    }

    /** 쪽 그림·줄 준비. null이면 칠할 글줄이 없는 쪽(칠한 쪽으로 봐요). 실패는 예외. */
    private fun prepare(p: Int): Prepared? {
        val pi = session.pages.getOrNull(p) ?: return null
        val bmp = renderPage(p, pi) ?: throw IllegalStateException("render")
        var lines: List<TextLine> = emptyList()
        val images = JSONArray()
        val lineArr = JSONArray()
        var hadText = false
        var trustedGlyphs: PageGlyphs? = null
        try {
            val r = TextFinder.raster(bmp, pi.w, pi.h, RectF(0f, 0f, pi.w, pi.h), RasterBuf()) ?: return null
            var found = TextFinder.pageLines(r)
            if (found.isEmpty()) return null
            val hs = found.map { it.height }.sorted()
            val med = hs[hs.size / 2]
            found = found.filter { it.height <= med * 3.5f && it.cl.size >= 2 }
            if (found.size > MAX_LINES) found = found.take(MAX_LINES)
            if (found.isEmpty()) return null
            // PDF 글자 층이 신뢰 가능(S_OCR >= 0.52)하면 PageGlyphs를 보관해 세미-글로벌 정렬에 직접 사용
            val gl = session.glyphsOf(p) ?: session.docSync({ st -> PageGlyphs.from(st.textLayer(p)) }, 6000)
            if (gl != null && !gl.isEmpty && GlyphSnap.pageOcrScore(gl, r) >= CalcCfg.current.ocrMinScore) {
                trustedGlyphs = gl
            }
            // 글자 층(있으면): 줄마다 도움말로만 보내요. 틀린 곳이 많아 AI에게 그림을 먼저 보라고 해요.
            val words = session.docSync({ st -> st.pageWords(p) }, 6000) ?: emptyList()
            hadText = words.isNotEmpty()
            val hints = Array(found.size) { StringBuilder() }
            for (w in words) {
                val cy = (w.t + w.b) / 2f
                var best = -1; var bd = Float.MAX_VALUE
                for ((i, ln) in found.withIndex()) {
                    val tol = ln.height * 0.3f
                    if (cy < ln.top - tol || cy > ln.bottom + tol) continue
                    if (w.r < ln.left - ln.height || w.l > ln.right + ln.height) continue
                    val d = kotlin.math.abs(cy - (ln.top + ln.bottom) / 2f)
                    if (d < bd) { bd = d; best = i }
                }
                if (best >= 0) { if (hints[best].isNotEmpty()) hints[best].append(' '); hints[best].append(w.text.trim()) }
            }
            // 그림 묶음: 단이 바뀌거나(위로 돌아감) 그림이 너무 길어지면 새 그림
            val sPx = bmp.width / pi.w
            val groups = ArrayList<ArrayList<Int>>()
            var g = ArrayList<Int>()
            var gTop = 0f
            for ((i, ln) in found.withIndex()) {
                val prev = g.lastOrNull()?.let { found[it] }
                val newCol = prev != null && ln.top < prev.top - 1f
                val tooTall = g.isNotEmpty() && (ln.bottom - gTop + med) * sPx > IMG_MAX
                if (g.isNotEmpty() && (newCol || tooTall)) { groups.add(g); g = ArrayList() }
                if (g.isEmpty()) gTop = ln.top
                g.add(i)
            }
            if (g.isNotEmpty()) groups.add(g)
            val used = groups.take(MAX_IMAGES)
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(200, 0, 0); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.RIGHT
            }
            val bg = Paint().apply { color = Color.WHITE }
            val src = Rect()
            val dst = RectF()
            for ((gi, grp) in used.withIndex()) {
                var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var rr = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
                for (i in grp) { val ln = found[i]; l = min(l, ln.left); rr = max(rr, ln.right); t = min(t, ln.top); b = max(b, ln.bottom) }
                val pad = med * 0.5f
                l = max(0f, l - pad); rr = min(pi.w, rr + pad); t = max(0f, t - pad); b = min(pi.h, b + pad)
                val margin = med * 2.8f
                val wPx = (rr - l + margin) * sPx
                val hPx = (b - t) * sPx
                val k = min(1f, IMG_MAX / max(wPx, hPx))
                val ow = max(1, (wPx * k).roundToInt()); val oh = max(1, (hPx * k).roundToInt())
                val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                c.drawColor(Color.WHITE)
                src.set((l * sPx).roundToInt(), (t * sPx).roundToInt(), (rr * sPx).roundToInt(), (b * sPx).roundToInt())
                dst.set(margin * sPx * k, 0f, ow.toFloat(), oh.toFloat())
                c.drawBitmap(bmp, src, dst, Paint(Paint.FILTER_BITMAP_FLAG))
                for (i in grp) {
                    val ln = found[i]
                    val n = i + 1
                    val cy = ((ln.top + ln.bottom) / 2f - t) * sPx * k
                    label.textSize = (med * 0.8f * sPx * k).coerceIn(12f, 44f)
                    val tx = margin * sPx * k - label.textSize * 0.3f
                    val tw = label.measureText(n.toString())
                    c.drawRect(tx - tw - 2f, cy - label.textSize * 0.6f, tx + 2f, cy + label.textSize * 0.45f, bg)
                    c.drawText(n.toString(), tx, cy + label.textSize * 0.35f, label)
                    lineArr.put(JSONObject().put("n", n).put("img", gi + 1).put("hint", hints[i].toString()))
                }
                val bos = ByteArrayOutputStream()
                out.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                out.recycle()
                images.put(Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP))
            }
            lines = found
        } finally {
            bmp.recycle()
        }
        if (images.length() == 0) return null
        return Prepared(lines, images, lineArr, hadText, trustedGlyphs)
    }

    /** AI에게 묻기(서버에 같은 쪽 답이 있으면 서버가 그것을 줘요). 실패는 예외. */
    private fun askAi(p: Int, force: Boolean, pr: Prepared): Result {
        val body = JSONObject().put("page", p + 1).put("force", force).put("images", pr.images).put("lines", pr.lineArr)
        val res = Net.postJson("/api/pagemark", body, 600_000)
        val arr = res.optJSONArray("lines") ?: throw IllegalStateException("no lines")
        return Result(toPieces(pr.lines, arr, pr.glyphs), readText(arr), pr.hadText, CaseFinder.fromAi(pr.lines, arr, ArtNo.guessBook(session.name)), res.optInt("v", 1))
    }

    /** 구버전 캐시 응답(v1)만 조회합니다(AI 재호출 없음, 미존재 시 null). */
    private fun askStored(p: Int, pr: Prepared): List<Piece>? {
        val body = JSONObject().put("page", p + 1).put("force", false).put("images", pr.images).put("lines", pr.lineArr)
            .put("cache_only", true).put("v", 1)
        val res = Net.postJson("/api/pagemark", body, 120_000)
        if (res.optBoolean("miss", false)) return null
        val arr = res.optJSONArray("lines") ?: throw IllegalStateException("no lines")
        return toPieces(pr.lines, arr, pr.glyphs)
    }

    private fun readText(arr: JSONArray): String {
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ch = o.optJSONArray("chunks") ?: continue
            for (j in 0 until ch.length()) sb.append(ch.optJSONObject(j)?.optString("text") ?: "")
            sb.append('\n')
        }
        return sb.toString()
    }

    /** 한글 자모 분해 유사도 기반 세미-글로벌 DP 정렬로 PageGlyphs 실제 글자 좌표 매칭(일치율 eta >= 0.65 시 적용) */
    private fun isPunctOrSpace(c: Char): Boolean =
        c.isWhitespace() || c in ".,·()[]{}「」『』<>'\"?!:;~-—…/\\·•※○●"

    private fun jamoSubScore(a: Char, b: Char): Float {
        if (a == b || a.lowercaseChar() == b.lowercaseChar()) return 2.0f
        if (a in '가'..'힣' && b in '가'..'힣') {
            val va = a.code - 0xAC00
            val vb = b.code - 0xAC00
            var same = 0
            if (va / 588 == vb / 588) same++
            if ((va % 588) / 28 == (vb % 588) / 28) same++
            if (va % 28 == vb % 28) same++
            if (same >= 2) return 1.0f
        }
        return -1.5f
    }

    private fun gapCost(c: Char): Float = if (isPunctOrSpace(c)) 0.2f else 1.4f

    private fun alignLineToGlyphs(ln: TextLine, text: String, g: PageGlyphs): Array<FloatArray>? {
        val m = text.length
        if (m == 0) return null
        val tolY = ln.height * 0.35f
        val gIdx = ArrayList<Int>()
        for (k in 0 until g.count) {
            val cy = (g.t[k] + g.b[k]) * 0.5f
            if (cy < ln.top - tolY || cy > ln.bottom + tolY) continue
            if (g.r[k] < ln.left - ln.height || g.l[k] > ln.right + ln.height) continue
            gIdx.add(k)
        }
        val n = gIdx.size
        if (n == 0 || m * n > 250_000) return null
        gIdx.sortBy { g.l[it] }

        val dp = Array(m + 1) { FloatArray(n + 1) }
        val bt = Array(m + 1) { ByteArray(n + 1) } // 1: diag, 2: up (skip text[i-1]), 3: left (skip glyph[j-1])
        for (j in 0..n) dp[0][j] = 0f
        for (i in 1..m) {
            dp[i][0] = dp[i - 1][0] - gapCost(text[i - 1])
            bt[i][0] = 2
        }
        for (i in 1..m) {
            val tc = text[i - 1]
            val cUp = gapCost(tc)
            for (j in 1..n) {
                val gc = g.ch[gIdx[j - 1]]
                var best = dp[i - 1][j - 1] + jamoSubScore(tc, gc)
                var mv: Byte = 1
                val up = dp[i - 1][j] - cUp
                if (up > best) { best = up; mv = 2 }
                val left = dp[i][j - 1] - gapCost(gc)
                if (left > best) { best = left; mv = 3 }
                dp[i][j] = best
                bt[i][j] = mv
            }
        }
        var bestJ = 0
        var bestV = dp[m][0]
        for (j in 1..n) {
            if (dp[m][j] > bestV) { bestV = dp[m][j]; bestJ = j }
        }
        val mapped = IntArray(m) { -1 }
        var ci = m; var cj = bestJ
        while (ci > 0) {
            when (bt[ci][cj].toInt()) {
                1 -> {
                    if (cj > 0) { mapped[ci - 1] = gIdx[cj - 1]; ci--; cj-- } else ci--
                }
                2 -> ci--
                3 -> if (cj > 0) cj-- else ci--
                else -> ci--
            }
        }
        var nonWs = 0
        var matched = 0
        for (i in 0 until m) {
            if (text[i].isWhitespace()) continue
            nonWs++
            val mk = mapped[i]
            if (mk >= 0 && jamoSubScore(text[i], g.ch[mk]) > 0f) matched++
        }
        if (nonWs == 0 || matched.toFloat() / nonWs < CalcCfg.current.aiMinEta) return null

        val spans = Array(m) { FloatArray(2) }
        for (i in 0 until m) {
            val mk = mapped[i]
            if (mk >= 0) {
                spans[i][0] = g.l[mk]
                spans[i][1] = g.r[mk]
            } else {
                spans[i][0] = Float.NaN
                spans[i][1] = Float.NaN
            }
        }
        // 매칭되지 않은 공백·기호는 양쪽 매칭된 글자 사이로 보간
        for (i in 0 until m) {
            if (!spans[i][0].isNaN()) continue
            var p = i - 1; while (p >= 0 && spans[p][0].isNaN()) p--
            var q = i + 1; while (q < m && spans[q][0].isNaN()) q++
            val l = if (p >= 0) spans[p][1] else ln.left
            val r = if (q < m) spans[q][0] else ln.right
            spans[i][0] = min(l, r)
            spans[i][1] = max(l, r)
        }
        return spans
    }

    /**
     * 줄마다 AI가 나눈 어구를 그림의 글자 자리에 맞춰 띠로. 칠하는 어구마다 띠 하나예요(같은 색이 이어져도 끊어요).
     * 어구 앞뒤 빈칸은 칠하지 않고, 이웃 띠와는 줄 높이의 MIN_GAP만큼 늘 틈을 둬요(띠 양옆 여유가 틈을 메우지 않게).
     */
    private fun toPieces(lines: List<TextLine>, arr: JSONArray, glyphs: PageGlyphs? = null): List<Piece> {
        val out = ArrayList<Piece>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val n = o.optInt("n", -1)
            val ln = lines.getOrNull(n - 1) ?: continue
            val ch = o.optJSONArray("chunks") ?: continue
            val texts = ArrayList<String>(); val roles = ArrayList<String>(); val lites = ArrayList<Boolean>()
            for (j in 0 until ch.length()) {
                val c = ch.optJSONObject(j) ?: continue
                texts.add(c.optString("text", ""))
                val role = c.optString("role", "")
                roles.add(if (role in setOf("p", "d", "c", "r")) role else "")
                lites.add(c.optBoolean("lite", false))
            }
            val text = texts.joinToString("")
            val glyphSpans = if (glyphs != null) alignLineToGlyphs(ln, text, glyphs) else null
            val spans = glyphSpans ?: TextFinder.charSpans(ln, text) ?: continue
            val fromGlyph = glyphSpans != null
            val h = ln.height
            val gap = h * MIN_GAP
            // 어구마다 [어림 왼쪽, 어림 오른쪽, 맞춘 왼쪽, 맞춘 오른쪽]
            val segs = ArrayList<FloatArray>(); val segRole = ArrayList<String>(); val segLite = ArrayList<Boolean>()
            var pos = 0
            for (j in texts.indices) {
                val a = pos; val b = pos + texts[j].length
                pos = b
                if (roles[j].isEmpty()) continue
                var f = a; while (f < b && text[f].isWhitespace()) f++
                var e = b - 1; while (e >= f && text[e].isWhitespace()) e--
                if (f > e) continue
                val rawL = spans[f][0]; val rawR = spans[e][1]
                var l = if (fromGlyph) rawL else TextFinder.snapLeft(ln, rawL)
                var r = if (fromGlyph) rawR else TextFinder.snapRight(ln, rawR)
                if (r - l < h * 0.2f) { l = rawL; r = rawR }   // 맞추다 쪼그라들면 어림 자리로
                if (r <= l) continue
                segs.add(floatArrayOf(rawL, rawR, l, r)); segRole.add(roles[j]); segLite.add(lites[j])
            }
            // 이웃 띠가 겹치거나 붙으면(한 낱말 안에서 어구가 나뉠 때) 어림 경계에서 틈을 두고 나눠요
            for (k in 0 until segs.size - 1) {
                val a = segs[k]; val b = segs[k + 1]
                if (b[2] - a[3] >= gap) continue
                val mid = ((a[1] + b[0]) / 2f).coerceIn(a[2] + gap, max(a[2] + gap, b[3] - gap))
                a[3] = min(a[3], mid - gap / 2f)
                b[2] = max(b[2], mid + gap / 2f)
            }
            for (k in segs.indices) {
                val sg = segs[k]
                if (sg[3] - sg[2] < h * 0.15f) continue
                val padMax = h * 0.05f
                val leftGap = if (k > 0) sg[2] - segs[k - 1][3] else Float.MAX_VALUE
                val rightGap = if (k + 1 < segs.size) segs[k + 1][2] - sg[3] else Float.MAX_VALUE
                val padL = ((leftGap - gap) / 2f).coerceIn(0f, padMax)
                val padR = ((rightGap - gap) / 2f).coerceIn(0f, padMax)
                out.add(Piece(bandRect(lines, ln, sg[2], sg[3], padL, padR), segRole[k], segLite[k]))
            }
        }
        return out
    }

    /** 줄 위아래를 조금 넉넉히(옆 줄과 겹치지 않게). 양옆 여유는 이웃 띠와의 틈 안에서만. */
    private fun bandRect(lines: List<TextLine>, ln: TextLine, x0: Float, x1: Float, padL: Float, padR: Float): RectF {
        val h = ln.height
        var up = h; var down = h
        for (o in lines) {
            if (o === ln || o.right < x0 || o.left > x1) continue
            if (o.bottom <= ln.top) up = min(up, ln.top - o.bottom)
            if (o.top >= ln.bottom) down = min(down, o.top - ln.bottom)
        }
        val pad = h * 0.1f
        return RectF(x0 - padL, ln.top - min(pad, up / 2f), x1 + padR, ln.bottom + min(pad, down / 2f))
    }
}
