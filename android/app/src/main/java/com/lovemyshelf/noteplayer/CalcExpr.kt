package com.lovemyshelf.noteplayer

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 임의 코드 실행(eval) 없이 사칙연산·거듭제곱·허용 함수만 안전하게 평가하는 경량 수식 파서.
 * - 허용 연산자: +, -, *, /, ^ (우결합), 단항 +/-, 괄호 (...)
 * - 허용 함수: ln(x), log(x), exp(x), sqrt(x), abs(x), min(a,b), max(a,b), clip(x,lo,hi)
 * - 최대 길이 240자, 최대 깊이 24. 오류·0 나누기·NaN/Infinity 시 NaN 반환(호출부에서 기본 식 자동 폴백).
 */
object CalcExpr {
    private const val MAX_LEN = 240
    private const val MAX_DEPTH = 24

    sealed class Node {
        abstract fun eval(vars: Map<String, Double>): Double
    }

    private class NumNode(private val v: Double) : Node() {
        override fun eval(vars: Map<String, Double>): Double = v
    }

    private class VarNode(private val name: String) : Node() {
        override fun eval(vars: Map<String, Double>): Double = vars[name] ?: Double.NaN
    }

    private class UnaryNode(private val neg: Boolean, private val a: Node) : Node() {
        override fun eval(vars: Map<String, Double>): Double {
            val v = a.eval(vars)
            return if (!v.isFinite()) Double.NaN else if (neg) -v else v
        }
    }

    private class BinNode(private val op: Char, private val l: Node, private val r: Node) : Node() {
        override fun eval(vars: Map<String, Double>): Double {
            val a = l.eval(vars)
            val b = r.eval(vars)
            if (!a.isFinite() || !b.isFinite()) return Double.NaN
            val res = when (op) {
                '+' -> a + b
                '-' -> a - b
                '*' -> a * b
                '/' -> if (abs(b) < 1e-12) Double.NaN else a / b
                '^' -> a.pow(b)
                else -> Double.NaN
            }
            return if (res.isFinite()) res else Double.NaN
        }
    }

    private class CallNode(private val fn: String, private val args: List<Node>) : Node() {
        override fun eval(vars: Map<String, Double>): Double {
            val vs = DoubleArray(args.size) { i -> args[i].eval(vars) }
            for (v in vs) if (!v.isFinite()) return Double.NaN
            val res = when (fn) {
                "ln" -> if (vs[0] <= 0.0) Double.NaN else ln(vs[0])
                "log" -> if (vs[0] <= 0.0) Double.NaN else log10(vs[0])
                "exp" -> exp(vs[0])
                "sqrt" -> if (vs[0] < 0.0) Double.NaN else sqrt(vs[0])
                "abs" -> abs(vs[0])
                "min" -> min(vs[0], vs[1])
                "max" -> max(vs[0], vs[1])
                "clip" -> {
                    val lo = min(vs[1], vs[2])
                    val hi = max(vs[1], vs[2])
                    vs[0].coerceIn(lo, hi)
                }
                else -> Double.NaN
            }
            return if (res.isFinite()) res else Double.NaN
        }
    }

    private enum class TokType { NUM, ID, OP, LP, RP, COMMA, EOF }
    private class Tok(val type: TokType, val text: String)

