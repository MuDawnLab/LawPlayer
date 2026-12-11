package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 열린 PDF 하나(탭 하나).
 * - 화면 쪽 모델(model)은 화면 스레드에서만 만져요.
 * - PdfStore는 문서 스레드(doc)에서만 만져요.
 * 바꾸기(Op)는 화면 모델에 바로 적용하고, 같은 것을 문서 스레드에 보내 PDF에 적용해요.
 */
class DocSession(private val ctx: Context, val uri: Uri, private val listener: Listener) {

    interface Listener {
        fun onOpened(s: DocSession)
        fun onOpenFailed(s: DocSession, msg: String)
        fun onPageChanged(s: DocSession, page: Int)
        fun onStatus(s: DocSession, msg: String)
        fun onRenderUpdate(s: DocSession)
        fun onUndoChanged(s: DocSession)
    }

    private val ui = Handler(Looper.getMainLooper())
    private val ids = AtomicInteger(1)
    private val docThread = HandlerThread("doc").apply { start() }
    private val doc = Handler(docThread.looper)
    private var store: PdfStore? = null

    var name: String = uri.lastPathSegment?.substringAfterLast('/') ?: "PDF"
        private set
    var pages: List<PageInfo> = emptyList()
        private set
    var opened = false
        private set
    internal fun setPagesForTest(list: List<PageInfo>) { pages = list; opened = true }
    var closed = false
        private set
    var readOnlyReason: String? = null
        private set
    var renderer: PageRenderer? = null
        private set
    private var warnedReadOnly = false
    /** AI 형광펜·판례 미리 준비(쪽 구조를 읽은 PDF만) */
    var aiMarker: AiMarker? = null
        private set
    var prep: PrepSender? = null
        private set
    /** 판례 번호 자리(쪽 구조를 읽은 PDF만) */
    var cases: CaseFinder? = null
        private set
    /** PDF 원본 목차(TOC) 캐시 */
    @Volatile var outline: List<OutlineItem>? = null
        private set
    /** 화면에서 손가락으로 고른 띠(AI 띠를 고쳐 그릴 때 건드리지 않게) */
    var bandSelId = -1

    /** 쪽마다 주석(null = 아직 안 읽음) */
    var model: Array<ArrayList<Annot>?> = emptyArray()
        private set
    private val requested = HashSet<Int>()
    private val byId = HashMap<Int, Annot>()
    private class Gone(val a: Annot, val index: Int)
    private val removed = HashMap<Int, Gone>()
    private val pageVersion = HashMap<Int, Int>()

    private val undoStack = ArrayDeque<UndoEntry>()
    private val redoStack = ArrayDeque<UndoEntry>()

    // 화면 위치(탭을 바꾸거나 다시 열 때)
    var savedPage = 0
    var savedFrac = 0f
    var savedZoom = 1f
    var savedX = 0f

    private val saveRun = Runnable { store?.saveNow() }

    fun open() {
        doc.post {
            val st = PdfStore(ctx, uri, ids) { msg -> ui.post { if (!closed) listener.onStatus(this, msg) } }
            try {
                val list = st.open()
                store = st
                val nm = st.displayName
                val ro = st.readOnlyReason
                ui.post {
                    if (closed) return@post
                    name = nm
                    readOnlyReason = ro
                    setPages(list)
                    val pr = PrepSender(ctx, this)
                    prep = pr
                    cases = CaseFinder(ctx, this) { if (!closed) listener.onRenderUpdate(this) }
                    aiMarker = AiMarker(ctx, this).also { it.prep = pr }
                    opened = true
                    listener.onOpened(this)
                    // PDF 원본 목차(TOC) 백그라운드 미리 추출
                    loadOutline {}
                }
            } catch (e: Throwable) {
                try { st.close() } catch (x: Throwable) { }
                // 구조를 읽지 못해도 쪽은 보여 줘요(필기 저장은 안 됨)
                val sizes = sizesFromRenderer()
                ui.post {
                    if (closed) return@post
                    if (sizes == null) {
                        listener.onOpenFailed(this, "이 PDF를 열지 못했어요. 파일이 깨졌거나 PDF가 아닐 수 있어요.")
                    } else {
                        // 쪽은 보이는데 구조만 못 읽은 때예요. 파일이 큰 것은 이제 까닭이 아니에요(쓸 객체만 읽어요).
                        readOnlyReason = "이 PDF는 구조를 읽지 못해서 필기를 저장할 수 없어요. 써도 탭을 닫으면 사라져요."
                        setPages(sizes)
                        opened = true
                        listener.onOpened(this)
                    }
                }
            }
        }
    }

