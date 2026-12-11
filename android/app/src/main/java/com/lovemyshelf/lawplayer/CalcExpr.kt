package com.lovemyshelf.lawplayer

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

    /** 함수 이름과 받는 값 개수 */
    private val FN_ARITY = mapOf("ln" to 1, "log" to 1, "exp" to 1, "sqrt" to 1, "abs" to 1, "min" to 2, "max" to 2, "clip" to 3)

    sealed class Node {
        abstract fun eval(vars: Map<String, Double>): Double
    }

    private class NumNode(val v: Double) : Node() {
        override fun eval(vars: Map<String, Double>): Double = v
    }

    private class VarNode(val name: String) : Node() {
        override fun eval(vars: Map<String, Double>): Double = vars[name] ?: Double.NaN
    }

    private class UnaryNode(val neg: Boolean, val a: Node) : Node() {
        override fun eval(vars: Map<String, Double>): Double {
            val v = a.eval(vars)
            return if (!v.isFinite()) Double.NaN else if (neg) -v else v
        }
    }

    private class BinNode(val op: Char, val l: Node, val r: Node) : Node() {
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

    private class CallNode(val fn: String, val args: List<Node>) : Node() {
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
    private class TokResult(val toks: List<Tok>?, val error: String)

    private fun isAsciiDigit(c: Char) = c in '0'..'9'
    private fun isIdStart(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c == '_'
    private fun isIdPart(c: Char) = isIdStart(c) || isAsciiDigit(c)

    /** 글자를 토큰으로 나눕니다. 이름은 영문·숫자·밑줄만, 숫자는 0–9와 소수점만 받아요. */
    private fun tokenize(src: String): TokResult {
        val out = ArrayList<Tok>()
        var i = 0
        val n = src.length
        while (i < n) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                isAsciiDigit(c) || (c == '.' && i + 1 < n && isAsciiDigit(src[i + 1])) -> {
                    val st = i
                    var dots = 0
                    while (i < n && (isAsciiDigit(src[i]) || src[i] == '.')) {
                        if (src[i] == '.') {
                            dots++
                            if (dots > 1) return TokResult(null, "숫자에 소수점이 두 번 들어갔어요.")
                        }
                        i++
                    }
                    out.add(Tok(TokType.NUM, src.substring(st, i)))
                }
                isIdStart(c) -> {
                    val st = i
                    while (i < n && isIdPart(src[i])) i++
                    out.add(Tok(TokType.ID, src.substring(st, i)))
                }
                c == '+' || c == '-' || c == '*' || c == '/' || c == '^' -> {
                    out.add(Tok(TokType.OP, c.toString())); i++
                }
                c == '(' -> { out.add(Tok(TokType.LP, "(")); i++ }
                c == ')' -> { out.add(Tok(TokType.RP, ")")); i++ }
                c == ',' -> { out.add(Tok(TokType.COMMA, ",")); i++ }
                else -> return TokResult(null, "쓸 수 없는 문자예요: $c")
            }
        }
        out.add(Tok(TokType.EOF, ""))
        return TokResult(out, "")
    }

    /** 재귀 하강 파서. 처음 만난 오류 글 하나만 남깁니다. */
    private class Parser(private val toks: List<Tok>, private val allowedVars: Collection<String>) {
        private var pos = 0
        private var depth = 0
        var err = ""
            private set

        private fun cur(): Tok = toks[pos]
        private fun eat(): Tok = toks[pos++]
        private fun fail(m: String): Node? {
            if (err.isEmpty()) err = m
            return null
        }

        fun parseAll(): Node? {
            val node = parseExpr()
            if (node == null) {
                if (err.isEmpty()) err = "계산식 문법이 맞지 않아요."
                return null
            }
            if (cur().type != TokType.EOF) {
                err = "식에 남는 글자가 있어요: ${cur().text}"
                return null
            }
            return node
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
                if (++depth > MAX_DEPTH) return fail("괄호나 연산이 너무 깊어요.")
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
                if (++depth > MAX_DEPTH) return fail("괄호나 연산이 너무 깊어요.")
                val exp = parseUnary()
                depth--
                return if (exp != null) BinNode('^', base, exp) else null
            }
            return base
        }

        private fun parsePrimary(): Node? {
            val t = cur()
            when (t.type) {
                TokType.NUM -> {
                    eat()
                    val v = t.text.toDoubleOrNull()
                    return if (v != null && v.isFinite()) NumNode(v) else fail("숫자를 읽을 수 없어요.")
                }
                TokType.ID -> {
                    eat()
                    val name = t.text
                    if (cur().type == TokType.LP) {
                        val arity = FN_ARITY[name]
                            ?: return fail("쓸 수 없는 함수예요: $name (허용: ln, log, exp, sqrt, abs, min, max, clip)")
                        eat() // '('
                        if (++depth > MAX_DEPTH) return fail("괄호가 너무 깊어요.")
                        val args = ArrayList<Node>()
                        if (cur().type != TokType.RP) {
                            while (true) {
                                val arg = parseExpr() ?: return null
                                args.add(arg)
                                if (cur().type == TokType.COMMA) { eat(); continue }
                                break
                            }
                        }
                        if (cur().type != TokType.RP) return fail("함수의 닫는 괄호 ')'가 빠져 있어요.")
                        eat() // ')'
                        depth--
                        if (args.size != arity) return fail("함수 $name()에는 값 ${arity}개가 필요해요.")
                        return CallNode(name, args)
                    }
                    if (name !in allowedVars) return fail("알 수 없는 변수예요: $name (쓸 수 있는 변수: ${allowedVars.joinToString(", ")})")
                    return VarNode(name)
                }
                TokType.LP -> {
                    eat()
                    if (++depth > MAX_DEPTH) return fail("괄호가 너무 깊어요.")
                    val inner = parseExpr()
                    depth--
                    if (inner == null) return null
                    if (cur().type != TokType.RP) return fail("닫는 괄호 ')'가 빠져 있어요.")
                    eat()
                    return inner
                }
                else -> return fail("계산식 문법이 맞지 않아요.")
            }
        }
    }

    data class ParseResult(val node: Node?, val error: String = "")
    data class EvalResult(val value: Double, val error: String = "")

    /** 수식을 읽어 AST와 오류 글(실패할 때 처음 만난 까닭 하나)을 함께 돌려줍니다. */
    fun compileWithError(expr: String?, allowedVars: Collection<String>): ParseResult {
        val s = expr?.trim().orEmpty()
        if (s.isEmpty()) return ParseResult(null, "계산식을 입력해 주세요.")
        if (s.length > MAX_LEN) return ParseResult(null, "계산식이 너무 길어요(240자 이하로 적어 주세요).")
        val tr = tokenize(s)
        val toks = tr.toks ?: return ParseResult(null, tr.error)
        val parser = Parser(toks, allowedVars)
        val node = try { parser.parseAll() } catch (_: Throwable) { null }
        return if (node != null) ParseResult(node)
        else ParseResult(null, parser.err.ifEmpty { "계산식 문법이 맞지 않아요." })
    }

    private class EvalSink { var err = "" }

    private fun evalR(node: Node, env: Map<String, Double>, sink: EvalSink): Double {
        when (node) {
            is NumNode -> return node.v
            is VarNode -> {
                val v = env[node.name] ?: return Double.NaN
                return if (v.isFinite()) v else Double.NaN
            }
            is UnaryNode -> {
                val v = evalR(node.a, env, sink)
                return if (v.isFinite()) (if (node.neg) -v else v) else Double.NaN
            }
            is BinNode -> {
                val a = evalR(node.l, env, sink)
                val b = evalR(node.r, env, sink)
                if (!a.isFinite() || !b.isFinite()) return Double.NaN
                val r = when (node.op) {
                    '+' -> a + b
                    '-' -> a - b
                    '*' -> a * b
                    '/' -> {
                        if (abs(b) < 1e-12) { sink.err = "0으로 나눌 수 없어요."; return Double.NaN }
                        a / b
                    }
                    '^' -> a.pow(b)
                    else -> Double.NaN
                }
                if (!r.isFinite()) { if (sink.err.isEmpty()) sink.err = "계산 결과가 너무 크거나 숫자가 아니에요."; return Double.NaN }
                return r
            }
            is CallNode -> {
                val vs = DoubleArray(node.args.size) { i -> evalR(node.args[i], env, sink) }
                if (vs.any { !it.isFinite() }) return Double.NaN
                val r = when (node.fn) {
                    "ln" -> { if (vs[0] <= 0.0) { sink.err = "ln() 안에는 0보다 큰 값이 와야 해요."; return Double.NaN }; ln(vs[0]) }
                    "log" -> { if (vs[0] <= 0.0) { sink.err = "log() 안에는 0보다 큰 값이 와야 해요."; return Double.NaN }; log10(vs[0]) }
                    "exp" -> exp(vs[0])
                    "sqrt" -> { if (vs[0] < 0.0) { sink.err = "sqrt() 안에는 0 이상 값이 와야 해요."; return Double.NaN }; sqrt(vs[0]) }
                    "abs" -> abs(vs[0])
                    "min" -> min(vs[0], vs[1])
                    "max" -> max(vs[0], vs[1])
                    "clip" -> { val lo = min(vs[1], vs[2]); val hi = max(vs[1], vs[2]); max(lo, min(hi, vs[0])) }
                    else -> Double.NaN
                }
                if (!r.isFinite()) { if (sink.err.isEmpty()) sink.err = "계산 결과가 너무 크거나 숫자가 아니에요."; return Double.NaN }
                return r
            }
        }
    }

    /** AST를 계산하고 값 또는 계산할 수 없는 까닭을 돌려줍니다. */
    fun evalWithError(node: Node, vars: Map<String, Double>): EvalResult {
        val sink = EvalSink()
        val v = try { evalR(node, vars, sink) } catch (_: Throwable) { Double.NaN }
        return if (v.isFinite()) EvalResult(v)
        else EvalResult(Double.NaN, sink.err.ifEmpty { "계산할 수 없는 식이에요." })
    }

    /** 수식을 컴파일해 AST를 반환합니다. 문법 오류·허용되지 않은 변수/함수가 있으면 null. */
    fun compile(expr: String?, allowedVars: Collection<String>): Node? = compileWithError(expr, allowedVars).node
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
    val deskewMaxDeg: Float = 3.5f,
    // 15. 원문 구절 매칭 경계 정밀화 (findNear)
    val nearKappa: Double = 0.15,
    val nearMinDice: Double = 0.50,
    // 16. 기출 후보 매칭 (개인용)
    val examMinRho: Double = 0.65,
    val examLenGamma: Double = 0.25,
    val examExprAst: CalcExpr.Node? = null,
    // 17. 망각곡선(FSRS) 복습 우선순위 (개인용)
    val fsrsSBase: Double = 1.5,
    val fsrsSRev: Double = 0.8,
    val fsrsSView: Double = 0.3,
    val fsrsDAsk: Double = 0.5,
    val fsrsDEdit: Double = 0.35,
    val fsrsDWeight: Double = 0.25,
    val fsrsExamW: Double = 0.15,
    val fsrsExprAst: CalcExpr.Node? = null,
    // 18. 네이티브 문서 글자 선택 어절 스냅
    val docSnapChars: Int = 2,
    // 19. 네이티브 문서 드래그 가장자리 비선형 자동 스크롤
    val docEdgeDp: Float = 56f,
    val docScrollVmax: Float = 1400f,
    val docScrollP: Double = 2.2,
    val docScrollExprAst: CalcExpr.Node? = null,
    // 20. 네이티브 문서 6색 형광펜 구간 병합 · 알파 합성
    val docHlAlpha: Float = 0.42f,
    val docHlPadDp: Float = 1.5f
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

    fun evalDocScroll(r: Double): Double {
        val rc = r.coerceIn(0.0, 1.0)
        val ast = docScrollExprAst
        if (ast != null) {
            val res = ast.eval(mapOf("r" to rc, "vmax" to docScrollVmax.toDouble(), "p" to docScrollP))
            if (res.isFinite()) return res.coerceIn(0.0, 6000.0)
        }
        return (docScrollVmax.toDouble() * rc.pow(docScrollP)).coerceIn(0.0, 6000.0)
    }

    fun evalExamScore(raw: Double, len: Double, avgLen: Double): Double {
        val ast = examExprAst
        if (ast != null) {
            val res = ast.eval(mapOf("raw" to raw, "len" to len, "avg_len" to avgLen))
            if (res.isFinite()) return res
        }
        val denom = (max(1.0, len) / max(1.0, avgLen)).pow(examLenGamma)
        return raw / max(1e-6, denom)
    }

    fun evalFsrsPriority(dt: Double, s: Double, d: Double, r: Double, v: Double, rv: Double, a: Double, e: Double, g: Double): Double {
        val ast = fsrsExprAst
        if (ast != null) {
            val res = ast.eval(mapOf("dt" to dt, "S" to s, "D" to d, "R" to r, "v" to v, "r" to rv, "a" to a, "e" to e, "g" to g))
            if (res.isFinite()) return res
        }
        return (1.0 - r) * (1.0 + fsrsDWeight * d) * (1.0 + fsrsExamW * ln(1.0 + max(0.0, g)))
    }

    companion object {
        const val DEF_EXPR_OCR = "0.45 * d + 0.35 * iou + 0.20 * a"
        const val DEF_EXPR_MYREF = "bm25 + 8.0 * case_hits + 4.0 * stat_hits"
        const val DEF_EXPR_PREFETCH = "(1 + 1.8 * same_dir * min(1, v / 1.5)) / (1 + abs(dist) ^ 1.35)"
        const val DEF_EXPR_LAWCTX = "w_dir * exp(-dy / 4.0)"
        const val DEF_EXPR_EXAM = "raw / ((len / avg_len) ^ 0.25)"
        const val DEF_EXPR_FSRS = "(1 - R) * (1 + 0.25 * D) * (1 + 0.15 * ln(1 + g))"
        const val DEF_EXPR_DOC_SCROLL = "vmax * clip(r, 0, 1) ^ p"

        val VARS_OCR = setOf("d", "iou", "a")
        val VARS_MYREF = setOf("bm25", "case_hits", "stat_hits")
        val VARS_PREFETCH = setOf("dist", "same_dir", "v")
        val VARS_LAWCTX = setOf("dy", "w_dir")
        val VARS_EXAM = setOf("raw", "len", "avg_len")
        val VARS_FSRS = setOf("dt", "S", "D", "R", "v", "r", "a", "e", "g")
        val VARS_DOC_SCROLL = setOf("r", "vmax", "p")

        /** 공개 판의 복습 우선순위 기본식과 변수(기출 횟수 g 없음) */
        const val DEF_EXPR_FSRS_PUBLIC = "(1 - R) * (1 + 0.25 * D)"
        val VARS_FSRS_PUBLIC = setOf("dt", "S", "D", "R", "v", "r", "a", "e")

        /** 지금 판(공개·개인)에 맞는 복습 우선순위 기본식 */
        fun defExprFsrs(): String = if (AppEdition.isPublic) DEF_EXPR_FSRS_PUBLIC else DEF_EXPR_FSRS

        /** 지금 판(공개·개인)에 맞는 복습 우선순위 식 변수 */
        fun varsFsrs(): Set<String> = if (AppEdition.isPublic) VARS_FSRS_PUBLIC else VARS_FSRS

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

        @Volatile
        var docGen: Int = 0
            private set

        /** 계산식 설정(JSON)이 실제로 바뀔 때마다 하나씩 올라가요. */
        @Volatile
        var calcGen: Int = 0
            private set

        /** 마지막으로 읽은 설정 글(판 구분 포함). 같은 글이 다시 오면 다시 읽지 않아요. */
        @Volatile
        private var lastKey: String? = null

        private val changeListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

        /**
         * 계산식 설정이 바뀌면 불릴 함수를 등록해요(복습 추천 순 목록 다시 정렬 등).
         * 바꾼 쪽의 스레드에서 불리므로 화면을 고칠 때는 메인 스레드로 넘겨야 해요.
         */
        fun addChangeListener(l: () -> Unit) { if (!changeListeners.contains(l)) changeListeners.add(l) }

        fun removeChangeListener(l: () -> Unit) { changeListeners.remove(l) }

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
                val exprExamRaw = o.optString("expr_exam", "").trim()
                val examAst = if (exprExamRaw.isNotEmpty() && normExpr(exprExamRaw) != normExpr(DEF_EXPR_EXAM)) {
                    CalcExpr.compile(exprExamRaw, VARS_EXAM)
                } else null
                val exprFsrsRaw = o.optString("expr_fsrs", "").trim()
                val fsrsAst = if (exprFsrsRaw.isNotEmpty() && normExpr(exprFsrsRaw) != normExpr(defExprFsrs())) {
                    CalcExpr.compile(exprFsrsRaw, varsFsrs())
                } else null
                val exprDocScrollRaw = o.optString("expr_doc_scroll", "").trim()
                val docScrollAst = if (exprDocScrollRaw.isNotEmpty() && normExpr(exprDocScrollRaw) != normExpr(DEF_EXPR_DOC_SCROLL)) {
                    CalcExpr.compile(exprDocScrollRaw, VARS_DOC_SCROLL)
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
                    deskewMaxDeg = num(o, "deskew_max_deg", 3.5, 0.0, 8.0).toFloat(),
                    nearKappa = num(o, "near_kappa", 0.15, 0.0, 0.60),
                    nearMinDice = num(o, "near_min_dice", 0.50, 0.20, 0.90),
                    examMinRho = num(o, "exam_min_rho", 0.65, 0.30, 0.95),
                    examLenGamma = num(o, "exam_len_gamma", 0.25, 0.0, 1.0),
                    examExprAst = examAst,
                    fsrsSBase = num(o, "fsrs_s_base", 1.5, 0.5, 10.0),
                    fsrsSRev = num(o, "fsrs_s_rev", 0.8, 0.0, 3.0),
                    fsrsSView = num(o, "fsrs_s_view", 0.3, 0.0, 2.0),
                    fsrsDAsk = num(o, "fsrs_d_ask", 0.5, 0.0, 2.0),
                    fsrsDEdit = num(o, "fsrs_d_edit", 0.35, 0.0, 2.0),
                    fsrsDWeight = num(o, "fsrs_d_weight", 0.25, 0.0, 1.0),
                    fsrsExamW = num(o, "fsrs_exam_w", 0.15, 0.0, 1.0),
                    fsrsExprAst = fsrsAst,
                    docSnapChars = Math.round(num(o, "doc_snap_chars", 2.0, 0.0, 5.0)).toInt(),
                    docEdgeDp = num(o, "doc_edge_dp", 56.0, 24.0, 120.0).toFloat(),
                    docScrollVmax = num(o, "doc_scroll_vmax", 1400.0, 300.0, 3000.0).toFloat(),
                    docScrollP = num(o, "doc_scroll_p", 2.2, 1.0, 4.0),
                    docScrollExprAst = docScrollAst,
                    docHlAlpha = num(o, "doc_hl_alpha", 0.42, 0.15, 0.85).toFloat(),
                    docHlPadDp = num(o, "doc_hl_pad_dp", 1.5, 0.0, 5.0).toFloat()
                )
            } catch (e: Throwable) {
                CalcCfg()
            }
        }

        fun updateFromJson(json: String?) {
            val key = (if (AppEdition.isPublic) "P|" else "I|") + (json ?: "")
            synchronized(this) {
                if (key == lastKey) return
                lastKey = key
            }
            val old = current
            val next = fromJson(json)
            current = next
            calcGen++
            if (old.crAlpha != next.crAlpha || old.crMinDeg != next.crMinDeg) inkGen++
            if (old.colThresh != next.colThresh || old.colBand != next.colBand) colGen++
            if (old.lawLambda != next.lawLambda || old.lawDownW != next.lawDownW ||
                old.lawBookW != next.lawBookW || old.lawctxExprAst !== next.lawctxExprAst) lawCtxGen++
            if (old.deskewMaxDeg != next.deskewMaxDeg) deskewGen++
            if (old.docSnapChars != next.docSnapChars || old.docEdgeDp != next.docEdgeDp ||
                old.docScrollVmax != next.docScrollVmax || old.docScrollP != next.docScrollP ||
                old.docScrollExprAst !== next.docScrollExprAst || old.docHlAlpha != next.docHlAlpha ||
                old.docHlPadDp != next.docHlPadDp) docGen++
            for (l in changeListeners) {
                try { l() } catch (_: Throwable) {}
            }
        }
    }
}
