package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.annotation.TargetApi
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PDF 쪽을 그림으로 그리는 곳(안드로이드에 들어 있는 PdfRenderer).
 * 쪽 그림만 그리고 주석(필기)은 그리지 않아요. 필기는 화면에서 따로 선으로 그려요.
 *
 * 그림은 세 겹이에요:
 * - 작은 그림(thumb): 빨리 넘길 때 잠깐 보이는 것
 * - 쪽 그림(base): 화면 너비에 맞춘 크기
 * - 확대 그림(detail): 확대했을 때 보이는 부분만 화면 해상도로. 쪽 전체를 보려고 많이 줄였을 때도 그 크기로 다시 그려요.
 */
class PageRenderer(
    private val ctx: Context,
    private val uri: Uri,
    private val pages: List<PageInfo>,
    private val onUpdate: () -> Unit,
    private val onError: (String) -> Unit
) {
    class Piece(val page: Int, val rect: RectF)

    class Want(
        val visible: IntArray,
        val center: Int,
        val scale: Float,
        val idle: Boolean,
        val pieces: List<Piece>,
        val useBase: Boolean,
        val dir: Int = 0,
        val vel: Float = 0f
    )

    class Detail(val page: Int, val rect: RectF, val scale: Float, val bitmap: Bitmap)

    private sealed class Job {
        class Thumb(val page: Int) : Job()
        class Base(val page: Int) : Job()
        class Det(val piece: Piece, val scale: Float) : Job()
    }

    private val lock = Object()
    private var want: Want? = null
    @Volatile private var closed = false
    private var baseScale = 0f
    private var baseGen = 0
    private val base = LinkedHashMap<Int, Bitmap>(16, 0.75f, true)
    private val thumbs = LinkedHashMap<Int, Bitmap>(64, 0.75f, true)
    private var baseBytes = 0L
    private var thumbBytes = 0L
    private val failed = HashSet<Int>()
    private var details: List<Detail> = emptyList()

    private val baseBudget: Long
    private val thumbBudget: Long

    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var pageCount = 0
    private val thread = Thread({ loop() }, "render")

    init {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mb = am.largeMemoryClass.toLong()
        baseBudget = (mb * 1024 * 1024 * 35 / 100).coerceIn(64L shl 20, 256L shl 20)
        thumbBudget = (mb * 1024 * 1024 / 8).coerceIn(24L shl 20, 64L shl 20)
        thread.priority = Thread.NORM_PRIORITY + 1
        thread.start()
    }

    /** 화면 너비가 바뀌면 쪽 그림 크기도 바뀌어요(px/pt). */
    fun setBaseScale(s: Float) {
        synchronized(lock) {
            if (abs(s - baseScale) < 0.0001f) return
            baseScale = s
            baseGen++
            base.clear(); baseBytes = 0
            thumbs.clear(); thumbBytes = 0
            details = emptyList()
            lock.notifyAll()
        }
    }

    fun baseScale(): Float = synchronized(lock) { baseScale }

    /** 확대 그림을 남겨 둘 쪽: 보이는 쪽, 미리 그릴 부분이 있는 쪽(옆으로 넘길 때 닿을 자리), 가운데 쪽 앞뒤 */
    private fun keeps(w: Want?, p: Int): Boolean =
        w == null || w.visible.contains(p) || w.pieces.any { it.page == p } || abs(p - w.center) <= 1

    fun setWant(w: Want) {
        synchronized(lock) {
            want = w
            // 멀어진 쪽의 확대 그림은 버려요
            if (details.isNotEmpty()) {
                val keep = details.filter { d -> keeps(w, d.page) }
                if (keep.size != details.size) details = keep
            }
            lock.notifyAll()
        }
    }

    fun getBase(p: Int): Bitmap? = synchronized(lock) { base[p] }
    fun getThumb(p: Int): Bitmap? = synchronized(lock) { thumbs[p] }
    fun getDetails(): List<Detail> = synchronized(lock) { details }

    /** 화면에서 안 보일 때 그림을 비워 메모리를 돌려줘요. */
    fun trim() {
        synchronized(lock) {
            base.clear(); baseBytes = 0
            thumbs.clear(); thumbBytes = 0
            details = emptyList()
            want = null
        }
    }

    fun close() {
        closed = true
        synchronized(lock) { lock.notifyAll() }
    }

    // ───────────────────────── 그리는 스레드 ─────────────────────────

    private fun loop() {
        try {
            val p = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException()
            pfd = p
            val r = PdfRenderer(p)
            renderer = r
            pageCount = r.pageCount
        } catch (e: SecurityException) {
            onError("이 PDF는 잠겨 있어서 화면에 그릴 수 없어요.")
            cleanup(); return
        } catch (e: Throwable) {
            onError("이 PDF의 쪽을 화면에 그리지 못했어요.")
            cleanup(); return
        }
        while (!closed) {
            var job: Job? = null
            var gen = 0
            var scaleNow = 0f
            synchronized(lock) {
                while (!closed) {
                    job = pick()
                    if (job != null) break
                    try { lock.wait() } catch (e: InterruptedException) { }
                }
                gen = baseGen
                scaleNow = baseScale
            }
            val j = job ?: break
            if (closed) break
            try {
                when (j) {
                    is Job.Thumb -> {
                        val bmp = renderWhole(j.page, scaleNow / 4f)
                        synchronized(lock) {
                            if (gen == baseGen) {
                                if (bmp != null) {
                                    thumbs.put(j.page, bmp)?.let { thumbBytes -= it.allocationByteCount }
                                    thumbBytes += bmp.allocationByteCount
                                    trimThumbs()
                                } else failed.add(j.page)
                            }
                        }
                    }
                    is Job.Base -> {
                        val bmp = renderWhole(j.page, scaleNow)
                        synchronized(lock) {
                            if (gen == baseGen) {
                                if (bmp != null) {
                                    base.put(j.page, bmp)?.let { baseBytes -= it.allocationByteCount }
                                    baseBytes += bmp.allocationByteCount
                                    trimBase()
                                } else failed.add(j.page)
                            }
                        }
                    }
                    is Job.Det -> {
                        val bmp = renderPart(j.piece, j.scale)
                        synchronized(lock) {
                            if (bmp != null) {
                                val d = Detail(j.piece.page, RectF(j.piece.rect), j.scale, bmp)
                                val w = want
                                details = details.filter { it.page != d.page && keeps(w, it.page) } + d
                            } else failed.add(-1 - j.piece.page)
                        }
                    }
                }
            } catch (e: Throwable) {
                synchronized(lock) {
                    when (j) {
                        is Job.Thumb -> failed.add(j.page)
                        is Job.Base -> failed.add(j.page)
                        is Job.Det -> failed.add(-1 - j.piece.page)
                    }
                }
            }
            onUpdate()
        }
        cleanup()
    }

    private fun cleanup() {
        try { renderer?.close() } catch (e: Throwable) { }
        try { pfd?.close() } catch (e: Throwable) { }
        renderer = null
        pfd = null
    }

    private fun trimBase() {
        val w = want
        val it = base.entries.iterator()
        while (baseBytes > baseBudget && it.hasNext()) {
            val e = it.next()
            if (w != null && w.visible.contains(e.key) && base.size <= w.visible.size) break
            baseBytes -= e.value.allocationByteCount
            it.remove()
        }
    }

    private fun trimThumbs() {
        val it = thumbs.entries.iterator()
        while (thumbBytes > thumbBudget && it.hasNext()) {
            val e = it.next()
            thumbBytes -= e.value.allocationByteCount
            it.remove()
        }
    }

    private fun pageBytes(p: Int, s: Float): Long {
        val pi = pages.getOrNull(p) ?: return 0
        return (pi.w * s).toLong().coerceAtLeast(1) * (pi.h * s).toLong().coerceAtLeast(1) * 4
    }

    /** 다음에 그릴 것 고르기(잠금 안에서) */
    private fun pick(): Job? {
        val w = want ?: return null
        if (baseScale <= 0f) return null
        val n = min(pages.size, pageCount)
        fun ok(p: Int) = p in 0 until n
        // 1) 보이는 쪽인데 아무 그림도 없으면 작은 그림부터
        for (p in w.visible) {
            if (!ok(p) || p in failed) continue
            if (base[p] == null && thumbs[p] == null) return Job.Thumb(p)
        }
        // 2) 보이는 쪽의 쪽 그림
        if (w.useBase) {
            for (p in w.visible) {
                if (!ok(p) || p in failed) continue
                if (base[p] == null) return Job.Base(p)
            }
        }
        // 3) 확대했을 때 보이는 부분(쪽 전체를 보려고 많이 줄였을 때도 지금 크기로)
        if (w.idle && (w.scale > baseScale * 1.1f || w.scale < baseScale * 0.9f)) {
            for (pc in w.pieces) {
                if (!ok(pc.page) || (-1 - pc.page) in failed) continue
                val covered = details.any { d ->
                    d.page == pc.page && abs(d.scale - w.scale) <= w.scale * 0.01f &&
                        d.rect.left <= pc.rect.left + 0.5f && d.rect.top <= pc.rect.top + 0.5f &&
                        d.rect.right >= pc.rect.right - 0.5f && d.rect.bottom >= pc.rect.bottom - 0.5f
                }
                if (!covered) return Job.Det(pc, w.scale)
            }
        }
        // 4) 앞뒤 쪽 미리 그리기(방향·속도 적응형 우선순위 점수순, 보이는 쪽 그림을 밀어내지 않을 만큼만)
        val cfg = CalcCfg.current
        fun prefetchScore(p: Int): Double {
            val dist = (p - w.center).toDouble()
            val sameDir = if (w.dir != 0 && (p - w.center) * w.dir > 0) 1.0 else 0.0
            return cfg.evalPrefetchScore(dist, sameDir, w.vel.toDouble())
        }
        if (w.useBase) {
            var used = 0L
            for (p in w.visible) if (base[p] != null) used += base[p]!!.allocationByteCount
            val cands = ArrayList<Pair<Int, Double>>(8)
            for (d in -4..4) {
                if (d == 0) continue
                val p = w.center + d
                if (!ok(p) || p in failed || w.visible.contains(p)) continue
                cands.add(p to prefetchScore(p))
            }
            cands.sortByDescending { it.second }
            for ((p, _) in cands) {
                val cached = base[p]
                val need = cached?.allocationByteCount?.toLong() ?: pageBytes(p, baseScale)
                if (used + need > baseBudget) break
                used += need
                if (cached == null) return Job.Base(p)
            }
        }
        // 5) 더 먼 쪽의 작은 그림(방향·속도 적응형 우선순위 점수순)
        val thumbCands = ArrayList<Pair<Int, Double>>(12)
        for (d in -6..6) {
            if (d == 0) continue
            val p = w.center + d
            if (!ok(p) || p in failed) continue
            if (thumbs[p] == null && base[p] == null) thumbCands.add(p to prefetchScore(p))
        }
        if (thumbCands.isNotEmpty()) {
            thumbCands.sortByDescending { it.second }
            return Job.Thumb(thumbCands[0].first)
        }
        // 확대 실패 표시는 다음 요청에서 다시 해 보게 비워 둬요
        failed.removeAll { it < 0 }
        return null
    }

    private fun newBitmap(w: Int, h: Int): Bitmap? = try {
        Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
    } catch (e: OutOfMemoryError) {
        null
    }

    private fun renderWhole(p: Int, scale: Float): Bitmap? {
        val r = renderer ?: return null
        val pi = pages[p]
        var s = scale
        // 아주 길쭉한 쪽은 크기를 줄여서 그려요
        val px = pi.w * s * pi.h * s
        if (px > 24e6f) s *= kotlin.math.sqrt(24e6f / px)
        val bw = max(1, (pi.w * s).roundToInt())
        val bh = max(1, (pi.h * s).roundToInt())
        val bmp = newBitmap(bw, bh) ?: return null
        bmp.eraseColor(Color.WHITE)
        r.openPage(p).use { page ->
            val m = Matrix()
            m.setScale(bw / page.width.toFloat(), bh / page.height.toFloat())
            draw(page, bmp, m)
        }
        return bmp
    }

    private fun renderPart(pc: Piece, scale: Float): Bitmap? {
        val r = renderer ?: return null
        val pi = pages[pc.page]
        val bw = max(1, ceil(pc.rect.width() * scale).toInt())
        val bh = max(1, ceil(pc.rect.height() * scale).toInt())
        val bmp = newBitmap(bw, bh) ?: return null
        bmp.eraseColor(Color.WHITE)
        r.openPage(pc.page).use { page ->
            val m = Matrix()
            m.setScale(scale * pi.w / page.width, scale * pi.h / page.height)
            m.postTranslate(-pc.rect.left * scale, -pc.rect.top * scale)
            draw(page, bmp, m)
        }
        return bmp
    }

    private fun draw(page: PdfRenderer.Page, bmp: Bitmap, m: Matrix) = PageDraw.render(page, bmp, m)
}

/** 쪽 그림만 그려요(주석은 그리지 않음, 필기는 앱이 따로 그림). AI 형광펜이 읽을 그림도 같은 방법으로. */
object PageDraw {
    fun render(page: PdfRenderer.Page, bmp: Bitmap, m: Matrix) {
        if (Build.VERSION.SDK_INT >= 35) Api35.render(page, bmp, m)
        else page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    }

    @TargetApi(35)
    private object Api35 {
        fun render(page: PdfRenderer.Page, bmp: Bitmap, m: Matrix) {
            val params = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).setRenderFlags(0).build()
            page.render(bmp, null, m, params)
        }
    }
}