    private fun sizesFromRenderer(): List<PageInfo>? = try {
        ctx.contentResolver.openFileDescriptor(uri, "r")?.use { p ->
            android.graphics.pdf.PdfRenderer(p).use { r ->
                (0 until r.pageCount).map { i ->
                    r.openPage(i).use { pg ->
                        PageInfo(i, pg.width.toFloat(), pg.height.toFloat(), kotlin.math.min(pg.width, pg.height) / 595f)
                    }
                }
            }
        }
    } catch (e: Throwable) {
        null
    }

    private fun setPages(list: List<PageInfo>) {
        pages = list
        model = arrayOfNulls(list.size)
        renderer = PageRenderer(ctx, uri, list,
            onUpdate = { ui.post { if (!closed) listener.onRenderUpdate(this) } },
            onError = { msg -> ui.post { if (!closed) listener.onStatus(this, msg) } })
    }

    // ───────────────────────── 주석 읽기 ─────────────────────────

    /** 화면에 보이는(또는 곧 보일) 쪽의 주석을 읽어 와요. */
    fun requestPage(p: Int) {
        if (p < 0 || p >= pages.size || model[p] != null || !requested.add(p)) return
        doc.post {
            val list = try { store?.loadAnnots(p) } catch (e: Throwable) { null }
            ui.post { receive(p, list ?: emptyList()) }
        }
    }

    private fun receive(p: Int, list: List<Annot>) {
        if (closed || p >= model.size) return
        val cur = model[p]
        val merged = ArrayList<Annot>(list.size + (cur?.size ?: 0))
        merged.addAll(list)
        if (cur != null) merged.addAll(cur)
        model[p] = merged
        for (a in list) byId[a.id] = a
        bump(p)
        aiMarker?.noteLoaded(p, merged.any { it.isAi })
        listener.onRenderUpdate(this)
    }

    fun annots(p: Int): List<Annot>? = model.getOrNull(p)

    fun find(id: Int): Annot? = byId[id]

    /** 쪽 주석이 바뀐 횟수(화면이 다시 그릴지 판단) */
    fun version(p: Int): Int = pageVersion[p] ?: 0
    private fun bump(p: Int) { pageVersion[p] = (pageVersion[p] ?: 0) + 1 }
    fun touch(p: Int) = bump(p)

    fun newId(): Int = ids.getAndIncrement()

    // ───────────────────────── 그림 ─────────────────────────

    fun requestStampBitmap(a: Annot, maxDim: Int) {
        if (a.bitmapRequested) return
        a.bitmapRequested = true
        val local = a.localImage
        doc.post {
            val bmp: Bitmap? = try {
                if (local != null) ImageImport.decodeSampled(local, maxDim) else store?.decodeStamp(a.id, maxDim)
            } catch (e: Throwable) { null }
            if (bmp != null) ui.post {
                a.bitmap = bmp
                bump(a.page)
                listener.onRenderUpdate(this)
            }
        }
    }

