package com.lovemyshelf.lawplayer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ChatGPT로 로그인. OpenAI 문서 'Sign in with ChatGPT'의 오픈 소스 앱 길(시스템 브라우저 + 127.0.0.1 콜백 + PKCE)대로 했어요.
 * - 처음: client_id=dynamic_agent_client, agent_name_hint=BuildConfig.APP_NAME_HINT, 기기 ext_agent_host_id로 등록 후 client_id를 저장합니다.
 * - 재로그인: 저장된 client_id, id_token_hint, login_hint를 사용합니다.
 * - 수신된 ID 토큰은 OpenAI JWKS로 서명 및 발급자·대상·만료·nonce를 검증합니다.
 * - 권한에 chatgpt.tokens.use.direct가 없으면 로그인 상태만 유지하고 요금제 직접 호출은 비활성화합니다.
 * - 토큰은 Android Keystore 기반 Keys 저장소에만 보관하며 로그·외부로 전송하지 않습니다.
 * - 콜백 코드는 앱이 포그라운드로 복귀한 뒤(onResume) 토큰으로 교환하며, 실패 시 1회 재시도 후 오류 로그를 남깁니다.
 */
object ChatGpt {
    private const val AUTH = "https://auth.openai.com/api/accounts/authorize"
    private const val TOKEN = "https://auth.openai.com/api/accounts/oauth/token"
    private const val DISCOVERY = "https://auth.openai.com/.well-known/openid-configuration"
    private const val ISSUER = "https://auth.openai.com"
    private const val RESOURCE = "https://api.openai.com/v1"
    private const val DYNAMIC = "dynamic_agent_client"
    private val APP_NAME get() = BuildConfig.APP_NAME_HINT
    private val APP_SCHEME get() = BuildConfig.APP_SCHEME
    private val DISPLAY_APP_NAME get() = if (AppEdition.isPublic) "Law Player" else "LawPlayer-Personal"
    private const val SCOPE = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    private const val PATH = "/auth/callback"

    /** 로컬 Mock 서버 테스트 전용 엔드포인트 오버라이드(실행 환경에서는 비어 있음) */
    @Volatile internal var authEndpointOverride: String = ""
    @Volatile internal var tokenEndpointOverride: String = ""
    @Volatile internal var discoveryEndpointOverride: String = ""
    @Volatile internal var modelsEndpointOverride: String = ""

    private fun authEp(): String = authEndpointOverride.ifEmpty { AUTH }
    private fun tokenEp(): String = tokenEndpointOverride.ifEmpty { TOKEN }
    private fun discoveryEp(): String = discoveryEndpointOverride.ifEmpty { DISCOVERY }
    private fun modelsEp(): String = modelsEndpointOverride.ifEmpty { "https://api.openai.com/v1/models" }

    internal fun resetTestOverrides() {
        authEndpointOverride = ""
        tokenEndpointOverride = ""
        discoveryEndpointOverride = ""
        modelsEndpointOverride = ""
        disc = null
    }

    /** 로그인 상태가 바뀌거나 알릴 말이 생기면 화면에 알려요(말이 비었으면 다시 그리기만) */
    val listeners = CopyOnWriteArrayList<(String) -> Unit>()
    private fun tell(msg: String) { for (l in listeners) try { l(msg) } catch (e: Throwable) { } }

    private val lock = Any()
    private val refreshLock = Any()
    private val rnd = SecureRandom()

    // ───────── 저장: Keys.GPT 안의 JSON {"active": client_id, "regs": {client_id: 기록}} ─────────

    private fun load(): JSONObject = try { JSONObject(Keys.get(Keys.GPT).ifEmpty { "{}" }) } catch (e: Exception) { JSONObject() }
    private fun save(o: JSONObject) = Keys.put(Keys.GPT, o.toString())

    private fun active(): JSONObject? {
        val o = load()
        val cid = o.optString("active")
        return if (cid.isEmpty()) null else o.optJSONObject("regs")?.optJSONObject(cid)
    }

