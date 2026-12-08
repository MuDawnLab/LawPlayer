package com.lovemyshelf.noteplayer

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale

/** AI 사용량이 다 찼어요(판례보기.pyw AILimit와 같아요). manage: ChatGPT 사용량 관리로 보내야 하는 때 */
class AILimit(val prov: String, msg: String, val manage: Boolean = false) : Exception(msg)

/** AI 답 모양이 깨졌어요(JSON을 못 읽음) */
class AIShape(msg: String) : Exception(msg)

/** 태블릿에서 바로 묻기가 두 번 다 끊겼어요: 튕김 기록에 남기는 까닭 */
class AiDrop(detail: String, cause: Throwable) : IOException(detail, cause)

/** 묻기에 붙이는 그림: 이름('그림 1'), 종류(image/png 등), 내용 */
class AiImg(val label: String, val mime: String, val data: ByteArray)

/**
 * 태블릿에서 AI를 직접 불러요. 판례보기.pyw의 ai_call과 같은 일을 해요.
 * - ChatGPT로 로그인(기본): 코덱스 자리를 사용자의 ChatGPT 요금제로 물어요(OpenAI Responses API, 로그인 토큰).
 * 클로드를 고른 묻기는 "클로드는 PC를 거치거나 API 키가 있어야 해요"를 붙여 코덱스로 물어요.
 * 요금제 사용량이 다 차면 다른 결제 길로 넘기지 않아요(OpenAI 문서: 다른 결제로 몰래 넘기지 않음).
 * - API 키: 클로드는 Anthropic Messages API, 코덱스 자리는 OpenAI Responses API로 물어요(쓴 만큼 요금).
 * 고른 AI의 키가 없거나 사용량이 다 차면 다른 키가 있을 때 그쪽으로 물어요(pyw ai_call의 넘어가기와 같아요).
 * 키·토큰은 Keys에서 꺼내 요청 머리에만 실어요. 기록(로그)·주소에 넣지 않아요.
 */
object AiCall {
    const val AI_WAIT_MS = 1800_000L   // pyw AI_WAIT(30분)과 같아요
    const val AI_WAIT_MSG = "AI가 30분 안에 답하지 않았어요. 다시 눌러 주세요."
    val LABEL = mapOf("claude" to "클로드", "codex" to "코덱스", "gemini" to "제미나이", "deepseek" to "딥시크",
        "grok" to "Grok (xAI)", "openrouter" to "OpenRouter")
    /** API 키 전용 AI 제공자: 사용량 소진 시 다른 AI로 자동 전환하지 않음(서버 KEY_PROVS와 동일) */
    val KEY_PROVS = setOf("gemini", "deepseek", "grok", "openrouter")
    val CUSTOM_ID_RE = Regex("custom_[a-z0-9_]{1,32}")
    fun isKeyProv(prov: String?): Boolean = prov != null && (prov in KEY_PROVS || CUSTOM_ID_RE.matches(prov))
    val EFF_KO = mapOf("none" to "생각 안 함", "minimal" to "아주 낮음", "low" to "낮음", "medium" to "보통", "high" to "높음", "xhigh" to "엑스트라 하이", "max" to "최대")
    const val USAGE_URL = "https://chatgpt.com/settings/usage"

    /** ChatGPT 요금제 사용량이 다 찼을 때 화면에 알려요(MainActivity가 [사용량 관리]를 보여요) */
    @Volatile var onLimit: ((String) -> Unit)? = null

    /** 두 번 해 봐도 연결이 끊겨 실패했을 때 노란 줄에 실제 오류 글을 보여요(MainActivity가 달아요) */
    @Volatile var onFail: ((String) -> Unit)? = null

    private fun chatgpt() = AppSet.tabletAi == "chatgpt"
    private fun keyOf(prov: String) = if (prov == "claude") Keys.CLAUDE else Keys.OPENAI

    /** '자동'일 때 고를 AI: ChatGPT 길이면 코덱스, 키 길이면 클로드 키가 있으면 클로드 */
    fun autoProvider(): String = if (chatgpt()) "codex" else if (Keys.has(Keys.CLAUDE) || !Keys.has(Keys.OPENAI)) "claude" else "codex"

    /**
     * AI를 부르는 곳은 여기 하나예요. 답 글과 {provider, model, sec, switchNote?}를 돌려줘요.
     * bg: 뒤에서 하는 묻기(AI 형광펜 등). ChatGPT 길에서는 사용자가 ⋮ 설정에서 허락했을 때만 물어요(ChatGPT 로그인 약관).
     */
    fun call(prov0: String?, models: JSONObject?, system: String, prompt: String, web: Boolean = false,
             images: List<AiImg> = emptyList(), bg: Boolean = false): Pair<String, JSONObject> {
        if (isKeyProv(prov0)) return go(prov0!!, models, system, prompt, web, images, false)   // 제미나이·딥시크·Grok·OpenRouter·직접 추가 AI는 고른 그대로
        var prov = if (prov0 == "claude" || prov0 == "codex") prov0 else autoProvider()
        if (chatgpt()) {
            var note = ""
            if (prov == "claude") { note = "클로드는 PC를 거치거나 API 키가 있어야 해요. 그래서 코덱스(ChatGPT)로 물었어요."; prov = "codex" }
            if (bg && !AppSet.gptBg) throw IllegalStateException("ChatGPT 요금제로 뒤에서 묻는 것(AI 읽기·형광펜)은 허락이 있어야 해요. 노트앱 ⋮ 설정의 '뒤에서 묻기 허락'을 켜 주세요.")
            val r = go("codex", models, system, prompt, web, images, true)
            if (note.isNotEmpty()) r.second.put("switchNote", note)
            return r
        }
        var note = ""
        val other = if (prov == "claude") "codex" else "claude"
        if (!Keys.has(keyOf(prov))) {
            if (!Keys.has(keyOf(other))) throw IllegalStateException("API 키가 없어요. 노트앱 ⋮ 설정에서 클로드나 OpenAI API 키를 넣어 주세요.")
            note = "${LABEL[prov]} API 키가 없어서 ${LABEL[other]}로 물었어요."
            prov = other
        }
        return try {
            val r = go(prov, models, system, prompt, web, images, false)
            if (note.isNotEmpty()) r.second.put("switchNote", note)
            r
        } catch (e: AILimit) {
            val o2 = if (e.prov == "claude") "codex" else "claude"
            if (!Keys.has(keyOf(o2)) || note.isNotEmpty()) throw e
            val r = try { go(o2, models, system, prompt, web, images, false) } catch (e2: AILimit) {
                throw AILimit(e.prov, "클로드와 코덱스(OpenAI) 사용량이 모두 다 찼어요. 다시 차는 때를 기다려 주세요.")
            }
            r.second.put("switchNote", "${LABEL[e.prov]} 사용량이 다 차서 ${LABEL[o2]}로 물었어요.")
            r
        }
    }

