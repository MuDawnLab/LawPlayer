package com.lovemyshelf.noteplayer

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.Executors

/**
 * 판례 탭(WebView)과 앱 안 판례보기를 잇는 곳.
 * - 화면(/)은 앱이 내줘요: 'PC 통해서'이고 PC에 닿으면 PC의 최신 화면(받아서 남겨 둠), 아니면 앱에 든 화면(앱과 함께 새로 들어와요),
 * 그것도 없으면 예전에 남겨 둔 PC 화면.
 * 주소(https://app.lawplayer.local…)는 그대로라서 화면이 저장한 보기 상태(localStorage)도 그대로예요.
 * - 화면의 fetch("/api/…")는 앞에 넣은 작은 스크립트가 받아 NP.call로 넘기고, Route가 PC나 태블릿에서 답해요.
 * - 그림(<img src="/api/lawimg?…">)은 shouldInterceptRequest로 답해요.
 * - 화면이 새 탭을 열 때 NP.openTab(해시, 탭 이름)을 호출해 앱에서 판례보기 탭을 추가합니다(onOpenTab, UI 스레드).
 * - 화면 설정의 [자료 보내기·받기] 버튼은 NP.xfer("scan"|"export"|"import")를 불러요. 앱이 ⋮ 설정의 같은 버튼과 똑같이 해요(onXfer, 화면 스레드).
 */
