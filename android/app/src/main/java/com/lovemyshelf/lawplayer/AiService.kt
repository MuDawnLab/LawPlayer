package com.lovemyshelf.lawplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * 노트앱이 앞(화면에 보임)에 있는지. MainActivity의 onStart·onStop이 정해요.
 * 안드로이드 15부터는 앱이 뒤로 가면 인터넷 요청이 오류로 막혀요(공식 문서 behavior-changes-all, 모든 앱).
 */
object AppFront {
    @Volatile var on = false
        private set
    /** 앞·뒤가 마지막으로 바뀐 때 */
    @Volatile var changedAt = 0L
        private set
    @Volatile var app: Context? = null
        private set

    fun init(ctx: Context) { app = ctx.applicationContext }

    fun set(v: Boolean) { on = v; changedAt = System.currentTimeMillis() }

    /** 앞에 온 지 ms보다 오래됐는지(돌아온 바로 뒤에는 인터넷이 다시 열리는 데 잠깐 걸릴 수 있어요) */
    fun steady(ms: Long) = on && System.currentTimeMillis() - changedAt >= ms

    /** 화면이 켜져 있는지 */
    fun screenOn(): Boolean = try { (app?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true } catch (e: Throwable) { true }
}

/** 지금 인터넷 길(끊겼을 때 기록에 남겨요). 주소·이름은 넣지 않고 길 번호와 종류만 */
object NetNow {
    private fun cm(): ConnectivityManager? = try { AppFront.app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager } catch (e: Throwable) { null }

    /** 길 번호(바뀌었는지 견줄 때) */
    fun id(): String = try { cm()?.activeNetwork?.toString() ?: "없음" } catch (e: Throwable) { "?" }

    /** 길 종류: 와이파이, 모바일, VPN(Tailscale 등), 없음 */
    fun kind(): String = try {
        val c = cm()
        val n = c?.activeNetwork
        val caps = if (n != null) c.getNetworkCapabilities(n) else null
        if (caps == null) "없음" else {
            val k = ArrayList<String>()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) k.add("와이파이")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) k.add("모바일")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) k.add("유선")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) k.add("VPN")
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) k.add("인터넷 확인 안 됨")
            k.joinToString("+").ifEmpty { "그 밖" }
        }
    } catch (e: Throwable) { "?" }
}

/**
 * 태블릿에서 AI에게 묻고 있는 일 목록. 앱 안 판례보기의 뒤 일(Jobs)이 시작·끝을 알려요.
 * 하나라도 있으면 전경 서비스(AiService)를 켜서, 다른 앱으로 가거나 화면이 꺼져도 끝까지 받게 해요. 다 끝나면 꺼요.
 */
object AiBusy {
    private val jobs = LinkedHashMap<String, String>()   // 열쇠 → 알림 제목
    private val main = Handler(Looper.getMainLooper())
    /** 처음 AI를 물을 때 알림 권한을 한 번 물어요(MainActivity가 달아요) */
    @Volatile var askPerm: (() -> Unit)? = null

    fun begin(key: String) {
        val first: Boolean
        synchronized(jobs) { first = jobs.isEmpty(); jobs[key] = title(key) }
        if (first) try { askPerm?.invoke() } catch (e: Throwable) { }
        main.post { AiService.update() }
    }

    fun end(key: String) {
        synchronized(jobs) { jobs.remove(key) }
        main.post { AiService.update() }
    }

    fun count(): Int = synchronized(jobs) { jobs.size }

    /** 알림 제목: 가장 먼저 시작한 일 */
    fun first(): String = synchronized(jobs) { jobs.values.firstOrNull() } ?: "AI가 답을 만들고 있어요"

    private fun title(key: String): String = when {
        key.startsWith("ai:") -> "AI가 판례를 읽고 있어요"
        key.startsWith("web:") -> "AI가 판결문을 찾고 있어요"
        key.startsWith("pagemark:") -> "AI가 PDF 쪽을 읽고 있어요"
        key.startsWith("law:") -> "AI가 채팅에 답하고 있어요"
        key.startsWith("ask:") -> "AI가 질문에 답하고 있어요"
        else -> "AI가 답을 만들고 있어요"
    }
}