    private fun tokenize(src: String): List<Tok>? {
        if (src.length > MAX_LEN) return null
        val out = ArrayList<Tok>()
        var i = 0
        val n = src.length
        while (i < n) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) -> {
                    val st = i
                    var dots = 0
                    while (i < n && (src[i].isDigit() || src[i] == '.')) {
                        if (src[i] == '.') dots++
                        if (dots > 1) return null
                        i++
                    }
                    out.add(Tok(TokType.NUM, src.substring(st, i)))
                }
                c.isLetter() || c == '_' -> {
                    val st = i
                    while (i < n && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    out.add(Tok(TokType.ID, src.substring(st, i)))
                }
                c == '+' || c == '-' || c == '*' || c == '/' || c == '^' -> {
                    out.add(Tok(TokType.OP, c.toString())); i++
                }
                c == '(' -> { out.add(Tok(TokType.LP, "(")); i++ }
                c == ')' -> { out.add(Tok(TokType.RP, ")")); i++ }
                c == ',' -> { out.add(Tok(TokType.COMMA, ",")); i++ }
                else -> return null
            }
        }
        out.add(Tok(TokType.EOF, ""))
        return out
    }

    private class Parser(private val toks: List<Tok>, private val allowedVars: Set<String>) {
        private var pos = 0
        private var depth = 0

        private fun cur(): Tok = toks[pos]
        private fun eat(): Tok = toks[pos++]

        fun parseAll(): Node? {
            val node = parseExpr() ?: return null
            return if (cur().type == TokType.EOF) node else null
        }

        private fun parseExpr(): Node? {
            var left = parseTerm() ?: return null
            while (cur().type == TokType.OP && (cur().text == "+" || cur().text == "-")) {
                val op = eat().text[0]
                val right = parseTerm() ?: return null
                left = BinNode(op, left, right)
            }
            return left
        }

        private fun parseTerm(): Node? {
            var left = parseUnary() ?: return null
            while (cur().type == TokType.OP && (cur().text == "*" || cur().text == "/")) {
                val op = eat().text[0]
                val right = parseUnary() ?: return null
                left = BinNode(op, left, right)
            }
            return left
        }

        private fun parseUnary(): Node? {
            if (cur().type == TokType.OP && (cur().text == "+" || cur().text == "-")) {
                val neg = eat().text == "-"
                if (++depth > MAX_DEPTH) return null
                val inner = parseUnary()
                depth--
                return if (inner != null) UnaryNode(neg, inner) else null
            }
            return parsePower()
        }

        private fun parsePower(): Node? {
            val base = parsePrimary() ?: return null
            if (cur().type == TokType.OP && cur().text == "^") {
                eat()
                if (++depth > MAX_DEPTH) return null
                val exp = parseUnary()
                depth--
                return if (exp != null) BinNode('^', base, exp) else null
            }
            return base
        }

        private fun parsePrimary(): Node? {
            val t = cur()
            return when (t.type) {
                TokType.NUM -> {
                    eat()
                    val v = t.text.toDoubleOrNull() ?: return null
                    if (!v.isFinite()) return null
                    NumNode(v)
                }
                TokType.ID -> {
                    eat()
                    val name = t.text
                    if (cur().type == TokType.LP) {
                        val expected = when (name) {
                            "ln", "log", "exp", "sqrt", "abs" -> 1
                            "min", "max" -> 2
                            "clip" -> 3
                            else -> return null
                        }
                        eat() // '('
                        if (++depth > MAX_DEPTH) return null
                        val args = ArrayList<Node>()
                        if (cur().type != TokType.RP) {
                            while (true) {
                                val arg = parseExpr() ?: return null
                                args.add(arg)
                                if (cur().type == TokType.COMMA) { eat(); continue }
                                break
                            }
                        }
                        if (cur().type != TokType.RP || args.size != expected) return null
                        eat() // ')'
                        depth--
                        CallNode(name, args)
                    } else {
                        if (name !in allowedVars) return null
                        VarNode(name)
                    }
                }
                TokType.LP -> {
                    eat()
                    if (++depth > MAX_DEPTH) return null
                    val inner = parseExpr()
                    depth--
                    if (inner == null || cur().type != TokType.RP) return null
                    eat()
                    inner
                }
                else -> null
            }
        }
    }

    /** 수식을 컴파일해 AST를 반환해요. 문법 오류·허용되지 않은 변수/함수가 있으면 null. */
    fun compile(expr: String?, allowedVars: Set<String>): Node? {
        val s = expr?.trim() ?: return null
        if (s.isEmpty() || s.length > MAX_LEN) return null
        val toks = tokenize(s) ?: return null
        return try {
            Parser(toks, allowedVars).parseAll()
        } catch (e: Throwable) {
            null
        }
    }
}

/**
 * 앱 전역 계산식 파라미터·사전 컴파일된 수식 스냅샷.
 * - S펜·PDF 픽셀 처리 등 실시간 경로는 숫자 필드만 바로 읽어 렉이 생기지 않아요.
 * - 사용자 정의 식이 비어 있거나 기본 식과 같으면 네이티브 산술을 그대로 실행해요.
 */
