package com.lovemyshelf.lawplayer

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 판례 미리 준비 순수 Kotlin 백그라운드 워커.
 * PPrep 대기열에서 판례를 하나씩 받아 PLaw.precedent 조회 -> LawPrompts로 프롬프트 생성 ->
 * PAi.aiRequest(bg=1) 및 Jobs 대기(PPrep.beatNow 주기 갱신) -> PPrep.done 보고를 직접 수행합니다.
 */
object PrepWorker {
    private val running = AtomicBoolean(false)

    /** 미리 준비는 이 기기 안 판례 엔진에서 판례·원심·기출을 받아요. */
    private val LOCAL_SRC = object : LawPrompts.StageSrc {
        override fun search(q: String): JSONArray = PLaw.search(q)
        override fun precedent(id: String): JSONObject = PLaw.precedent(id)
        override fun lower(pid: String): JSONObject = PLaw.lower(pid)
        override fun exam(keywords: JSONArray, type: String): JSONObject {
            val k = if (type in PExam.KINDS) type else ""
            return JSONObject().put("cands", PExam.find(keywords, k)).put("have", PExam.have(k))
        }
    }
    @Volatile private var workerThread: Thread? = null

    fun setRunning(on: Boolean) {
        if (!on) {
            running.set(false)
            try { workerThread?.interrupt() } catch (_: Throwable) {}
            workerThread = null
            return
        }
        if (running.compareAndSet(false, true)) {
            val t = Thread({ loop() }, "prep-worker").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
            workerThread = t
            t.start()
        }
    }

    private fun loop() {
        var lastBeat = System.currentTimeMillis()
        while (running.get()) {
            try {
                val now = System.currentTimeMillis()
                if (now - lastBeat >= 20_000L) {
                    PPrep.beatNow()
                    lastBeat = now
                }
                if (!Panrye.isReady() || Guard.isOff(Guard.PANRYE) || AppSet.aiWhere == "pc") {
                    Thread.sleep(5_000L)
                    continue
                }
                val job = PPrep.next()
                val pid = Py.str(job, "id")
                if (pid.isEmpty()) {
                    Thread.sleep(5_000L)
                    continue
                }
                val (ok, err) = processOne(job)
                PPrep.done(JSONObject().put("id", pid).put("ok", ok).put("err", err))
                lastBeat = System.currentTimeMillis()
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                try { Thread.sleep(5_000L) } catch (_: InterruptedException) { break }
            }
        }
        running.set(false)
    }

    private fun waitJob(res: JSONObject): JSONObject {
        val key = res.optString("job", "")
        if (key.isEmpty() || res.optString("state", "") != "running") return res
        var lastBeat = System.currentTimeMillis()
        while (running.get()) {
            Thread.sleep(2_000L)
            val now = System.currentTimeMillis()
            if (now - lastBeat >= 15_000L) {
                PPrep.beatNow()
                lastBeat = now
            }
            val st = Jobs.state(key)
            when (st.optString("state")) {
                "done" -> return st.optJSONObject("r") ?: JSONObject()
                "error" -> throw IllegalStateException(st.optString("error").ifEmpty { "AI 처리 중 오류가 발생했습니다." })
                "none" -> throw IllegalStateException("백그라운드 작업이 중단되었습니다.")
            }
        }
        throw InterruptedException("중단됨")
    }

    private fun runStageSync(
        pid: String,
        kind: String,
        sub: String,
        extra: JSONObject,
        force: Boolean,
        isPrepFlag: Boolean,
        provider: String,
        models: JSONObject,
        par: Int
    ): JSONObject {
        val req = JSONObject(extra.toString())
        req.put("id", pid)
        req.put("kind", kind)
        if (sub.isNotEmpty()) req.put("sub", sub)
        req.put("run", true)
        req.put("force", force)
        req.put("bg", 1)
        req.put("prep", if (isPrepFlag) 1 else 0)
        if (!req.has("provider")) req.put("provider", provider)
        if (!req.has("models")) req.put("models", models)
        req.put("par", par)
        req.put("v", LawPrompts.AI_V)
        val initial = PAi.aiRequest(req)
        return waitJob(initial)
    }

    private fun checkStageCached(pid: String, kind: String, sub: String): JSONObject? {
        val req = JSONObject().put("id", pid).put("kind", kind).put("run", false)
        if (sub.isNotEmpty()) req.put("sub", sub)
        val r = PAi.aiRequest(req)
        return if (r.optString("status") == "ok") r else null
    }