/**
 * AI 묻는 동안 켜 두는 전경 서비스(종류 dataSync: 공식 문서의 '인터넷으로 데이터 받기').
 * 알림: "AI가 판례를 읽고 있어요 · n건 남았어요". 누르면 노트앱으로 와요. 다 받으면 알림이 사라져요.
 * 알림 권한을 거절해도 서비스는 돌아요(알림 창 대신 작업 관리자에만 보여요, 공식 문서).
 * 뒤에 있을 때는 켤 수 없어서(안드로이드 12+, ForegroundServiceStartNotAllowedException) 앱이 앞에 올 때 켜요.
 * 화면이 꺼져도 CPU가 잠들지 않게 묻는 동안만 가벼운 깨움 잠금(PARTIAL_WAKE_LOCK)을 잡고, 끝나면 바로 놓아요.
 */
class AiService : Service() {
    companion object {
        private const val CH = "ai"
        private const val ID = 2101
        private const val WAKE_MS = 40 * 60 * 1000L   // 한 번 묻기 한도(30분)보다 조금 길게. 다 끝나면 바로 놓아요.
        @Volatile private var me: AiService? = null
        @Volatile private var starting = 0L

        /** 지금 켜져 있는지(끊겼을 때 기록에 남겨요) */
        fun on(): Boolean = me != null

        /** 화면 스레드에서: 할 일이 있으면 켜고 알림 글을 고치고, 없으면 꺼요 */
        fun update() {
            val n = AiBusy.count()
            val s = me
            if (n == 0) { s?.finish(); return }
            if (s != null) { s.refresh(); return }
            if (System.currentTimeMillis() - starting < 10_000) return   // 켜는 중
            if (!AppFront.on) return   // 뒤에서는 켤 수 없어요. 앱이 앞에 오면(onStart) 다시 불러요.
            val ctx = AppFront.app ?: return
            try {
                starting = System.currentTimeMillis()
                ctx.startForegroundService(Intent(ctx, AiService::class.java))
            } catch (e: Throwable) {
                starting = 0L
                Crash.noted("AI 알림(전경 서비스)", e)
            }
        }
    }

    private var wl: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        starting = 0L
        try {
            startForeground(ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: Throwable) {
            // 켜지 못했어요. 묻기는 그대로 해요(앱이 앞에 있으면 끝까지 받아요).
            Crash.noted("AI 알림(전경 서비스)", e)
            stopSelf()
            return START_NOT_STICKY
        }
        me = this
        hold()
        if (AiBusy.count() == 0) finish()
        return START_NOT_STICKY
    }

    /** 안드로이드 15: dataSync는 하루 6시간까지예요. 다 쓰면 불러요(몇 초 안에 멈춰야 해요). 묻기는 이어서 해요. */
    override fun onTimeout(startId: Int, fgsType: Int) { finish() }

    override fun onDestroy() {
        release()
        if (me === this) me = null
        super.onDestroy()
    }

    private fun refresh() {
        hold()
        try { getSystemService(NotificationManager::class.java)?.notify(ID, build()) } catch (e: Throwable) { }
    }

    private fun finish() {
        release()
        if (me === this) me = null
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Throwable) { }
        stopSelf()
    }

    private fun hold() {
        try {
            val w = wl ?: (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, BuildConfig.WAKELOCK_TAG)
                .also { it.setReferenceCounted(false); wl = it }
            w.acquire(WAKE_MS)   // 새 일이 오면 다시 불러 시간을 늘려요
        } catch (e: Throwable) { }
    }

    private fun release() {
        try { wl?.takeIf { it.isHeld }?.release() } catch (e: Throwable) { }
    }

    private fun build(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, "AI 묻기", NotificationManager.IMPORTANCE_LOW).apply {
                description = "AI가 답을 만드는 동안 보여요. 다 받으면 사라져요."
                setShowBadge(false)
            })
        }
        val open = Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = AiBusy.count().coerceAtLeast(1)
        return Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(AiBusy.first())
            .setContentText("${n}건 남았어요. 다른 앱으로 가도 끝까지 받아요.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(pi)
            .build()
    }
}
