package com.lovemyshelf.lawplayer

import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/** 서버가 까닭을 글로 돌려준 오류(연결은 됐어요). 이것은 다시 보내지 않아요. */
class HttpError(message: String) : IOException(message)

/** 판례보기에 묻는 곳. PC의 판례보기로 갈지, 태블릿 안의 판례보기(Panrye)가 답할지는 Route가 정해요. */
object Net {
    private const val TRY = 3                        // 길이 끊겼을 때 다시 보낼 횟수
    private val WAIT = intArrayOf(1000, 2000, 4000)  // 다시 보내기 전에 쉬는 시간
    private const val JOB_WAIT = 2500L               // 뒤에서 도는 묻기의 상태를 보는 사이
    private const val JOB_MAX = 40 * 60 * 1000L      // 끝까지 기다리는 가장 긴 시간

    /**
     * 끊겨도 조용히 다시 보내도 되는 길. 같은 쪽 그림·같은 줄이면 서버가 같은 열쇠로 묶어서,
     * 두 번 보내도 AI는 한 번만 불러요. 다른 쓰기 길(/api/hl, /api/paperfile 등)은 다시 보내지 않아요.
     */
    private val AGAIN = setOf("/api/pagemark")

    /**
     * JSON을 보내고 JSON을 받아요. 연결이 안 되거나 서버가 오류를 돌려주면 IOException.
     * 서버가 "뒤에서 돌고 있다"고 하면({"state":"running","job":열쇠}) 끝날 때까지 기다려 그 답을 돌려줘요.
     * 그래서 부르는 쪽은 전과 똑같이 쓰면 돼요.
     */
    fun postJson(path: String, body: JSONObject, readTimeoutMs: Int): JSONObject {
        return waitJob(send(path, body, readTimeoutMs, AGAIN.contains(path)))
    }

    /** 보기만 하는 길(GET). 끊기면 조용히 다시 봐요. */
    fun getJson(path: String, readTimeoutMs: Int): JSONObject = send(path, null, readTimeoutMs, true)

    /** 뒤에서 도는 묻기라면 2.5초마다 상태를 보고 끝난 답을 돌려줘요. 아니면 받은 것 그대로. */
    private fun waitJob(res: JSONObject): JSONObject {
        val key = res.optString("job", "")
        if (key.isEmpty() || res.optString("state", "") != "running") return res
        val until = System.currentTimeMillis() + JOB_MAX
        val q = "/api/job?key=" + URLEncoder.encode(key, "UTF-8")
        while (true) {
            try {
                Thread.sleep(JOB_WAIT)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("기다리는 것을 멈췄어요.")
            }
            val j = send(q, null, 30000, true)   // 보기만 하는 길이라 끊기면 늘 다시 봐요
            when (j.optString("state", "")) {
                "done" -> return j.optJSONObject("r") ?: throw IOException("답이 비어 있어요.")
                "error" -> throw HttpError(j.optString("error").ifEmpty { "AI가 답하지 못했어요." })
                "none" -> throw IOException("묻던 것이 사라졌어요(서버를 다시 켠 것 같아요). 다시 눌러 주세요.")
            }
            if (System.currentTimeMillis() > until) throw IOException("AI가 너무 오래 걸려요. 다시 눌러 주세요.")
        }
    }

    /** 길이 끊긴 때만 조용히 다시 보내요(세 번, 1·2·4초). 서버가 까닭을 말한 오류는 그대로 올려 보내요. */
    private fun send(path: String, body: JSONObject?, readTimeoutMs: Int, again: Boolean): JSONObject {
        val n = if (again) TRY else 1
        var last: IOException? = null
        for (i in 0 until n) {
            if (i > 0) {
                try {
                    Thread.sleep(WAIT[(i - 1).coerceAtMost(WAIT.size - 1)].toLong())
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw last ?: IOException("기다리는 것을 멈췄어요.")
                }
            }
            try {
                return once(path, body, readTimeoutMs)
            } catch (e: HttpError) {
                throw e
            } catch (e: IOException) {
                last = e
            }
        }
        throw last ?: IOException("서버에 닿지 못했어요.")
    }

    /**
     * 단일 HTTP 요청 수행(body가 null이면 GET). Route 설정에 따라 PC 또는 로컬 엔진으로 라우팅합니다.
     * PC에서만 하는 일(미리 준비)은 PC에 닿지 않으면 IOException(앱이 조금 뒤 다시 보내요).
     */
    private fun once(path: String, body: JSONObject?, readTimeoutMs: Int): JSONObject {
        val r = Route.call(if (body == null) "GET" else "POST", path, body?.toString()?.toByteArray(Charsets.UTF_8), readTimeoutMs)
        if (!r.ok) throw HttpError("HTTP ${r.code} ${r.text().take(200)}")
        return JSONObject(r.text().ifEmpty { "{}" })
    }
}
