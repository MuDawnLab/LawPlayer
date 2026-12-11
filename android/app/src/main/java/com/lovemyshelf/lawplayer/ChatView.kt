package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * AI 채팅 탭: 왼쪽 목록(새 채팅·찾기·프로젝트·채팅 전체·고정·최근·설정 · 지침), 가운데 대화, 아래 입력 칸.
 * 같은 탭 안에서 채팅·프로젝트 목록·프로젝트 화면·채팅 전체를 오가요. 탭 주소:
 *  - #chat?new=열쇠(&p=프로젝트): 새 채팅
 *  - #chat?id=채팅: 그 채팅
 *  - #chat?p=프로젝트: 프로젝트 화면
 *  - #chat?list=projects|all|archive: 프로젝트 목록·채팅 전체·보관함
 * 답은 화면과 따로 받아서(Chats), 탭을 닫거나 다른 탭을 봐도 끊기지 않고 채팅에 남아요.
 */
internal class ChatView(ctx: Context, private val nav: LawNav) : FrameLayout(ctx), LawDestroyable {
    var hash: String = "#chat"
        private set
    private var page = "chat"
    private var chat: JSONObject? = null
    private var newKey = ""
    private var projId = ""
    private var alive = true
    private var searchQ = ""
    private var projQ = ""
    private var narrowOpen = false
    private var projSideOpen = false

    private val d = { v: Float -> LawUi.dp(ctx, v) }