    /** 크게 보기용 그림 */
    fun loadLargeImage(a: Annot, maxDim: Int, done: (Bitmap?) -> Unit) {
        val local = a.localImage
        doc.post {
            val bmp: Bitmap? = try {
                if (local != null) ImageImport.decodeSampled(local, maxDim) else store?.decodeStamp(a.id, maxDim)
            } catch (e: Throwable) { null }
            ui.post { done(bmp) }
        }
    }

    fun importImage(src: Uri, done: (EncodedImage?, Bitmap?) -> Unit) {
        doc.post {
            var img: EncodedImage? = null
            var bmp: Bitmap? = null
            try {
                img = ImageImport.load(ctx, src)
                if (img != null) bmp = ImageImport.decodeSampled(img, 1024)
            } catch (e: Throwable) { img = null }
            ui.post { done(img, bmp) }
        }
    }

    // ───────────────────────── 바꾸기·되돌리기 ─────────────────────────

    /** 새 주석을 화면 모델에 넣어요(PDF에는 commit에서 보냄). */
    fun addLocal(a: Annot) {
        val list = model[a.page] ?: ArrayList<Annot>().also { model[a.page] = it }
        list.add(a)
        byId[a.id] = a
        bump(a.page)
    }

    /** 화면 모델에만 바꾸기 적용 */
    fun applyUi(op: Op) {
        when (op) {
            is OpAdd -> addLocal(op.a)
            is OpRemove -> {
                val a = byId[op.id] ?: return
                val list = model[a.page] ?: return
                val idx = list.indexOf(a)
                if (idx < 0) return
                list.removeAt(idx)
                byId.remove(op.id)
                removed[op.id] = Gone(a, idx)
                bump(a.page)
            }
            is OpRestore -> {
                val g = removed.remove(op.id) ?: return
                val list = model[g.a.page] ?: ArrayList<Annot>().also { model[g.a.page] = it }
                list.add(g.index.coerceIn(0, list.size), g.a)
                byId[op.id] = g.a
                bump(g.a.page)
            }
            is OpColor -> {
                val a = byId[op.id] ?: return
                a.color = op.color
                // 다른 앱 모양을 그대로 그리던 글상자는 색을 바꾸면 앱이 새로 그려요(PDF도 새로 씀)
                if (a.kind == Kind.FREETEXT) a.clearApLayout()
                bump(a.page)
            }
            is OpBox -> {
                val a = byId[op.id] ?: return
                val b = op.box
                a.text = b.text; a.rect.set(b.rect); a.color = b.color; a.fontSize = b.fontSize
                a.font = b.font; a.weight = b.weight; a.fill = b.fill; a.hasFill = b.hasFill
                a.width = b.width; a.borderColor = b.borderColor; a.borderKeep = b.borderKeep
                a.opacity = b.opacity; a.hAlign = b.hAlign; a.vAlign = b.vAlign; a.autoW = b.autoW
                a.clearApLayout()
                bump(a.page)
            }
            is OpNote -> {
                val a = byId[op.id] ?: return
                a.color = op.color; a.opacity = op.opacity; a.noteName = op.name
                bump(a.page)
            }
            is OpPaths -> {
                val a = byId[op.id] ?: return
                a.paths = Array(op.paths.size) { op.paths[it].copyOf() }
                a.rebuild(); bump(a.page)
            }
            is OpMove -> { val a = byId[op.id] ?: return; a.translate(op.dx, op.dy); bump(a.page) }
            is OpRect -> { val a = byId[op.id] ?: return; a.rect.set(op.rect); a.clearApLayout(); bump(a.page) }
            is OpText -> {
                val a = byId[op.id] ?: return
                a.text = op.text
                a.clearApLayout()
                op.rect?.let { a.rect.set(it) }
                bump(a.page)
            }
            is OpQuads -> {
                val a = byId[op.id] ?: return
                a.quads = Array(op.quads.size) { op.quads[it].copyOf() }
                a.rebuild(); bump(a.page)
            }
            is OpAuthor -> { val a = byId[op.id] ?: return; a.author = op.author; bump(a.page) }
        }
    }