    private fun go(prov: String, models: JSONObject?, system: String, prompt: String, web: Boolean,
                   images: List<AiImg>, gpt: Boolean): Pair<String, JSONObject> {
        val mo = models?.optJSONObject(prov) ?: JSONObject()
        val t0 = System.currentTimeMillis()
        val info = JSONObject().put("provider", prov)
        val text: String
        if (isKeyProv(prov)) {
            val used = arrayOf("")
            text = when (prov) {
                "gemini" -> gemini(mo.optString("model", ""), mo.optString("effort", ""), system, prompt, web, images, used)
                "deepseek" -> deepseek(mo.optString("model", ""), mo.optString("effort", ""), system, prompt, web,
                    if (mo.has("vision") && !mo.optBoolean("vision", false)) emptyList() else images, used)
                else -> openaiCompat(prov, mo, system, prompt, web, images, used)
            }
            info.put("model", used[0])
        } else if (prov == "claude") {
            val model = claudeModel(mo.optString("model", ""))
            val effort = mo.optString("effort", "").takeIf { it in Panrye.EFFORTS && it.isNotEmpty() } ?: ""
            text = claude(model, effort, system, prompt, web, images)
            info.put("model", model + " · " + effort.ifEmpty { "기본" })
        } else {
            val cm = Panrye.codexModels()
            var model = mo.optString("model", "").ifEmpty { cm.optString("default", "") }
            if (model.isEmpty()) throw IllegalStateException(if (gpt) "ChatGPT 계정의 모델 목록을 아직 받지 못했어요. 잠시 뒤 다시 눌러 주세요." else "코덱스(OpenAI) 모델을 판례보기 AI 설정에서 골라 주세요.")
            if (!SAFE.matches(model)) model = cm.optString("default", "")
            val effort = mo.optString("effort", "").ifEmpty { cm.optString("defaultEffort", "") }.takeIf { SAFE.matches(it) } ?: ""
            val used = arrayOf("")
            text = openai(model, effort, system, prompt, web, images, gpt, used)
            info.put("model", model + " · " + effort.ifEmpty { "기본" })
            if (used[0].isNotEmpty()) info.put("switchNote", used[0])
        }
        info.put("sec", Math.round((System.currentTimeMillis() - t0) / 1000.0))
        return Pair(text, info)
    }

    private val SAFE = Regex("[A-Za-z0-9._\\-]{1,60}")

    /** Claude 허용 모델(Opus 5.5, Fable 5.2)로 정규화하고 레거시 별칭을 매핑합니다. */
    fun claudeModel(m: String): String {
        val x = mapOf("opus" to "claude-opus-5-5", "fable" to "claude-fable-5-2")[m.trim()] ?: m.trim()
        return if (x == "claude-opus-5-5" || x == "claude-fable-5-2") x else Panrye.CLAUDE_DEFAULT
    }

    // ───────── 공통: HTTP와 서버가 보내는 이벤트 줄(SSE) ─────────

    private class HttpFail(val code: Int, val body: String, val retryAfter: Long) : IOException("HTTP $code")

    /** 앱이 스스로 만든 오류 글. 인터넷이 끊긴 것(다시 해 볼 것)과 가려요. */
    private class Said(msg: String) : IOException(msg)

    /**
     * 한 번 묻기의 자취: 끊겼을 때 튕김 기록에 남겨요. 키·토큰·묻는 글은 넣지 않아요.
     * who: "코덱스(ChatGPT)", "코덱스(OpenAI)", "클로드"
     */
    private class Trace(val who: String) {
        var t0 = System.currentTimeMillis()
        var got = 0L       // 이번 시도에서 받은 이벤트 줄 글자 수
        var text = 0L      // 그중 답 글자 수
        var front0 = AppFront.on
        var fgs0 = AiService.on()
        var net0 = NetNow.id()
        var drops = 0
        val lines = ArrayList<String>()

        fun restart() {
            t0 = System.currentTimeMillis(); got = 0; text = 0
            front0 = AppFront.on; fgs0 = AiService.on(); net0 = NetNow.id()
        }

        fun line(e: Throwable): String {
            val sec = (System.currentTimeMillis() - t0) / 1000.0
            val net1 = NetNow.id()
            fun fr(b: Boolean) = if (b) "앞" else "뒤"
            return String.format(Locale.US, "%d번째: %.1f초 만에", lines.size + 1, sec) +
                ", 받은 글자 $got(답 글자 $text)" +
                ", 노트앱 ${fr(front0)}→${fr(AppFront.on)}" +
                ", AI 알림(전경 서비스) ${if (fgs0) "켜짐" else "꺼짐"}→${if (AiService.on()) "켜짐" else "꺼짐"}" +
                ", 화면 ${if (AppFront.screenOn()) "켜짐" else "꺼짐"}" +
                ", 인터넷 길 ${if (net0 == net1) "그대로" else "바뀜"}(${NetNow.kind()})" +
                ", 오류 ${e.javaClass.name}: ${e.message ?: ""}"
        }
    }