    private val root = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val side = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ChatUi.SIDE) }
    private val sideList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val mainBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ChatUi.PAGE) }
    private val overlay = FrameLayout(ctx)
    private val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val menuBtn = TextView(ctx)
    private val titleBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
    private val newBtn = TextView(ctx)
    private val body = FrameLayout(ctx)

    // 채팅 화면
    private val scroll = FollowScrollView(ctx).apply { isFillViewport = true }
    private val col = CenterCol(ctx, 760f, 18f)
    private val thread = ChatThread(ctx, nav)
    private val composer = ChatComposer(ctx, nav, "무엇이든 물어보세요")
    private val bottom = CenterCol(ctx, 760f, 14f)
    private val newBelow = ChatFollow.pillView(ctx)
    private val chatCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val chatFrame = FrameLayout(ctx)

    // 다른 쪽(프로젝트 목록·프로젝트·채팅 전체)
    private val pageScroll = ScrollView(ctx).apply { isFillViewport = true }
    private val pageCol = CenterCol(ctx, 1040f, 20f)

    private val onChats: (String) -> Unit = { id -> if (alive) chatsChanged(id) }
    private val onRun: (String) -> Unit = { id -> if (alive && id == chat?.optString("id")) runTick() }
    private val onBusy: () -> Unit = { if (alive) composer.setBusy(chat?.let { Chats.running(it.optString("id")) } != null) }

    init {
        setBackgroundColor(ChatUi.PAGE)
        addView(root, LayoutParams(-1, -1))
        addView(overlay, LayoutParams(-1, -1))
        overlay.visibility = View.GONE
        overlay.setBackgroundColor(Color.argb(70, 0, 0, 0))
        overlay.setOnClickListener { narrowOpen = false; placeSide() }
        root.addView(mainBox, LinearLayout.LayoutParams(0, -1, 1f))
        buildSide()
        // 위 줄
        menuBtn.apply {
            LawFonts.apply(this, 400)
            text = "☰"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(18f))
            setTextColor(LawUi.TEXT)
            gravity = Gravity.CENTER
            background = RtUi.btnBg(ctx, false)
            tooltipText = "채팅 목록"
            contentDescription = "채팅 목록"
            setOnClickListener { toggleSide() }
        }
        top.addView(menuBtn, LinearLayout.LayoutParams(d(40f), d(40f)))
        top.addView(titleBox, LinearLayout.LayoutParams(0, -2, 1f))
        newBtn.apply {
            LawFonts.apply(this, 400)
            text = "+"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(20f))
            setTextColor(LawUi.TEXT)
            gravity = Gravity.CENTER
            background = RtUi.btnBg(ctx, false)
            tooltipText = "새 채팅"
            contentDescription = "새 채팅"
            setOnClickListener { openNew("") }
        }
        top.addView(newBtn, LinearLayout.LayoutParams(d(40f), d(40f)))
        top.setPadding(d(6f), d(4f), d(6f), d(2f))
        mainBox.addView(top, LinearLayout.LayoutParams(-1, -2))
        mainBox.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        // 채팅 화면
        scroll.addView(col, LayoutParams(-1, -2))
        col.addView(thread, LinearLayout.LayoutParams(-1, -2))
        col.setPadding(col.paddingLeft, d(6f), col.paddingRight, d(24f))
        chatFrame.addView(scroll, LayoutParams(-1, -1))
        newBelow.apply {
            visibility = View.GONE
            setOnClickListener { scroll.follow.toEnd() }
        }
        chatFrame.addView(newBelow, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = d(10f) })
        chatCol.addView(chatFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        bottom.setPadding(bottom.paddingLeft, d(4f), bottom.paddingRight, d(12f))
        chatCol.addView(bottom, LinearLayout.LayoutParams(-1, -2))
        pageScroll.addView(pageCol, LayoutParams(-1, -2))
        pageCol.setPadding(pageCol.paddingLeft, d(10f), pageCol.paddingRight, d(40f))
        body.addView(chatCol, LayoutParams(-1, -1))
        body.addView(pageScroll, LayoutParams(-1, -1))
        scroll.follow.onPill = { on -> newBelow.visibility = if (on) View.VISIBLE else View.GONE }
        // 입력 칸
        composer.onSend = { q, qt, im, fs -> sendNow(q, qt, im, fs) }
        composer.onStop = { chat?.optString("id")?.let { Chats.stop(it) } }
        composer.onProject = { projectMenuFor(if (page == "chat") chat else null) }
        thread.onRetry = { nid -> chat?.let { c -> Chats.retry(c.optString("id"), nid, LawSet.cfgOf("law"), LawSet.lqWeb) } }
        thread.onRegen = { nid, _, anchor -> regenMenu(nid, anchor) }
        thread.onEdit = { nid, q -> chat?.let { c -> trySend { Chats.send(c, Chats.Ask(q, editOf = nid, cfg = LawSet.cfgOf("law"), web = LawSet.lqWeb)) } } }
        ChatDrop.wire(this) { uris -> if (page == "chat") composer.addUris(uris) }
        Chats.listeners.add(onChats)
        Chats.runListeners.add(onRun)
        Chats.busyListeners.add(onBusy)
    }

    override fun destroy() {
        alive = false
        Chats.listeners.remove(onChats)
        Chats.runListeners.remove(onRun)
        Chats.busyListeners.remove(onBusy)
    }

    // ───────── 주소 ─────────

    private fun q(h: String, k: String): String {
        val u = try { Uri.parse("np://x/?" + h.substringAfter('?', "")) } catch (_: Throwable) { null }
        return u?.getQueryParameter(k).orEmpty()
    }

    /** 탭 주소대로 열어요 */
    fun open(h0: String) {
        val h = if (h0.startsWith("#chat")) h0 else "#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36)
        val id = q(h, "id"); val p = q(h, "p"); val list = q(h, "list")
        when {
            id.isNotEmpty() -> {
                val c = Chats.load(id)
                if (c != null) { page = "chat"; chat = c; projId = c.optString("project"); newKey = "" }
                else { page = "chat"; newKey = q(h, "new").ifEmpty { id }; projId = ""; chat = null }
            }
            list in setOf("projects", "all", "archive") -> { page = list }
            p.isNotEmpty() && q(h, "new").isEmpty() -> {
                if (Chats.proj(p) != null) { page = "project"; projId = p } else { page = "projects" }
            }
            else -> {
                page = "chat"; chat = null; projId = p.takeIf { Chats.proj(it) != null }.orEmpty()
                newKey = q(h, "new").ifEmpty { java.lang.Long.toString(System.currentTimeMillis(), 36) }
            }
        }
        hash = currentHash()
        render()
        if (page == "chat") scroll.follow.toEnd()
    }

    private fun currentHash(): String = when (page) {
        "chat" -> chat?.takeIf { Chats.nodes(it).isNotEmpty() }?.let { "#chat?id=" + it.optString("id") }
            ?: ("#chat?new=" + newKey + if (projId.isNotEmpty()) "&p=$projId" else "")
        "project" -> "#chat?p=$projId"
        else -> "#chat?list=$page"
    }

    private fun go(h: String) {
        // 목록에서 고른 채팅을 다른 탭이 이미 보고 있으면 그 탭으로 가요(같은 채팅 탭이 둘 생기지 않게)
        if (h.startsWith("#chat?id=") && h != hash && (nav as? LawNavMore)?.showChatTabIfOpen(h, this) == true) { closeNarrow(); return }
        open(h)
        (nav as? LawNavMore)?.setTabHashOf(this, hash)
        (nav as? LawNavMore)?.setTabTitleOf(this, tabTitle())
    }

    private fun syncTab() {
        val h = currentHash()
        if (h != hash) { hash = h; (nav as? LawNavMore)?.setTabHashOf(this, h) }
        (nav as? LawNavMore)?.setTabTitleOf(this, tabTitle())
    }

    /** 탭에 적을 이름 */
    fun tabTitle(): String = when (page) {
        "chat" -> chat?.takeIf { Chats.nodes(it).isNotEmpty() }?.let { Chats.title(it) } ?: "새 채팅"
        "project" -> Chats.proj(projId)?.optString("name").orEmpty().ifEmpty { "프로젝트" }
        "projects" -> "프로젝트"
        "archive" -> "보관한 프로젝트"
        else -> "채팅 전체"
    }

    /** 지금 보는 채팅 번호(새 채팅이면 빈 글) */
    fun chatId(): String = chat?.takeIf { Chats.nodes(it).isNotEmpty() }?.optString("id").orEmpty()

    fun isEmptyChat(): Boolean = page == "chat" && chatId().isEmpty()

    /** 새 채팅을 열고 바로 물어요(주소 칸에 적은 질문 등) */
    fun askNow(q: String) {
        if (q.isBlank()) return
        if (!isEmptyChat()) openNew("")
        sendNow(q.trim(), null, emptyList(), emptyList())
    }

    /** [이 법리 AI에게 질문하기]: 인용 칩을 붙이고 입력 칸에 커서(보내지 않음) */
    fun quote(text: String, no: String, imgs: List<String> = emptyList()) {
        if (!isEmptyChat()) openNew("")
        composer.setQuote(text, no)
        composer.addImgs(imgs)
        post { composer.focusInput() }
    }

    fun prefill(text: String, imgs: List<String> = emptyList()) {
        if (page != "chat") openNew("")
        if (text.isNotEmpty()) composer.prefill(text)
        composer.addImgs(imgs)
        post { composer.focusInput() }
    }

    fun focusInput() { if (page == "chat") post { composer.focusInput() } }

    private fun openNew(pid: String) {
        go("#chat?new=" + java.lang.Long.toString(System.currentTimeMillis(), 36) + if (pid.isNotEmpty()) "&p=$pid" else "")
        post { composer.focusInput() }
    }

    // ───────── 보내기 ─────────

    private fun trySend(fn: () -> Unit): Boolean = try { fn(); true } catch (e: Throwable) { nav.showNotice(LawUi.friendlyError(e)); false }

    private fun sendNow(q: String, qt: JSONObject?, im: List<String>, fs: List<AiFiles.Att>) {
        // 채팅 화면에서는 보던 채팅에 이어 묻고, 프로젝트 화면에서는 늘 그 프로젝트의 새 채팅을 시작해요
        // (앞서 다른 채팅을 보다 프로젝트 화면으로 왔어도 그 채팅에 붙지 않게)
        val c = (if (page == "chat") chat else null)
            ?: Chats.fresh("chat", if (page == "chat" || page == "project") projId else "").also { chat = it }
        val id = c.optString("id")
        val ok = trySend { Chats.send(c, Chats.Ask(q, qt, im, fs, cfg = LawSet.cfgOf("law"), web = LawSet.lqWeb)) }
        if (!ok) { composer.putBack(q, qt, im, fs); return }
        chat = Chats.load(id) ?: c
        page = "chat"
        syncTab()
        render()
        scroll.follow.toEnd()
    }

    private fun regenMenu(nid: String, anchor: View) {
        val c = chat ?: return
        val items = ArrayList<Pair<String, (() -> Unit)?>>()
        val cfg = LawSet.cfgOf("law")
        items.add("같은 설정으로 다시 답하기" to { trySend { Chats.send(c, Chats.Ask("", regen = nid, cfg = cfg, web = LawSet.lqWeb)) }; Unit })
        items.add("-" to null)
        val provs = arrayListOf("claude", "codex", "gemini", "deepseek", "grok", "openrouter") + LawSet.customAis().map { it.id }
        for (p in provs) {
            if (p == cfg.ai) continue
            items.add("${LawSet.providerLabel(p)}로 다시 답하기" to { trySend { Chats.send(c, Chats.Ask("", regen = nid, cfg = LawSet.AiCfg(p, cfg.models), web = LawSet.lqWeb)) }; Unit })
        }
        ChatUi.menu(anchor, items, 240f)
    }

    // ───────── 바뀜 알림 ─────────

    private fun chatsChanged(id: String) {
        when (page) {
            "chat" -> {
                val cid = chat?.optString("id").orEmpty()
                if (cid.isNotEmpty() && (id.isEmpty() || id == cid)) {
                    val fresh = Chats.load(cid)
                    if (fresh != null) { chat = fresh; thread.update(fresh); renderTop(); syncTab() }
                    else if (Chats.nodes(chat!!).isNotEmpty()) { openNew(""); return }
                    composer.setBusy(Chats.running(cid) != null)
                    // 따라가는 중일 때만 맨 아래로 맞춰요(위로 올려 읽는 중이면 그 자리 그대로)
                    scroll.follow.catchUp()
                }
            }
            else -> renderPage()
        }
        renderSideList()
    }

    /** 답이 조금씩 올 때: 따라가는 중이면 맨 아래로, 사용자가 위로 올려 읽는 중이면 그 자리에 두고 [새 답 ↓]만 */
    private fun runTick() {
        thread.updateLive()
        scroll.follow.grew()
    }

    // ───────── 왼쪽 목록 ─────────

    private fun wide(): Boolean {
        val w = if (width > 0) width else resources.displayMetrics.widthPixels
        return w / resources.displayMetrics.density >= 900f
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w != ow) post { placeSide(); if (page == "project") renderPage() }
    }

    private fun toggleSide() {
        if (wide()) { sideHidden = !sideHidden } else narrowOpen = !narrowOpen
        placeSide()
    }

    private fun placeSide() {
        val wd = wide()
        (side.parent as? ViewGroup)?.removeView(side)
        overlay.visibility = View.GONE
        if (wd && !sideHidden) {
            root.addView(side, 0, LinearLayout.LayoutParams(d(264f), -1))
            side.elevation = 0f
        } else if (!wd && narrowOpen) {
            overlay.visibility = View.VISIBLE
            overlay.addView(side, LayoutParams(min(d(300f), (width * 0.86f).toInt().coerceAtLeast(d(240f))), -1, Gravity.START))
            side.elevation = d(8f).toFloat()
            side.isClickable = true
        }
        newBtn.visibility = if (wd && !sideHidden) View.GONE else View.VISIBLE
        renderSideList()
    }

    private fun buildSide() {
        val ctx = context
        side.setPadding(d(8f), d(8f), d(8f), d(8f))
        val topRows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        topRows.addView(ChatUi.sideRow(ctx, "+  새 채팅", 14f, 600) { closeNarrow(); openNew("") })
        topRows.addView(ChatUi.sideRow(ctx, "찾기", 14f) { closeNarrow(); searchQ = ""; go("#chat?list=all"); post { pageCol.findViewWithTag<EditText>("find")?.requestFocus() } })
        topRows.addView(ChatUi.sideRow(ctx, "프로젝트", 14f) { closeNarrow(); go("#chat?list=projects") })
        topRows.addView(ChatUi.sideRow(ctx, "채팅 전체", 14f) { closeNarrow(); searchQ = ""; go("#chat?list=all") })
        side.addView(topRows, LinearLayout.LayoutParams(-1, -2))
        side.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = d(6f); bottomMargin = d(4f) })
        val sv = ScrollView(ctx).apply { addView(sideList) }
        side.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        side.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = d(4f); bottomMargin = d(4f) })
        side.addView(ChatUi.sideRow(ctx, "설정 · 지침", 13.5f) { closeNarrow(); nav.openSettings("chatguide") }.apply { tooltipText = "AI가 답할 때 따를 지침을 고쳐요" })
        side.addView(ChatUi.sideRow(ctx, "의견 보내기", 13.5f) { closeNarrow(); nav.openSettings("feedback") })
    }

    private fun closeNarrow() { if (narrowOpen) { narrowOpen = false; placeSide() } }

    private fun renderSideList() {
        if (side.parent == null) return
        val ctx = context
        sideList.removeAllViews()
        val all = Chats.list()
        val cur = chatId()
        fun head(t: String) = sideList.addView(ChatUi.tv(ctx, t, 12f, LawUi.SUBTLE, 600).apply { setPadding(d(10f), d(10f), 0, d(4f)) })
        val pinned = all.filter { it.pinned }
        if (pinned.isNotEmpty()) { head("고정"); for (s in pinned) sideList.addView(chatRow(s, s.id == cur)) }
        head("최근")
        val rest = all.filter { !it.pinned }
        if (rest.isEmpty()) sideList.addView(ChatUi.tv(ctx, "아직 채팅이 없어요.", 13f, LawUi.SUBTLE).apply { setPadding(d(10f), d(4f), 0, d(4f)) })
        for (s in rest.take(SIDE_N)) sideList.addView(chatRow(s, s.id == cur))
        if (rest.size > SIDE_N) sideList.addView(ChatUi.sideRow(ctx, "채팅 전체 보기", 13f) { closeNarrow(); go("#chat?list=all") }.apply { setTextColor(LawUi.SUBTLE) })
    }

    private fun chatRow(s: Chats.Sum, on: Boolean): View {
        val ctx = context
        val r = ChatUi.sideRow(ctx, s.title, 13.5f, if (on) 600 else 400, on) { closeNarrow(); go("#chat?id=" + s.id) }
        if (Chats.running(s.id) != null) r.text = SpannableStringBuilder(s.title).append("  ·").also { it.setSpan(ForegroundColorSpan(LawUi.ACCENT), it.length - 1, it.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        r.setOnLongClickListener { chatMenu(it, s.id); true }
        r.setOnContextClickListener { chatMenu(it, s.id); true }
        return r
    }

    // ───────── 채팅 하나에 대한 메뉴 ─────────

    private fun chatMenu(anchor: View, id: String) {
        val c = Chats.load(id) ?: return
        val pinned = c.optBoolean("pinned")
        val pid = c.optString("project")
        val items = ArrayList<Pair<String, (() -> Unit)?>>()
        items.add("이름 바꾸기" to { ChatUi.ask(context, "채팅 이름 바꾸기", Chats.title(c), "채팅 이름") { Chats.rename(id, it) } })
        items.add((if (pinned) "고정 풀기" else "고정") to { Chats.pin(id, !pinned) })
        items.add("프로젝트에 넣기" to { ChatUi.pickProject(context, pid) { p -> Chats.setProject(id, p); nav.toast("「${Chats.proj(p)?.optString("name").orEmpty()}」 프로젝트에 넣었어요.") } })
        if (pid.isNotEmpty()) items.add("프로젝트에서 빼기" to { Chats.setProject(id, "") })
        items.add("-" to null)
        items.add("지우기" to {
            ChatUi.confirm(context, "채팅 지우기", "「${Chats.title(c)}」 채팅을 지워요. 되돌릴 수 없어요.", "지우기") { _ ->
                Chats.delete(id)
                if (id == chatId()) openNew("")
            }
        })
        ChatUi.menu(anchor, items)
    }

    /** [+] 메뉴의 '프로젝트에 넣기 ›' */
    private fun projectMenuFor(c: JSONObject?) {
        val cur = c?.optString("project").orEmpty().ifEmpty { projId }
        ChatUi.pickProject(context, cur) { p ->
            // 프로젝트 화면에서는 고른 프로젝트 화면으로 가요(입력 칸의 질문은 그 프로젝트의 새 채팅이 돼요)
            if (page == "project") { go("#chat?p=$p"); return@pickProject }
            val id = chatId()
            if (id.isNotEmpty()) Chats.setProject(id, p) else { projId = p; chat?.put("project", p) }
            nav.toast("「${Chats.proj(p)?.optString("name").orEmpty()}」 프로젝트에 넣었어요. 프로젝트 지침과 파일이 함께 가요.")
            syncTab(); renderTop()
        }
    }

    // ───────── 그리기 ─────────

    private fun render() {
        placeSide()
        renderTop()
        if (page == "chat") {
            chatCol.visibility = View.VISIBLE; pageScroll.visibility = View.GONE
            renderChat()
        } else {
            chatCol.visibility = View.GONE; pageScroll.visibility = View.VISIBLE
            renderPage()
        }
    }

    private fun renderTop() {
        val ctx = context
        titleBox.removeAllViews()
        if (page != "chat") return
        val c = chat
        val pid = (c?.optString("project")).orEmpty().ifEmpty { projId }
        val pname = if (pid.isNotEmpty()) Chats.proj(pid)?.optString("name").orEmpty() else ""
        if (pname.isNotEmpty()) titleBox.addView(ChatUi.tv(ctx, pname, 11.5f, LawUi.SUBTLE).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(d(6f), 0, d(6f), 0)
            background = RtUi.btnBg(ctx, false)
            tooltipText = "프로젝트 화면으로"
            setOnClickListener { go("#chat?p=$pid") }
        })
        val id = chatId()
        if (id.isNotEmpty()) {
            val t = ChatUi.tv(ctx, Chats.title(c!!) + "  ▾", 14.5f, LawUi.TEXT, 600).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(d(10f), d(4f), d(10f), d(4f))
                background = RtUi.btnBg(ctx, false)
                tooltipText = "이름 바꾸기 · 고정 · 프로젝트에 넣기 · 지우기"
                setOnClickListener { chatMenu(it, id) }
            }
            titleBox.addView(t)
        }
    }

    private fun renderChat() {
        val ctx = context
        val c = chat
        val empty = c == null || Chats.nodes(c).isEmpty()
        (composer.parent as? ViewGroup)?.removeView(composer)
        composer.store = if (empty) "chatnew:$newKey" else "chat:" + c!!.optString("id")
        col.removeAllViews()
        bottom.removeAllViews()
        if (empty) {
            col.gravity = Gravity.CENTER_HORIZONTAL
            col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1f))
            col.addView(ChatUi.tv(ctx, "무엇을 물어볼까요?", 24f, LawUi.TEXT, 600).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(18f) })
            if (projId.isNotEmpty()) Chats.proj(projId)?.let { p ->
                col.addView(ChatUi.tv(ctx, "「${p.optString("name")}」 프로젝트의 지침과 파일이 함께 가요.", 12.5f, LawUi.SUBTLE).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(10f) })
            }
            col.addView(composer, LinearLayout.LayoutParams(-1, -2))
            col.addView(startBelow(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(18f) })
            col.addView(View(ctx), LinearLayout.LayoutParams(-1, 0, 1.3f))
            bottom.visibility = View.GONE
            thread.bind(null)
        } else {
            col.gravity = Gravity.NO_GRAVITY
            kindNote(c!!)?.let { col.addView(it) }
            col.addView(thread, LinearLayout.LayoutParams(-1, -2))
            thread.bind(c)
            bottom.addView(composer, LinearLayout.LayoutParams(-1, -2))
            bottom.visibility = View.VISIBLE
        }
        composer.input.hint = if (empty) "무엇이든 물어보세요" else "이어서 물어보세요"
        composer.setBusy(c?.let { Chats.running(it.optString("id")) } != null)
        composer.refreshCfg()
    }

    /** 판례 옆·법리 탭에서 시작한 채팅이면 맨 위 한 줄 */
    private fun kindNote(c: JSONObject): View? {
        val ctx = context
        val x = c.optJSONObject("ctx") ?: return null
        val sb = SpannableStringBuilder()
        when (c.optString("kind")) {
            "case" -> {
                val no = x.optString("no").takeIf { it.isNotEmpty() } ?: return null
                sb.append("판례 ")
                val a = sb.length
                sb.append(no)
                sb.setSpan(RtUi.click(LawUi.ACCENT) { nav.openCase(no, "", true) }, a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append("을 보며 나눈 채팅이에요. 여기서 이어 물으면 AI가 필요할 때 판결문을 받아 봐요.")
            }
            "rule" -> {
                val t = x.optString("text").takeIf { it.isNotEmpty() } ?: return null
                sb.append("법리 탭에서 나눈 채팅이에요. ")
                val a = sb.length
                sb.append("법리 탭 열기")
                sb.setSpan(RtUi.click(LawUi.ACCENT) { nav.openRule(t, x.optString("no"), "", "", true) }, a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            else -> return null
        }
        return RtUi.text(ctx, sb, 12.5f, LawUi.SUBTLE, 400, 1.4f).apply { layoutParams = RtUi.lp(4f, 2f, ctx) }
    }

    /** 새 채팅 첫 화면 아래: [PDF 열기]와 최근 PDF */
    private fun startBelow(): View {
        val ctx = context
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val more = nav as? LawNavMore ?: return box
        val pdfBtn = RtUi.btn(ctx, "PDF 열기", false, "PDF를 골라 이 탭에서 열어요", 14f) { more.pickPdfHere(this) }.apply {
            background = RtUi.btnBg(ctx, false, LawUi.DOC_PAPER, LawUi.STRONG_LINE)
        }
        box.addView(BtnNoteRow(ctx, pdfBtn, RtUi.text(ctx, PDF_HINT, 12f, LawUi.SUBTLE, 400, 1.4f, false)), RtUi.lp(0f, 8f, ctx))
        val recent = more.recentPdfs()
        if (recent.isNotEmpty()) {
            box.addView(RtUi.h2s(ctx, "최근 PDF"))
            val n = if (morePdf) recent.size else min(recent.size, AppSet.newTabPdfN)
            for (r in recent.take(n)) box.addView(listRow(r.second, AgoText.of(r.third)) { more.openPdfHere(this, r.first) })
            if (recent.size > n) box.addView(RtUi.btn(ctx, "더 보기", false, "", 13f) { morePdf = true; renderChat() }.apply { setTextColor(LawUi.SUBTLE) })
        }
        return box
    }
    private var morePdf = false

    private fun listRow(name: String, right: String, onLong: ((View) -> Unit)? = null, onTap: () -> Unit): View {
        val ctx = context
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(10f), d(9f), d(10f), d(9f))
            background = RtUi.btnBg(ctx, false)
            isClickable = true
            setOnClickListener { onTap() }
            if (onLong != null) { setOnLongClickListener { onLong(it); true }; setOnContextClickListener { onLong(it); true } }
        }
        row.addView(ChatUi.tv(ctx, name.replace(Regex("\\s+"), " ").trim(), 14f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        if (right.isNotEmpty()) row.addView(ChatUi.tv(ctx, right, 12f, LawUi.SUBTLE).apply { maxLines = 1 }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = d(10f) })
        if (onLong != null) row.addView(ChatUi.link(ctx, "···", "이름 바꾸기 · 고정 · 지우기") { onLong(it) }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = d(4f) })
        return row
    }

    // ───────── 프로젝트 목록 · 프로젝트 화면 · 채팅 전체 ─────────

    private fun renderPage() {
        when (page) {
            "projects" -> renderProjects(false)
            "archive" -> renderProjects(true)
            "project" -> renderProject()
            "all" -> renderAll()
        }
    }

    private fun pageHead(title: String, right: View?) {
        val ctx = context
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ChatUi.tv(ctx, title, 22f, LawUi.TEXT, 700), LinearLayout.LayoutParams(0, -2, 1f))
        if (right != null) row.addView(right)
        pageCol.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(12f) })
    }

    private fun findBox(hint: String, init: String, onChange: (String) -> Unit): EditText = EditText(context).apply {
        LawFonts.apply(this, 400)
        tag = "find"
        this.hint = hint
        setText(init)
        setSingleLine(true)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
        setTextColor(LawUi.TEXT)
        setHintTextColor(LawUi.SUBTLE)
        background = LawUi.roundBg(context, LawUi.DOC_PAPER, ChatUi.BOX_LINE, 10f)
        setPadding(d(12f), d(9f), d(12f), d(9f))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { onChange(s?.toString().orEmpty()) }
        })
    }

    private fun renderAll() {
        val ctx = context
        pageCol.removeAllViews()
        pageHead("채팅 전체", LawUi.pillBtn(ctx, "+ 새 채팅", primary = true) { openNew("") })
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            list.removeAllViews()
            val got = Chats.search(searchQ)
            list.addView(ChatUi.tv(ctx, if (searchQ.isBlank()) "채팅 ${got.size}개" else "「${searchQ.trim()}」이 든 채팅 ${got.size}개", 12.5f, LawUi.SUBTLE).apply { setPadding(d(4f), d(10f), 0, d(6f)) })
            for (s in got) list.addView(listRow(s.title + projTag(s.project), ChatUi.ago(s.at), { v -> chatMenu(v, s.id) }) { go("#chat?id=" + s.id) })
        }
        pageCol.addView(findBox("채팅 찾기 (제목과 글)", searchQ) { searchQ = it; fill() }, LinearLayout.LayoutParams(-1, -2))
        pageCol.addView(list, LinearLayout.LayoutParams(-1, -2))
        fill()
    }

    private fun projTag(pid: String): String = if (pid.isEmpty()) "" else Chats.proj(pid)?.optString("name")?.let { "  · $it" }.orEmpty()

    private fun renderProjects(archived: Boolean) {
        val ctx = context
        pageCol.removeAllViews()
        if (archived) pageHead("보관한 프로젝트", LawUi.pillBtn(ctx, "프로젝트 목록") { go("#chat?list=projects") })
        else pageHead("프로젝트", LawUi.pillBtn(ctx, "+ 새 프로젝트", primary = true) { ChatUi.newProject(ctx) { p -> go("#chat?p=" + p.optString("id")) } })
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            list.removeAllViews()
            val ps = Chats.projects(archived).filter { projQ.isBlank() || it.optString("name").lowercase(Locale.ROOT).contains(projQ.trim().lowercase(Locale.ROOT)) || it.optString("desc").lowercase(Locale.ROOT).contains(projQ.trim().lowercase(Locale.ROOT)) }
            if (ps.isEmpty()) {
                list.addView(RtUi.text(ctx, when {
                    projQ.isNotBlank() -> "「${projQ.trim()}」이 든 프로젝트가 없어요."
                    archived -> "보관한 프로젝트가 없어요."
                    else -> "아직 프로젝트가 없어요.\n프로젝트를 만들면 지침과 파일을 한 번 넣어 두고, 그 안의 모든 채팅에서 함께 쓸 수 있어요."
                }, 13.5f, LawUi.SUBTLE, 400, 1.5f, false).apply { setPadding(d(4f), d(16f), 0, d(16f)) })
            }
            val wideCards = pageCol.width <= 0 || pageCol.width / resources.displayMetrics.density >= 640f
            var rowBox: LinearLayout? = null
            for ((i, p) in ps.withIndex()) {
                val card = projCard(p, archived)
                if (wideCards) {
                    if (i % 2 == 0) { rowBox = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }; list.addView(rowBox, LinearLayout.LayoutParams(-1, -2)) }
                    rowBox!!.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(d(4f), d(4f), d(4f), d(4f)) })
                } else list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, d(4f), 0, d(4f)) })
            }
            if (wideCards && ps.size % 2 == 1) rowBox?.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(d(4f), 0, d(4f), 0) })
        }
        pageCol.addView(findBox("프로젝트 찾기", projQ) { projQ = it; fill() }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(8f) })
        pageCol.addView(list, LinearLayout.LayoutParams(-1, -2))
        fill()
        if (!archived) {
            val n = Chats.projects(true).size
            if (n > 0) pageCol.addView(ChatUi.link(ctx, "보관함 ($n)", "보관한 프로젝트") { go("#chat?list=archive") }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(14f) })
        }
    }

    private fun projCard(p: JSONObject, archived: Boolean): View {
        val ctx = context
        val id = p.optString("id")
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(14f), d(12f), d(8f), d(12f))
            background = RtUi.btnBg(ctx, false, LawUi.DOC_PAPER, ChatUi.BOX_LINE)
            isClickable = true
            setOnClickListener { if (!archived) go("#chat?p=$id") }
            setOnLongClickListener { projMenu(it, p); true }
            setOnContextClickListener { projMenu(it, p); true }
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(ChatUi.tv(ctx, p.optString("name"), 15f, LawUi.TEXT, 600).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        if (p.optBoolean("pinned")) head.addView(ChatUi.tv(ctx, "고정", 11f, LawUi.SUBTLE).apply { setPadding(d(6f), d(1f), d(6f), d(1f)); background = LawUi.roundBg(ctx, LawUi.PANEL, 0, 6f) })
        if (archived) head.addView(LawUi.smallBtn(ctx, "되살리기") { Chats.editProj(id) { it.put("archived", false) } })
        head.addView(ChatUi.link(ctx, "···", "고정 · 이름 바꾸기 · 보관 · 지우기") { projMenu(it, p) })
        card.addView(head)
        val desc = p.optString("desc").trim()
        if (desc.isNotEmpty()) card.addView(ChatUi.tv(ctx, desc, 13f, LawUi.SUBTLE).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, d(4f), 0, 0) })
        val n = Chats.chatsOf(id).size
        card.addView(ChatUi.tv(ctx, "채팅 ${n}개 · ${ChatUi.ago(p.optDouble("at", 0.0))} 고침", 11.5f, LawUi.SUBTLE).apply { setPadding(0, d(6f), 0, 0) })
        return card
    }

    private fun projMenu(anchor: View, p: JSONObject) {
        val ctx = context
        val id = p.optString("id")
        val items = ArrayList<Pair<String, (() -> Unit)?>>()
        items.add((if (p.optBoolean("pinned")) "고정 풀기" else "고정") to { Chats.editProj(id) { it.put("pinned", !p.optBoolean("pinned")) }; Unit })
        items.add("이름 바꾸기" to { ChatUi.ask(ctx, "프로젝트 이름 바꾸기", p.optString("name"), "프로젝트 이름") { t -> Chats.editProj(id) { it.put("name", t) } } })
        items.add("설명 고치기" to { ChatUi.ask(ctx, "프로젝트 설명", p.optString("desc"), "무엇을 하는 프로젝트인지", multi = true, allowEmpty = true, note = "찾기 쉽게 적어 두는 글이에요. AI에게는 보내지 않아요.") { t -> Chats.editProj(id) { it.put("desc", t) } } })
        if (p.optBoolean("archived")) items.add("되살리기" to { Chats.editProj(id) { it.put("archived", false) }; Unit })
        else items.add("보관하기" to {
            Chats.editProj(id) { it.put("archived", true) }
            nav.toast("보관했어요. 프로젝트 목록 아래 '보관함'에서 되살릴 수 있어요.", 4000L)
            if (page == "project" && projId == id) go("#chat?list=projects")
        })
        items.add("-" to null)
        items.add("지우기" to { deleteProject(p) })
        ChatUi.menu(anchor, items)
    }

    private fun deleteProject(p: JSONObject) {
        val id = p.optString("id")
        val nf = Chats.files(p).size
        val nc = Chats.chatsOf(id).size
        ChatUi.confirm(context, "「${p.optString("name")}」 프로젝트 지우기",
            "프로젝트, 지침, 올린 파일 사본 ${nf}개가 지워져요. 원래 파일은 그대로예요. 이 프로젝트의 채팅 ${nc}개는 지우지 않고 일반 채팅으로 옮겨요.",
            "지우기", if (nc > 0) "채팅 ${nc}개도 함께 지우기" else "") { withChats ->
            Chats.deleteProject(id, withChats)
            if (page == "project" && projId == id) go("#chat?list=projects")
        }
    }

    private fun renderProject() {
        val ctx = context
        val p = Chats.proj(projId) ?: run { go("#chat?list=projects"); return }
        pageCol.removeAllViews()
        val wd = (if (pageCol.width > 0) pageCol.width else width) / resources.displayMetrics.density >= 720f
        val left = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        // 이름과 설명
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(ChatUi.link(ctx, "‹ 프로젝트", "프로젝트 목록") { go("#chat?list=projects") })
        left.addView(head)
        val nameRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nameRow.addView(ChatUi.tv(ctx, p.optString("name"), 24f, LawUi.TEXT, 700), LinearLayout.LayoutParams(0, -2, 1f))
        if (p.optBoolean("pinned")) nameRow.addView(ChatUi.tv(ctx, "고정", 11.5f, LawUi.SUBTLE).apply { setPadding(d(6f), d(1f), d(6f), d(1f)); background = LawUi.roundBg(ctx, LawUi.PANEL, 0, 6f) })
        nameRow.addView(ChatUi.link(ctx, "···", "고정 · 이름 바꾸기 · 보관 · 지우기") { projMenu(it, p) })
        left.addView(nameRow)
        p.optString("desc").trim().takeIf { it.isNotEmpty() }?.let { left.addView(ChatUi.tv(ctx, it, 13.5f, LawUi.SUBTLE).apply { setPadding(0, d(2f), 0, d(4f)) }) }
        // 좁으면 지침·파일을 한 줄로 접어 둬요
        val files = Chats.files(p)
        val rightBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        rightBox.addView(guideCard(p), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(10f) })
        rightBox.addView(filesCard(p), LinearLayout.LayoutParams(-1, -2))
        if (!wd) {
            val label = (if (projSideOpen) "▴ " else "▾ ") + "지침 · 파일 ${files.size}개"
            left.addView(LawUi.pillBtn(ctx, label) { projSideOpen = !projSideOpen; renderProject() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(6f) })
            if (projSideOpen) left.addView(rightBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(8f) })
        }
        // 이 프로젝트에서 새 채팅
        val pc = ChatComposer(ctx, nav, "이 프로젝트에서 새 채팅")
        pc.store = "projnew:$projId"
        pc.onSend = { q, qt, im, fs ->
            val c = Chats.fresh("chat", projId)
            if (trySend { Chats.send(c, Chats.Ask(q, qt, im, fs, cfg = LawSet.cfgOf("law"), web = LawSet.lqWeb)) }) go("#chat?id=" + c.optString("id"))
            else pc.putBack(q, qt, im, fs)
        }
        left.addView(pc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(14f); bottomMargin = d(16f) })
        // 채팅 목록
        val cs = Chats.chatsOf(projId)
        left.addView(ChatUi.tv(ctx, "채팅 ${cs.size}개", 12.5f, LawUi.SUBTLE, 600).apply { setPadding(d(4f), 0, 0, d(4f)) })
        if (cs.isEmpty()) left.addView(ChatUi.tv(ctx, "아직 채팅이 없어요. 위 칸에 물으면 이 프로젝트의 채팅이 돼요.", 13f, LawUi.SUBTLE).apply { setPadding(d(4f), d(4f), 0, 0) })
        for (s in cs) left.addView(listRow(s.title, ChatUi.ago(s.at), { v -> chatMenu(v, s.id) }) { go("#chat?id=" + s.id) })
        if (wd) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(rightBox, LinearLayout.LayoutParams(d(300f), -2).apply { leftMargin = d(20f) })
            pageCol.addView(row, LinearLayout.LayoutParams(-1, -2))
        } else pageCol.addView(left, LinearLayout.LayoutParams(-1, -2))
    }

    private fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(d(14f), d(12f), d(14f), d(12f))
        background = LawUi.roundBg(context, LawUi.DOC_PAPER, ChatUi.BOX_LINE, 12f)
    }

    private fun cardHead(c: LinearLayout, title: String, right: View?) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ChatUi.tv(context, title, 14f, LawUi.TEXT, 600), LinearLayout.LayoutParams(0, -2, 1f))
        if (right != null) row.addView(right)
        c.addView(row)
    }

    private fun guideCard(p: JSONObject): View {
        val ctx = context
        val id = p.optString("id")
        val c = card()
        cardHead(c, "프로젝트 지침", ChatUi.link(ctx, "고치기", "이 프로젝트 지침 고치기", LawUi.ACCENT) { editGuide(p) })
        val g = p.optString("guide").trim()
        c.addView(ChatUi.tv(ctx, g.ifEmpty { "아직 없어요. 이 프로젝트의 채팅에서만 따를 지침을 적을 수 있어요." }, 12.5f, LawUi.SUBTLE).apply {
            maxLines = 6; ellipsize = TextUtils.TruncateAt.END; setPadding(0, d(6f), 0, 0); setLineSpacing(0f, 1.3f)
            setOnClickListener { editGuide(p) }
        })
        c.tag = id
        return c
    }

    private fun editGuide(p: JSONObject) {
        val id = p.optString("id")
        ChatUi.ask(context, "프로젝트 지침 · ${p.optString("name")}", p.optString("guide"), "예: 답은 변호사시험 사례형 답안 순서로 써 주세요.", "저장", multi = true,
            note = "이 프로젝트의 모든 채팅에서 AI가 따를 지침이에요. 모든 채팅에 적용되는 지침 다음에 붙고, 서로 부딪히면 이 지침을 따라요.", allowEmpty = true) { t ->
            Chats.editProj(id) { it.put("guide", t) }
        }
    }

    private fun filesCard(p: JSONObject): View {
        val ctx = context
        val pid = p.optString("id")
        val c = card()
        cardHead(c, "프로젝트 파일", ChatUi.link(ctx, "+", "파일 넣기", LawUi.TEXT) { addFileMenu(it, pid) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(18f)) })
        // 채운 양
        val cfg = LawSet.cfgOf("law")
        val (prov, model) = ChatCaps.chosen(cfg)
        val C = ChatCaps.ctxTokens(prov, model)
        val chars = Chats.fileChars(p)
        val budget = ChatCaps.budgetChars(prov, model)
        val frac: Float
        val line: String
        if (C > 0) {
            // 막대가 다 차는 곳 = 통째로 보내다가 골라 보내기 시작하는 곳(B)
            val pct = chars.toDouble() / max(1L, budget) * 100.0
            frac = (pct / 100.0).toFloat()
            line = "지금 고른 AI(${LawSet.providerLabel(prov)})에 통째로 보낼 수 있는 양의 ${pctText(pct)}"
        } else {
            frac = (chars.toDouble() / max(1L, budget)).toFloat()
            line = "파일 글 ${String.format(Locale.US, "%,d", chars)}자. 지금 고른 AI가 한 번에 받는 양은 확인하지 못해서, ${String.format(Locale.US, "%,d", budget)}자가 넘으면 관련 부분만 골라 보내요."
        }
        val over = chars > budget
        c.addView(FillBar(ctx, frac.coerceIn(0f, 1f), if (over) RtUi.C_BAD else LawUi.ACCENT), LinearLayout.LayoutParams(-1, d(6f)).apply { topMargin = d(10f) })
        c.addView(ChatUi.tv(ctx, line, 12f, LawUi.TEXT).apply { setPadding(0, d(6f), 0, 0) })
        if (over) c.addView(ChatUi.tv(ctx, "파일이 많아서 질문과 관련된 부분만 골라 보내요.", 12f, RtUi.C_BAD).apply { setPadding(0, d(2f), 0, 0) })
        c.addView(ChatUi.tv(ctx, "프로젝트 파일은 이 프로젝트의 모든 질문에 함께 가요. 파일이 클수록 한 번 묻는 데 드는 사용량이 늘어요.", 11.5f, LawUi.SUBTLE).apply { setPadding(0, d(4f), 0, d(6f)); setLineSpacing(0f, 1.3f) })
        val fs = Chats.files(p)
        if (fs.isEmpty()) c.addView(ChatUi.tv(ctx, "아직 파일이 없어요. +를 눌러 PDF·그림·글 파일을 넣을 수 있어요.", 12.5f, LawUi.SUBTLE).apply { setPadding(0, d(4f), 0, 0) })
        for (f in fs) c.addView(fileRow(pid, f))
        return c
    }

    private fun pctText(pct: Double): String = when {
        pct <= 0.0 -> "0%"
        pct < 1.0 -> "1% 미만"
        else -> "${pct.roundToInt()}%"
    }

    private fun fileRow(pid: String, f: JSONObject): View {
        val ctx = context
        val fid = f.optString("fid")
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(4f), d(6f), 0, d(6f))
            background = RtUi.btnBg(ctx, false)
            isClickable = true
            setOnClickListener { openFile(f) }
            setOnLongClickListener { fileMenu(it, pid, f); true }
            setOnContextClickListener { fileMenu(it, pid, f); true }
        }
        val txt = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(ChatUi.tv(ctx, f.optString("name"), 13.5f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        val sz = f.optLong("size", 0L)
        val note: CharSequence = when (f.optString("state")) {
            "reading" -> "읽는 중…"
            "err" -> SpannableStringBuilder(f.optString("err").ifEmpty { "넣지 못했어요." }).also { it.setSpan(ForegroundColorSpan(RtUi.C_BAD), 0, it.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            else -> when (f.optString("k")) {
                "pdf" -> if (f.optBoolean("noText")) "PDF · ${f.optInt("pages")}쪽 · 글자를 읽을 수 없는 PDF예요(스캔). PDF를 직접 받는 AI에만 통째로 보내요."
                         else "PDF · ${f.optInt("pages")}쪽 · 글 ${String.format(Locale.US, "%,d", f.optLong("chars"))}자 · ${size(sz)}"
                "img" -> "그림 · ${size(sz)}"
                else -> "글 ${String.format(Locale.US, "%,d", f.optLong("chars"))}자 · ${size(sz)}"
            }
        }
        txt.addView(ChatUi.tv(ctx, note, 11.5f, LawUi.SUBTLE).apply { setLineSpacing(0f, 1.25f) })
        row.addView(txt, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ChatUi.link(ctx, "···", "이름 바꾸기 · 빼기") { fileMenu(it, pid, f) })
        return row
    }

    private fun size(b: Long): String = when {
        b >= 1024L * 1024L -> String.format(Locale.US, "%.1fMB", b / 1048576.0)
        b >= 1024L -> "${b / 1024L}KB"
        else -> "${b}B"
    }

    private fun fileMenu(anchor: View, pid: String, f: JSONObject) {
        val fid = f.optString("fid")
        ChatUi.menu(anchor, listOf(
            "이름 바꾸기" to { ChatUi.ask(context, "파일 이름 바꾸기", f.optString("name"), "파일 이름") { Chats.renameFile(pid, fid, it) } },
            "-" to null,
            "프로젝트에서 빼기" to { Chats.removeFile(pid, fid) }))
    }

    private fun openFile(f: JSONObject) {
        if (f.optString("state") != "ok") return
        when (f.optString("k")) {
            "img" -> LqImg.showBig(context, f.optString("file"), null)
            "pdf" -> (nav as? LawNavMore)?.openPdfCopy(f.optString("name"), AiFiles.fileOf(f.optString("file")))
            else -> {
                val t = try { AiFiles.fileOf(f.optString("txt").ifEmpty { f.optString("file") }).readText(Charsets.UTF_8) } catch (_: Throwable) { "" }
                showText(f.optString("name"), t)
            }
        }
    }

    private fun showText(title: String, t: String) {
        val ctx = context
        val dlg = android.app.Dialog(ctx)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(18f), d(14f), d(18f), d(12f))
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, 0, 14f)
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(ChatUi.tv(ctx, title, 15f, LawUi.TEXT, 700).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(LawUi.smallBtn(ctx, "닫기") { dlg.dismiss() })
        box.addView(head)
        val sv = ScrollView(ctx)
        sv.addView(RtUi.text(ctx, if (t.length > 200_000) t.take(200_000) + "\n…" else t, 13.5f, LawUi.TEXT, 400, 1.5f))
        box.addView(sv, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.7f).toInt()).apply { topMargin = d(8f) })
        dlg.setContentView(box)
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setLayout(min(d(760f), (resources.displayMetrics.widthPixels * 0.94f).toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
        dlg.show()
    }

    /** 프로젝트 파일 [+]: 파일 올리기 · 열린 PDF 넣기 · 글 붙여 넣기 */
    private fun addFileMenu(anchor: View, pid: String) {
        val more = nav as? LawNavMore
        ChatUi.menu(anchor, listOf(
            "파일 올리기" to { more?.pickDocs { imgs, fs -> addToProject(pid, imgs, fs) } ?: Unit },
            "열린 PDF 넣기" to (if (more?.hasOpenPdf() == true) ({ more.pickOpenPdf(anchor) { fs -> addToProject(pid, emptyList(), fs) } }) else null),
            "글 붙여 넣기" to { pasteText(pid) }), 220f)
    }

    private fun addToProject(pid: String, imgs: List<String>, fs: List<AiFiles.Att>) {
        for ((i, dataUrl) in imgs.withIndex()) {
            val raw = try { LqImg.bytesOf(dataUrl) } catch (_: Throwable) { null } ?: continue
            val png = dataUrl.startsWith("data:image/png")
            Chats.addFile(pid, "그림 ${i + 1}." + (if (png) "png" else "jpg"), null, raw, if (png) "image/png" else "image/jpeg")
        }
        for (a in fs) Chats.addFile(pid, a.name, a)
        if (imgs.isNotEmpty() || fs.isNotEmpty()) nav.toast("파일을 넣었어요. 글을 한 번 읽어 두는 동안 '읽는 중…'으로 보여요.")
    }

    private fun pasteText(pid: String) {
        val ctx = context
        val dlg = android.app.Dialog(ctx)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(18f), d(16f), d(18f), d(14f))
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, 0, 14f)
        }
        box.addView(ChatUi.tv(ctx, "글 붙여 넣기", 16f, LawUi.TEXT, 700))
        fun ed(hint: String, multi: Boolean) = EditText(ctx).apply {
            LawFonts.apply(this, 400)
            this.hint = hint
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(14f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, ChatUi.BOX_LINE, 8f)
            setPadding(d(10f), d(8f), d(10f), d(8f))
            if (multi) { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 8; maxLines = 16; gravity = Gravity.TOP or Gravity.START } else setSingleLine(true)
        }
        val name = ed("이름 (예: 강의 메모)", false)
        val text = ed("넣을 글", true)
        box.addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(12f) })
        box.addView(text, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(8f) })
        val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        btns.addView(LawUi.smallBtn(ctx, "취소") { dlg.dismiss() })
        btns.addView(LawUi.smallBtn(ctx, "넣기", true) {
            val t = text.text.toString()
            if (t.isBlank()) { text.error = "글을 붙여 넣어 주세요"; return@smallBtn }
            val nm = name.text.toString().trim().ifEmpty { "붙여 넣은 글" }
            try {
                val a = AiFiles.attach("$nm.txt", t.toByteArray(Charsets.UTF_8), "text/plain")
                Chats.addFile(pid, nm, a)
                dlg.dismiss()
            } catch (e: Throwable) { nav.showNotice(LawUi.friendlyError(e)) }
        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = d(8f) })
        box.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(12f) })
        dlg.setContentView(box)
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setLayout(min(d(620f), (resources.displayMetrics.widthPixels * 0.94f).toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
        dlg.show()
        name.requestFocus()
    }

    /** 채운 양 막대 */
    private class FillBar(ctx: Context, val frac: Float, val color: Int) : View(ctx) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val r = height / 2f
            p.color = LawUi.RAISED
            c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
            if (frac > 0f) {
                p.color = color
                c.drawRoundRect(0f, 0f, max(height.toFloat(), width * frac), height.toFloat(), r, r, p)
            }
        }
    }

    // 테스트에서 보는 것
    internal fun composerForTest(): ChatComposer = composer
    internal fun threadForTest(): ChatThread = thread
    internal fun pageForTest(): String = page
    internal fun scrollForTest(): FollowScrollView = scroll
    internal fun newBelowForTest(): TextView = newBelow

    companion object {
        /** 넓은 화면에서 사용자가 목록을 접었는지(앱을 켜 둔 동안) */
        @JvmStatic var sideHidden = false
        private const val SIDE_N = 40
        const val PDF_HINT = "PDF를 고르면 이 탭에서 열려요. 보면서 바로 필기할 수 있어요."
    }
}

