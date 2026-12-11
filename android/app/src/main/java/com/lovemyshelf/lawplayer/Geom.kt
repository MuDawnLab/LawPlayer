package com.lovemyshelf.lawplayer

import kotlin.math.floor
import kotlin.math.min

/**
 * 한 쪽의 좌표 바꾸기.
 * - user: PDF 안의 좌표(왼쪽 아래가 원점, 위로 갈수록 y가 커짐)
 * - display: 화면에 보이는 방향의 쪽 좌표(왼쪽 위가 원점, 단위는 pt)
 * 안드로이드 PdfRenderer(PDFium)가 쪽을 그리는 방식과 맞춰요:
 * 보이는 상자는 CropBox(MediaBox와 겹치는 곳), /Rotate는 시계 방향, 크기는 소수점 아래를 버림.
 */
class PageGeom(
    val llx: Float, val lly: Float, val urx: Float, val ury: Float, rotate: Int
) {
    val rot: Int = ((rotate % 360) + 360) % 360 / 90 * 90
    private val cw = (urx - llx).coerceAtLeast(1f)
    private val ch = (ury - lly).coerceAtLeast(1f)
    private val rotW = if (rot % 180 == 0) cw else ch
    private val rotH = if (rot % 180 == 0) ch else cw
    val dispW: Float = floor(rotW).coerceAtLeast(1f)
    val dispH: Float = floor(rotH).coerceAtLeast(1f)
    private val sx = dispW / rotW
    private val sy = dispH / rotH

    /** 굵기 같은 값의 기준: A4 폭(595pt)일 때 1. 쪽이 작으면 그만큼 줄여요. */
    val widthUnit: Float = min(dispW, dispH) / 595f

    fun toDisp(ux: Float, uy: Float, out: FloatArray, off: Int = 0) {
        when (rot) {
            90 -> { out[off] = (uy - lly) * sx; out[off + 1] = (ux - llx) * sy }
            180 -> { out[off] = (urx - ux) * sx; out[off + 1] = (uy - lly) * sy }
            270 -> { out[off] = (ury - uy) * sx; out[off + 1] = (urx - ux) * sy }
            else -> { out[off] = (ux - llx) * sx; out[off + 1] = (ury - uy) * sy }
        }
    }

    fun toUser(px: Float, py: Float, out: FloatArray, off: Int = 0) {
        val qx = px / sx
        val qy = py / sy
        when (rot) {
            90 -> { out[off] = llx + qy; out[off + 1] = lly + qx }
            180 -> { out[off] = urx - qx; out[off + 1] = lly + qy }
            270 -> { out[off] = urx - qy; out[off + 1] = ury - qx }
            else -> { out[off] = llx + qx; out[off + 1] = ury - qy }
        }
    }

    /** display 길이 하나가 user 길이로 얼마인지(굵기 바꿀 때). */
    val userPerDisp: Float = 2f / (sx + sy)

    /** 여러 점(x,y,x,y,...)을 한꺼번에 바꿔요. */
    fun pointsToUser(src: FloatArray): FloatArray {
        val out = FloatArray(src.size)
        var i = 0
        while (i + 1 < src.size) { toUser(src[i], src[i + 1], out, i); i += 2 }
        return out
    }

    fun pointsToDisp(src: FloatArray): FloatArray {
        val out = FloatArray(src.size)
        var i = 0
        while (i + 1 < src.size) { toDisp(src[i], src[i + 1], out, i); i += 2 }
        return out
    }
}

/** 화면 쪽에서 쓰는 한 쪽의 정보(문서 공간 안 자리). */
class PageInfo(val index: Int, val w: Float, val h: Float, val widthUnit: Float) {
    var left = 0f
    var top = 0f
}