    private fun putReg(reg: JSONObject, makeActive: Boolean) {
        synchronized(lock) {
            val o = load()
            val regs = o.optJSONObject("regs") ?: JSONObject().also { o.put("regs", it) }
            regs.put(reg.getString("client_id"), reg)
            if (makeActive) o.put("active", reg.getString("client_id"))
            save(o)
        }
    }

    fun signedIn(): Boolean = active()?.optString("refresh_token")?.isNotEmpty() == true
    fun planReady(): Boolean = signedIn() && (active()?.optJSONArray("scopes")?.let { a -> (0 until a.length()).any { a.optString(it) == PLAN_SCOPE } } ?: false)
    /** 설정 화면에 보일 계정 이름(이메일). 다른 곳으로 보내지 않아요. */
    fun email(): String = active()?.optString("email") ?: ""
    fun hasSaved(): Boolean = active() != null

    // ───────── 로그인 시작 ─────────

    private class Pending(val state: String, val nonce: String, val verifier: String, val clientId: String, val redirect: String,
                          val isNew: Boolean, val oldSub: String)
    @Volatile private var server: ServerSocket? = null

    /** 콜백으로 받은 코드. 앱이 앞으로 돌아온 뒤 토큰으로 바꿔요(10분 지나면 버려요). */
    private class Got(val p: Pending, val code: String, val cbClient: String, val at: Long)
    @Volatile private var got: Got? = null
    /** 앱 화면이 앞에 있는지(MainActivity의 onResume·onPause가 알려요) */
    @Volatile private var front = false
    private val exchanging = AtomicBoolean(false)

    /**
     * MainActivity가 onResume(true)·onPause(false)에서 불러요.
     * 브라우저가 앱 스킴으로 앱을 다시 열 때도 onNewIntent 다음에 onResume이 와요. 그때 들고 있던 코드를 바꿔요.
     */
    fun foreground(on: Boolean) {
        front = on
        if (on) exchangeSoon()
    }

    private fun exchangeSoon() {
        if (!front || got == null) return
        if (!exchanging.compareAndSet(false, true)) return
        try { Thread({ exchange() }, "chatgpt-token").start() }
        catch (e: Throwable) { exchanging.set(false); Guard.fail(Guard.GPT, e) }
    }

    private fun exchange() {
        try {
            val g = synchronized(lock) { val x = got; got = null; x } ?: return
            val waited = System.currentTimeMillis() - g.at
            if (waited > 600_000) { tell("로그인하고 10분이 지나 로그인 코드가 끝났어요. 'ChatGPT로 계속하기'를 다시 눌러 주세요."); return }
            tell("ChatGPT 로그인을 마무리하고 있어요…")
            finish(g.p, g.code, g.cbClient, waited)
        } catch (e: Throwable) {   // 앱을 끄지 않고 로그인 기능만 꺼요
            Guard.fail(Guard.GPT, e)
        } finally {
            exchanging.set(false)
        }
        if (got != null) exchangeSoon()   // 바꾸는 동안 새 로그인이 끝났으면 이어서
    }

    private fun rand(n: Int): String { val b = ByteArray(n); rnd.nextBytes(b); return b64url(b) }
    private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** OAuth Authorize URL 생성(실제 로그인 시작과 규격 테스트 공용). */
    internal fun buildAuthorizeUrl(
        other: Boolean = false,
        consent: Boolean = false,
        redirectUri: String,
        state: String = rand(24),
        nonce: String = rand(24),
        verifier: String = rand(48)
    ): String {
        val reg = if (other) null else active()
        val isNew = reg == null
        val clientId = reg?.optString("client_id")?.ifEmpty { null } ?: DYNAMIC
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val q = ArrayList<Pair<String, String>>()
        q.add("client_id" to clientId)
        if (isNew) q.add("agent_name_hint" to APP_NAME)
        q.add("ext_agent_host_id" to AppSet.gptHost())
        reg?.optString("id_token")?.takeIf { it.isNotEmpty() }?.let { q.add("id_token_hint" to it) }
        reg?.optString("email")?.takeIf { it.isNotEmpty() }?.let { q.add("login_hint" to it) }
        q.add("response_type" to "code")
        q.add("redirect_uri" to redirectUri)
        q.add("scope" to SCOPE)
        q.add("resource" to RESOURCE)
        q.add("state" to state)
        q.add("nonce" to nonce)
        q.add("code_challenge_method" to "S256")
        q.add("code_challenge" to challenge)
        if (consent) q.add("prompt" to "consent")
        return authEp() + "?" + q.joinToString("&") { enc(it.first) + "=" + enc(it.second) }
    }

