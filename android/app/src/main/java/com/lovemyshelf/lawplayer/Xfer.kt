package com.lovemyshelf.lawplayer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 자료 보내기·받기: PC와 태블릿은 저절로 맞추지 않고, 사용자가 누를 때만 주고받아요. 판례보기.pyw의 xfer_* 와 같은 파일 모양이에요.
 * 한 파일(zip): meta.json(어디서·언제, 파일마다 수정 시각, 화면 설정) + cache/(답·판결문·형광펜·문장 고침·AI 채팅·프로젝트·올린 파일 사본·그림) + paper/(종이 묶음 글).
 * AI 키·법제처 키·ChatGPT 로그인·사용량은 넣지 않아요.
 * 받을 때: 같은 파일은 나중 것이 앞서요(답 안의 at, 없으면 수정 시각). 질문 대화는 양쪽 질문을 모두 남겨요. 종이 묶음 글은 나중에 고친 쪽을 남기고,
 * 바뀌는 태블릿 글은 paper-before-import에 남겨 둬요. 지우는 것은 없어요.
 * 같은 와이파이: PC 화면의 QR을 카메라 앱으로 찍으면(앱은 카메라 권한을 묻지 않아요) 그 사진에서 주소를 읽어(ZXing) 태블릿 자료를 올리고 PC 자료를 받아요.
 */
object Xfer {
    private val lock = Any()
    private val NAME = Regex("(?:ai(?:-[a-z]+)?-(?:prec|detc|net)-[0-9a-f]+(?:-[0-9a-z]{1,16})?|ai-(?:ask|law)-\\d{8}-\\d{6}-\\d{3}" +
            "|(?:hl|edits)-[0-9A-Za-z가-힣]+|recent|(?:prec|detc)-\\d+|net-[0-9a-f]{16}(?:-fail)?" +
            "|lower-(?:prec|detc|net)-[0-9a-f]+|(?:art|lawver|lawchg)-[0-9A-Za-z가-힣·_\\-]+" +
            "|ai-(?:lawtab|doctab)-[0-9a-f]{16}|lawwhy-\\d+-\\d+)\\.json" +
            "|(?:chat|proj)-\\d{8}-\\d{6}-\\d{3}\\.json" +
            "|ai-law-img-[0-9a-f]{20}\\.(?:png|jpg|gif|webp)" +
            "|ai-law-file-[0-9a-f]{20}\\.(?:pdf|txt|png|jpg)")
    private val SKIP = setOf("usage.json", "paper.json")
    private val CONV = Regex("ai-(?:ask|law)-\\d.*")
    private val CHAT = Regex("chat-\\d.*")
    private val PAPER_ANS = Regex("ai-paper-(prec|detc|net)-([0-9a-f]+)\\.json")

    fun okName(n: String) = !n.contains("..") && !n.contains("/") && !n.contains("\\") && n !in SKIP && NAME.matches(n)

    /** 이 태블릿의 자료를 한 파일(zip)로 */
    fun pack(): ByteArray {
        val bo = ByteArrayOutputStream()
        val m = JSONObject()
        ZipOutputStream(bo).use { z ->
            for (f in (Panrye.cache.listFiles() ?: emptyArray()).sortedBy { it.name }) {
                if (!f.isFile || !okName(f.name)) continue
                val data = try { f.readBytes() } catch (e: IOException) { continue }
                z.putNextEntry(ZipEntry("cache/" + f.name)); z.write(data); z.closeEntry()
                m.put("cache/" + f.name, f.lastModified())
            }
            for (n in PPaper.NAMES) {
                val f = PPaper.path(n)
                if (!f.isFile) continue
                z.putNextEntry(ZipEntry("paper/$n.md")); z.write(f.readBytes()); z.closeEntry()
                m.put("paper/$n.md", f.lastModified())
            }
            val meta = JSONObject().put("app", "Law Player").put("kind", "law-player-data").put("v", 1).put("from", "tablet")
                .put("at", System.currentTimeMillis()).put("m", m)
            val ps = Panrye.prepsetLoad()
            if (ps.optJSONObject("set") != null) meta.put("prepset", ps)
            z.putNextEntry(ZipEntry("meta.json")); z.write(meta.toString().toByteArray(Charsets.UTF_8)); z.closeEntry()
        }
        return bo.toByteArray()
    }

