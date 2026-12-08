package com.lovemyshelf.noteplayer

import android.graphics.RectF

/**
 * 주석 바꾸기 한 건. 화면 모델과 PDF(문서 스레드) 양쪽에 같은 것을 적용해요.
 * 좌표는 display 좌표.
 */
sealed class Op

/** 새로 만든 주석(a는 사본이라 화면 쪽에서 더 바꾸지 않음) */
class OpAdd(val a: Annot) : Op()
class OpRemove(val id: Int) : Op()
class OpRestore(val id: Int) : Op()
class OpColor(val id: Int, val color: Int) : Op()
class OpPaths(val id: Int, val paths: Array<FloatArray>) : Op()
class OpMove(val id: Int, val dx: Float, val dy: Float) : Op()
class OpRect(val id: Int, val rect: RectF) : Op()
class OpText(val id: Int, val text: String, val rect: RectF?) : Op()
/** 형광펜·밑줄의 띠(네 점씩, display 좌표)를 바꿔요 */
class OpQuads(val id: Int, val quads: Array<FloatArray>) : Op()
/** 만든 이(/T). AI가 칠한 것은 "AI", 사용자가 고친 뒤에는 "" */
class OpAuthor(val id: Int, val author: String) : Op()

/** 되돌리기 한 칸 */
class UndoEntry(val undo: List<Op>, val redo: List<Op>)