    /** AI 형광펜이 칠한 것: 되돌리기 목록에 넣지 않아요(사용자가 쓰던 것을 되돌릴 때 섞이지 않게). */
    fun addAi(list: List<Annot>) {
        if (closed || list.isEmpty()) return
        for (a in list) addLocal(a)
        send(list.map { OpAdd(it) })
        listener.onRenderUpdate(this)
    }

    /**
     * 쪽 p의 AI 형광펜을 모두 지워요. undoable이면 되돌리기 목록에 넣어요([이 쪽 AI 형광펜 지우기]).
     * 다시 칠하기 전에 지울 때는 넣지 않아요(새로 칠한 것과 겹치지 않게).
     */
    fun removeAi(p: Int, undoable: Boolean): Int {
        val list = model.getOrNull(p) ?: return 0
        val ids = list.filter { it.isAi }.map { it.id }
        if (ids.isEmpty()) return 0
        for (id in ids) applyUi(OpRemove(id))
        val ops = ids.map { OpRemove(it) }
        if (undoable) commit(UndoEntry(ids.reversed().map { OpRestore(it) }, ops)) else send(ops)
        listener.onRenderUpdate(this)
        return ids.size
    }

    /**
     * 예전에 한 덩어리로 칠한 AI 띠를 어구마다 끊은 띠로 바꿔요(AI에게 새로 묻지 않고 서버에 둔 답으로).
     * AI가 칠한 것처럼 되돌리기 목록에 넣지 않아요.
     */
    fun replaceAi(removeIds: List<Int>, add: List<Annot>) {
        if (closed || (removeIds.isEmpty() && add.isEmpty())) return
        val ops = ArrayList<Op>()
        for (id in removeIds) {
            applyUi(OpRemove(id))
            removed.remove(id)   // 되돌리기로 옛 띠가 다시 살아나 겹치지 않게
            ops.add(OpRemove(id))
        }
        for (a in add) { addLocal(a); ops.add(OpAdd(a)) }
        send(ops)
        listener.onRenderUpdate(this)
    }

    /** 되돌리기·다시 하기 목록에 이 주석을 바꾸는 것이 있는지 */
    fun inUndo(id: Int): Boolean {
        fun hit(op: Op): Boolean = when (op) {
            is OpAdd -> op.a.id == id
            is OpRemove -> op.id == id
            is OpRestore -> op.id == id
            is OpColor -> op.id == id
            is OpPaths -> op.id == id
            is OpMove -> op.id == id
            is OpRect -> op.id == id
            is OpText -> op.id == id
            is OpQuads -> op.id == id
            is OpAuthor -> op.id == id
            is OpBox -> op.id == id
            is OpNote -> op.id == id
        }
        return undoStack.any { e -> e.undo.any(::hit) || e.redo.any(::hit) } ||
            redoStack.any { e -> e.undo.any(::hit) || e.redo.any(::hit) }
    }

    /** 문서 스레드에서 PdfStore로 일을 하고, 결과를 화면 스레드로(실패·닫힘은 null). */
    fun <T> onDoc(work: (PdfStore) -> T, done: (T?) -> Unit) {
        doc.post {
            val st = store
            val r: T? = if (st == null) null else try { work(st) } catch (e: Throwable) { null }
            ui.post { if (!closed) done(r) }
        }
    }

    // ───────────────────────── 찾기 ─────────────────────────

    /** 찾기용 본문 글(처음 찾을 때 만들어요) */
    var search: SearchIndex? = null
        private set
    private var indexing = false

    /** 사용자가 쪽을 넘기거나 쓰는 동안은 이 시각(uptime)까지 본문 글 뽑기를 쉬어요 */
    @Volatile private var indexQuietUntil = 0L

    /** 화면을 만지거나 움직일 때마다 불러요. 그동안 문서 일꾼이 주석 읽기·저장을 먼저 하게 뽑기를 잠깐 멈춰요 */
    fun userActive() {
        indexQuietUntil = SystemClock.uptimeMillis() + INDEX_PAUSE_MS
    }