    /** 같은 대화를 양쪽에서 이어 물었을 때: 두 쪽 질문을 모두 남겨요(pyw sync_turns) */
    private fun turns(old: JSONObject, new: JSONObject): JSONObject {
        val keep = JSONObject((if (new.optDouble("at", 0.0) >= old.optDouble("at", 0.0)) new else old).toString())
        val seen = HashSet<String>()
        val all = ArrayList<JSONObject>()
        for (src in listOf(old, new)) {
            val a = src.optJSONArray("turns") ?: continue
            for (i in 0 until a.length()) {
                val t = a.optJSONObject(i) ?: continue
                if (seen.add(Py.s(t.opt("at")) + "\u0000" + Py.s(t.opt("q")) + "\u0000" + Py.s(t.opt("a")).take(200))) all.add(t)
            }
        }
        all.sortBy { it.optDouble("at", 0.0) }
        keep.put("turns", JSONArray(all))
        keep.put("at", maxOf(old.optDouble("at", 0.0), new.optDouble("at", 0.0)).let { if (it == Math.floor(it)) it.toLong() else it })
        val made = listOf(old.opt("created"), new.opt("created")).filter { it != null && it != JSONObject.NULL && Py.s(it).isNotEmpty() }
        if (made.isNotEmpty()) keep.put("created", made.minByOrNull { Py.s(it).toDoubleOrNull() ?: 0.0 })
        return keep
    }

    /** 같은 채팅을 두 기기에서 이어 물었을 때: 양쪽 질문·답(node)을 모두 남기고, 이름·고정 같은 나머지는 나중에 고친 쪽을 따라요 */
    private fun chatMerge(old: JSONObject, new: JSONObject): JSONObject {
        val newer = new.optDouble("at", 0.0) >= old.optDouble("at", 0.0)
        val keep = JSONObject((if (newer) new else old).toString())
        val byId = LinkedHashMap<String, JSONObject>()
        for (src in if (newer) listOf(old, new) else listOf(new, old)) {
            val a = src.optJSONArray("nodes") ?: continue
            for (i in 0 until a.length()) {
                val n = a.optJSONObject(i) ?: continue
                val id = n.optString("id")
                val prev = byId[id]
                // 같은 node면 답이 끝난 쪽, 둘 다 끝났으면 나중 것을 남겨요
                if (prev == null || (prev.optString("state") != "ok" && n.optString("state") == "ok") ||
                    (prev.optString("state") == n.optString("state") && n.optDouble("at", 0.0) >= prev.optDouble("at", 0.0))) byId[id] = n
            }
        }
        val all = byId.values.sortedBy { it.optDouble("at", 0.0) }
        keep.put("nodes", JSONArray(all))
        keep.put("at", maxOf(old.optDouble("at", 0.0), new.optDouble("at", 0.0)))
        return keep
    }

    /** 받은 cache 파일 하나(pyw sync_put_one): 1 바뀜, 0 같음, -1 이 태블릿 것이 더 새것 */
    private fun putOne(name: String, data: ByteArray, m: Long): Int {
        val f = File(Panrye.cache, name)
        val old = if (f.exists()) f.readBytes() else null
        if (old != null && old.contentEquals(data)) return 0
        var new = data
        if (old != null) {
            if (!name.endsWith(".json")) return 0   // 그림은 이름이 내용 해시라 같은 이름이면 같은 그림
            val nj = try { JSONObject(String(data, Charsets.UTF_8)) } catch (e: Exception) { throw IllegalArgumentException("$name: 파일 모양이 맞지 않아요.") }
            val oj = try { JSONObject(String(old, Charsets.UTF_8)) } catch (e: Exception) { null }
            if (oj != null) {
                if (CONV.matches(name)) new = turns(oj, nj).toString().toByteArray(Charsets.UTF_8)
                else if (CHAT.matches(name)) new = chatMerge(oj, nj).toString().toByteArray(Charsets.UTF_8)
                else if (oj.has("at") || nj.has("at")) { if (nj.optDouble("at", 0.0) <= oj.optDouble("at", 0.0)) return -1 }
                else if (m <= f.lastModified()) return -1
            } else if (m <= f.lastModified()) return -1
        } else if (name.endsWith(".json")) {
            try { JSONObject(String(data, Charsets.UTF_8)) } catch (e: Exception) { throw IllegalArgumentException("$name: 파일 모양이 맞지 않아요.") }
        }
        Py.writeBytes(f, new)
        PAPER_ANS.matchEntire(name)?.let { pm ->   // 다른 기기에서 판례를 열어 만든 종이 묶음 답: 이 태블릿 종이 묶음 후보에 넣어요
            try { Py.readJson(f)?.let { PPaper.soon("${pm.groupValues[1]}:${pm.groupValues[2]}", it) } } catch (e: Exception) { }
        }
        return 1
    }