/**
 * 판례 오른쪽 판과 법리 탭에 붙는 채팅: 그 판례(또는 법리)를 보며 나눈 채팅을 이어 가요.
 * kind "case"는 판결문을 자료로, "rule"은 법리 탭의 법리와 AI 설명을 자료로 함께 보내요.
 * scrollOwn이 거짓이면 대화 글은 바깥 화면이 스크롤해요(법리 탭). 그때 따라가기는 바깥이 [onSent]·[onTick]으로 맞춰요.
 */
internal class ChatPane(ctx: Context, private val nav: LawNav, val kind: String, private val scrollOwn: Boolean) : LinearLayout(ctx) {
    /** 보낼 때 함께 줄 자료(판결문·법리 설명). 매번 새로 만들어요. */
    var material: () -> String = { "" }
    private var ctxObj = JSONObject()
    private var chat: JSONObject? = null
    private var alive = true
    private val d = { v: Float -> LawUi.dp(ctx, v) }
    private val head = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val thread = ChatThread(ctx, nav).apply { sizeSp = 14.5f }
    val composer = ChatComposer(ctx, nav, if (kind == "case") "이 판례에 대해 물어보세요" else "이 법리에 대해 더 물어보세요", if (kind == "case") "ask" else "law")
    private val scroll: FollowScrollView? = if (scrollOwn) FollowScrollView(ctx).apply { isFillViewport = true } else null
    private val newBelow = ChatFollow.pillView(ctx).apply { visibility = View.GONE }
    private val onChats: (String) -> Unit = { id -> if (alive && (id.isEmpty() || id == chat?.optString("id"))) reload() }
    private val onRun: (String) -> Unit = { id -> if (alive && id == chat?.optString("id")) { thread.updateLive(); scroll?.follow?.grew(); onTick?.invoke() } }
    private val onBusy: () -> Unit = { if (alive) composer.setBusy(chat?.let { Chats.running(it.optString("id")) } != null) }
    /** 화면이 달라지면(답이 오면) 바깥이 스크롤을 맞추게 */
    var onChanged: (() -> Unit)? = null
    /** 질문을 보냈을 때(바깥이 스크롤하는 법리 탭이 따라가기를 켜요) */
    var onSent: (() -> Unit)? = null
    /** 답이 조금씩 올 때(바깥이 스크롤하는 법리 탭) */
    var onTick: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        addView(head, LayoutParams(-1, -2))
        if (scroll != null) {
            val inner = LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(d(4f), 0, d(4f), d(10f)) }
            inner.addView(thread, LayoutParams(-1, -2))
            scroll.addView(inner)
            val frame = FrameLayout(ctx)
            frame.addView(scroll, FrameLayout.LayoutParams(-1, -1))
            frame.addView(newBelow, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = d(8f) })
            newBelow.setOnClickListener { scroll.follow.toEnd() }
            scroll.follow.onPill = { on -> newBelow.visibility = if (on) View.VISIBLE else View.GONE }
            addView(frame, LayoutParams(-1, 0, 1f))
        } else addView(thread, LayoutParams(-1, -2))
        addView(composer, LayoutParams(-1, -2).apply { topMargin = d(6f) })
        composer.onSend = { q, qt, im, fs -> send(q, qt, im, fs) }
        composer.onStop = { chat?.optString("id")?.let { Chats.stop(it) } }
        composer.onProject = { addToProject() }
        thread.onRetry = { nid -> chat?.let { Chats.retry(it.optString("id"), nid, cfg(), composer.web(), safeMaterial()) } }
        thread.onEdit = { nid, q -> chat?.let { c -> trySend { Chats.send(c, Chats.Ask(q, editOf = nid, material = safeMaterial(), cfg = cfg(), web = composer.web())) } } }
        thread.onRegen = { nid, _, _ -> chat?.let { c -> trySend { Chats.send(c, Chats.Ask("", regen = nid, material = safeMaterial(), cfg = cfg(), web = composer.web())) } } }
        ChatDrop.wire(this) { composer.addUris(it) }
        Chats.listeners.add(onChats); Chats.runListeners.add(onRun); Chats.busyListeners.add(onBusy)
    }

    fun destroy() {
        alive = false
        Chats.listeners.remove(onChats); Chats.runListeners.remove(onRun); Chats.busyListeners.remove(onBusy)
    }

    private fun cfg(): LawSet.AiCfg = LawSet.cfgOf(composer.px)
    private fun safeMaterial(): String = try { material() } catch (_: Throwable) { "" }
    private fun trySend(fn: () -> Unit): Boolean = try { fn(); true } catch (e: Throwable) { nav.showNotice(LawUi.friendlyError(e)); false }

    /**
     * 이 판례(no) 또는 이 법리(key)의 채팅을 붙여요. 가장 최근 채팅이 있으면 그것을, 없으면 새 채팅.
     * ctx에는 no(판례), key·text·no(법리)를 넣어요.
     */
    fun bindTo(ctx: JSONObject) {
        ctxObj = ctx
        val s = Chats.latestFor(kind, ctx.optString("no"), ctx.optString("key"))
        chat = s?.let { Chats.load(it.id) }
        composer.store = "pane:$kind:" + (if (kind == "case") ctx.optString("no") else ctx.optString("key"))
        render()
    }

    fun openChat(id: String) { chat = Chats.load(id); render() }

    fun newChat() { chat = null; render(); composer.focusInput() }

    fun chatId(): String = chat?.optString("id").orEmpty()

    private fun reload() {
        val id = chat?.optString("id") ?: return
        chat = Chats.load(id) ?: return
        thread.update(chat)
        renderHead()
        composer.setBusy(Chats.running(id) != null)
        onChanged?.invoke()
        // 따라가는 중일 때만 맨 아래로 맞춰요(위로 올려 읽는 중이면 그 자리 그대로)
        scroll?.follow?.catchUp()
    }

    private fun send(q: String, qt: JSONObject?, im: List<String>, fs: List<AiFiles.Att>) {
        val c = chat ?: Chats.fresh(kind, "", JSONObject(ctxObj.toString())).also { chat = it }
        val ok = trySend { Chats.send(c, Chats.Ask(q, qt, im, fs, material = safeMaterial(), cfg = cfg(), web = composer.web())) }
        if (!ok) { composer.putBack(q, qt, im, fs); return }
        chat = Chats.load(c.optString("id")) ?: c
        render()
        onSent?.invoke()
    }

    /** 질문을 바로 보내요(판례 화면 주소 칸에서 번호와 함께 적은 질문 등) */
    fun askNow(q: String) { if (q.isNotBlank()) send(q.trim(), null, emptyList(), emptyList()) }

    private fun addToProject() {
        val c = chat
        ChatUi.pickProject(context, c?.optString("project").orEmpty()) { p ->
            val id = chatId()
            if (id.isNotEmpty() && Chats.nodes(c!!).isNotEmpty()) Chats.setProject(id, p)
            else { val f = Chats.fresh(kind, p, JSONObject(ctxObj.toString())); chat = f }
            nav.toast("「${Chats.proj(p)?.optString("name").orEmpty()}」 프로젝트에 넣었어요. 프로젝트 지침과 파일이 함께 가요.")
            renderHead()
        }
    }

    private fun render() {
        renderHead()
        thread.bind(chat?.takeIf { Chats.nodes(it).isNotEmpty() })
        composer.setBusy(chat?.let { Chats.running(it.optString("id")) } != null)
        composer.refreshCfg()
        onChanged?.invoke()
        // 채팅을 열거나 바꾸면 맨 아래(마지막 답)부터 보여요
        scroll?.follow?.toEnd()
    }

    private fun renderHead() {
        val ctx = context
        head.removeAllViews()
        val c = chat?.takeIf { Chats.nodes(it).isNotEmpty() }
        val title = if (c != null) Chats.title(c) else "새 채팅"
        val pid = chat?.optString("project").orEmpty()
        val tv = ChatUi.tv(ctx, "$title  ▾", 13.5f, LawUi.TEXT, 600).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(d(6f), d(4f), d(6f), d(4f))
            background = RtUi.btnBg(ctx, false)
            tooltipText = "새 채팅 · 지난 채팅 · 프로젝트에 넣기"
            setOnClickListener { menu(it) }
        }
        head.addView(tv, LayoutParams(0, -2, 1f))
        if (pid.isNotEmpty()) head.addView(ChatUi.tv(ctx, Chats.proj(pid)?.optString("name").orEmpty(), 11.5f, LawUi.SUBTLE).apply { maxLines = 1; setPadding(d(6f), 0, d(6f), 0) })
        if (c != null) head.addView(ChatUi.link(ctx, "크게 보기", "이 채팅을 AI 채팅 탭에서 열어요") { (nav as? LawNavMore)?.openChatTab("#chat?id=" + c.optString("id")) })
    }

    private fun menu(anchor: View) {
        val items = ArrayList<Pair<String, (() -> Unit)?>>()
        items.add("+ 새 채팅" to { newChat() })
        val mine = Chats.list().filter { it.kind == kind && (if (kind == "rule") it.key == ctxObj.optString("key") else it.no == ctxObj.optString("no")) }
        if (mine.isNotEmpty()) {
            items.add("-" to null)
            for (s in mine.take(12)) items.add(((if (s.id == chatId()) "✓ " else "") + s.title + "  · " + ChatUi.ago(s.at)) to { openChat(s.id) })
        }
        val c = chat?.takeIf { Chats.nodes(it).isNotEmpty() }
        if (c != null) {
            items.add("-" to null)
            items.add("프로젝트에 넣기" to { addToProject() })
            if (c.optString("project").isNotEmpty()) items.add("프로젝트에서 빼기" to { Chats.setProject(c.optString("id"), "") })
            items.add("이름 바꾸기" to { ChatUi.ask(context, "채팅 이름 바꾸기", Chats.title(c), "채팅 이름") { Chats.rename(c.optString("id"), it) } })
            items.add("지우기" to {
                ChatUi.confirm(context, "채팅 지우기", "「${Chats.title(c)}」 채팅을 지워요. 되돌릴 수 없어요.", "지우기") { _ -> Chats.delete(c.optString("id")); chat = null; render() }
            })
        }
        ChatUi.menu(anchor, items, 300f)
    }

    // 테스트에서 보는 것
    internal fun threadForTest(): ChatThread = thread
    internal fun scrollForTest(): FollowScrollView? = scroll
    internal fun newBelowForTest(): TextView = newBelow
}