    /**
     * 시스템 브라우저로 로그인 화면을 열어요. other: 다른 계정으로(새로 등록). consent: 요금제 쓰기를 다시 허락받기(prompt=consent).
     * 콜백을 받을 127.0.0.1 듣는 곳을 먼저 켜고 브라우저를 열어요(문서 차례).
     */
    fun start(ctx: Context, other: Boolean = false, consent: Boolean = false) {
        synchronized(lock) {
            try { server?.close() } catch (e: Exception) { }
            server = null
            got = null   // 새로 로그인하면 전에 들고 있던 코드는 버려요
            val reg = if (other) null else active()
            val isNew = reg == null
            val clientId = reg?.optString("client_id")?.ifEmpty { null } ?: DYNAMIC
            val ss = try { ServerSocket(1455, 1, InetAddress.getByName("127.0.0.1")) }
                     catch (e: IOException) { ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) }   // 문서: 다음 로그인은 다른 빈 포트도 돼요
            server = ss
            val redirect = "http://127.0.0.1:${ss.localPort}$PATH"
            val verifier = rand(48)
            val p = Pending(rand(24), rand(24), verifier, clientId, redirect, isNew, reg?.optString("subject") ?: "")
            val url = buildAuthorizeUrl(other, consent, redirect, p.state, p.nonce, verifier)
            Thread({ listen(ss, p) }, "chatgpt-login").start()
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            if (ctx !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        }
    }

    /** 콜백 한 번을 받아요(10분 기다림). 다른 주소(파비콘 등)는 404로 돌려보내고 계속 기다려요. */
    private fun listen(ss: ServerSocket, p: Pending) {
        try {
            ss.soTimeout = 600000
            while (true) {
                val s = ss.accept()
                val q = try { readQuery(s) } catch (e: Exception) { null }
                if (q == null) { reply(s, 404, "<p>Not found</p>"); continue }
                if (q["state"] != p.state) { reply(s, 400, page("로그인 확인에 실패했어요", "다시 시도해 주세요.")); continue }
                val err = q["error"]
                if (err != null) {
                    reply(s, 200, page("로그인을 멈췄어요", if (err == "access_denied") "허락하지 않아서 로그인을 멈췄어요." else "로그인하지 못했어요."))
                    tell(if (err == "access_denied") "ChatGPT 허락을 받지 못해 로그인을 멈췄어요. ⋮ 설정에서 다시 할 수 있어요." else "ChatGPT 로그인을 하지 못했어요($err).")
                    return
                }
                val code = q["code"]
                val cbClient = q["client_id"] ?: ""
                if (code.isNullOrEmpty()) { reply(s, 400, page("로그인하지 못했어요", "다시 시도해 주세요.")); tell("ChatGPT 로그인을 하지 못했어요."); return }
                reply(s, 200, callbackSuccessHtml())
                // 토큰 바꾸기는 앱이 앞으로 돌아온 뒤에 해요(지금은 브라우저가 앞에 있어요). 앱이 이미 앞에 있으면 바로 해요.
                got = Got(p, code, cbClient, System.currentTimeMillis())
                exchangeSoon()
                return
            }
        } catch (e: java.net.SocketTimeoutException) {
            tell("ChatGPT 로그인을 10분 동안 기다렸지만 끝나지 않았어요. 다시 해 주세요.")
        } catch (e: Exception) {
            if (server === ss) tell("ChatGPT 로그인을 하지 못했어요. " + Py.msg(e))
        } catch (e: Throwable) {   // 앱을 끄지 않고 로그인 기능만 꺼요
            Guard.fail(Guard.GPT, e)
        } finally {
            try { ss.close() } catch (e: Exception) { }
            synchronized(lock) { if (server === ss) server = null }
        }
    }

