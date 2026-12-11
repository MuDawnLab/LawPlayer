package com.lovemyshelf.lawplayer

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.io.RandomAccessRead
import com.tom_roush.pdfbox.io.ScratchFile
import com.tom_roush.pdfbox.pdfparser.PDFParser
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap

/**
 * PDF를 열 때 객체를 다 풀지 않는 파서.
 *
 * PDFBox는 파일을 열면서 /Root에서 닿는 객체를 전부 램에 풀어 놓아요
 * (PDFParser.initialParse 안의 parseDictObjects). 쪽이 많고 객체가 수십만 개인 PDF는 그 자리가
 * 몇백 MB가 되어서 앱이 쓸 수 있는 메모리를 넘겨요. 709MB·484쪽·객체 203,190개인 PDF는
 * 그 방식으로 열려면 896MB가 필요했고(768MB에서는 멈췄어요) 안드로이드 한도로는 닿을 수 없는 값이에요.
 *
 * 이 파서는 열 때 파일 끝의 목차(xref)와 /Root, 쪽나무 뿌리만 읽고, 나머지는 쓸 때 그 객체만
 * 파일에서 읽어 와요(need). 같은 PDF가 64MB로도 열려요. 다른 뷰어가 큰 PDF를 빨리 여는 것과 같은 길이에요.
 *
 * 저장(덧붙여 쓰기)은 참조를 참조로 그대로 다시 쓰기 때문에 안 풀린 객체가 있어도 그대로 돼요.
 */
class LazyPdfParser(src: RandomAccessRead, scratch: ScratchFile) : PDFParser(src, "", scratch) {

    /** 지금까지 파일에서 읽어 푼 객체 수 */
    var resolved = 0
        private set

    override fun initialParse() {
        val trailer = retrieveTrailer()
        val root = parseTrailerValuesDynamically(trailer) as? COSDictionary
            ?: throw IOException("PDF 목차(Root)를 찾지 못했어요.")
        if (isLenient && !root.containsKey(COSName.TYPE)) root.setItem(COSName.TYPE, COSName.CATALOG)
        // 원래 PDFBox는 여기서 parseDictObjects(root)로 객체를 전부 풀어요. 그 줄을 빼고 쪽나무 뿌리만 풀어요.
        need(root.getItem(COSName.PAGES))
        checkPages(root)
        if (root.getDictionaryObject(COSName.PAGES) == null) throw IOException("PDF에 쪽나무가 없어요.")
        document.setDecrypted()
        initialParseDone = true
    }

    /** 이 객체 하나만 파일에서 읽어 풀어요(이미 풀려 있으면 그대로 돌려줘요). */
    fun need(b: COSBase?): COSBase? {
        if (b !is COSObject) return b
        if (b.getObject() == null) {
            parseObjectDynamically(b, false)
            resolved++
        }
        return b.getObject()
    }

    /**
     * 이 아래로 전부 필요할 때만 써요(한 쪽의 글자 층처럼). 쪽 하나씩 부르면 쓰는 메모리가 그 쪽만큼이에요.
     * 쪽나무 전체에 쓰면 처음 방식과 같아지니 쓰지 않아요.
     */
    fun needDeep(b: COSBase?) {
        val seen: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        walk(b, 0, seen)
    }

    private fun walk(b: COSBase?, depth: Int, seen: MutableSet<COSBase>) {
        if (b == null || depth > 24) return
        val v = try { need(b) } catch (e: Exception) { null } ?: return
        if (!seen.add(v)) return
        when (v) {
            is COSArray -> for (i in 0 until v.size()) walk(v.get(i), depth + 1, seen)
            is COSDictionary -> for (x in ArrayList(v.values)) walk(x, depth + 1, seen)
            else -> {}
        }
    }
}