class WebBridge(private val ctx: Context, private val web: WebView,
                private val onOpenTab: (String, String) -> Unit = { _, _ -> },
                private val onXfer: (String) -> Unit = { },
                private val onGetAppSet: () -> String = { "{}" },
                private val onSetAppSet: (String, String) -> Unit = { _, _ -> },
                private val onAppAction: (String) -> Unit = { },
                private val onPickMyRef: (String) -> Unit = { }) {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "panrye-bridge") }

    companion object {
        private val tempImgs = object : LinkedHashMap<String, String>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 12
        }
        private var imgSeq = 0

        fun putImg(dataUrl: String): String {
            if (dataUrl.isEmpty()) return ""
            val k = "img" + (++imgSeq) + "_" + (System.currentTimeMillis() and 0xffff)
            synchronized(tempImgs) { tempImgs[k] = dataUrl }
            return k
        }

        private val SHIM = """<script>(function(){
window.__IS_PUBLIC__=${BuildConfig.IS_PUBLIC};
if(window.__npShim)return;window.__npShim=1;
var of=window.fetch.bind(window),n=0,W={};
window.__npDone=function(id,st,ct,tx){var w=W[id];if(!w)return;delete W[id];
 var nb=(st===204||st===205||st===304);
 try{w[0](new Response(nb?null:tx,{status:(st>=200&&st<=599)?st:500,headers:{"Content-Type":ct||"application/json"}}));}catch(e){w[1](e);}};
window.__npFail=function(id,msg){var w=W[id];if(!w)return;delete W[id];w[1](new TypeError("Failed to fetch"));};
window.fetch=function(input,opt){
 try{
  var url=(typeof input==="string")?input:((input&&input.url)||String(input));
  var u=new URL(url,location.href);
  if(window.NP&&u.origin===location.origin&&u.pathname.indexOf("/api/")===0){
   var m=String((opt&&opt.method)||(input&&input.method)||"GET").toUpperCase();
   var b=opt?opt.body:null;
   if(b!=null&&typeof b!=="string")return of(input,opt);
   var id=++n;
   return new Promise(function(res,rej){W[id]=[res,rej];NP.call(id,m,u.pathname+u.search,b==null?null:b);});
  }
 }catch(e){}
 return of(input,opt);
};
})();</script>"""

        /** 앱에 든 화면(빌드할 때 판례보기의 index.html을 넣어요). 판은 "0-0"이라 PC에 닿으면 PC의 새 화면으로 바뀌어요. */
        fun bundled(ctx: Context): ByteArray? = try {
            ctx.assets.open("panrye/index.html").use { readAll(it) }.toString(Charsets.UTF_8)
                .replace("__PAGE_VER__", "0-0")
                .replace("__IS_PUBLIC__", BuildConfig.IS_PUBLIC.toString())
                .toByteArray(Charsets.UTF_8)
        } catch (e: Exception) { null }
    }

    @JavascriptInterface
    fun call(id: Int, method: String, path: String, body: String?) {
        if (!path.startsWith("/api/")) { done(id, 404, "text/plain", ""); return }
        pool.execute {
            try {
                val r = Route.call(method, path, body?.toByteArray(Charsets.UTF_8), 120_000, true)
                done(id, r.code, r.type, String(r.body, Charsets.UTF_8))
            } catch (e: IOException) {
                fail(id)
            } catch (e: Throwable) {
                // 앱을 끄지 않고 화면에 오류로 돌려줘요. 까닭은 튕김 기록(막은 오류)에 남겨요.
                Crash.caught(Guard.WEB, e)
                val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                try { done(id, 500, Res.JSON, JSONObject().put("error", msg).toString()) } catch (x: Throwable) { fail(id) }
            }
        }
    }

    /** 판례보기 화면이 새 탭을 열어요: hash는 "#사건번호", "#lone?…", "#law", "#law?new=…", title은 탭 이름 */
    @JavascriptInterface
    fun openTab(hash: String?, title: String?) {
        val h = hash ?: return
        if (!h.startsWith("#") || h.length < 2) return
        main.post { try { onOpenTab(h, title ?: "") } catch (e: Throwable) { Crash.caught(Guard.WEB, e) } }
    }

    /** 판례보기 화면의 [자료 보내기·받기]: kind는 scan(PC QR 찍기), export(파일로 내보내기), import(파일에서 받기) */
    @JavascriptInterface
    fun xfer(kind: String?) {
        val k = kind ?: return
        if (k !in setOf("scan", "export", "import")) return
        main.post { try { onXfer(k) } catch (e: Throwable) { Crash.caught(Guard.WEB, e) } }
    }

    /** 통합 '설정 및 설명' 창에서 노트앱 설정 읽기·쓰기·실행 */
    @JavascriptInterface
    fun getAppSet(): String = try { onGetAppSet() } catch (e: Throwable) { "{}" }

    @JavascriptInterface
    fun setAppSet(key: String?, value: String?) {
        val k = key ?: return
        val v = value ?: ""
        main.post { try { onSetAppSet(k, v) } catch (e: Throwable) { Crash.caught(Guard.WEB, e) } }
    }

    @JavascriptInterface
    fun appAction(act: String?) {
        val a = act ?: return
        main.post { try { onAppAction(a) } catch (e: Throwable) { Crash.caught(Guard.WEB, e) } }
    }

    /** PDF에서 잘라낸 선택 영역 화면 이미지(data:image/jpeg;base64,...) 가져오기 */
    @JavascriptInterface
    fun getImg(key: String?): String {
        val k = key?.takeIf { it.isNotEmpty() } ?: return ""
        return synchronized(tempImgs) { tempImgs[k] ?: "" }
    }

    /** '+ 내 버튼 만들기' 참고 파일 SAF 고르기 */
    @JavascriptInterface
    fun pickMyRef(btnId: String?) {
        val id = btnId?.trim() ?: return
        if (id.isEmpty()) return
        main.post { try { onPickMyRef(id) } catch (e: Throwable) { Crash.caught(Guard.WEB, e) } }
    }

    private fun done(id: Int, code: Int, type: String, text: String) {
        val js = "window.__npDone&&window.__npDone($id,$code,${JSONObject.quote(type)},${JSONObject.quote(text)})"
        main.post { try { web.evaluateJavascript(js, null) } catch (e: Throwable) { } }
    }

    private fun fail(id: Int) {
        main.post { try { web.evaluateJavascript("window.__npFail&&window.__npFail($id)", null) } catch (e: Throwable) { } }
    }

    /** WebViewClient.shouldInterceptRequest에서 불러요(다른 스레드). 판례보기 주소가 아니면 null(평소대로). */
    fun intercept(req: WebResourceRequest): WebResourceResponse? {
        val u = req.url
        val home = Uri.parse(AppSet.base())
        if (!u.host.equals(home.host, true) || (u.scheme != "https" && u.scheme != "http")) return null
        val path = u.path ?: "/"
        return try {
            when {
                path == "/" || path.isEmpty() -> html(page())
                path == "/api/lawimg" && req.method == "GET" -> {
                    val r = Route.call("GET", path + (u.encodedQuery?.let { "?$it" } ?: ""), null, 30_000, true)
                    WebResourceResponse(r.type.substringBefore(';').trim().ifEmpty { "image/png" }, null, if (r.ok) 200 else 404,
                        if (r.ok) "OK" else "Not Found", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(r.body))
                }
                else -> WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
        } catch (e: Throwable) {
            if (e !is Exception) Crash.caught(Guard.WEB, e)
            WebResourceResponse("text/plain", "utf-8", 502, "Bad Gateway", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
    }

    private fun html(b: ByteArray): WebResourceResponse =
        WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(b))

    /** 화면 글: ('PC 통해서'일 때) PC 화면 → 앱에 든 화면 → 예전에 남겨 둔 PC 화면. 맨 앞에 fetch를 받는 스크립트를 넣어요. */
    private fun page(): ByteArray {
        var b: ByteArray? = null
        if (AppSet.aiWhere == "pc" && Pc.fresh(5_000)) {
            try {
                val r = Pc.call("GET", "/", null, 15_000)
                if (r.ok && r.body.size > 1000) { b = r.body; Sync.savePage(r.body) }
            } catch (e: IOException) { Pc.markDown() }
        }
        if (b == null) b = bundled(ctx)
        if (b == null) b = Sync.storedPage()
        val text = b?.toString(Charsets.UTF_8)
            ?: "<!doctype html><meta charset=utf-8><body style='font-family:sans-serif;padding:24px'>판례보기 화면을 열지 못했어요. 노트앱을 새로 깔아 주세요.</body>"
        val i = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(text)
        val out = if (i != null) text.substring(0, i.range.last + 1) + SHIM + text.substring(i.range.last + 1) else SHIM + text
        return out.toByteArray(Charsets.UTF_8)
    }

    fun close() { pool.shutdown() }
}