    private fun readQuery(s: Socket): Map<String, String>? {
        s.soTimeout = 10000
        val head = StringBuilder()
        val inp = s.getInputStream()
        while (head.length < 16384) {
            val c = inp.read()
            if (c < 0) break
            head.append(c.toChar())
            if (head.endsWith("\r\n\r\n") || head.endsWith("\n\n")) break
        }
        val first = head.lineSequence().firstOrNull() ?: return null
        val parts = first.split(" ")
        if (parts.size < 2 || parts[0] != "GET") return null
        val target = parts[1]
        if (target.substringBefore('?') != PATH) return null
        val out = HashMap<String, String>()
        for (kv in target.substringAfter('?', "").split("&")) {
            if (kv.isEmpty()) continue
            out[URLDecoder.decode(kv.substringBefore('='), "UTF-8")] = URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8")
        }
        return out
    }

    internal fun callbackSuccessHtml(): String = page("로그인했어요", "${DISPLAY_APP_NAME} 앱으로 돌아가요.")

    private fun page(title: String, msg: String): String =
        "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><title>$DISPLAY_APP_NAME</title>" +
        "<body style='font-family:sans-serif;padding:32px;color:#222;background:#fff'><h2>$title</h2><p>$msg</p>" +
        "<p><a href='$APP_SCHEME://chatgpt' style='font-size:18px'>${DISPLAY_APP_NAME}로 돌아가기</a></p>" +
        "<script>setTimeout(function(){location.href='$APP_SCHEME://chatgpt'},300)</script></body>"

    private fun reply(s: Socket, code: Int, html: String) {
        try {
            val b = html.toByteArray(Charsets.UTF_8)
            val h = "HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            s.getOutputStream().apply { write(h.toByteArray(Charsets.US_ASCII)); write(b); flush() }
        } catch (e: Exception) { } finally { try { s.close() } catch (e: Exception) { } }
    }

    // ───────── 코드 바꾸기와 ID 토큰 확인 ─────────

    internal fun finishForTest(
        clientId: String,
        redirect: String,
        verifier: String,
        nonce: String,
        code: String,
        cbClient: String,
        isNew: Boolean = true,
        oldSub: String = ""
    ) {
        finish(Pending("st", nonce, verifier, clientId, redirect, isNew, oldSub), code, cbClient, 0L)
    }