    /**
     * 본문 글을 뒤에서 쪽마다 읽어요. 한 쪽 읽고 화면 스레드에 알린 뒤 다음 쪽을 문서 스레드 맨 뒤에 넣어서,
     * 그 사이 주석 읽기·저장 같은 다른 일이 먼저 돌아요(넘겨 보기가 멈추지 않게). 읽은 글은 캐시 파일에 남겨요.
     */
    fun startIndex(onProgress: () -> Unit) {
        if (closed || pages.isEmpty()) return
        val idx = search ?: SearchIndex(pages.size, SearchIndex.cacheFile(ctx, uri)).also { search = it }
        if (indexing) return
        indexing = true
        var loadedCache = false
        lateinit var step: (Int) -> Unit
        step = { p ->
            doc.post {
                if (!loadedCache) { idx.loadCache(); loadedCache = true }
                val st = store
                if (st != null && p < idx.pageCount) {
                    if (idx.body[p] == null) {
                        val t = try { st.textLayer(p, false).text } catch (e: Throwable) { "" }
                        idx.body[p] = NormText(t)
                        if ((p + 1) % 16 == 0) idx.saveCache()
                    }
                    idx.peeked[p] = try { st.peekTexts(p) } catch (e: Throwable) { null }
                }
                idx.done = p + 1
                val last = p + 1 >= idx.pageCount
                if (last) { idx.saveCache(); idx.finished = true }
                ui.post {
                    if (closed) return@post
                    onProgress()
                    if (last) { indexing = false; return@post }
                    // 넘기거나 쓰는 중이면 손을 뗀 뒤 이어서 뽑아요
                    lateinit var go: () -> Unit
                    go = {
                        if (!closed) {
                            val wait = indexQuietUntil - SystemClock.uptimeMillis()
                            if (wait > 0) ui.postDelayed(go, wait) else step(p + 1)
                        }
                    }
                    go()
                }
            }
        }
        step(0)
    }

    /** 찾기에 쓸 글상자·메모 글: 화면에 올린 쪽은 지금 모델, 아니면 PDF에서 읽어 둔 것 */
    fun annotTexts(): Array<List<AnnotText>?> {
        val idx = search
        return Array(pages.size) { p ->
            val m = model.getOrNull(p)
            if (m != null) m.filter { (it.kind == Kind.FREETEXT || it.kind == Kind.NOTE) && it.text.isNotBlank() }
                .map { AnnotText(it.kind, it.id, it.text, RectF(it.rect)) }
            else idx?.peeked?.getOrNull(p)
        }
    }

    /** PDF 원본 목차(TOC) 백그라운드 추출 및 캐시 */
    fun loadOutline(done: (List<OutlineItem>) -> Unit) {
        outline?.let { done(it); return }
        onDoc({ st -> st.extractOutline() }) { list ->
            val res = list ?: emptyList()
            outline = res
            done(res)
        }
    }

    /** 서랍(형광펜·메모 탭)용으로 주석이 존재하는 모든 쪽을 백그라운드에서 불러와요 */
    fun loadAllAnnotatedPages(done: () -> Unit) {
        doc.post {
            val st = store
            if (st == null) { ui.post { if (!closed) done() }; return@post }
            val loadedPairs = ArrayList<Pair<Int, List<Annot>>>()
            try {
                for (p in st.pagesWithAnnots()) {
                    val list = try { st.loadAnnots(p) } catch (_: Throwable) { null }
                    if (list != null) loadedPairs.add(p to list)
                }
            } catch (_: Throwable) {}
            ui.post {
                if (closed) return@post
                for ((p, list) in loadedPairs) receive(p, list)
                done()
            }
        }
    }

    // ───────────────────────── 글자 층의 글자 네모(형광펜 맞추기) ─────────────────────────

