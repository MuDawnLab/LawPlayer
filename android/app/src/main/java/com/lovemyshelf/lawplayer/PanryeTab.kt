package com.lovemyshelf.lawplayer

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 조문 탭·법리 탭: 판례보기.pyw의 law_why·law_tab_src·tab_answer·tab_request를 옮긴 것이에요.
 * 조문 탭: 조문 원문은 /api/article(법제처). 입법취지·주요 판례·다른 조문과의 관계는 AI가 써요. 입법취지는 이 조문이 바뀐 판의
 * 법제처 제·개정 이유를 AI에게 주고 짧게 설명하게 해요.
 * 법리 탭: 고른 법리 문장을 AI가 설명해요(법리 설명, 대표 판례, 간단한 사실과 적용). 답은 받은 그대로 보여요.
 */
object PTab {
    private val cache get() = Panrye.cache
    private val TAG = Regex("<[^>]*>")
    private val NORM = Regex("\\s|<[^>]*>|\\([^)]*\\)")

    fun sha16(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)

    /** 그 판의 법령 본문에서 '개정이유'·'제정이유'가 들어간 칸의 글 */
    private fun lawWhy(v: JSONObject): String {
        val f = File(cache, "lawwhy-${Py.str(v, "mst")}-${Py.str(v, "ef")}.json")
        Py.readJson(f)?.let { return it.optString("text") }
        val data = PLaw.get("lawService.do", listOf("target" to "eflaw", "MST" to Py.str(v, "mst"), "efYd" to Py.str(v, "ef")))
        val found = ArrayList<String>()
        fun walk(x: Any?, on: Boolean) {
            when (x) {
                is JSONObject -> for (k in x.keys()) walk(x.opt(k), on || k.contains("개정이유") || k.contains("제정이유"))
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i), on)
                is String -> if (on && x.isNotBlank()) found.add(TAG.replace(x, "").trim())
            }
        }
        walk(data, false)
        val text = found.filter { it.isNotEmpty() }.joinToString("\n")
        Py.write(f, JSONObject().put("text", text).toString())
        return text
    }

    private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    /** 조문 탭에 줄 것: 지금 조문, 이 조문이 바뀐 판들(처음 생긴 판 포함)과 그 판의 제·개정 이유 */
    private fun lawTabSrc(name: String, jo: String): JSONObject {
        if (!Keys.has(Keys.LAW)) return JSONObject().put("status", "no_oc").put("name", name).put("jo", jo)
        val vers = Py.objs(PLaw.findVersions(name))
        if (vers.isEmpty()) return JSONObject().put("status", "none").put("name", name)
        val memo = HashMap<Int, String>()
        fun txt(i: Int): String = memo.getOrPut(i) { NORM.replace(Py.str(PLaw.articleAt(vers[i], jo), "text"), "") }
        val found = ArrayList<JSONObject>()
        fun walk(lo: Int, hi: Int) {
            if (hi <= lo || txt(lo) == txt(hi)) return
            if (hi - lo == 1) { found.add(vers[hi]); return }
            val mid = (lo + hi) / 2
            walk(lo, mid); walk(mid, hi)
        }
        val t = today()
        val last = vers.indices.filter { Py.str(vers[it], "ef") <= t }.maxOrNull() ?: (vers.size - 1)
        if (txt(0).isNotEmpty()) found.add(vers[0])
        walk(0, last)
        val now = PLaw.articleAt(vers[last], jo)
        val whys = JSONArray()
        for (v in found.sortedByDescending { Py.str(it, "ef") }) {
            val o = JSONObject().put("ef", v.opt("ef")).put("prom", v.opt("prom")).put("kind", v.opt("kind"))
            try { o.put("why", lawWhy(v)) } catch (e: Exception) { o.put("why", "").put("err", Py.msg(e)) }
            whys.put(o)
        }
        return JSONObject().put("status", "ok").put("name", vers.last().opt("name")).put("jo", jo).put("now", now).put("whys", whys)
    }

    private fun ymd(d0: String): String {
        val d = Regex("\\D").replace(d0, "")
        return if (d.length == 8) "${d.substring(0, 4)}. ${d.substring(4, 6).toInt()}. ${d.substring(6, 8).toInt()}." else d
    }

    private fun joLabel(jo: String): String {
        val sub = jo.substring(4).toIntOrNull() ?: 0
        return "제${jo.substring(0, 4).toInt()}조" + (if (sub != 0) "의$sub" else "")
    }

    private fun path(kind: String, key: String) = File(cache, "ai-$kind-${sha16(key)}.json")

    private fun answer(b: JSONObject): JSONObject {
        val kind = Py.str(b, "kind")
        val prompt: String
        val keep: JSONObject
        val f: File
        var imgs: List<AiImg> = emptyList()
        if (kind == "lawtab") {
            val name = Py.WS_RUN.replace(Py.str(b, "law"), " ").trim()
            val jo = Py.str(b, "jo")
            if (!Regex("\\d{6}").matches(jo) || name.isEmpty() || name.length > 80) throw IllegalArgumentException("조문 모양이 맞지 않아요.")
            val src = lawTabSrc(name, jo)
            if (src.optString("status") == "no_oc") {
                prompt = "법: $name\n조문: ${joLabel(jo)}\n" +
                    "법제처 Open API 키가 없어 조문 원문과 제·개정 이유를 받아 오지 못했습니다.\n" +
                    "웹 검색으로 현행 조문 내용과 입법취지(제·개정 이유), 주요 판례, 다른 조문과의 관계를 확인해 답해 주세요."
                keep = JSONObject().put("name", name).put("jo", jo).put("title", "").put("changes", JSONArray()).put("web_src", true)
                f = path("lawtab", "$name|$jo")
            } else if (src.optString("status") != "ok") {
                throw IllegalArgumentException("법제처에서 '$name'을 찾지 못했어요.")
            } else {
                val now = src.getJSONObject("now")
                val sb = StringBuilder("법: ${src.optString("name")}\n조문: ${joLabel(jo)} ${Py.str(now, "title")}\n지금 시행 중인 조문(시행 ${ymd(Py.str(now, "ef"))}):\n${Py.str(now, "text").ifEmpty { "(없음)" }}\n\n" +
                    "이 조문이 바뀐 판과 그 판의 제·개정 이유(법제처, 새것부터. 제·개정 이유는 법 전체에 대한 글이라 이 조문과 상관없는 부분도 있어요):\n")
                val ch = JSONArray()
                val ws = src.getJSONArray("whys")
                for (i in 0 until ws.length()) {
                    val w = ws.getJSONObject(i)
                    sb.append("\n[시행 ${ymd(Py.str(w, "ef"))} · 공포 ${ymd(Py.str(w, "prom"))} · ${Py.str(w, "kind")}]\n${Py.str(w, "why").ifEmpty { "(제·개정 이유를 받지 못했어요)" }}\n")
                    ch.put(JSONObject().put("ef", w.opt("ef")).put("prom", w.opt("prom")).put("kind", w.opt("kind")).put("why", Py.str(w, "why").isNotEmpty()))
                }
                prompt = sb.toString()
                keep = JSONObject().put("name", src.optString("name")).put("jo", jo).put("title", Py.str(now, "title")).put("changes", ch)
                f = path("lawtab", src.optString("name") + "|" + jo)
            }
        } else if (kind == "doctab") {
            val text = Py.str(b, "text").trim()
            val imgUrl = Py.str(b, "image").trim()
            if (text.isEmpty() && imgUrl.isEmpty()) throw IllegalArgumentException("고른 법리가 비었어요.")
            if (text.length > 6000) throw IllegalArgumentException("고른 법리가 너무 길어요.")
            val no = Py.str(b, "no").trim().take(40)
            val ctx = Py.str(b, "ctx").trim().take(2000)
            val decoded = if (imgUrl.isNotEmpty()) PAi.decodeDataUrlImg("선택한 PDF 화면", imgUrl) else null
            if (decoded != null) imgs = listOf(decoded)
            val imgGuide = if (decoded != null) "\n첨부한 이미지는 사용자가 책 PDF에서 선택한 영역의 실제 화면입니다. 위 텍스트는 OCR 오류로 깨져 있을 수 있으므로, 반드시 이미지에 인쇄된 정확한 한글을 직접 읽고 정리하세요. JSON 결과에 \"quote\" 필드로 이미지에서 정확히 읽은 원문 문장을 적어 주세요.\n" else ""
            prompt = "고른 법리:\n$text\n" + (if (no.isNotEmpty()) "\n이 법리가 나온 판례: $no\n" else "") + (if (ctx.isNotEmpty()) "\n고른 곳: $ctx\n" else "") + imgGuide
            keep = JSONObject().put("text", text).put("no", no)
            f = path("doctab", text)
        } else throw IllegalArgumentException("탭 종류가 맞지 않아요.")
        val models = b.optJSONObject("models")
        val system = Py.str(b, "system")
        val (_, info, result) = AiCall.json({ p -> PAi.call(p, models, system, prompt, true, par = b.opt("par"), images = imgs) }, Py.str(b, "provider").ifEmpty { "auto" }, false)
        val note = info.optString("switchNote", ""); info.remove("switchNote")
        val data = JSONObject().put("status", "ok")
        for (k in info.keys()) data.put(k, info.get(k))
        data.put("at", Py.now()).put("kind", kind).put("result", result).put("keep", keep)
        Py.write(f, data.toString())
        return if (note.isNotEmpty()) JSONObject(data.toString()).put("switchNote", note) else data
    }

    /** 법제처 키가 없을 때 AI 웹 검색으로 현행 조문을 찾아 cache에 둬요 */
    fun webArticle(b: JSONObject): JSONObject {
        val name = Py.WS_RUN.replace(Py.str(b, "law"), " ").trim()
        val jo = Py.str(b, "jo")
        if (!Regex("\\d{6}").matches(jo) || name.isEmpty() || name.length > 80) throw IllegalArgumentException("조문 번호 모양이 맞지 않아요.")
        val f = File(cache, "artweb-${sha16("$name|$jo")}.json")
        if (f.exists() && b.opt("force") != true) Py.readJson(f)?.let { return it }
        val sys = "웹 검색으로 대한민국 현행 법령의 해당 조문 원문을 찾아 아래 JSON 하나만 답합니다. JSON 밖에는 아무것도 쓰지 않습니다.\n" +
            "웹 검색 결과에서 직접 확인한 현행 조문 원문만 적습니다. 기억에 의존해 조문을 지어내거나 추측하지 마세요. 검색에서 조문 원문을 확실히 찾지 못하면 반드시 found를 false로, text를 빈 문자열(\"\")로 답합니다.\n" +
            "{\"found\": true 또는 false, \"name\": 정식 법 이름, \"title\": 조문 제목(괄호 없이, 없으면 \"\"), \"ef\": 시행일 YYYYMMDD(모르면 \"\"), \"text\": 조문 원문(항·호 줄바꿈 포함)}"
        val prompt = "법령: $name\n조문: ${joLabel(jo)}\n오늘 기준 현행 조문 원문을 찾아 JSON으로 답해 주세요."
        val models = b.optJSONObject("models")
        val (_, _, resAny) = AiCall.json({ p -> PAi.call(p, models, sys, prompt, true, par = b.opt("par")) }, Py.str(b, "provider").ifEmpty { "auto" }, false)
        val r = resAny as? JSONObject ?: JSONObject()
        val txt = Py.str(r, "text").trim()
        if (r.opt("found") == false || txt.isEmpty()) return JSONObject().put("status", "none").put("name", name).put("jo", jo).put("web_src", true)
        val now = JSONObject().put("ef", Regex("\\D").replace(Py.str(r, "ef"), "").take(8)).put("prom", "").put("kind", "웹 검색")
            .put("title", Py.str(r, "title").trim()).put("text", txt)
        val out = JSONObject().put("status", "ok").put("web_src", true).put("name", Py.str(r, "name").trim().ifEmpty { name }).put("jo", jo)
            .put("now", now).put("then", JSONObject.NULL).put("same", true)
        Py.write(f, out.toString())
        return out
    }

    /** 저장해 둔 답은 바로, 새로 묻는 것은 뒤에서(/api/job) */
    fun request(b: JSONObject): JSONObject {
        val kind = Py.str(b, "kind")
        var key: String
        var imgs: List<AiImg> = emptyList()
        if (kind == "lawtab") {
            key = Py.WS_RUN.replace(Py.str(b, "law"), " ").trim() + "|" + Py.str(b, "jo")
            try {
                val vers = PLaw.findVersions(key.substringBefore('|'))
                if (vers.length() > 0) key = Py.str(vers.optJSONObject(vers.length() - 1), "name") + "|" + Py.str(b, "jo")
            } catch (e: Exception) { }
        } else if (kind == "doctab") key = Py.str(b, "text").trim()
        else throw IllegalArgumentException("탭 종류가 맞지 않아요.")
        val f = path(kind, key)
        if (f.exists() && b.opt("force") != true) Py.readJson(f)?.let { return it }
        if (b.opt("run") != true) return JSONObject().put("status", "none")
        return Jobs.start("tab:$kind:${sha16(key)}:${if (b.opt("force") == true) 1 else 0}") { answer(b) }
    }
}