    /** waited: 콜백을 받고 토큰을 바꾸기 시작할 때까지 걸린 시간(기록용) */
    private fun finish(p: Pending, code: String, cbClient: String, waited: Long) {
        val clientId: String
        if (p.isNew) {
            if (cbClient.isEmpty() || cbClient == DYNAMIC) { tell("ChatGPT 등록이 끝나지 않았어요(앱 번호를 받지 못함). 다시 로그인해 주세요."); return }
            clientId = cbClient
        } else {
            if (cbClient.isNotEmpty() && cbClient != p.clientId) { tell("다른 앱 번호가 돌아와서 로그인을 멈췄어요. 다시 해 주세요."); return }
            clientId = p.clientId
        }
        // 토큰 바꾸기. 인터넷 오류나 서버 오류(5xx)면 조용히 한 번 더 해요.
        val form = listOf("grant_type" to "authorization_code", "client_id" to clientId, "code" to code,
            "code_verifier" to p.verifier, "redirect_uri" to p.redirect, "resource" to RESOURCE)
        var r: Pair<Int, String>? = null
        var fail: IOException? = null
        for (n in 0..1) {
            try {
                val x = post(tokenEp(), form)
                if (x.first >= 500 && n == 0) { fail = IOException("HTTP ${x.first} ${errCode(x.second)}".trim()); nap(1500); continue }
                r = x
                break
            } catch (e: IOException) {
                fail = e
                if (n == 0) nap(1500)
            }
        }
        if (r == null) {
            val e = fail ?: IOException("까닭을 모름")
            tell("ChatGPT 로그인을 마치지 못했어요(${errText(e)}). 다시 해 주세요.")
            record("토큰 바꾸기 두 번 실패, 콜백 뒤 ${waited / 1000}초", e)
            return
        }
        if (r.first !in 200..299) {
            val ec = errCode(r.second)
            val name = listOf("HTTP ${r.first}", ec).filter { it.isNotEmpty() }.joinToString(" ")
            val desc = errDesc(r.second)
            if (ec == "invalid_grant" && fail == null) tell("로그인 코드가 지났어요. 'ChatGPT로 계속하기'를 다시 눌러 주세요.")
            else if (ec == "invalid_grant") tell("ChatGPT 로그인을 마치지 못했어요(첫 시도: ${errText(fail!!)}). 'ChatGPT로 계속하기'를 다시 눌러 주세요.")
            else tell("ChatGPT 로그인을 마치지 못했어요($name${if (desc.isNotEmpty()) ": $desc" else ""}). 다시 해 주세요.")
            record("토큰 바꾸기 답 $name${if (desc.isNotEmpty()) " ($desc)" else ""}, 콜백 뒤 ${waited / 1000}초", fail)
            return
        }
        val t = try { JSONObject(r.second) } catch (e: Exception) { tell("ChatGPT 로그인 답을 읽지 못했어요."); return }
        val idTok = t.optString("id_token")
        val claims = try { verifyIdToken(idTok, clientId, p.nonce) } catch (e: Exception) {
            tell("ChatGPT 계정 확인에 실패했어요. 다시 로그인해 주세요. (" + errText(e) + ")")
            record("ID 토큰 확인 실패", e)
            return
        }
        val sub = claims.optString("sub")
        if (!p.isNew && p.oldSub.isNotEmpty() && sub != p.oldSub) { tell("전에 쓰던 ChatGPT 계정과 달라요. 다른 계정은 '다른 계정으로'를 눌러 주세요."); return }
        val scopes = JSONArray()
        for (sc in t.optString("scope").split(" ")) if (sc.isNotBlank()) scopes.put(sc)
        val now = System.currentTimeMillis()
        val reg = JSONObject().put("email", claims.optString("email")).put("issuer", ISSUER).put("subject", sub)
            .put("client_id", clientId).put("ext_agent_host_id", AppSet.gptHost()).put("id_token", idTok)
            .put("access_token", t.optString("access_token")).put("refresh_token", t.optString("refresh_token"))
            .put("token_type", t.optString("token_type", "Bearer")).put("expires_in", t.optLong("expires_in", 3600))
            .put("expires_at", now + t.optLong("expires_in", 3600) * 1000).put("scopes", scopes).put("saved_at", now)
        if (t.has("earliest_refresh_at")) reg.put("earliest_refresh_at", t.opt("earliest_refresh_at"))
        putReg(reg, true)
        modelsF.delete()
        val plan = (0 until scopes.length()).any { scopes.optString(it) == PLAN_SCOPE }
        tell(if (plan) "ChatGPT로 로그인했어요." else "로그인했지만 ChatGPT 요금제 쓰기를 허락하지 않았어요. 설정에서 '요금제 쓰기 켜기'를 누르면 다시 물어요.")
        if (plan) modelsSoon(true)
    }

    private var disc: JSONObject? = null
    private fun discovery(): JSONObject {
        disc?.let { return it }
        val r = get(discoveryEp(), null)
        if (r.first !in 200..299) throw IOException("OpenAI 로그인 정보를 받지 못했어요.")
        return JSONObject(r.second).also { disc = it }
    }