    /** 받은 자료 파일을 이 태블릿에 넣어요 */
    fun importZip(data: ByteArray): JSONObject {
        val entries = LinkedHashMap<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(data)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val b = readAll(z, 64L * 1024 * 1024)
                    entries[e.name] = b
                }
            }
        } catch (e: IOException) { throw IllegalArgumentException("Law Player 자료 파일이 아니에요.") }
        val meta = try { JSONObject(String(entries["meta.json"] ?: throw IllegalArgumentException("x"), Charsets.UTF_8)) }
            catch (e: Exception) { throw IllegalArgumentException("Law Player 자료 파일이 아니에요(meta.json이 없어요).") }
        if (meta.optString("kind") != "law-player-data") throw IllegalArgumentException("Law Player 자료 파일이 아니에요.")
        val mt = meta.optJSONObject("m") ?: JSONObject()
        var changed = 0; var kept = 0
        val errs = JSONArray()
        val res = synchronized(lock) {
            for ((n, b) in entries) {
                try {
                    if (n.startsWith("cache/")) {
                        val name = n.substring(6)
                        if (!okName(name)) continue
                        when (putOne(name, b, mt.optLong(n, 0))) { 1 -> changed++; -1 -> kept++ }
                    } else if (n.startsWith("paper/") && n.endsWith(".md")) {
                        when (PPaper.importMd(n.substring(6, n.length - 3), b, mt.optLong(n, 0))) { 1 -> changed++; -1 -> kept++ }
                    }
                } catch (e: Exception) { if (errs.length() < 5) errs.put("$n: ${Py.msg(e)}") }
            }
            var setNew = false
            val ps = meta.optJSONObject("prepset")
            if (ps?.optJSONObject("set") != null) {
                val mine = Panrye.prepsetLoad()
                // 더 새 설정을 받으면 그 가운데 화면이 쓰는 AI 설정(답할 AI·지침·내 버튼 등)을 받은 것으로 바꿔요.
                // 글자 크기 같은 보기 모양은 이 기기 것 그대로예요. 설정 파일의 시각은 받은 파일의 시각으로 적어 둬서
                // 같은 파일을 다시 읽거나 보낸 쪽에 되돌려 줄 때 또 바꾸지 않아요.
                if (ps.optDouble("at", 0.0) > mine.optDouble("at", 0.0)) {
                    LawSet.applyImportedSet(ps.getJSONObject("set"))
                    val keep = Panrye.prepsetLoad().optJSONObject("set") ?: mine.optJSONObject("set")
                    if (keep != null) Py.write(File(Panrye.root, "prepset.json"), JSONObject().put("at", ps.opt("at")).put("set", keep).toString())
                    setNew = true
                }
            }
            JSONObject().put("ok", true).put("changed", changed).put("kept", kept).put("errors", errs)
                .put("from", meta.optString("from")).put("at", meta.opt("at") ?: 0).put("set", setNew)
        }
        // 예전 모양의 형광펜·어구 고침 파일이 들어왔으면 지금 모양으로 옮겨요(이미 지금 모양이면 아무것도 안 해요).
        try { LawMigrate.migrateFiles() } catch (_: Throwable) {}
        // 받은 채팅·프로젝트를 목록에 다시 읽어요
        try { Chats.reload() } catch (_: Throwable) {}
        return res
    }

    /** 파일 이름(태블릿에서 만든 것은 'PC'를 넣지 않아요. PC 화면이 이름으로 태블릿 파일을 가려요) */
    fun fileName(): String = BuildConfig.XFER_FILE_PREFIX + " " + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".zip"

    // ───────── QR(같은 와이파이) ─────────

    /** 찍은 사진에서 QR 글을 읽어요. 못 읽으면 null */
    fun readQr(photo: ByteArray): String? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photo, 0, photo.size, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > 2000) s *= 2
        val bmp = BitmapFactory.decodeByteArray(photo, 0, photo.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        try {
            for (target in listOf(0, 1400, 900)) {
                val b = if (target == 0 || maxOf(bmp.width, bmp.height) <= target) bmp
                    else Bitmap.createScaledBitmap(bmp, bmp.width * target / maxOf(bmp.width, bmp.height), bmp.height * target / maxOf(bmp.width, bmp.height), true)
                val px = IntArray(b.width * b.height)
                b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")
                val r = try { MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, px))), hints) } catch (e: Exception) { null }
                if (b !== bmp) b.recycle()
                if (r != null) return r.text
            }
        } finally { bmp.recycle() }
        return null
    }

    private val QR_URL = Regex("http://(?:10|127|172|192|169)\\.[0-9.]{3,15}:\\d{2,5}/x/[A-Za-z0-9_\\-]{16,64}")

    fun qrOk(t: String) = QR_URL.matches(t.trim())

    private fun http(method: String, url: String, body: ByteArray?, timeout: Int): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 8000; c.readTimeout = timeout; c.useCaches = false
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/zip")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val b = (if (code in 200..299) c.inputStream else c.errorStream)?.use { readAll(it, 600L * 1024 * 1024) } ?: ByteArray(0)
            if (code == 403) throw IOException("PC가 받지 않았어요. PC 화면의 QR이 닫혔거나 10분이 지났어요. PC에서 QR을 다시 띄워 주세요.")
            if (code !in 200..299) throw IOException("PC가 답하지 못했어요(${code}). " + (try { JSONObject(String(b, Charsets.UTF_8)).optString("error") } catch (e: Exception) { "" }))
            return b
        } finally { c.disconnect() }
    }

    /** QR 주소로 PC와 주고받아요: 태블릿 자료 올리기 → PC 자료 받기. 사람이 읽을 결과 글을 돌려줘요. */
    fun exchange(base0: String): String {
        val base = base0.trim().trimEnd('/')
        try { http("GET", "$base/ping", null, 8000) }
        catch (e: IOException) { throw IOException("PC에 닿지 못했어요. 태블릿과 PC가 같은 와이파이에 있는지, PC 화면에 QR이 떠 있는지 봐 주세요. (${Py.msg(e)})") }
        val mine = pack()
        val put = JSONObject(String(http("POST", "$base/put", mine, 600_000), Charsets.UTF_8))
        val got = importZip(http("GET", "$base/pack", null, 600_000))
        return "보냈어요: PC에서 바뀐 것 ${put.optInt("changed")}개, PC 것이 더 새것이라 그대로 둔 것 ${put.optInt("kept")}개. " +
            "받았어요: 이 태블릿에서 바뀐 것 ${got.optInt("changed")}개, 태블릿 것이 더 새것이라 그대로 둔 것 ${got.optInt("kept")}개."
    }

    fun exportText(sizeBytes: Int, isPublic: Boolean = AppEdition.isPublic): String {
        val kb = (sizeBytes + 1023) / 1024
        return if (isPublic) {
            "백업 파일을 내보냈습니다(${kb}KB). 나중에 '설정 및 설명'의 백업 · 복원에서 [파일에서 불러오기]로 복원할 수 있습니다."
        } else {
            "내보냈어요(${kb}KB). PC 판례보기의 설정 ▸ 자세히 ▸ [파일에서 받기]로 이 파일을 골라 주세요."
        }
    }

    fun importText(r: JSONObject): String {
        val e = r.optJSONArray("errors")
        return "받았어요: 바뀐 것 ${r.optInt("changed")}개, 이 태블릿 것이 더 새것이라 그대로 둔 것 ${r.optInt("kept")}개." +
            (if (r.optBoolean("set")) " 화면 설정도 받은 것으로 바꿨어요." else "") +
            (if (e != null && e.length() > 0) " 못 넣은 것: ${e.optString(0)}" else "")
    }
}
