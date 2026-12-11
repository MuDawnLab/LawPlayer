package com.lovemyshelf.lawplayer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64

/**
 * PDF 선택 영역 캡처 이미지의 메모리 임시 저장소(LRU, 최대 12장).
 * 법리 탭·이 법리만 정리 탭 생성 시 디스크 복사 없이 데이터 URL 또는 Bitmap을 전달합니다.
 */
object TempImgs {
    private val map = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 12
    }
    private var seq = 0

    fun put(dataUrl: String): String {
        if (dataUrl.isEmpty()) return ""
        val k = "img" + (++seq) + "_" + (System.currentTimeMillis() and 0xffff)
        synchronized(map) { map[k] = dataUrl }
        return k
    }

    fun get(key: String?): String {
        val k = key?.takeIf { it.isNotEmpty() } ?: return ""
        return synchronized(map) { map[k] ?: "" }
    }

    fun decodeBitmap(dataUrl: String?): Bitmap? {
        if (dataUrl.isNullOrBlank()) return null
        val comma = dataUrl.indexOf(',')
        val b64 = if (comma >= 0) dataUrl.substring(comma + 1) else dataUrl
        return try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        }
    }
}