    /**
     * 연결이 끊기거나 인터넷 오류로 실패했어요. 처음 한 번은 2초 쉬고 조용히 처음부터 다시 해요(그냥 돌아와요).
     * 재시도 실패 시 원인을 로컬 크래시 기록에 남기고 실제 오류 메시지를 반환합니다.
     */
    private fun linkLost(tr: Trace, e: Throwable) {
        tr.lines.add(tr.line(e))
        if (tr.drops++ == 0) {
            try { Thread.sleep(2000) } catch (x: InterruptedException) { Thread.currentThread().interrupt(); throw Said("멈췄어요.") }
            tr.restart()
            return
        }
        val real = (e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName).take(200)
        val head = if (e is java.net.UnknownHostException) "인터넷에 닿지 못해 ${tr.who}에게 묻지 못했어요" else "${tr.who}와 연결이 끊겨 답을 받지 못했어요"
        val msg = "$head(두 번 해 봄): $real. 다시 눌러 주세요."
        Crash.noted(Guard.AI, AiDrop("태블릿에서 바로 묻기(${tr.who})가 두 번 다 끊겼어요.\n" + tr.lines.joinToString("\n"), e))   // 로컬 크래시 기록에만 저장(외부 자동 전송 없음)
        try { onFail?.invoke(msg) } catch (x: Throwable) { }
        throw Said(msg)
    }