class CalcCfg(
    // 1. S펜 필기 스무딩 (One-Euro Filter)
    val fCMin: Double = 1.5,
    val beta: Double = 0.007,
    val fCD: Double = 1.0,
    // 2. S펜 점 압축 (RDP)
    val rdpMinEps: Float = 0.15f,
    val rdpStrokeRatio: Float = 0.12f,
    // 3. PDF OCR 신뢰도 판정 (S_OCR)
    val ocrMinScore: Float = 0.52f,
    val ocrMinValid: Float = 0.65f,
    val ocrWD: Double = 0.45,
    val ocrWIou: Double = 0.35,
    val ocrWA: Double = 0.20,
    val ocrExprAst: CalcExpr.Node? = null,
    // 4. 한글 여백 보정 (CDF) · Sauvola 지역 이진화
    val padTop: Float = 0.11f,
    val padBot: Float = 0.09f,
    val sauvolaK: Double = 0.25,
    val sauvolaWin: Int = 15,
    // 5. 자유 일직선 펴기 (PCA)
    val pcaVertDeg: Double = 12.0,
    val pcaIqrRatio: Float = 0.90f,
    // 6. 내 버튼 참고 자료 발췌 (BM25 · MMR)
    val bm25K1: Double = 1.2,
    val bm25B: Double = 0.75,
    val refCaseBonus: Double = 8.0,
    val refStatBonus: Double = 4.0,
    val mmrLambda: Double = 0.75,
    val myrefExprAst: CalcExpr.Node? = null,
    // 7. AI 형광펜 세미-글로벌 정렬
    val aiMinEta: Float = 0.65f,
    val aiSkipPen: Float = 1.5f,
    // 8. 방향·속도 적응형 PDF 미리 그리기 
    val pfAlpha: Double = 1.8,
    val pfV0: Double = 1.5,
    val pfGamma: Double = 1.35,
    val prefetchExprAst: CalcExpr.Node? = null,
    // 9. S펜 곡선 매끄럽게 잇기 — Centripetal Catmull-Rom 
    val crAlpha: Float = 0.50f,
    val crMinDeg: Float = 12f,
    // 10. 2단 법률 PDF 자동 칼럼 분리 
    val colThresh: Float = 0.028f,
    val colBand: Float = 0.15f,
    // 11. 법 이름 생략 조문 문맥 추론 
    val lawLambda: Double = 4.0,
    val lawDownW: Double = 0.35,
    val lawBookW: Double = 0.45,
    val lawctxExprAst: CalcExpr.Node? = null,
    // 12. 투영 정지 거리 기반 쪽 넘김 스냅 물리식 
    val snapFric: Float = 4200f,
    val snapRatio: Float = 0.35f,
    // 13. 홀수·짝수 PDF 여백 자동 계산 
    val cropQ: Float = 0.05f,
    val cropPad: Float = 2.0f,
    val cropExtraLeft: Float = 0.0f,
    // 14. 스캔 PDF 미세 기울기 추정 
    val deskewMaxDeg: Float = 3.5f
) {
    fun evalOcrScore(d: Double, iou: Double, a: Double): Double {
        val ast = ocrExprAst
        if (ast != null) {
            val v = ast.eval(mapOf("d" to d, "iou" to iou, "a" to a))
            if (v.isFinite()) return v
        }
        return ocrWD * d + ocrWIou * iou + ocrWA * a
    }

    fun evalMyRefScore(bm25: Double, caseHits: Double, statHits: Double): Double {
        val ast = myrefExprAst
        if (ast != null) {
            val v = ast.eval(mapOf("bm25" to bm25, "case_hits" to caseHits, "stat_hits" to statHits))
            if (v.isFinite()) return v
        }
        return bm25 + refCaseBonus * caseHits + refStatBonus * statHits
    }

    fun evalPrefetchScore(dist: Double, sameDir: Double, v: Double): Double {
        val ast = prefetchExprAst
        if (ast != null) {
            val res = ast.eval(mapOf("dist" to dist, "same_dir" to sameDir, "v" to v))
            if (res.isFinite()) return res
        }
        val ratio = min(1.0, max(0.0, v) / max(1e-6, pfV0))
        return (1.0 + pfAlpha * sameDir * ratio) / (1.0 + abs(dist).pow(pfGamma))
    }

    fun evalLawCtxContrib(dy: Double, wDir: Double): Double {
        val ast = lawctxExprAst
        if (ast != null) {
            val res = ast.eval(mapOf("dy" to dy, "w_dir" to wDir))
            if (res.isFinite()) return res
        }
        return wDir * exp(-dy / max(1e-6, lawLambda))
    }

    companion object {
        const val DEF_EXPR_OCR = "0.45 * d + 0.35 * iou + 0.20 * a"
        const val DEF_EXPR_MYREF = "bm25 + 8.0 * case_hits + 4.0 * stat_hits"
        const val DEF_EXPR_PREFETCH = "(1 + 1.8 * same_dir * min(1, v / 1.5)) / (1 + abs(dist) ^ 1.35)"
        const val DEF_EXPR_LAWCTX = "w_dir * exp(-dy / 4.0)"

        private val VARS_OCR = setOf("d", "iou", "a")
        private val VARS_MYREF = setOf("bm25", "case_hits", "stat_hits")
        private val VARS_PREFETCH = setOf("dist", "same_dir", "v")
        private val VARS_LAWCTX = setOf("dy", "w_dir")

        @Volatile
        var current: CalcCfg = CalcCfg()
            private set

        @Volatile
        var inkGen: Int = 0
            private set

        @Volatile
        var colGen: Int = 0
            private set

        @Volatile
        var lawCtxGen: Int = 0
            private set

        @Volatile
        var deskewGen: Int = 0
            private set

        private fun num(o: JSONObject, k: String, def: Double, lo: Double, hi: Double): Double {
            if (!o.has(k) || o.isNull(k)) return def
            val v = o.optDouble(k, def)
            return if (v.isFinite()) v.coerceIn(lo, hi) else def
        }

        private fun oddInt(o: JSONObject, k: String, def: Int, lo: Int, hi: Int): Int {
            if (!o.has(k) || o.isNull(k)) return def
            val v = o.optDouble(k, def.toDouble())
            if (!v.isFinite()) return def
            var iv = Math.round(v).toInt().coerceIn(lo, hi)
            if (iv % 2 == 0) iv = if (iv < hi) iv + 1 else iv - 1
            return iv.coerceIn(lo, hi)
        }

        private fun normExpr(s: String): String = s.replace(Regex("\\s+"), "")

        fun fromJson(json: String?): CalcCfg {
            if (json.isNullOrBlank()) return CalcCfg()
            return try {
                val o = JSONObject(json)
                val exprOcrRaw = o.optString("expr_ocr", "").trim()
                val ocrAst = if (exprOcrRaw.isNotEmpty() && normExpr(exprOcrRaw) != normExpr(DEF_EXPR_OCR)) {
                    CalcExpr.compile(exprOcrRaw, VARS_OCR)
                } else null
                val exprMyrefRaw = o.optString("expr_myref", "").trim()
                val myrefAst = if (exprMyrefRaw.isNotEmpty() && normExpr(exprMyrefRaw) != normExpr(DEF_EXPR_MYREF)) {
                    CalcExpr.compile(exprMyrefRaw, VARS_MYREF)
                } else null
                val exprPrefetchRaw = o.optString("expr_prefetch", "").trim()
                val prefetchAst = if (exprPrefetchRaw.isNotEmpty() && normExpr(exprPrefetchRaw) != normExpr(DEF_EXPR_PREFETCH)) {
                    CalcExpr.compile(exprPrefetchRaw, VARS_PREFETCH)
                } else null
                val exprLawctxRaw = o.optString("expr_lawctx", "").trim()
                val lawctxAst = if (exprLawctxRaw.isNotEmpty() && normExpr(exprLawctxRaw) != normExpr(DEF_EXPR_LAWCTX)) {
                    CalcExpr.compile(exprLawctxRaw, VARS_LAWCTX)
                } else null
                CalcCfg(
                    fCMin = num(o, "f_c_min", 1.5, 0.3, 8.0),
                    beta = num(o, "beta", 0.007, 0.0, 0.08),
                    fCD = num(o, "f_c_d", 1.0, 0.2, 5.0),
                    rdpMinEps = num(o, "rdp_min_eps", 0.15, 0.05, 1.0).toFloat(),
                    rdpStrokeRatio = num(o, "rdp_stroke_ratio", 0.12, 0.02, 0.40).toFloat(),
                    ocrMinScore = num(o, "ocr_min_score", 0.52, 0.20, 0.90).toFloat(),
                    ocrMinValid = num(o, "ocr_min_valid", 0.65, 0.30, 0.95).toFloat(),
                    ocrWD = num(o, "ocr_w_d", 0.45, 0.0, 1.0),
                    ocrWIou = num(o, "ocr_w_iou", 0.35, 0.0, 1.0),
                    ocrWA = num(o, "ocr_w_a", 0.20, 0.0, 1.0),
                    ocrExprAst = ocrAst,
                    padTop = num(o, "pad_top", 0.11, 0.0, 0.30).toFloat(),
                    padBot = num(o, "pad_bot", 0.09, 0.0, 0.30).toFloat(),
                    sauvolaK = num(o, "sauvola_k", 0.25, 0.05, 0.60),
                    sauvolaWin = oddInt(o, "sauvola_win", 15, 7, 31),
                    pcaVertDeg = num(o, "pca_vert_deg", 12.0, 3.0, 30.0),
                    pcaIqrRatio = num(o, "pca_iqr_ratio", 0.90, 0.30, 2.00).toFloat(),
                    bm25K1 = num(o, "bm25_k1", 1.2, 0.2, 3.0),
                    bm25B = num(o, "bm25_b", 0.75, 0.0, 1.0),
                    refCaseBonus = num(o, "ref_case_bonus", 8.0, 0.0, 20.0),
                    refStatBonus = num(o, "ref_stat_bonus", 4.0, 0.0, 15.0),
                    mmrLambda = num(o, "mmr_lambda", 0.75, 0.20, 1.00),
                    myrefExprAst = myrefAst,
                    aiMinEta = num(o, "ai_min_eta", 0.65, 0.30, 0.95).toFloat(),
                    aiSkipPen = num(o, "ai_skip_pen", 1.5, 0.5, 4.0).toFloat(),
                    pfAlpha = num(o, "pf_alpha", 1.8, 0.0, 5.0),
                    pfV0 = num(o, "pf_v0", 1.5, 0.3, 6.0),
                    pfGamma = num(o, "pf_gamma", 1.35, 0.5, 3.0),
                    prefetchExprAst = prefetchAst,
                    crAlpha = num(o, "cr_alpha", 0.50, 0.0, 1.0).toFloat(),
                    crMinDeg = num(o, "cr_min_deg", 12.0, 0.0, 60.0).toFloat(),
                    colThresh = num(o, "col_thresh", 0.028, 0.005, 0.150).toFloat(),
                    colBand = num(o, "col_band", 0.15, 0.05, 0.30).toFloat(),
                    lawLambda = num(o, "law_lambda", 4.0, 1.0, 20.0),
                    lawDownW = num(o, "law_down_w", 0.35, 0.0, 1.0),
                    lawBookW = num(o, "law_book_w", 0.45, 0.0, 2.0),
                    lawctxExprAst = lawctxAst,
                    snapFric = num(o, "snap_fric", 4200.0, 1000.0, 12000.0).toFloat(),
                    snapRatio = num(o, "snap_ratio", 0.35, 0.15, 0.70).toFloat(),
                    cropQ = num(o, "crop_q", 0.05, 0.01, 0.20).toFloat(),
                    cropPad = num(o, "crop_pad", 2.0, 0.0, 10.0).toFloat(),
                    cropExtraLeft = num(o, "crop_extra_left", 0.0, 0.0, 35.0).toFloat(),
                    deskewMaxDeg = num(o, "deskew_max_deg", 3.5, 0.0, 8.0).toFloat()
                )
            } catch (e: Throwable) {
                CalcCfg()
            }
        }

        fun updateFromJson(json: String?) {
            val old = current
            val next = fromJson(json)
            current = next
            if (old.crAlpha != next.crAlpha || old.crMinDeg != next.crMinDeg) inkGen++
            if (old.colThresh != next.colThresh || old.colBand != next.colBand) colGen++
            if (old.lawLambda != next.lawLambda || old.lawDownW != next.lawDownW ||
                old.lawBookW != next.lawBookW || old.lawctxExprAst !== next.lawctxExprAst) lawCtxGen++
            if (old.deskewMaxDeg != next.deskewMaxDeg) deskewGen++
        }
    }
}