    /** RS256 서명(JWKS), iss, aud, exp, nonce를 확인하고 내용(claims)을 돌려줘요 */
    private fun verifyIdToken(jwt: String, clientId: String, nonce: String): JSONObject {
        val parts = jwt.split(".")
        if (parts.size != 3) throw IOException("ID 토큰 모양이 맞지 않아요")
        val head = JSONObject(String(Base64.decode(parts[0], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8))
        val claims = JSONObject(String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8))
        if (head.optString("alg") != "RS256") throw IOException("서명 방식이 맞지 않아요")
        val d = discovery()
        val jw = get(d.getString("jwks_uri"), null)
        val keys = JSONObject(jw.second).optJSONArray("keys") ?: JSONArray()
        val kid = head.optString("kid")
        var ok = false
        for (i in 0 until keys.length()) {
            val k = keys.optJSONObject(i) ?: continue
            if (k.optString("kty") != "RSA" || (kid.isNotEmpty() && k.optString("kid") != kid)) continue
            val n = BigInteger(1, Base64.decode(k.getString("n"), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
            val e = BigInteger(1, Base64.decode(k.getString("e"), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
            val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e))
            val sig = Signature.getInstance("SHA256withRSA")
            sig.initVerify(pub)
            sig.update((parts[0] + "." + parts[1]).toByteArray(Charsets.US_ASCII))
            if (sig.verify(Base64.decode(parts[2], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))) { ok = true; break }
        }
        if (!ok) throw IOException("서명이 맞지 않아요")
        val iss = d.optString("issuer", ISSUER)
        if (claims.optString("iss") != iss) throw IOException("발급자가 맞지 않아요")
        val aud = claims.opt("aud")
        val audOk = when (aud) { is String -> aud == clientId; is JSONArray -> (0 until aud.length()).any { aud.optString(it) == clientId }; else -> false }
        if (!audOk) throw IOException("대상이 맞지 않아요")
        if (claims.optLong("exp", 0) * 1000 < System.currentTimeMillis()) throw IOException("기한이 지났어요")
        if (claims.optString("nonce") != nonce) throw IOException("확인 값이 맞지 않아요")
        if (claims.optString("sub").isEmpty()) throw IOException("계정 값이 없어요")
        return claims
    }

    // ───────── 토큰 쓰기·갱신 ─────────

    /** 묻기에 쓸 토큰. 끝나기 5분 전이면 먼저 새로 받아요. 로그인 안 했으면 "". */
    fun accessToken(): String {
        val r = active() ?: return ""
        if (r.optString("refresh_token").isEmpty()) return ""
        if (r.optLong("expires_at") - System.currentTimeMillis() > 300_000) return r.optString("access_token")
        refreshNow()
        return active()?.optString("access_token") ?: ""
    }

    /** 새 토큰을 받아요(한 번에 하나만). 바꿔 받았으면 true. */
    fun refreshNow(): Boolean {
        synchronized(refreshLock) {
            val r = active() ?: return false
            val rt = r.optString("refresh_token")
            if (rt.isEmpty()) return false
            if (r.optLong("expires_at") - System.currentTimeMillis() > 3_000_000) return true   // 다른 묻기가 막 새로 받았어요
            val cid = r.getString("client_id")
            // 인터넷 오류나 서버 오류(5xx)면 조용히 한 번 더. 그래도 인터넷 오류면 잠깐 끊긴 것으로 보고 지우지 않아요.
            var got2: Pair<Int, String>? = null
            for (n in 0..1) {
                try {
                    val x = post(tokenEp(), listOf("grant_type" to "refresh_token", "client_id" to cid, "refresh_token" to rt, "resource" to RESOURCE))
                    if (x.first >= 500 && n == 0) { nap(1500); continue }
                    got2 = x
                    break
                } catch (e: IOException) {
                    if (n == 0) nap(1500) else return false
                }
            }
            val res = got2 ?: return false
            if (res.first in 200..299) {
                val t = try { JSONObject(res.second) } catch (e: Exception) { return false }
                val now = System.currentTimeMillis()
                r.put("access_token", t.optString("access_token")).put("expires_in", t.optLong("expires_in", 3600))
                    .put("expires_at", now + t.optLong("expires_in", 3600) * 1000).put("saved_at", now)
                t.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { r.put("refresh_token", it) }
                t.optString("id_token").takeIf { it.isNotEmpty() }?.let { r.put("id_token", it) }
                if (t.has("scope")) { val a = JSONArray(); for (sc in t.optString("scope").split(" ")) if (sc.isNotBlank()) a.put(sc); r.put("scopes", a) }
                if (t.has("earliest_refresh_at")) r.put("earliest_refresh_at", t.opt("earliest_refresh_at"))
                putReg(r, false)
                return true
            }
            val ec = errCode(res.second)
            if (ec in setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused")) {
                clearTokens(cid)
                tell("ChatGPT 로그인이 끝났어요. ⋮ 설정에서 'ChatGPT로 계속하기'를 다시 눌러 주세요.")
            } else if (ec == "invalid_client") {
                tell("ChatGPT 로그인 설정이 맞지 않아요(invalid_client). '다른 계정으로'로 새로 로그인해 주세요.")
            }
            return false
        }
    }

    /** 토큰만 지워요. 계정·앱 번호 짝과 이 기기 번호는 남겨요(문서: 다음 로그인 때 다시 써요). */
    private fun clearTokens(cid: String) {
        synchronized(lock) {
            val o = load()
            val r = o.optJSONObject("regs")?.optJSONObject(cid) ?: return
            r.remove("access_token"); r.remove("refresh_token"); r.remove("id_token"); r.remove("expires_at")
            save(o)
        }
        modelsF.delete()
    }

    /** 로그아웃: 갱신 세션을 끊고(revocation) 토큰을 지워요. 끊은 것을 확인했으면 true. */
    fun signOut(): Boolean {
        val r = active() ?: return true
        val rt = r.optString("refresh_token")
        val cid = r.optString("client_id")
        var confirmed = rt.isEmpty()
        if (rt.isNotEmpty()) {
            for (n in 0..2) {
                try {
                    val ep = discovery().optString("revocation_endpoint")
                    if (ep.isEmpty()) break
                    val res = post(ep, listOf("token" to rt, "token_type_hint" to "refresh_token", "client_id" to cid))
                    if (res.first == 200) { confirmed = true; break }
                    if (res.first < 500) break
                } catch (e: IOException) { }
                try { Thread.sleep(longArrayOf(1000, 3000, 8000)[n]) } catch (e: InterruptedException) { break }
            }
        }
        clearTokens(cid)
        return confirmed
    }

    // ───────── 모델 목록(계정마다): GET /v1/models의 models[] 가운데 visibility "list" ─────────

    private val modelsF get() = File(Panrye.root, "gptmodels.json")   // 모델 이름만(토큰 아님)
    @Volatile private var modelsBusy = false

    /** 받아 둔 목록을 바로 돌려줘요. 한 시간이 지났으면 뒤에서 새로 받아요. ChatGPT 길이 아니거나 로그인 전이면 null. */
    fun modelList(): JSONArray? {
        if (AppSet.tabletAi != "chatgpt" || !planReady()) return null
        val d = Py.readJson(modelsF)
        if (d == null || System.currentTimeMillis() - d.optLong("at") > 3_600_000) modelsSoon(false)
        return d?.optJSONArray("models")
    }

    fun modelsSoon(force: Boolean) {
        if (modelsBusy) return
        modelsBusy = true
        Thread({
            try {
                val tok = accessToken()
                if (tok.isNotEmpty()) {
                    val r = get(modelsEp(), tok)
                    if (r.first in 200..299) {
                        val ms = JSONObject(r.second).optJSONArray("models") ?: JSONArray()
                        val out = JSONArray()
                        for (i in 0 until ms.length()) {
                            val m = ms.optJSONObject(i) ?: continue
                            if (m.optString("visibility", "list") != "list" || m.optString("slug").isEmpty()) continue
                            val ef = JSONArray()
                            m.optJSONArray("supported_reasoning_levels")?.let { a -> for (j in 0 until a.length()) a.optJSONObject(j)?.optString("effort")?.takeIf { it.isNotEmpty() }?.let { ef.put(it) } }
                            out.put(JSONObject().put("id", m.optString("slug")).put("name", m.optString("display_name").ifEmpty { m.optString("slug") }).put("efforts", ef))
                        }
                        Py.write(modelsF, JSONObject().put("at", System.currentTimeMillis()).put("models", out).toString())
                        if (force) tell("")
                    }
                }
            } catch (e: Exception) {
            } catch (e: Throwable) { Crash.caught(Guard.GPT, e)
            } finally { modelsBusy = false }
        }, "chatgpt-models").start()
    }

    // ───────── 작은 HTTP 도구 ─────────

    private fun errCode(body: String): String = try {
        val o = JSONObject(body)
        when (val e = o.opt("error")) { is String -> e; is JSONObject -> e.optString("code").ifEmpty { e.optString("type") }; else -> o.optString("code") }
    } catch (e: Exception) { "" }

    /** OAuth 오류 설명(error_description). 코드·토큰 값은 들어 있지 않아요. */
    private fun errDesc(body: String): String = try {
        val o = JSONObject(body)
        (o.optString("error_description").ifEmpty { o.optJSONObject("error")?.optString("message") ?: "" }).take(160)
    } catch (e: Exception) { "" }

    /** 예외 종류와 메시지(원인이 따로 있으면 그것도). 노란 줄과 기록에 그대로 보여요. */
    private fun errText(e: Throwable): String {
        val sb = StringBuilder(e.javaClass.simpleName)
        val m = e.message
        if (!m.isNullOrBlank()) sb.append(": ").append(m)
        val c = e.cause
        if (c != null && c !== e && m?.contains(c.javaClass.simpleName) != true) {
            sb.append(" ← ").append(c.javaClass.simpleName)
            val cm = c.message
            if (!cm.isNullOrBlank() && m?.contains(cm) != true) sb.append(": ").append(cm)
        }
        return sb.toString().take(300)
    }

    private fun nap(ms: Long) { try { Thread.sleep(ms) } catch (e: InterruptedException) { } }

    /**
     * 로그인 실패 내역을 로컬 크래시 기록(caught)에 저장합니다(기능은 유지).
     * 코드·토큰·verifier 값은 넣지 않아요(넣는 글에 없고, Crash가 키·토큰 모양을 한 번 더 지워요).
     */
    private fun record(what: String, cause: Throwable?) {
        try {
            Crash.noted(Guard.GPT, IOException("ChatGPT 로그인: $what (앱이 앞에 ${if (front) "있음" else "없음"})", cause))
        } catch (e: Throwable) { }
    }

    /**
     * 401에 WWW-Authenticate 머리가 없으면 HttpURLConnection이 응답 번호를 읽다가 IOException("No authentication challenges found")을 낼 수 있어요.
     * 그때는 401로 보고 errorStream(오류 글)을 읽어요.
     */
    private fun respCode(c: HttpURLConnection): Int = try { c.responseCode } catch (e: IOException) {
        if (e.message?.contains("authentication challenge", ignoreCase = true) == true) 401 else throw e
    }

    private fun respText(c: HttpURLConnection, code: Int, max: Long): String {
        if (code in 200..299) return c.inputStream.use { String(readAll(it, max), Charsets.UTF_8) }
        return try { c.errorStream?.use { String(readAll(it, max), Charsets.UTF_8) } ?: "" } catch (e: IOException) { "" }
    }

    private fun post(url: String, form: List<Pair<String, String>>): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.connectTimeout = 15000; c.readTimeout = 30000; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.setRequestProperty("Accept", "application/json")
            c.outputStream.use { it.write(form.joinToString("&") { enc(it.first) + "=" + enc(it.second) }.toByteArray(Charsets.UTF_8)) }
            val code = respCode(c)
            return Pair(code, respText(c, code, 4_000_000))
        } finally { c.disconnect() }
    }

    private fun get(url: String, bearer: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("Accept", "application/json")
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
            val code = respCode(c)
            return Pair(code, respText(c, code, 8_000_000))
        } finally { c.disconnect() }
    }
}