    private fun open(url: String, headers: Map<String, String>, body: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 20000
        c.readTimeout = 600000   // 오래 생각하는 동안에도 서버가 중간중간 소식을 보내요
        c.doOutput = true
        for ((k, v) in headers) c.setRequestProperty(k, v)
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "text/event-stream")
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = c.responseCode
        if (code !in 200..299) {
            val txt = try { (c.errorStream ?: c.inputStream)?.use { String(readAll(it, 1_000_000), Charsets.UTF_8) } ?: "" } catch (e: Exception) { "" }
            val ra = c.getHeaderField("retry-after")?.trim()?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: 0L
            c.disconnect()
            throw HttpFail(code, txt, ra)
        }
        return c
    }

    /** 이벤트 줄을 하나씩 읽어 (event, data JSON)으로 넘겨요. 받은 글자 수는 tr에 세요(끊겼을 때 기록). */
    private fun sse(c: HttpURLConnection, deadline: Long, tr: Trace, fn: (String, JSONObject) -> Unit) {
        BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { rd ->
            var ev = ""
            val data = StringBuilder()
            while (true) {
                if (System.currentTimeMillis() > deadline) throw Said(AI_WAIT_MSG)
                val line = rd.readLine() ?: break
                tr.got += line.length + 1
                if (line.isEmpty()) {
                    if (data.isNotEmpty()) {
                        val d = try { JSONObject(data.toString()) } catch (e: Exception) { null }
                        if (d != null) fn(ev.ifEmpty { d.optString("type") }, d)
                    }
                    ev = ""; data.setLength(0)
                    continue
                }
                if (line.startsWith(":")) continue
                if (line.startsWith("event:")) ev = line.substring(6).trim()
                else if (line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.substring(5).trimStart()) }
            }
            if (data.isNotEmpty()) {
                val d = try { JSONObject(data.toString()) } catch (e: Exception) { null }
                if (d != null) fn(ev.ifEmpty { d.optString("type") }, d)
            }
        }
    }

    private fun backoff(n: Int, ra: Long) {
        val ms = if (ra > 0) ra.coerceAtMost(60000) else longArrayOf(2000, 5000, 15000)[n.coerceAtMost(2)]
        try { Thread.sleep(ms) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw Said("멈췄어요.") }
    }

    private fun errMsg(body: String): Pair<String, String> {
        // (code·type, message): Anthropic {"error":{"type","message"}}, OpenAI {"error":{"code","message","param"}}, 그 밖 {"detail"}
        return try {
            val o = JSONObject(body)
            val e = o.optJSONObject("error")
            if (e != null) Pair(e.optString("code").ifEmpty { e.optString("type") }, e.optString("message"))
            else Pair("", o.optString("detail", body.take(300)))
        } catch (e: Exception) { Pair("", body.take(300)) }
    }

    // ───────── 클로드: Anthropic Messages API(스트리밍) ─────────

    private const val ANTHROPIC = "https://api.anthropic.com/v1/messages"

    private fun claude(model: String, effort: String, system: String, prompt: String, web: Boolean, images: List<AiImg>): String {
        val key = Keys.get(Keys.CLAUDE)
        if (key.isEmpty()) throw IllegalStateException("클로드 API 키가 없어요. 노트앱 ⋮ 설정에서 넣어 주세요.")
        val content = JSONArray()
        for (im in images) {
            content.put(JSONObject().put("type", "text").put("text", im.label))
            content.put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64")
                .put("media_type", im.mime).put("data", Base64.encodeToString(im.data, Base64.NO_WRAP))))
        }
        content.put(JSONObject().put("type", "text").put("text", prompt))
        val user = JSONObject().put("role", "user").put("content", content)
        val done = JSONArray()   // 지금까지 받은 답 블록(pause_turn 뒤 이어 받을 때 다시 보내요)
        val deadline = System.currentTimeMillis() + AI_WAIT_MS
        val headers = mapOf("x-api-key" to key, "anthropic-version" to "2026-10-21")
        val tr = Trace("클로드")
        while (true) {
            val body = JSONObject().put("model", model).put("max_tokens", 64000).put("stream", true)
            if (system.isNotEmpty()) body.put("system", system)
            if (effort.isNotEmpty()) body.put("output_config", JSONObject().put("effort", effort))
            if (web) body.put("tools", JSONArray()
                .put(JSONObject().put("type", "web_search_20260209").put("name", "web_search"))
                .put(JSONObject().put("type", "web_fetch_20260209").put("name", "web_fetch")))
            val msgs = JSONArray().put(user)
            if (done.length() > 0) msgs.put(JSONObject().put("role", "assistant").put("content", done))
            body.put("messages", msgs)
            val before = done.length()
            val stop = claudeOnce(headers, body.toString(), deadline, done, tr)
            when (stop) {
                "pause_turn" -> { if (done.length() == before) throw IOException("클로드가 답을 이어 가지 못했어요. 다시 눌러 주세요."); continue }
                "refusal" -> throw IllegalStateException("${if (model.contains("fable")) "Fable 5.2" else "클로드"}가 이 묻기에 답하지 않았어요. 모델을 바꿔 다시 물어 주세요.")
                else -> {
                    val sb = StringBuilder()
                    for (i in 0 until done.length()) { val b = done.optJSONObject(i) ?: continue; if (b.optString("type") == "text") sb.append(b.optString("text")) }
                    if (sb.isBlank()) throw IOException("클로드가 빈 답을 줬어요. 다시 눌러 주세요.")
                    return sb.toString()
                }
            }
        }
    }

    /**
     * 한 번 물어 받은 블록을 done 뒤에 붙이고 stop_reason을 돌려줘요. 연결 전 실패는 SDK처럼 두 번까지 다시 해요.
     * 도중에 끊기면 한 번 조용히 이 요청을 처음부터 다시 해요(linkLost).
     */
    private fun claudeOnce(headers: Map<String, String>, body: String, deadline: Long, done: JSONArray, tr: Trace): String {
        var n = 0
        while (true) {
            val blocks = HashMap<Int, JSONObject>()
            val partial = HashMap<Int, StringBuilder>()
            var stop = ""
            var streamErr: Pair<String, String>? = null
            try {
                val c = open(ANTHROPIC, headers, body)
                try {
                    sse(c, deadline, tr) { ev, d ->
                        when (ev) {
                            "content_block_start" -> {
                                val i = d.optInt("index")
                                val b = JSONObject(d.optJSONObject("content_block")?.toString() ?: "{}")
                                blocks[i] = b
                                if (b.optString("type") in setOf("tool_use", "server_tool_use")) partial[i] = StringBuilder()
                            }
                            "content_block_delta" -> {
                                val i = d.optInt("index")
                                val b = blocks[i] ?: return@sse
                                val dl = d.optJSONObject("delta") ?: return@sse
                                when (dl.optString("type")) {
                                    "text_delta" -> { val t = dl.optString("text"); tr.text += t.length; b.put("text", b.optString("text") + t) }
                                    "thinking_delta" -> b.put("thinking", b.optString("thinking") + dl.optString("thinking"))
                                    "signature_delta" -> b.put("signature", dl.optString("signature"))
                                    "input_json_delta" -> partial[i]?.append(dl.optString("partial_json"))
                                    "citations_delta" -> {
                                        val arr = b.optJSONArray("citations") ?: JSONArray().also { b.put("citations", it) }
                                        dl.opt("citation")?.let { arr.put(it) }
                                    }
                                }
                            }
                            "content_block_stop" -> {
                                val i = d.optInt("index")
                                val p = partial[i]
                                if (p != null && p.isNotEmpty()) blocks[i]?.put("input", try { JSONObject(p.toString()) } catch (e: Exception) { JSONObject() })
                            }
                            "message_delta" -> d.optJSONObject("delta")?.optString("stop_reason")?.takeIf { it.isNotEmpty() && it != "null" }?.let { stop = it }
                            "error" -> { val e = d.optJSONObject("error"); streamErr = Pair(e?.optString("type") ?: "", e?.optString("message") ?: "") }
                        }
                    }
                } finally { c.disconnect() }
                val se = streamErr
                if (se != null) {
                    if (se.first == "overloaded_error" && n < 2 && done.length() == 0 && blocks.isEmpty()) { backoff(n++, 0); continue }
                    throw claudeErr(529.takeIf { se.first == "overloaded_error" } ?: 500, se.first, se.second)
                }
                if (stop.isEmpty()) {
                    if (n < 2 && blocks.isEmpty()) { backoff(n++, 0); continue }
                    linkLost(tr, IOException("답이 끝나기 전에 연결이 닫혔어요")); continue   // 한 번 처음부터 다시(두 번째면 오류)
                }
                for (i in blocks.keys.sorted()) done.put(blocks[i])
                return stop
            } catch (e: HttpFail) {
                val (type, msg) = errMsg(e.body)
                val again = e.code == 408 || e.code == 409 || e.code == 429 && type != "enforced_spend_limit_reached" || e.code >= 500
                if (again && n < 2) { backoff(n++, e.retryAfter); continue }
                throw claudeErr(e.code, type, msg)
            } catch (e: Said) {
                throw e
            } catch (e: SocketTimeoutException) {
                if (n < 2) { backoff(n++, 0); continue }
                throw Said("클로드에 연결하지 못했어요. 인터넷 연결을 확인해 주세요.")
            } catch (e: IOException) {
                // 연결이 끊김(Software caused connection abort 등)·인터넷 없음(안드로이드 15+는 앱이 뒤에 있으면 이렇게 막아요)
                linkLost(tr, e); continue
            }
        }
    }

    private fun claudeErr(code: Int, type: String, msg: String): Exception = when {
        code == 401 -> IllegalStateException("클로드 API 키가 맞지 않아요. 노트앱 ⋮ 설정에서 키를 다시 넣어 주세요.")
        code == 402 || type == "billing_error" -> AILimit("claude", "클로드 API 크레딧이 없어요. Claude Console에서 충전한 뒤 다시 눌러 주세요.")
        code == 429 -> AILimit("claude", if (type == "enforced_spend_limit_reached") "클로드 API 사용 한도에 닿았어요. Claude Console에서 한도를 확인해 주세요." else "클로드 사용량이 다 찼어요. 잠시 뒤 다시 눌러 주세요.")
        code == 529 -> Said("클로드 서버가 지금 바빠요. 잠시 뒤 다시 눌러 주세요.")
        code == 403 -> IllegalStateException("클로드 API 키로 이 일을 할 권한이 없어요. " + msg.take(200))
        else -> Said("클로드가 답하지 못했어요. " + (msg.ifEmpty { "HTTP $code" }).take(300))
    }

    // ───────── 코덱스 자리: OpenAI Responses API(스트리밍). ChatGPT 로그인 토큰이나 OpenAI API 키 ─────────

    private const val RESPONSES = "https://api.openai.com/v1/responses"

    private fun openai(model: String, effort0: String, system: String, prompt: String, web0: Boolean, images: List<AiImg>,
                       gpt: Boolean, note: Array<String>): String {
        var web = web0
        var effort = effort0
        val deadline = System.currentTimeMillis() + AI_WAIT_MS
        var n = 0
        var refreshed = false
        val dropped = HashSet<String>()
        val tr = Trace(if (gpt) "코덱스(ChatGPT)" else "코덱스(OpenAI)")
        while (true) {
            val content = JSONArray()
            for (im in images) {
                content.put(JSONObject().put("type", "input_text").put("text", im.label))
                content.put(JSONObject().put("type", "input_image")
                    .put("image_url", "data:${im.mime};base64," + Base64.encodeToString(im.data, Base64.NO_WRAP)))
            }
            content.put(JSONObject().put("type", "input_text").put("text", prompt))
            // ChatGPT 요금제 길: store false, stream true, input은 배열, 시스템 글은 instructions(OpenAI 문서 '미리보기 제한')
            val body = JSONObject().put("model", model).put("store", false).put("stream", true)
                .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            if (system.isNotEmpty()) body.put("instructions", system)
            if (effort.isNotEmpty()) body.put("reasoning", JSONObject().put("effort", effort))
            if (web) body.put("tools", JSONArray().put(JSONObject().put("type", "web_search")))
            val auth = if (gpt) ChatGpt.accessToken() else Keys.get(Keys.OPENAI)
            if (auth.isEmpty()) throw IllegalStateException(if (gpt) "노트앱 ⋮ 설정에서 'ChatGPT로 계속하기'로 로그인해 주세요." else "OpenAI API 키가 없어요. 노트앱 ⋮ 설정에서 넣어 주세요.")
            try {
                val c = open(RESPONSES, mapOf("Authorization" to "Bearer $auth"), body.toString())
                val out = StringBuilder()
                var final: JSONObject? = null
                var fail: Pair<String, String>? = null
                var incomplete = ""
                try {
                    sse(c, deadline, tr) { ev, d ->
                        when (ev) {
                            "response.output_text.delta" -> { val t = d.optString("delta"); tr.text += t.length; out.append(t) }
                            "response.completed" -> final = d.optJSONObject("response") ?: JSONObject()
                            "response.failed" -> { val e = d.optJSONObject("response")?.optJSONObject("error"); fail = Pair(e?.optString("code") ?: "", e?.optString("message") ?: "") }
                            "response.incomplete" -> incomplete = d.optJSONObject("response")?.optJSONObject("incomplete_details")?.optString("reason") ?: "incomplete"
                            "error" -> fail = Pair(d.optString("code"), d.optString("message"))
                        }
                    }
                } finally { c.disconnect() }
                val f = fail
                if (f != null) {
                    val again = f.first in setOf("subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable", "server_error", "rate_limit_exceeded")
                    if (again && n < 2 && out.isEmpty()) { backoff(n++, 0); continue }
                    throw openaiErr(if (f.first == "subscription_sharing_usage_limit_exceeded") 429 else 500, f.first, f.second, gpt)
                }
                if (incomplete.isNotEmpty()) throw Said("코덱스 답이 끝까지 오지 않았어요($incomplete). 다시 눌러 주세요.")
                val fin = final
                if (fin == null) {
                    if (n < 2 && out.isEmpty()) { backoff(n++, 0); continue }
                    linkLost(tr, IOException("답이 끝나기 전에 연결이 닫혔어요")); continue   // 한 번 처음부터 다시(두 번째면 오류)
                }
                val text = outputText(fin).ifEmpty { out.toString() }
                if (text.isBlank()) throw Said("코덱스가 빈 답을 줬어요. 다시 눌러 주세요.")
                if (dropped.isNotEmpty()) note[0] = dropped.joinToString(" ")
                return text
            } catch (e: HttpFail) {
                val (code, msg) = errMsg(e.body)
                val param = try { JSONObject(e.body).optJSONObject("error")?.optString("param") ?: "" } catch (x: Exception) { "" }
                if (code == "subscription_sharing_unsupported_capability") {
                    // 문서: error.param이 가리키는 것을 빼고 다시 보내요(같은 몸을 그대로 다시 보내지 않음)
                    if (web && param.contains("tool")) { web = false; dropped.add("이 계정에서는 웹 검색을 쓸 수 없어 웹 검색 없이 물었어요."); continue }
                    if (effort.isNotEmpty() && param.contains("reasoning")) { effort = ""; dropped.add("이 모델은 추론 수준을 고를 수 없어 기본으로 물었어요."); continue }
                    throw IllegalStateException("ChatGPT 요금제로는 이 묻기를 할 수 없어요($param). " + msg.take(200))
                }
                if (gpt && e.code == 401 && !refreshed && code != "subscription_sharing_invalid_user") {
                    refreshed = true
                    if (ChatGpt.refreshNow()) continue
                }
                val again = (e.code == 503 && code != "subscription_sharing_user_not_eligible") || e.code >= 500 || (e.code == 429 && !gpt && code != "insufficient_quota")
                if (again && n < 2) { backoff(n++, e.retryAfter); continue }
                throw openaiErr(e.code, code, msg, gpt)
            } catch (e: Said) {
                throw e
            } catch (e: SocketTimeoutException) {
                if (n < 2) { backoff(n++, 0); continue }
                throw Said("OpenAI에 연결하지 못했어요. 인터넷 연결을 확인해 주세요.")
            } catch (e: IOException) {
                // 연결이 끊김(Software caused connection abort 등)·인터넷 없음(안드로이드 15+는 앱이 뒤에 있으면 이렇게 막아요)
                linkLost(tr, e); continue
            }
        }
    }

    /** 끝난 답의 output에서 글만 모아요(message 안의 output_text) */
    private fun outputText(r: JSONObject): String {
        val sb = StringBuilder()
        val out = r.optJSONArray("output") ?: return ""
        for (i in 0 until out.length()) {
            val it = out.optJSONObject(i) ?: continue
            if (it.optString("type") != "message") continue
            val cs = it.optJSONArray("content") ?: continue
            for (j in 0 until cs.length()) { val c = cs.optJSONObject(j) ?: continue; if (c.optString("type") == "output_text") sb.append(c.optString("text")) }
        }
        return sb.toString()
    }

    private fun openaiErr(status: Int, code: String, msg: String, gpt: Boolean): Exception {
        if (gpt) return when {
            code == "subscription_sharing_usage_limit_exceeded" || status == 429 -> {
                val m = "ChatGPT 요금제 사용량이 다 찼어요(요금제 한도이거나 이 앱의 한도예요). ChatGPT 설정의 사용량에서 확인해 주세요."
                try { onLimit?.invoke(m) } catch (e: Throwable) { }
                AILimit("codex", m, true)
            }
            code == "subscription_sharing_user_not_eligible" -> IllegalStateException("이 ChatGPT 계정(또는 워크스페이스)은 다른 앱에서 요금제를 쓸 수 없어요. 노트앱 ⋮ 설정에서 API 키 길을 골라 주세요.")
            code == "subscription_sharing_invalid_user" || status == 401 -> IllegalStateException("ChatGPT 로그인이 끝났어요. 노트앱 ⋮ 설정에서 'ChatGPT로 계속하기'를 다시 눌러 주세요.")
            code == "subscription_sharing_route_not_supported" -> IllegalStateException("ChatGPT 요금제로는 이 길로 물을 수 없어요. " + msg.take(200))
            code.startsWith("chatpass_v2_") -> IllegalStateException("ChatGPT 로그인 권한으로 이 일을 할 수 없어요. 노트앱 ⋮ 설정에서 다시 로그인해 주세요.")
            status == 403 -> IllegalStateException("ChatGPT가 이 요청을 받지 않았어요(지역·권한 제한일 수 있어요). " + msg.take(200))
            status == 503 || code == "subscription_sharing_usage_unavailable" || code == "subscription_sharing_user_unavailable" -> Said("ChatGPT 요금제 확인이 잠시 안 돼요. 조금 뒤 다시 눌러 주세요.")
            else -> Said("코덱스(ChatGPT)가 답하지 못했어요. " + msg.ifEmpty { "HTTP $status" }.take(300))
        }
        return when {
            status == 401 -> IllegalStateException("OpenAI API 키가 맞지 않아요. 노트앱 ⋮ 설정에서 키를 다시 넣어 주세요.")
            code == "insufficient_quota" || status == 429 -> AILimit("codex", if (code == "insufficient_quota") "OpenAI API 크레딧이 없어요. OpenAI 결제 화면에서 확인해 주세요." else "OpenAI 사용량이 다 찼어요. 잠시 뒤 다시 눌러 주세요.")
            else -> Said("코덱스(OpenAI)가 답하지 못했어요. " + msg.ifEmpty { "HTTP $status" }.take(300))
        }
    }

    // ───────── 제미나이·딥시크: API 키로 한 번에 묻기(판례보기.pyw run_gemini·run_deepseek와 같아요) ─────────
    // 제미나이: https://aistudio.google.com/api-reference/generate-content (generateContent, x-goog-api-key 머리)
    // 딥시크: https://api-docs.deepseek.com/api/create-chat-completion/ (chat/completions, Authorization: Bearer)

    val GEMINI_MODELS = listOf("gemini-4-carbon" to "Gemini 4 Carbon", "gemini-4-neon" to "Gemini 4 Neon", "gemini-4-hydrogen" to "Gemini 4 Hydrogen",
        "gemini-3.8-flash" to "Gemini 3.8 Flash", "gemini-3.6-flash" to "Gemini 3.6 Flash", "gemini-3.5-flash-lite" to "Gemini 3.5 Flash-Lite")
    const val GEMINI_DEF = "gemini-4-carbon"
    val GEMINI_EFF = listOf("minimal", "low", "medium", "high", "xhigh")
    val DEEPSEEK_MODELS = listOf("deepseek-chat" to "DeepSeek Chat", "deepseek-reasoner" to "DeepSeek Reasoner", "deepseek-v4-pro" to "DeepSeek V4 Pro", "deepseek-flash" to "DeepSeek Flash")
    const val DEEPSEEK_DEF = "deepseek-chat"
    val DEEPSEEK_EFF = listOf("none", "low", "high", "max")
    val GROK_MODELS = listOf("grok-3" to "Grok 3", "grok-3-mini" to "Grok 3 Mini", "grok-2-vision-1212" to "Grok 2 Vision")
    const val GROK_DEF = "grok-3"
    val OPENROUTER_MODELS = listOf("openai/gpt-4o-mini" to "OpenAI GPT-4o mini", "anthropic/claude-sonnet-4" to "Claude Sonnet 4", "google/gemini-2.5-pro" to "Gemini 2.5 Pro")
    const val OPENROUTER_DEF = "openai/gpt-4o-mini"
    private val MODEL_NAME = Regex("[A-Za-z0-9._\\-/:@+]{1,120}")

    /** OpenAI 호환 프리셋 기본 API 주소 */
    private fun compatBaseUrl(prov: String, mo: JSONObject): String {
        val raw = mo.optString("baseUrl", "").trim().ifEmpty {
            when (prov) {
                "grok" -> "https://api.x.ai/v1"
                "openrouter" -> "https://openrouter.ai/api/v1"
                "deepseek" -> "https://api.deepseek.com/v1"
                else -> ""
            }
        }
        return raw.trimEnd('/')
    }

    /** OpenAI 호환 API(/v1/models)에서 모델 목록 불러오기 */
    fun fetchCompatModels(prov: String, baseUrl0: String, keyOverride: String = ""): JSONArray {
        val base = baseUrl0.trim().trimEnd('/').ifEmpty {
            when (prov) {
                "grok" -> "https://api.x.ai/v1"
                "openrouter" -> "https://openrouter.ai/api/v1"
                "deepseek" -> "https://api.deepseek.com/v1"
                else -> ""
            }
        }
        if (base.isEmpty() || !(base.startsWith("https://") || base.startsWith("http://"))) {
            throw IllegalArgumentException("API 주소(Base URL)가 올바르지 않아요. https:// 로 시작하는 주소를 넣어 주세요.")
        }
        val key = keyOverride.trim().ifEmpty { if (prov.isNotEmpty()) Keys.get(prov) else "" }
        val url = if (base.endsWith("/models")) base else "$base/models"
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.setRequestProperty("Accept", "application/json")
            if (key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
            val code = c.responseCode
            val txt = try { (if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream))?.use { String(readAll(it, 5_000_000), Charsets.UTF_8) } ?: "" } catch (e: Exception) { "" }
            if (code !in 200..299) {
                val msg = errMsg(txt).second.ifEmpty { "HTTP $code" }
                throw IllegalStateException("모델 목록을 불러오지 못했어요($code): ${msg.take(200)}")
            }
            val root = JSONObject(txt)
            val data = root.optJSONArray("data") ?: root.optJSONArray("models") ?: JSONArray()
            val out = JSONArray()
            val seen = HashSet<String>()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").ifEmpty { item.optString("name") }.trim()
                if (id.isEmpty() || !seen.add(id)) continue
                val nm = item.optString("name").ifEmpty { id }
                out.put(JSONObject().put("id", id).put("name", nm))
            }
            return out
        } finally { c.disconnect() }
    }

    private fun effKo(e: String) = if (e.isEmpty()) "기본" else EFF_KO[e] ?: e

    /** JSON으로 묻고 JSON 답을 한 번에 받아요. 키·잔액·한도 문제는 사람이 읽을 말로(pyw http_json과 같아요). */
    private fun postJson(url: String, headers: Map<String, String>, body: String, prov: String): JSONObject {
        val name = LABEL[prov] ?: prov
        val deadline = System.currentTimeMillis() + AI_WAIT_MS
        val tr = Trace(name)
        var n = 0
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw Said(AI_WAIT_MSG)
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.requestMethod = "POST"
                    c.connectTimeout = 20000
                    c.readTimeout = left.coerceAtMost(AI_WAIT_MS).toInt()
                    c.doOutput = true
                    for ((k, v) in headers) c.setRequestProperty(k, v)
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = c.responseCode
                    if (code !in 200..299) {
                        val txt = try { (c.errorStream ?: c.inputStream)?.use { String(readAll(it, 1_000_000), Charsets.UTF_8) } ?: "" } catch (e: Exception) { "" }
                        val ra = c.getHeaderField("retry-after")?.trim()?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: 0L
                        throw HttpFail(code, txt, ra)
                    }
                    val txt = c.inputStream.use { String(readAll(it, 50_000_000), Charsets.UTF_8) }
                    tr.got += txt.length; tr.text += txt.length
                    return try { JSONObject(txt) } catch (e: Exception) { throw Said("$name 답을 읽지 못했어요. 다시 눌러 주세요.") }
                } finally { c.disconnect() }
            } catch (e: HttpFail) {
                val msg = errMsg(e.body).second
                when {
                    e.code == 401 || e.code == 403 -> throw IllegalStateException("$name API 키가 맞지 않아요. 노트앱 ⋮ 설정에서 키를 다시 넣어 주세요. (${e.code})")
                    e.code == 402 -> throw AILimit(prov, "$name 계정 잔액이 모자라요. 충전한 뒤 다시 눌러 주세요.")
                    e.code == 429 -> throw AILimit(prov, "$name 요청이 한도를 넘었어요. 잠시 뒤 다시 눌러 주세요.")
                    (e.code >= 500 || e.code == 408) && n < 2 -> { backoff(n++, e.retryAfter); continue }
                    else -> throw Said("${name}가 답하지 못했어요(${e.code}). " + msg.take(300))
                }
            } catch (e: Said) {
                throw e
            } catch (e: SocketTimeoutException) {
                if (System.currentTimeMillis() >= deadline - 5000) throw Said(AI_WAIT_MSG)
                if (n < 2) { backoff(n++, 0); continue }
                throw Said("${name}에 연결하지 못했어요. 인터넷 연결을 확인해 주세요.")
            } catch (e: IOException) {
                linkLost(tr, e); continue   // 한 번 조용히 처음부터 다시(두 번째면 오류)
            }
        }
    }

    private fun gemini(model0: String, effort: String, system: String, prompt: String, web: Boolean, images: List<AiImg>, used: Array<String>): String {
        val key = Keys.get(Keys.GEMINI)
        if (key.isEmpty()) throw IllegalStateException("제미나이 API 키가 없어요. 노트앱 ⋮ 설정에서 넣어 주세요.")
        val model = if (MODEL_NAME.matches(model0)) model0 else GEMINI_DEF
        val parts = JSONArray()
        for (im in images) {
            parts.put(JSONObject().put("text", im.label))
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", im.mime).put("data", Base64.encodeToString(im.data, Base64.NO_WRAP))))
        }
        parts.put(JSONObject().put("text", prompt))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        if (system.isNotEmpty()) body.put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
        if (web) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        if (effort in GEMINI_EFF) body.put("generationConfig", JSONObject().put("thinkingConfig", JSONObject().put("thinkingLevel", effort.uppercase(Locale.US))))
        val d = postJson("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent", mapOf("x-goog-api-key" to key), body.toString(), "gemini")
        used[0] = d.optString("modelVersion").ifEmpty { model } + " · " + effKo(if (effort in GEMINI_EFF) effort else "")
        val c0 = d.optJSONArray("candidates")?.optJSONObject(0)
        val sb = StringBuilder()
        val ps = c0?.optJSONObject("content")?.optJSONArray("parts")
        if (ps != null) for (i in 0 until ps.length()) {
            val p = ps.optJSONObject(i) ?: continue
            if (p.optBoolean("thought", false) || !p.has("text")) continue   // 생각 줄은 빼요
            sb.append(p.optString("text"))
        }
        if (sb.isBlank()) {
            val why = c0?.optString("finishReason").orEmpty().ifEmpty { d.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty() }
            throw Said("제미나이 답이 비어 있어요${if (why.isNotEmpty()) " ($why)" else ""}. 다시 눌러 주세요.")
        }
        return sb.toString()
    }

    private fun deepseek(model0: String, effort: String, system: String, prompt: String, web: Boolean, images: List<AiImg>, used: Array<String>): String {
        val key = Keys.get(Keys.DEEPSEEK)
        if (key.isEmpty()) throw IllegalStateException("딥시크 API 키가 없어요. 노트앱 ⋮ 설정에서 넣어 주세요.")
        var model = if (MODEL_NAME.matches(model0)) model0 else DEEPSEEK_DEF
        if (images.isNotEmpty() && model == "deepseek-v4-pro") model = "deepseek-flash"   // 그림은 deepseek-flash만 읽어요(공식 가격 표의 Vision 칸)
        val content: Any = if (images.isEmpty()) prompt else JSONArray().also { a ->
            for (im in images) {
                a.put(JSONObject().put("type", "text").put("text", im.label))
                a.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:${im.mime};base64," + Base64.encodeToString(im.data, Base64.NO_WRAP))))
            }
            a.put(JSONObject().put("type", "text").put("text", prompt))
        }
        val msgs = JSONArray()
        if (system.isNotEmpty()) msgs.put(JSONObject().put("role", "system").put("content", system))
        msgs.put(JSONObject().put("role", "user").put("content", content))
        val body = JSONObject().put("model", model).put("messages", msgs).put("stream", false)
        if (effort in DEEPSEEK_EFF) body.put("reasoning_effort", effort)
        if (web) body.put("tools", JSONArray().put(JSONObject().put("type", "deepseek_web_search")).put(JSONObject().put("type", "deepseek_read_url")))
        val d = postJson("https://api.deepseek.com/chat/completions", mapOf("Authorization" to "Bearer $key"), body.toString(), "deepseek")
        used[0] = d.optString("model").ifEmpty { model } + " · " + effKo(if (effort in DEEPSEEK_EFF) effort else "")
        val ch = d.optJSONArray("choices")?.optJSONObject(0)
        val m = ch?.optJSONObject("message")
        val text = if (m == null || m.isNull("content")) "" else m.optString("content")
        if (text.isBlank()) {
            val why = if (ch == null || ch.isNull("finish_reason")) "" else ch.optString("finish_reason")
            throw Said("딥시크 답이 비어 있어요${if (why.isNotEmpty()) " ($why)" else ""}. 다시 눌러 주세요.")
        }
        return text
    }

    /** OpenAI 호환 API 호출: Grok, OpenRouter, 사용자 직접 추가 AI */
    private fun openaiCompat(prov: String, mo: JSONObject, system: String, prompt: String, web: Boolean, images: List<AiImg>, used: Array<String>): String {
        val label = mo.optString("name", "").trim().ifEmpty { LABEL[prov] ?: prov }
        val key = Keys.get(prov)
        if (key.isEmpty()) throw IllegalStateException("${label} API 키가 없어요. '설정 및 설명'의 API 키 · 연결에서 넣어 주세요.")
        val base = compatBaseUrl(prov, mo)
        if (base.isEmpty() || !(base.startsWith("https://") || base.startsWith("http://"))) {
            throw IllegalStateException("${label}의 API 주소(Base URL)가 비어 있거나 올바르지 않아요.")
        }
        val defModel = when (prov) {
            "grok" -> GROK_DEF
            "openrouter" -> OPENROUTER_DEF
            else -> ""
        }
        val m0 = mo.optString("model", "").trim()
        val model = if (m0.isNotEmpty() && MODEL_NAME.matches(m0)) m0 else defModel
        if (model.isEmpty()) throw IllegalStateException("${label}의 모델 이름을 입력해 주세요.")
        val allowVision = mo.optBoolean("vision", true)
        val imgs = if (allowVision) images else emptyList()
        val content: Any = if (imgs.isEmpty()) prompt else JSONArray().also { a ->
            for (im in imgs) {
                a.put(JSONObject().put("type", "text").put("text", im.label))
                a.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:${im.mime};base64," + Base64.encodeToString(im.data, Base64.NO_WRAP))))
            }
            a.put(JSONObject().put("type", "text").put("text", prompt))
        }
        val msgs = JSONArray()
        if (system.isNotEmpty()) msgs.put(JSONObject().put("role", "system").put("content", system))
        msgs.put(JSONObject().put("role", "user").put("content", content))
        val body = JSONObject().put("model", model).put("messages", msgs).put("stream", false)
        val allowWeb = mo.optBoolean("web", false)
        if (web && allowWeb && prov == "openrouter" && !model.endsWith(":online")) {
            body.put("model", "$model:online")
        }
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val headers = HashMap<String, String>()
        headers["Authorization"] = "Bearer $key"
        if (prov == "openrouter") {
            headers["HTTP-Referer"] = "https://mudawnlab.com"
            headers["X-Title"] = "Law Player"
        }
        val d = postJson(url, headers, body.toString(), label)
        used[0] = d.optString("model").ifEmpty { model }
        val ch = d.optJSONArray("choices")?.optJSONObject(0)
        val m = ch?.optJSONObject("message")
        val rawC = m?.opt("content")
        val text = when (rawC) {
            is String -> rawC
            is JSONArray -> buildString {
                for (i in 0 until rawC.length()) {
                    val p = rawC.optJSONObject(i) ?: continue
                    if (p.has("text")) append(p.optString("text"))
                }
            }
            else -> ""
        }
        if (text.isBlank()) {
            val why = if (ch == null || ch.isNull("finish_reason")) "" else ch.optString("finish_reason")
            throw Said("${label} 답이 비어 있어요${if (why.isNotEmpty()) " ($why)" else ""}. 다시 눌러 주세요.")
        }
        return text
    }

    // ───────── 답 모양(pyw ai_json) ─────────

    private val JSON_RE = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL)

    /** 묻고 답 글의 JSON까지 읽어요. again이면 답 모양이 깨졌을 때 같은 AI에게 한 번 더 물어요. */
    fun json(ask: (String) -> Pair<String, JSONObject>, prov: String, again: Boolean): Triple<String, JSONObject, Any> {
        var p = prov
        for (n in 0..1) {
            val (text, info) = ask(p)
            try {
                val m = JSON_RE.find(text) ?: throw AIShape("AI 답에서 정리 내용을 찾지 못했어요. [이 판례 다시 묻기]를 눌러 주세요.")
                val v = try { org.json.JSONTokener(m.value).nextValue() } catch (e: Exception) { null }
                if (v !is JSONObject) throw AIShape("AI 답 모양이 깨졌어요. [이 판례 다시 묻기]를 눌러 주세요.")
                return Triple(text, info, v)
            } catch (e: AIShape) {
                if (!again || n > 0) throw e
                p = info.optString("provider").ifEmpty { p }
            }
        }
        throw AIShape("AI 답 모양이 깨졌어요.")
    }
}
