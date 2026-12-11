package com.lovemyshelf.lawplayer

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 열쇠 보관함: 클로드·OpenAI·제미나이·딥시크 API 키, 법제처 키, ChatGPT 로그인 토큰을 이 태블릿 안에만 둬요.
 * 잠그는 열쇠(AES-256, GCM)는 Android Keystore 안에서 만들어 밖으로 나오지 않고, 잠근 글만 앱 설정 파일(keys)에 둬요.
 * PC·GitHub·기록(로그)·화면 그림으로 보내지 않아요. 화면에는 끝 네 자만 보여요. 앱은 백업하지 않아요(allowBackup=false).
 */
object Keys {
    const val CLAUDE = "claude"
    const val OPENAI = "openai"
    const val LAW = "law"
    const val GPT = "gpt"   // ChatGPT 로그인 기록(JSON: 계정마다 발급받은 client_id, 토큰, 받은 권한)
    const val GEMINI = "gemini"     // 제미나이 API 키
    const val DEEPSEEK = "deepseek" // 딥시크 API 키
    const val GROK = "grok"         // Grok (xAI) API 키
    const val OPENROUTER = "openrouter" // OpenRouter API 키

    /** 로컬 단위·Mock 테스트 전용 인메모리 저장소(실행 환경에서는 항상 null) */
    @Volatile internal var testStore: MutableMap<String, String>? = null

    fun customNames(): List<String> {
        testStore?.let { return it.keys.filter { k -> k.startsWith("custom_") }.sorted() }
        synchronized(lock) {
            if (!::p.isInitialized) return emptyList()
            return p.all.keys.filter { it.startsWith("custom_") }.sorted()
        }
    }

    private val ALIAS get() = BuildConfig.KEYSTORE_ALIAS
    private lateinit var p: SharedPreferences
    private val lock = Any()

    fun init(ctx: Context) {
        synchronized(lock) {
            if (!::p.isInitialized) p = ctx.applicationContext.getSharedPreferences("keys", Context.MODE_PRIVATE)
        }
    }

    /**
     * 공개판 1.x가 값을 잠글 때 쓴 Keystore 별칭이에요. 2.0부터 별칭이 바뀌어서, 1.x에서 넣은 API 키와 ChatGPT 로그인은
     * 처음 읽을 때 이 별칭의 열쇠로 한 번 풀고 지금 별칭으로 다시 잠가 둬요. 개인용 앱에는 해당하지 않아요.
     */
    private val OLD_ALIAS: String? get() = if (AppEdition.isPublic) "noteplayer-keys" else null

    /** 시험 전용: 별칭마다 쓸 열쇠(실행 환경에서는 늘 null이라 Android Keystore를 써요) */
    @Volatile internal var testKeys: MutableMap<String, SecretKey>? = null

    /** 그 별칭의 열쇠가 있으면 돌려줘요. 없으면 만들지 않고 null이에요. */
    private fun findKey(alias: String): SecretKey? {
        testKeys?.let { return it[alias] }
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun secret(): SecretKey {
        testKeys?.let { m -> return m.getOrPut(ALIAS) { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() } }
        findKey(ALIAS)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return g.generateKey()
    }

    /** 앞 12바이트가 IV인 잠근 값을 그 열쇠로 풀어요. 풀 수 없으면 null. */
    private fun open(raw: ByteArray, key: SecretKey): String? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw, 0, 12))
        String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    /** 잠근 값을 풀어 돌려줘요. 없거나 풀 수 없으면 "". */
    fun get(name: String): String {
        testStore?.let { return it[name].orEmpty() }
        synchronized(lock) {
            if (!::p.isInitialized) return ""
            val s = p.getString(name, null) ?: return ""
            val raw = try { Base64.decode(s, Base64.NO_WRAP) } catch (e: Exception) { return "" }
            (try { open(raw, secret()) } catch (e: Exception) { null })?.let { return it }
            // 1.x에서 잠근 값이면 옛 열쇠로 풀고 지금 열쇠로 다시 잠가요(다음부터는 위에서 바로 풀려요)
            val old = OLD_ALIAS ?: return ""
            val v = (try { findKey(old) } catch (e: Exception) { null })?.let { open(raw, it) } ?: return ""
            try { put(name, v) } catch (e: Exception) { }
            return v
        }
    }

    /** 잠가서 둬요. 빈 값이면 지워요. */
    fun put(name: String, value: String) {
        testStore?.let { st ->
            if (value.isEmpty()) st.remove(name) else st[name] = value
            return
        }
        synchronized(lock) {
            if (!::p.isInitialized) return
            if (value.isEmpty()) { p.edit().remove(name).commit(); return }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, secret())
            val iv = c.iv
            val ct = c.doFinal(value.toByteArray(Charsets.UTF_8))
            p.edit().putString(name, Base64.encodeToString(iv + ct, Base64.NO_WRAP)).commit()
        }
    }

    /**
     * 튕김 기록에서 지울 값들. 튕기는 순간에 불려서 잠금을 기다리지 않고 읽기만 해요.
     * 잠그는 열쇠가 없으면 새로 만들지 않아요. 실패하면 빈 목록이에요. 이 값은 화면·파일·PC로 내보내지 않아요.
     */
    fun valuesForScrub(): List<String> {
        val out = ArrayList<String>()
        try {
            if (!::p.isInitialized) return out
            val names = p.all.keys.filter { p.contains(it) }
            if (names.isEmpty()) return out
            val keys = listOfNotNull(ALIAS, OLD_ALIAS).mapNotNull { a -> try { findKey(a) } catch (e: Throwable) { null } }
            if (keys.isEmpty()) return out
            for (n in names) {
                try {
                    val raw = Base64.decode(p.getString(n, null) ?: continue, Base64.NO_WRAP)
                    keys.firstNotNullOfOrNull { k -> open(raw, k) }?.let { out.add(it) }
                } catch (e: Throwable) { }
            }
        } catch (e: Throwable) { }
        return out
    }

    fun has(name: String) = get(name).isNotEmpty()

    /** 화면에 보일 끝 네 자(다섯 자보다 짧으면 보이지 않아요) */
    fun last4(name: String): String {
        val v = get(name)
        return if (v.length <= 4) "" else v.takeLast(4)
    }

    fun clear(name: String) = put(name, "")
}
