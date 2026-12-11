package com.lovemyshelf.lawplayer

import android.annotation.TargetApi
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.MotionPredictor

/** 펜 끝이 갈 곳을 조금 앞서 그려서 선이 펜을 덜 늦게 따라오게 해요(안드로이드 14부터). 저장에는 쓰지 않아요. */
class Predictor(ctx: Context) {
    private val impl: Any? = if (Build.VERSION.SDK_INT >= 34) Impl34(ctx) else null

    fun record(e: MotionEvent) {
        if (Build.VERSION.SDK_INT >= 34) (impl as Impl34).record(e)
    }

    /** 앞선 점들(화면 좌표 x,y,x,y...). 없으면 null */
    fun predict(pointerId: Int): FloatArray? {
        if (Build.VERSION.SDK_INT >= 34) return (impl as Impl34).predict(pointerId)
        return null
    }

    @TargetApi(34)
    private class Impl34(ctx: Context) {
        private val p = MotionPredictor(ctx)
        private var ok = false

        fun record(e: MotionEvent) {
            if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                ok = try { p.isPredictionAvailable(e.deviceId, e.source) } catch (x: Throwable) { false }
            }
            if (!ok) return
            try { p.record(e) } catch (x: Throwable) { ok = false }
        }

        fun predict(pointerId: Int): FloatArray? {
            if (!ok) return null
            // System.nanoTime은 안드로이드에서 uptimeMillis와 같은 시계(CLOCK_MONOTONIC)를 나노초로 줘요.
            val ev = try { p.predict(System.nanoTime()) } catch (x: Throwable) { null } ?: return null
            try {
                var i = ev.findPointerIndex(pointerId)
                if (i < 0) i = 0
                val n = ev.historySize
                val out = FloatArray((n + 1) * 2)
                for (h in 0 until n) { out[2 * h] = ev.getHistoricalX(i, h); out[2 * h + 1] = ev.getHistoricalY(i, h) }
                out[2 * n] = ev.getX(i); out[2 * n + 1] = ev.getY(i)
                return out
            } finally {
                ev.recycle()
            }
        }
    }
}