    /**
     * 쪽마다 글자 네모를 한 번 읽어 기억해 둬요(최근 24쪽). 보이는 쪽이 멈췄을 때 뒤에서(문서 스레드) 읽어서
     * 쪽을 넘길 때 느려지지 않아요. 다 읽기 전에 그으면 형광펜은 쪽 그림으로 맞춰요. 화면 스레드에서만 써요.
     */
    private val glyphs = object : LinkedHashMap<Int, PageGlyphs>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PageGlyphs>?) = size > 24
    }
    private val glyphWant = HashSet<Int>()

    /** 읽어 둔 글자 네모(아직이면 null, 글자 층이 없는 쪽은 비어 있음) */
    fun glyphsOf(p: Int): PageGlyphs? = glyphs[p]

    /** 아직 안 읽은 쪽이면 뒤에서 읽어요 */
    fun wantGlyphs(p: Int) {
        if (closed || p !in pages.indices || glyphs.containsKey(p) || !glyphWant.add(p)) return
        onDoc({ st -> PageGlyphs.from(st.textLayer(p)) }) { g ->
            glyphWant.remove(p)
            glyphs[p] = g ?: PageGlyphs.EMPTY
        }
    }

    /** 다른 일하는 스레드에서 문서 스레드 일을 기다려요(화면 스레드에서는 부르지 않음). */
    fun <T> docSync(work: (PdfStore) -> T, timeoutMs: Long): T? {
        if (closed) return null
        val latch = CountDownLatch(1)
        var out: T? = null
        doc.post {
            try { store?.let { out = work(it) } } catch (e: Throwable) { } finally { latch.countDown() }
        }
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) out else null
    }

    /** 이미 화면 모델에 적용한 바꾸기를 되돌리기 목록에 넣고 PDF에 보내요. */
    fun commit(entry: UndoEntry, toStore: List<Op> = entry.redo) {
        undoStack.addLast(entry)
        while (undoStack.size > 300) undoStack.removeFirst()
        redoStack.clear()
        send(toStore)
        listener.onUndoChanged(this)
    }

    fun canUndo() = undoStack.isNotEmpty()
    fun canRedo() = redoStack.isNotEmpty()

    fun undo() {
        val e = undoStack.removeLastOrNull() ?: return
        for (op in e.undo) applyUi(op)
        send(e.undo)
        redoStack.addLast(e)
        listener.onUndoChanged(this)
        listener.onRenderUpdate(this)
    }

    fun redo() {
        val e = redoStack.removeLastOrNull() ?: return
        for (op in e.redo) applyUi(op)
        send(e.redo)
        undoStack.addLast(e)
        listener.onUndoChanged(this)
        listener.onRenderUpdate(this)
    }

    private fun send(ops: List<Op>) {
        if (ops.isEmpty()) return
        val ro = readOnlyReason
        if (ro != null && !warnedReadOnly) {
            warnedReadOnly = true
            // ro가 이미 "필기를 저장할 수 없어요"를 말해요(앞에 같은 말을 또 붙이지 않음)
            listener.onStatus(this, ro)
        }
        val copies = ops.map { op ->
            when (op) {
                is OpAdd -> OpAdd(op.a.copy())
                is OpRect -> OpRect(op.id, RectF(op.rect))
                is OpText -> OpText(op.id, op.text, op.rect?.let { RectF(it) })
                is OpPaths -> OpPaths(op.id, Array(op.paths.size) { op.paths[it].copyOf() })
                is OpQuads -> OpQuads(op.id, Array(op.quads.size) { op.quads[it].copyOf() })
                is OpBox -> OpBox(op.id, op.box.copy())
                else -> op
            }
        }
        doc.post {
            val st = store ?: return@post
            for (op in copies) {
                try {
                    if (op is OpAdd) {
                        // 화면이 그 쪽 주석을 아직 못 받았으면 먼저 읽어서 넘겨요
                        val loaded = st.ensureLoaded(op.a.page)
                        if (loaded != null) {
                            val p = op.a.page
                            ui.post { if (!closed) receive(p, loaded) }
                        }
                    }
                    st.apply(op)
                } catch (e: Throwable) {
                    ui.post { if (!closed) listener.onStatus(this, "필기를 PDF에 넣다가 문제가 생겼어요. 이 필기는 저장되지 않을 수 있어요.") }
                }
            }
            doc.removeCallbacks(saveRun)
            doc.postDelayed(saveRun, 1500)
        }
    }

    // ───────────────────────── 저장·닫기 ─────────────────────────

    /**
     * 고른 글상자를 쪽에 새기고 바로 저장해요. 되돌리기 기록은 비워요(새긴 것은 되돌릴 수 없어요).
     * 쪽 그림을 새로 그리려면 끝난 뒤 탭을 다시 열어야 해서 done(true)에서 그렇게 해요.
     */
    fun flatten(ids: List<Int>, done: (Boolean) -> Unit) {
        if (closed) return
        doc.post {
            var ok = false
            try {
                doc.removeCallbacks(saveRun)
                val st = store
                ok = st != null && st.flatten(ids) && st.saveNow()
            } catch (e: Throwable) { ok = false }
            ui.post {
                if (closed) return@post
                if (ok) {
                    undoStack.clear(); redoStack.clear()
                    listener.onUndoChanged(this)
                }
                done(ok)
            }
        }
    }

    /** 기다리던 저장을 바로 해요(앱이 뒤로 갈 때). 앱 전환 전에 디스크 저장이 끝날 때까지 짧게 기다려요. */
    fun flush(waitMs: Long = 2500L) {
        if (closed || !docThread.isAlive) return
        val latch = CountDownLatch(1)
        val posted = doc.post {
            try {
                doc.removeCallbacks(saveRun)
                store?.saveNow()
            } catch (e: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        if (posted && waitMs > 0L) {
            try { latch.await(waitMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
        }
    }

    /** 다른 앱이 파일을 바꿨는지 보고, 바꿨으면 알려 줘요.
     * 다른 앱이 옛 복사본으로 덮어쓴 것 같으면 자동으로 새로고침하지 않고 지금 화면의 필기를 보호해요. */
    fun checkOutside(onChanged: () -> Unit) {
        doc.post {
            val st = store ?: return@post
            val state = try { st.outsideState() } catch (e: Throwable) { PdfStore.OutsideChange.NONE }
            when (state) {
                PdfStore.OutsideChange.NONE -> return@post
                PdfStore.OutsideChange.PROTECT -> {
                    ui.post {
                        if (!closed) listener.onStatus(this, "다른 앱이 이전 파일로 덮어쓴 것 같아 지금 화면의 필기를 지켜 두었어요.")
                    }
                }
                PdfStore.OutsideChange.RELOAD -> {
                    if (!st.hasChanges()) ui.post { if (!closed) onChanged() }
                    else ui.post { if (!closed) listener.onStatus(this, "다른 앱이 이 파일을 바꿨어요. 여기서 쓴 필기와 섞이지 않게, 탭을 닫았다가 다시 열어 주세요.") }
                }
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        aiMarker?.close()
        cases?.close()
        prep?.close()
        renderer?.close()
        doc.post {
            doc.removeCallbacks(saveRun)
            try { store?.saveNow() } catch (e: Throwable) { }
            try { store?.close() } catch (e: Throwable) { }
            store = null
            docThread.quitSafely()
        }
    }

    fun notifyPage(p: Int) {
        listener.onPageChanged(this, p)
        prep?.onPage(p)
        aiMarker?.onPage(p)
    }
}

/** 넘기기·쓰기가 멈춘 뒤 본문 글 뽑기를 다시 시작하기까지(ms) */
private const val INDEX_PAUSE_MS = 1000L