    private fun processOne(job: JSONObject): Pair<Boolean, String> {
        val pid = Py.str(job, "id")
        val no = Py.str(job, "no")
        val jobKind = Py.str(job, "kind").ifEmpty { "prep" }
        val paperAllowed = job.opt("paper") != false
        val since = job.optLong("since", 0L)
        val isPrepFlag = !(jobKind == "again" && paperAllowed)

        // AI가 꺼져 있으면 판결문만 받아 둬요
        LawSet.init()
        val data = try {
            PLaw.precedent(pid)
        } catch (e: Throwable) {
            return Pair(false, Py.msg(e))
        }
        PPrep.beatNow()

        if (!LawSet.isAiEnabled()) return Pair(true, "")

        val prepCase = LawPrompts.prepareCase(pid, data, no)
        val provider = LawSet.effectiveProvider()
        val models = LawSet.aiModelsJson()
        val par = LawSet.par
        val forceAll = (jobKind == "again")

        val activeKeys = LawPrompts.activeRunKeys()
        val maxStep = LawSet.stepCount()
        val doneRes = ConcurrentHashMap<String, JSONObject>()
        val errors = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
        // 일마다 한 번만 해요. 같은 일을 두 곳에서 기다리면(같은 단계의 두 일이 같은 앞 일을 부를 때) 먼저 시작한 것을 기다려요.
        val lock = Any()
        val tasks = HashMap<String, CompletableFuture<Boolean>>()

        fun alreadyNewEnough(k: String): Boolean {
            val sub = if (LawPrompts.isMyKey(k)) k.removePrefix("my_") else ""
            val kind = if (LawPrompts.isMyKey(k)) "my" else k
            val cached = checkStageCached(pid, kind, sub) ?: return false
            doneRes[k] = cached
            if (!forceAll) return true
            return since > 0L && cached.optLong("at", 0L) >= since
        }

        lateinit var ensureStage: (String) -> Boolean
        fun doStage(k: String): Boolean {
            if (!running.get()) return false
            if (BuildConfig.IS_PUBLIC && k in LawPrompts.BAR_ONLY_KEYS) return true
            if (alreadyNewEnough(k)) return true
            // 앞 일이 없으면 먼저 하고, 앞 일을 하지 못했으면 이 일은 하지 않아요(판례를 열 때와 같이 그 자리 단추로 남아요)
            for (dep in LawPrompts.RUN_NEED[k].orEmpty()) {
                if (!ensureStage(dep)) return false
            }
            val markRes = doneRes["mark"]?.optJSONObject("result")
            val factsRes = doneRes["facts"]?.optJSONObject("result")
            return try {
                val kind = if (LawPrompts.isMyKey(k)) "my" else k
                val sub = if (LawPrompts.isMyKey(k)) k.removePrefix("my_") else ""
                val extra = if (k == "mark") {
                    JSONObject().put("system", LawPrompts.sysP("mark")).put("prompt", LawPrompts.markPrompt(prepCase))
                } else {
                    if (LawPrompts.isMyKey(k) && LawSet.myBtn(k) == null) return true
                    LawPrompts.stageExtra(prepCase, k, markRes, factsRes, LOCAL_SRC, LawPrompts.essayCfg())
                }
                val r = runStageSync(pid, kind, sub, extra, forceAll, isPrepFlag, provider, models, par)
                doneRes[k] = r
                PPrep.beatNow()
                true
            } catch (e: InterruptedException) {
                false
            } catch (e: Throwable) {
                errors.add(k to Py.msg(e))
                false
            }
        }
        ensureStage = { k ->
            val (f, mine) = synchronized(lock) {
                val had = tasks[k]
                if (had != null) had to false else CompletableFuture<Boolean>().also { tasks[k] = it } to true
            }
            if (!mine) {
                try { f.get() } catch (_: Throwable) { false }
            } else {
                val ok = try { doStage(k) } catch (_: Throwable) { false }
                f.complete(ok)
                ok
            }
        }

        // 판례를 열 때와 같이: 단계 1부터, 같은 단계의 일은 함께 시작하고 모두 끝나면(못 한 일이 있어도) 다음 단계로 가요.
        // AI 묻기는 뒤 묻기라 사용자가 묻는 동안에는 기다려요(PAi의 뒤 묻기 차례).
        for (step in 1..maxStep) {
            if (!running.get()) break
            val keys = activeKeys.filter { LawSet.stepOf(it) == step }
            if (keys.isEmpty()) continue
            if (keys.size == 1) { ensureStage(keys[0]); continue }
            val ths = keys.map { k -> Thread({ ensureStage(k) }, "prep-$k").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() } }
            for (t in ths) {
                while (t.isAlive) {
                    try { t.join(1_000L) } catch (e: InterruptedException) { ths.forEach { it.interrupt() }; throw e }
                }
            }
        }
        // 못 한 일은 판례를 여는 차례(단계 순서)로 적어요
        val errs = activeKeys.mapNotNull { k -> synchronized(errors) { errors.firstOrNull { it.first == k } }?.let { "${LawPrompts.jobName(k)}: ${it.second}" } } +
            synchronized(errors) { errors.filter { it.first !in activeKeys }.map { "${LawPrompts.jobName(it.first)}: ${it.second}" } }
        return Pair(errs.isEmpty(), errs.joinToString(" / ").take(400))
    }
}
