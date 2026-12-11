package com.lovemyshelf.lawplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.lovemyshelf.lawplayer.LawSettingsCalc.ExprDef
import com.lovemyshelf.lawplayer.LawSettingsCalc.FormulaDef
import com.lovemyshelf.lawplayer.LawSettingsCalc.ParamDef
import com.lovemyshelf.lawplayer.LawSettingsDialog.SettingsHost
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 설정창 '계산식' 장: 앱이 쓰는 계산식 정의(숫자 칸·식 칸), 값 맞춤·저장, 그 카드.
 * 카드 차례·글·숫자 규격은 판례 화면 계산식 장과 같게 둡니다.
 */
object LawSettingsCalc {

    /** 숫자 칸 하나의 처음 값·범위·한 칸 크기·소수 자리(odd: 홀수만 받음) */
    data class Spec(val def: Double, val min: Double, val max: Double, val step: Double, val dec: Int, val odd: Boolean = false)

    /** 계산식 숫자 칸 규격(저장 키 → 규격). 저장할 때와 읽을 때 모두 이 범위·자리로 맞춥니다. */
    val PARAM_SPEC: Map<String, Spec> = linkedMapOf(
        "f_c_min" to Spec(1.5, 0.3, 8.0, 0.1, 1),
        "beta" to Spec(0.007, 0.0, 0.08, 0.001, 3),
        "f_c_d" to Spec(1.0, 0.2, 5.0, 0.1, 1),
        "rdp_min_eps" to Spec(0.15, 0.05, 1.0, 0.05, 2),
        "rdp_stroke_ratio" to Spec(0.12, 0.02, 0.4, 0.01, 2),
        "ocr_min_score" to Spec(0.52, 0.2, 0.9, 0.02, 2),
        "ocr_min_valid" to Spec(0.65, 0.3, 0.95, 0.02, 2),
        "ocr_w_d" to Spec(0.45, 0.0, 1.0, 0.05, 2),
        "ocr_w_iou" to Spec(0.35, 0.0, 1.0, 0.05, 2),
        "ocr_w_a" to Spec(0.2, 0.0, 1.0, 0.05, 2),
        "pad_top" to Spec(0.11, 0.0, 0.3, 0.01, 2),
        "pad_bot" to Spec(0.09, 0.0, 0.3, 0.01, 2),
        "sauvola_k" to Spec(0.25, 0.05, 0.6, 0.02, 2),
        "sauvola_win" to Spec(15.0, 7.0, 31.0, 2.0, 0, odd = true),
        "pca_vert_deg" to Spec(12.0, 3.0, 30.0, 1.0, 0),
        "pca_iqr_ratio" to Spec(0.9, 0.3, 2.0, 0.05, 2),
        "bm25_k1" to Spec(1.2, 0.2, 3.0, 0.1, 1),
        "bm25_b" to Spec(0.75, 0.0, 1.0, 0.05, 2),
        "ref_case_bonus" to Spec(8.0, 0.0, 20.0, 0.5, 1),
        "ref_stat_bonus" to Spec(4.0, 0.0, 15.0, 0.5, 1),
        "mmr_lambda" to Spec(0.75, 0.2, 1.0, 0.05, 2),
        "ai_min_eta" to Spec(0.65, 0.3, 0.95, 0.05, 2),
        "ai_skip_pen" to Spec(1.5, 0.5, 4.0, 0.1, 1),
        "near_kappa" to Spec(0.15, 0.0, 0.6, 0.02, 2),
        "near_min_dice" to Spec(0.5, 0.2, 0.9, 0.05, 2),
        "exam_min_rho" to Spec(0.65, 0.3, 0.95, 0.05, 2),
        "exam_len_gamma" to Spec(0.25, 0.0, 1.0, 0.05, 2),
        "fsrs_s_base" to Spec(1.5, 0.5, 10.0, 0.1, 1),
        "fsrs_s_rev" to Spec(0.8, 0.0, 3.0, 0.1, 1),
        "fsrs_s_view" to Spec(0.3, 0.0, 2.0, 0.05, 2),
        "fsrs_d_ask" to Spec(0.5, 0.0, 2.0, 0.05, 2),
        "fsrs_d_edit" to Spec(0.35, 0.0, 2.0, 0.05, 2),
        "fsrs_d_weight" to Spec(0.25, 0.0, 1.0, 0.05, 2),
        "fsrs_exam_w" to Spec(0.15, 0.0, 1.0, 0.05, 2),
        "pf_alpha" to Spec(1.8, 0.0, 5.0, 0.1, 1),
        "pf_v0" to Spec(1.5, 0.3, 6.0, 0.1, 1),
        "pf_gamma" to Spec(1.35, 0.5, 3.0, 0.05, 2),
        "cr_alpha" to Spec(0.5, 0.0, 1.0, 0.05, 2),
        "cr_min_deg" to Spec(12.0, 0.0, 60.0, 1.0, 0),
        "col_thresh" to Spec(0.028, 0.005, 0.15, 0.002, 3),
        "col_band" to Spec(0.15, 0.05, 0.3, 0.01, 2),
        "law_lambda" to Spec(4.0, 1.0, 20.0, 0.5, 1),
        "law_down_w" to Spec(0.35, 0.0, 1.0, 0.05, 2),
        "law_book_w" to Spec(0.45, 0.0, 2.0, 0.05, 2),
        "snap_fric" to Spec(4200.0, 1000.0, 12000.0, 200.0, 0),
        "snap_ratio" to Spec(0.35, 0.15, 0.7, 0.01, 2),
        "crop_q" to Spec(0.05, 0.01, 0.2, 0.01, 2),
        "crop_pad" to Spec(2.0, 0.0, 10.0, 0.5, 1),
        "crop_extra_left" to Spec(0.0, 0.0, 35.0, 1.0, 1),
        "deskew_max_deg" to Spec(3.5, 0.0, 8.0, 0.25, 2),
        "chat_file_share" to Spec(0.5, 0.1, 0.9, 0.05, 2),
        "chat_tok_per_char" to Spec(1.0, 0.2, 3.0, 0.05, 2),
        "chat_chunk_chars" to Spec(1500.0, 300.0, 8000.0, 100.0, 0),
        "chat_unknown_chars" to Spec(200000.0, 20000.0, 2000000.0, 10000.0, 0)
    )

    data class ParamDef(
        val key: String,
        val label: String,
        val defVal: Double,
        val minVal: Double,
        val maxVal: Double,
        val step: Double,
        val decimals: Int = 2,
        val oddOnly: Boolean = false,
        val suffix: String = "",
        /** 올리고 내리면 무엇이 달라지는지 한 줄 */
        val eff: String = ""
    )

    data class ExprDef(
        val key: String,
        val defExpr: String,
        val vars: Set<String>,
        val sampleVars: Map<String, Double>,
        /** 미리보기 앞에 붙는 예시 값 글 */
        val sampleDesc: String,
        /** 바꿔 보기 예시(이름 → 식) */
        val presets: List<Pair<String, String>>
    )

    data class FormulaDef(
        val id: String,
        val title: String,
        val eq: String,
        val desc: String,
        val params: List<ParamDef>,
        val expr: ExprDef? = null,
        val personalOnly: Boolean = false,
        /** 기호 풀이(기호 → 뜻) */
        val legend: List<Pair<String, String>> = emptyList()
    )

    private fun p(key: String, name: String, unit: String, eff: String): ParamDef {
        val sp = PARAM_SPEC.getValue(key)
        return ParamDef(key, name, sp.def, sp.min, sp.max, sp.step, sp.dec, sp.odd, unit, eff)
    }

    /** 계산식 카드 목록(개인용 18개, 공개 판은 기출·복습 카드를 뺀 16개) */
    fun formulas(): List<FormulaDef> = buildList {
        add(FormulaDef(
            id = "calc-spen",
            title = "1. S펜 필기 스무딩 (One-Euro Filter)",
            desc = "천천히 작은 글씨를 쓸 때는 손떨림을 부드럽게 잡고, 빠르게 그을 때는 지연 없이 바로 따라오게 계산합니다.",
            eq = "f_c = f_{c,min} + β · |dx̂/dt|\nα(f_c) = 1 / (1 + 1 / (2π · f_c · Δt))\nx̂_k = α(f_c) · x_k + (1 - α(f_c)) · x̂_{k-1}",
            legend = listOf(
                "f_{c,min}" to "느리게 쓸 때 손떨림을 거르는 기본 기준(Hz)",
                "β" to "빨리 움직일 때 지연을 줄이는 반응 계수",
                "f_{c,d}" to "펜 이동 속도를 부드럽게 계산하는 기준(Hz)",
                "Δt" to "펜 좌표가 들어온 시간 간격(초)"
            ),
            params = listOf(
                p("f_c_min", "기본 필터 기준 (f_c,min)", "Hz", "올리면 펜이 더 즉각 반응하고, 내리면 천천히 쓸 때 손떨림이 더 부드러워져요."),
                p("beta", "속도 반응 계수 (β)", "", "올리면 빨리 그을 때 지연이 줄어들고, 내리면 빠른 선도 더 매끈하게 다듬어요."),
                p("f_c_d", "속도 평활 기준 (f_c,d)", "Hz", "올리면 속도 변화에 민감해지고, 내리면 속도 변화가 완만하게 반영돼요.")
            )
        ))
        add(FormulaDef(
            id = "calc-rdp",
            title = "2. S펜 점 압축 (RDP) · 지우개 선분 거리",
            desc = "글씨 모양과 시작·끝점은 그대로 두면서 불필요한 중간점을 줄여 파일 용량과 속도를 유지하고, 빠르게 지워도 닿은 획을 정확히 지웁니다.",
            eq = "ε = max(rdp_min_eps, rdp_stroke_ratio · w_stroke)\nD(E₀E₁, AB) ≤ r_eraser + w / 2",
            legend = listOf(
                "ε" to "중간점을 생략해도 되는 최대 허용 오차(pt)",
                "w_stroke" to "지금 쓰는 펜·형광펜의 선 굵기(pt)",
                "D(E₀E₁, AB)" to "지우개 이동 선분과 필기 선분 사이의 최단 거리"
            ),
            params = listOf(
                p("rdp_min_eps", "최소 허용 오차 (rdp_min_eps)", "pt", "올리면 점이 더 많이 줄어 가벼워지고, 내리면 아주 작은 꺾임까지 그대로 남겨요."),
                p("rdp_stroke_ratio", "선 굵기 비례 오차 (rdp_stroke_ratio)", "", "올리면 굵은 펜일수록 점을 더 과감히 줄이고, 내리면 굵은 선도 촘촘히 저장해요.")
            )
        ))
        add(FormulaDef(
            id = "calc-ocr",
            title = "3. PDF OCR 신뢰도 판정 및 자동 폴백 (S_OCR)",
            desc = "글자 층이 어긋난 스캔 PDF에서 형광펜이 엉뚱한 줄에 찍히지 않도록 먹 밀도·집중도·중심 정렬도를 점수로 매겨 자동으로 그림 인식에 넘깁니다.",
            eq = "d = clip((I(B)/A(B) - 0.06) / 0.14, 0, 1)\niou = I(B) / (I(B̃) + ε),  a = max(0, 1 - ‖μ - c‖₂ / (0.45√(w²+h²)))\nS_OCR = (1/M) · Σ (ocr_w_d · d + ocr_w_iou · iou + ocr_w_a · a)",
            legend = listOf(
                "d" to "글자 칸 안에 실제 먹(잉크)이 적당히 차 있는 정도 (0–1)",
                "iou" to "주변 확장 칸과 비교해 먹이 글자 칸 안에 모인 정도 (0–1)",
                "a" to "먹의 무게중심이 글자 칸 가운데에 맞는 정도 (0–1)",
                "S_OCR" to "표본 글자들의 평균 신뢰도 점수"
            ),
            params = listOf(
                p("ocr_min_score", "신뢰도 통과 기준 (ocr_min_score)", "", "올리면 조금만 어긋나도 그림 인식으로 전환하고, 내리면 글자 층을 더 넓게 신뢰해요."),
                p("ocr_min_valid", "유효 먹 박스 비율 기준 (ocr_min_valid)", "", "올리면 빈 글자 칸이 적을 때만 글자 층을 쓰고, 내리면 일부 누락이 있어도 유지해요."),
                p("ocr_w_d", "먹 밀도 비중 (ocr_w_d)", "", "올리면 칸 안의 먹 양을 더 중요하게 보고, 내리면 덜 반영해요."),
                p("ocr_w_iou", "먹 집중도 비중 (ocr_w_iou)", "", "올리면 글자 칸 바깥 번짐 여부를 더 엄격히 보고, 내리면 덜 반영해요."),
                p("ocr_w_a", "중심 정렬도 비중 (ocr_w_a)", "", "올리면 글자 위치 치우침을 더 크게 보고, 내리면 덜 반영해요.")
            ),
            expr = ExprDef(
                key = "expr_ocr",
                defExpr = CalcCfg.DEF_EXPR_OCR,
                vars = setOf("d", "iou", "a"),
                sampleVars = linkedMapOf("d" to 0.82, "iou" to 0.74, "a" to 0.88),
                sampleDesc = "예시 값: d=0.82, iou=0.74, a=0.88",
                presets = listOf(
                    "중심 정렬 강조" to "0.30 * d + 0.30 * iou + 0.40 * a",
                    "보수적 최솟값 반영" to "0.50 * min(d, iou) + 0.50 * a"
                )
            )
        ))
        add(FormulaDef(
            id = "calc-cdf",
            title = "4. 한글 여백 보정 (CDF) · 지역 적응 이진화 (Sauvola)",
            desc = "스캔 먼지를 걸러 한글 윗부분과 받침이 고르게 덮이게 하고, 책 안쪽 그림자가 진 곳에서도 글자와 배경을 또렷이 나눕니다.",
            eq = "T_final = max((T + prevB)/2, y_top - pad_top · h_ink)\nB_final = min((B + nextT)/2, y_bot + pad_bot · h_ink)\nT(x,y) = μ(x,y) · [1 + sauvola_k · (σ(x,y)/128 - 1)]",
            legend = listOf(
                "y_top, y_bot" to "실제 먹이 시작·끝나는 위아래 높이",
                "h_ink" to "실제 먹의 세로 높이",
                "μ(x,y), σ(x,y)" to "주변 창(sauvola_win) 안 픽셀 밝기의 평균과 표준편차",
                "T(x,y)" to "글자(먹)와 흰 배경을 나누는 밝기 기준"
            ),
            params = listOf(
                p("pad_top", "위쪽 여백 비율 (pad_top)", "", "올리면 형광펜 윗부분이 더 넉넉히 덮이고, 내리면 글자 꼭대기에 딱 붙어요."),
                p("pad_bot", "아래쪽 여백 비율 (pad_bot)", "", "올리면 받침 아래 여백이 늘어나고, 내리면 받침에 바짝 붙어요."),
                p("sauvola_k", "이진화 민감도 (sauvola_k)", "", "올리면 진한 글자만 먹으로 잡고, 내리면 흐린 인쇄도 먹으로 더 잘 잡아요."),
                p("sauvola_win", "지역 계산 창 크기 (sauvola_win)", "px", "올리면 넓은 그림자 변화에 안정적이고, 내리면 작은 글자 주변 밝기에 더 민감해요(홀수 자동 맞춤).")
            )
        ))
        add(FormulaDef(
            id = "calc-pca",
            title = "5. 자유 일직선 펴기 (Huber 중심선 · PCA 각도 판정)",
            desc = "펜을 뗄 때 끝이 살짝 꺾여도 흔들리지 않는 반듯한 중심선을 잡고, 세로로 그은 선은 수직 강조 띠로 펴 줍니다.",
            eq = "ψ_i = min(1, 1.345·σ̂ / max(|y_i - m₀|, ε)),  y* = Σ(w_i·ψ_i·y_i) / Σ(w_i·ψ_i)\nθ = ½ · atan2(2·σ_xy, σ_xx - σ_yy)\n수직 판정: |90° - |θ|| ≤ pca_vert_deg  그리고  IQR_x < pca_iqr_ratio · w",
            legend = listOf(
                "y*" to "끝부분 흔들림을 줄여 구한 반듯한 중심 높이",
                "θ" to "그은 선이 놓인 주된 각도(도)",
                "IQR_x" to "그은 점들의 가로 퍼짐 폭(사분위 범위)",
                "w" to "형광펜 굵기"
            ),
            params = listOf(
                p("pca_vert_deg", "수직 판정 허용 각도 (pca_vert_deg)", "도", "올리면 약간 비스듬히 내린 선도 수직 띠로 펴고, 내리면 거의 곧게 내린 선만 수직으로 봐요."),
                p("pca_iqr_ratio", "수직 판정 가로 퍼짐 한도 (pca_iqr_ratio)", "", "올리면 좌우로 조금 흔들려도 수직으로 인정하고, 내리면 반듯한 세로선만 수직으로 봐요.")
            )
        ))
        add(FormulaDef(
            id = "calc-myref",
            title = "6. 내 버튼 참고 자료 발췌 (BM25 · 법명·조문 · MMR)",
            desc = "긴 참고 파일에서 중복되는 문단을 빼고 현재 판례의 사건번호·법명·조문과 핵심 쟁점이 맞는 부분만 12,000자 안에 골라 AI에 보냅니다.",
            eq = "R(q,d) = bm25 + ref_case_bonus · case_hits + ref_stat_bonus · stat_hits\nd* = argmax [mmr_lambda · R̃(q,d) - (1 - mmr_lambda) · max Sim_char3(d, d_j)]",
            legend = listOf(
                "bm25" to "문단과 질문 단어의 관련도 점수",
                "case_hits" to "문단 안에 일치하는 사건번호 개수",
                "stat_hits" to "법명·조문 일치 가중 합(법명+조문 1.0, 조번호만 0.35)",
                "Sim_char3" to "이미 뽑은 문단과의 글자 겹침 정도(0–1)"
            ),
            params = listOf(
                p("bm25_k1", "단어 반복 가중 (bm25_k1)", "", "올리면 같은 단어가 여러 번 나온 문단을 더 우대하고, 내리면 한 번만 나와도 고르게 봐요."),
                p("bm25_b", "문단 길이 보정 (bm25_b)", "", "올리면 짧은 핵심 문단이 유리해지고, 내리면 긴 문단의 불이익을 줄여요."),
                p("ref_case_bonus", "사건번호 일치 가산점 (ref_case_bonus)", "점", "올리면 같은 사건번호가 적힌 문단을 최우선으로 뽑고, 내리면 본문 단어 비중이 커져요."),
                p("ref_stat_bonus", "법명·조문 일치 가산점 (ref_stat_bonus)", "점", "올리면 같은 조문이 나온 문단을 우선 뽑고, 내리면 본문 단어 비중이 커져요."),
                p("mmr_lambda", "관련도 대 다양성 균형 (mmr_lambda)", "", "올리면 최고 점수 문단 위주로 뽑고, 내리면 내용이 겹치지 않게 다양한 문단을 섞어요.")
            ),
            expr = ExprDef(
                key = "expr_myref",
                defExpr = CalcCfg.DEF_EXPR_MYREF,
                vars = setOf("bm25", "case_hits", "stat_hits"),
                sampleVars = linkedMapOf("bm25" to 6.4, "case_hits" to 1.0, "stat_hits" to 1.35),
                sampleDesc = "예시 값: bm25=6.4, case_hits=1, stat_hits=1.35",
                presets = listOf(
                    "사건번호 최우선" to "bm25 + 12.0 * case_hits + 4.0 * stat_hits",
                    "본문·조문 균형형" to "1.3 * bm25 + 6.0 * case_hits + 6.0 * stat_hits"
                )
            )
        ))
        add(FormulaDef(
            id = "calc-aihl",
            title = "7. AI 형광펜 세미-글로벌 정렬 (자모 유사도 · 어절 스킵)",
            desc = "OCR 오타나 띄어쓰기 차이가 있어도 한글 자모 유사도와 어절 스킵 계산으로 실제 글자 위치에 맞춰 형광펜을 칠합니다.",
            eq = "일치 +2.0 / 자모 2/3 이상 일치 +1.0 / 불일치 -1.5\n글자 층 적용 조건: S_OCR ≥ ocr_min_score  그리고  일치율 η ≥ ai_min_eta\n래스터 폴백: 어절 경계 스킵 페널티 = ai_skip_pen",
            legend = listOf(
                "η" to "찾으려는 문구 중 실제 PDF 글자와 자모가 맞은 비율 (0–1)",
                "ai_skip_pen" to "스캔 이미지에서 띄어쓰기 수가 다를 때 건너뛰기 비용"
            ),
            params = listOf(
                p("ai_min_eta", "글자 층 최소 일치율 (ai_min_eta)", "", "올리면 거의 정확히 맞을 때만 글자 층을 쓰고, 내리면 오타가 좀 있어도 글자 층으로 맞춰요."),
                p("ai_skip_pen", "래스터 어절 스킵 비용 (ai_skip_pen)", "", "올리면 띄어쓰기 건너뛰기를 아끼고, 내리면 띄어쓰기가 어긋난 스캔 줄에 유연하게 맞춰요.")
            )
        ))
        add(FormulaDef(
            id = "calc-near",
            title = "8. 판결문 원문 구절 매칭 경계 정밀화 (findNear)",
            desc = "AI가 조사나 괄호를 조금 다르게 써도 앞 어구와의 위치를 이어 받아 원문의 정확한 시작·끝을 찾아냅니다.",
            eq = "Score(st) = Dice_2gram(q, T[st..st+W]) - near_kappa · |st - from| / |T|\n최소 통과 기준: Dice_2gram ≥ near_min_dice",
            legend = listOf(
                "Dice_2gram" to "두 글자 묶음이 원문 구간과 겹치는 비율 (0–1)",
                "st, from" to "후보 위치와 직전 어구가 끝난 위치",
                "|T|" to "정규화된 판결문 전체 글자 수"
            ),
            params = listOf(
                p("near_kappa", "위치 연속성 페널티 (near_kappa)", "", "올리면 직전 어구 바로 뒤쪽을 더 우선 찾고, 내리면 판결문 멀리 있는 비슷한 구절도 잘 찾아요."),
                p("near_min_dice", "최소 구절 유사도 (near_min_dice)", "", "올리면 원문과 아주 비슷한 구절만 연결하고, 내리면 표현이 꽤 달라도 가까운 곳을 연결해요.")
            )
        ))
        add(FormulaDef(
            id = "calc-prefetch",
            title = "9. 방향·속도 적응형 PDF 미리 그리기 우선순위",
            desc = "지금 쪽을 넘기는 방향과 속도를 보고, 곧 보게 될 쪽부터 먼저 그려 두어 넘길 때 흰 화면이 뜨는 시간을 줄입니다.",
            eq = "P_prefetch(p) = (1 + pf_alpha · same_dir · min(1, v / pf_v0)) / (1 + |dist| ^ pf_gamma)",
            legend = listOf(
                "dist" to "현재 중심 쪽에서 후보 쪽까지의 거리(p - center)",
                "same_dir" to "진행 방향과 같은 쪽이면 1, 반대쪽이면 0",
                "v" to "최근 쪽 넘김 속도(쪽/초, 1.5초 이상 정지 시 감쇠)",
                "P_prefetch" to "점수가 높은 쪽부터 우선 미리 그리기"
            ),
            params = listOf(
                p("pf_alpha", "진행 방향 가중치 (pf_alpha)", "", "올리면 넘기는 방향 앞쪽을 더 집중해서 미리 그리고, 내리면 앞뒤 쪽을 고르게 준비해요."),
                p("pf_v0", "빠른 넘김 기준 속도 (pf_v0)", "쪽/초", "올리면 꽤 빠르게 넘길 때만 방향 가중을 최대로 쓰고, 내리면 천천히 넘겨도 앞쪽을 우선 그려요."),
                p("pf_gamma", "거리 감쇠 지수 (pf_gamma)", "", "올리면 바로 옆 쪽 위주로 준비하고, 내리면 3–4쪽 먼 곳도 미리 그리기 후보에 올려요.")
            ),
            expr = ExprDef(
                key = "expr_prefetch",
                defExpr = CalcCfg.DEF_EXPR_PREFETCH,
                vars = setOf("dist", "same_dir", "v"),
                sampleVars = linkedMapOf("dist" to 2.0, "same_dir" to 1.0, "v" to 1.8),
                sampleDesc = "예시 값: dist=2, same_dir=1, v=1.8쪽/초",
                presets = listOf(
                    "진행 방향 최우선" to "(1 + 3.0 * same_dir * min(1, v / 1.0)) / (1 + abs(dist) ^ 1.2)",
                    "양방향 균형 준비" to "1 / (1 + abs(dist) ^ 1.4)"
                )
            )
        ))
        add(FormulaDef(
            id = "calc-catmull",
            title = "10. S펜 곡선 매끄럽게 잇기 (Centripetal Catmull-Rom)",
            desc = "압축된 필기 점 사이를 부드러운 3차 곡선으로 이어 각짐과 루프를 막고, 직선이나 급격한 모서리는 그대로 또렷하게 남깁니다.",
            eq = "t_k = max(10⁻⁴, ‖P_k - P_{k-1}‖ ^ cr_alpha)\n꺾임 각도 < cr_min_deg 또는 > 120° → 직선(lineTo)\n그 외 구간 → 제어점 C₁, C₂로 3차 곡선(cubicTo)",
            legend = listOf(
                "cr_alpha" to "점 간 거리를 곡선 매듭에 반영하는 지수 (0.5 = Centripetal, 0 = 기존 2차 곡선)",
                "cr_min_deg" to "곡선 보간을 시작하는 최소 꺾임 각도(도)"
            ),
            params = listOf(
                p("cr_alpha", "곡선 매듭 지수 (cr_alpha)", "", "0.50이 가장 자연스럽고 루프가 없어요. 0으로 내리면 기존 2차 곡선 방식을 써요."),
                p("cr_min_deg", "곡선 적용 최소 각도 (cr_min_deg)", "도", "올리면 꽤 꺾인 구간만 곡선으로 잇고, 내리면 완만한 굴곡도 곡선으로 부드럽게 이어 줘요.")
            )
        ))
        add(FormulaDef(
            id = "calc-column",
            title = "11. 2단 법률 PDF 자동 칼럼 분리",
            desc = "쪽 가운데 여백을 세로 투영 히스토그램으로 찾아 2단 문서를 자동 판별하고, 형광펜·글자 선택이 옆 단으로 번지는 일을 막습니다.",
            eq = "S_col = (g / W) · min(N_L / max(1, N_R), N_R / max(1, N_L)) · (1 - H_min / H̄)\nS_col ≥ col_thresh 이면 2단 경계 x* 로 좌·우 단 분리",
            legend = listOf(
                "g, W" to "중앙 빈 골(여백) 폭과 쪽 전체 너비",
                "N_L, N_R" to "경계 x* 기준 왼쪽·오른쪽 글자 수",
                "H_min, H̄" to "중앙 탐색 구간(±col_band)의 최소·평균 글자 밀도"
            ),
            params = listOf(
                p("col_thresh", "2단 판정 기준 점수 (col_thresh)", "", "올리면 뚜렷한 2단 문서만 분리하고, 내리면 단 사이 여백이 좁은 문서도 2단으로 인식해요."),
                p("col_band", "중앙 탐색 폭 비율 (col_band)", "", "올리면 쪽 가운데에서 좌우로 더 넓게 단 경계를 찾고, 내리면 정중앙 부근만 검사해요.")
            )
        ))
        add(FormulaDef(
            id = "calc-lawctx",
            title = "12. 법 이름 생략 조문 문맥 추론 (거리 감쇠 점수)",
            desc = "\"제250조\"처럼 법 이름이 빠진 조문을 만나면 쪽 안에 나온 법령 위치와의 줄 거리로 가장 가능성이 높은 법을 추론합니다.",
            eq = "Score(L) = Σ (w_dir · exp(-dy / law_lambda)) + law_book_w · I[L = bookLaw]\nw_dir = 1.0 (조문 위쪽 등장) / law_down_w (조문 아래쪽 등장)",
            legend = listOf(
                "dy" to "조문 줄과 법 이름 등장 줄 사이의 거리(줄)",
                "w_dir" to "위쪽 문맥(1.0)과 아래쪽 문맥(law_down_w)의 방향 가중치",
                "bookLaw" to "PDF 파일 이름에서 추론한 기본 법령"
            ),
            params = listOf(
                p("law_lambda", "거리 감쇠 길이 (law_lambda)", "줄", "올리면 멀리 떨어진 위쪽 법 이름도 오래 기억하고, 내리면 바로 가까운 줄의 법 이름을 우선해요."),
                p("law_down_w", "아래쪽 문맥 비중 (law_down_w)", "", "올리면 조문 아래에 나온 법 이름도 더 반영하고, 내리면 위쪽 문맥을 더 신뢰해요."),
                p("law_book_w", "책 이름 기본 법령 가산 (law_book_w)", "", "올리면 파일 이름의 법령 쪽으로 기울고, 내리면 쪽 안 본문 문맥을 더 강하게 따라가요.")
            ),
            expr = ExprDef(
                key = "expr_lawctx",
                defExpr = CalcCfg.DEF_EXPR_LAWCTX,
                vars = setOf("dy", "w_dir"),
                sampleVars = linkedMapOf("dy" to 3.0, "w_dir" to 1.0),
                sampleDesc = "예시 값: dy=3줄, w_dir=1.0 (위쪽 등장)",
                presets = listOf(
                    "가까운 줄 강한 집중" to "w_dir * exp(-dy / 2.5)",
                    "완만한 역수 감쇠" to "w_dir / (1 + dy / 4.0)"
                )
            )
        ))
        add(FormulaDef(
            id = "calc-snap",
            title = "13. 투영 정지 거리 기반 쪽 넘김 스냅 물리식",
            desc = "가로로 한 쪽씩 넘길 때 손을 뗀 위치와 밀기 속도로 관성 정지 위치를 계산해, 가볍게 튕겨도 자연스럽게 다음 쪽으로 넘어갑니다.",
            eq = "x_end = shift + (v_x · |v_x|) / (2 · snap_fric · density)\n|x_end| ≥ width · snap_ratio 이면 다음/이전 쪽으로 넘김",
            legend = listOf(
                "shift" to "손을 떼는 순간 쪽이 밀려 있는 거리(px)",
                "v_x" to "손가락을 튕긴 가로 속도(px/초)",
                "x_end" to "마찰 감속 후 멈출 것으로 예상되는 위치(px)"
            ),
            params = listOf(
                p("snap_fric", "관성 감속 마찰 (snap_fric)", "dp/s²", "올리면 더 세게 밀어야 쪽이 넘어가고, 내리면 가볍게 튕겨도 시원하게 넘어가요."),
                p("snap_ratio", "넘김 판정 화면 비율 (snap_ratio)", "", "올리면 화면을 더 많이 밀어야 넘어가고, 내리면 조금만 밀어도 다음 쪽으로 넘어가요.")
            )
        ))
        add(FormulaDef(
            id = "calc-crop",
            title = "14. 홀수·짝수 PDF 여백 자동 계산 (분위수 경계 + 왼쪽 첨부 여백)",
            desc = "홀수 쪽과 짝수 쪽 표본에서 본문 글자(또는 먹 밀도)의 상하좌우 분위수 경계를 구하고, 안전 여백과 목표 왼쪽 첨부 여백을 반영해 제본 여백을 비파괴로 자릅니다.",
            eq = "L_cut = max(0, Q(minX, crop_q) - crop_pad)\nL_final = clip(L_cut - crop_extra_left, -40%, 45%)\n(음수 %는 원본 왼쪽 바깥으로 빈 흰 종이 여백을 늘림)",
            legend = listOf(
                "Q(minX, crop_q)" to "표본 글자 왼쪽 좌표의 하위 분위수(잡음·쪽번호 제외)",
                "crop_pad" to "본문이 잘리지 않도록 남기는 안전 여백(%)",
                "crop_extra_left" to "왼쪽에 확보할 추가 첨부·필기 여백(%)"
            ),
            params = listOf(
                p("crop_q", "경계 분위수 (crop_q)", "", "올리면 쪽번호·테두리 잡음을 더 과감히 무시하고, 내리면 아주 작은 글자도 안 잘리게 보수적으로 잡아요."),
                p("crop_pad", "안전 여백 (crop_pad)", "%", "올리면 본문 바깥으로 여유 흰 공간을 더 남기고, 내리면 글자에 더 바짝 맞춰 잘라요."),
                p("crop_extra_left", "왼쪽 추가 첨부 여백 (crop_extra_left)", "%", "올리면 자동 계산 시 왼쪽에 빈 흰 필기·첨부 공간이 그만큼 더 확보돼요.")
            )
        ))
        add(FormulaDef(
            id = "calc-deskew",
            title = "15. 스캔 PDF 미세 기울기 추정 (투영 분산 최대화)",
            desc = "스캔할 때 미세하게 비틀어진 PDF의 기울기 각도를 추정해, 자유 직선 형광펜을 그을 때 글자 줄과 나란하게 펴 줍니다.",
            eq = "y'_i(θ) = -x_i · sin(θ) + y_i · cos(θ)\nθ* = argmax_{|θ| ≤ deskew_max_deg} Var(H_θ(y'))",
            legend = listOf(
                "θ" to "탐색 회전 각도 (-deskew_max_deg – +deskew_max_deg, 0.25° 간격)",
                "H_θ(y')" to "회전된 세로 좌표의 투영 히스토그램(줄이 가지런할수록 분산이 최대)"
            ),
            params = listOf(
                p("deskew_max_deg", "최대 기울기 탐색 각도 (deskew_max_deg)", "°", "올리면 더 크게 기울어진 스캔도 보정하고, 0으로 두면 기울기 보정을 꺼요.")
            )
        ))
        if (!AppEdition.isPublic) {
            add(FormulaDef(
                id = "calc-exam",
                title = "16. 기출 후보 매칭 (IDF 가중 커버리지 · 길이 정규화)",
                desc = "흔한 법률어보다 핵심 쟁점어에 높은 비중을 두고, 긴 지문이 무조건 유리해지지 않게 길이를 보정해 기출 후보를 찾습니다.",
                eq = "ρ = Σ(IDF_exam(c) · I[c∈u]) / Σ IDF_exam(c)  (통과 기준: ρ ≥ exam_min_rho)\nScore_final = raw / ((len / avg_len) ^ exam_len_gamma)",
                legend = listOf(
                    "ρ" to "핵심 키워드 중 기출 지문에 들어 있는 비중 (0–1)",
                    "raw" to "핵심어 일치로 얻은 기본 점수",
                    "len, avg_len" to "해당 지문 길이와 같은 유형 지문의 평균 길이"
                ),
                params = listOf(
                    p("exam_min_rho", "최소 키워드 커버리지 (exam_min_rho)", "", "올리면 핵심어가 대부분 들어간 지문만 뽑고, 내리면 일부 핵심어만 맞아도 후보에 올려요."),
                    p("exam_len_gamma", "지문 길이 보정 지수 (exam_len_gamma)", "", "올리면 짧은 지문에 더 유리해지고, 내리면 긴 지문 감점을 줄여요.")
                ),
                expr = ExprDef(
                    key = "expr_exam",
                    defExpr = CalcCfg.DEF_EXPR_EXAM,
                    vars = setOf("raw", "len", "avg_len"),
                    sampleVars = linkedMapOf("raw" to 8.5, "len" to 320.0, "avg_len" to 200.0),
                    sampleDesc = "예시 값: raw=8.5, len=320, avg_len=200",
                    presets = listOf(
                        "길이 보정 없음" to "raw",
                        "강한 길이 보정" to "raw / ((len / avg_len) ^ 0.5)"
                    )
                ),
                personalOnly = true
            ))
        }
        if (!AppEdition.isPublic) {
            add(FormulaDef(
                id = "calc-fsrs",
                title = "17. 망각곡선(FSRS) 기반 판례 복습 우선순위",
                desc = "열어 본 뒤 시간이 지나 기억이 흐려지거나, 자주 질문하고 손으로 고친 판례를 왼쪽 목록 [복습 추천 순] 위쪽에 올려 줍니다.",
                eq = "R(Δt) = 1 / (1 + Δt / (9 · S))\nP = (1 - R) · (1 + fsrs_d_weight · D) · (1 + fsrs_exam_w · ln(1 + g))",
                legend = listOf(
                    "Δt (dt)" to "마지막으로 본 뒤 지난 일수",
                    "S" to "기억 안정도 = fsrs_s_base · (1 + fsrs_s_rev·r + fsrs_s_view·ln(1+v))",
                    "D" to "어려움 점수 = min(4, fsrs_d_ask·a + fsrs_d_edit·e)",
                    "R" to "현재 기억 유지율 = 1 / (1 + dt / (9·S))",
                    "v, r" to "조회 횟수(v), 복습 횟수(r)",
                    "a, e" to "AI 질문 횟수(a), 직접 수정 횟수(e)",
                    "g" to "관련 기출 출제 횟수"
                ),
                params = listOf(
                    p("fsrs_s_base", "기본 기억 안정도 (fsrs_s_base)", "일", "올리면 기억이 더 천천히 줄어드는 것으로 보고, 내리면 며칠만 지나도 복습 순위가 빨리 올라가요."),
                    p("fsrs_s_rev", "복습 횟수 안정도 증가 (fsrs_s_rev)", "", "올리면 복습한 판례는 목록 아래로 오래 밀리고, 내리면 복습했어도 자주 다시 떠요."),
                    p("fsrs_s_view", "조회 횟수 안정도 증가 (fsrs_s_view)", "", "올리면 여러 번 열어 본 판례의 복습 간격이 길어지고, 내리면 조회 수 영향을 줄여요."),
                    p("fsrs_d_ask", "질문 횟수 어려움 가중 (fsrs_d_ask)", "", "올리면 질문을 많이 한 판례를 더 위로 올리고, 내리면 질문 수 영향을 줄여요."),
                    p("fsrs_d_edit", "수정 횟수 어려움 가중 (fsrs_d_edit)", "", "올리면 손으로 많이 고친 판례를 더 위로 올리고, 내리면 수정 수 영향을 줄여요."),
                    p("fsrs_d_weight", "어려움 점수 반영 비중 (fsrs_d_weight)", "", "올리면 어려운 판례가 상단에 몰리고, 내리면 순수하게 오래 안 본 순서에 가까워져요."),
                    p("fsrs_exam_w", "기출 빈도 반영 비중 (fsrs_exam_w)", "", "올리면 기출이 많은 판례를 더 위로 올리고, 내리면 기출 횟수 영향을 줄여요.")
                ),
                expr = ExprDef(
                    key = "expr_fsrs",
                    defExpr = CalcCfg.defExprFsrs(),
                    vars = setOf("dt", "S", "D", "R", "v", "r", "a", "e", "g"),
                    sampleVars = linkedMapOf("dt" to 5.0, "S" to 2.8, "D" to 1.35, "R" to 0.834, "v" to 3.0, "r" to 1.0, "a" to 2.0, "e" to 1.0, "g" to 2.0),
                    sampleDesc = "예시 값: dt=5일, R=0.834, D=1.35, g=2 (조회 3, 복습 1, 질문 2, 수정 1)",
                    presets = listOf(
                        "어려운 판례 집중 복습" to "(1 - R) * (1 + 0.60 * D) * (1 + 0.15 * ln(1 + g))",
                        "기출 판례 최우선" to "(1 - R) * (1 + 0.25 * D) * (1 + 0.45 * ln(1 + g))"
                    )
                ),
                personalOnly = true
            ))
        }
        add(FormulaDef(
            id = "calc-projfiles",
            title = "${if (AppEdition.isPublic) 16 else 18}. 프로젝트 파일 보내기 (관련 부분 고르기)",
            desc = "프로젝트 파일은 그 프로젝트의 모든 질문에 함께 가요. 고른 AI가 한 번에 받을 수 있는 양 가운데 파일에 쓰는 몫(B) 안이면 통째로 보내고, 넘으면 질문과 관련된 조각만 골라 보내요. 프로젝트 화면의 막대는 B를 100%로 그려요.",
            eq = "B = C · s / t\nL ≤ B → 파일 글을 모두 보냄\nL > B → 조각 점수 = Σ_w tf(w) · ln(1 + N / df(w)), 점수 높은 조각부터 B까지",
            legend = listOf(
                "C" to "고른 AI·모델이 한 번에 받는 양(토큰). 공식 문서로 확인한 모델만 쓰고, 모르는 모델은 아래 '받는 양을 모를 때 글자 수'를 B로 써요",
                "s" to "그 가운데 파일에 쓰는 몫(나머지는 앞 대화·질문·답 자리)",
                "t" to "글자 하나를 토큰 몇 개로 어림하는지",
                "L" to "프로젝트 파일 글자 수 합",
                "w" to "질문의 두 글자 묶음, tf: 조각 안에 나온 횟수",
                "N, df(w)" to "조각 수, w가 든 조각 수"
            ),
            params = listOf(
                p("chat_file_share", "파일에 쓰는 몫 (s)", "", "올리면 파일을 더 많이 통째로 보내고, 내리면 더 일찍 관련 부분만 골라요."),
                p("chat_tok_per_char", "글자당 토큰 어림 (t)", "", "올리면 같은 파일도 더 크게 셈해서 더 일찍 골라 보내요."),
                p("chat_chunk_chars", "조각 하나의 글자 수", "자", "올리면 고른 부분이 앞뒤 글을 더 많이 품고, 내리면 더 잘게 골라요."),
                p("chat_unknown_chars", "받는 양을 모를 때 글자 수 (B)", "자", "올리면 받는 양을 공식 문서로 확인하지 못한 AI에도 파일을 더 많이 통째로 보내요.")
            )
        ))
    }

    /** 예전 카드 이름표 → 지금 이름표(설정창 다른 곳에서 예전 이름으로 열어도 같은 카드가 열리게) */
    private val LEGACY_IDS = mapOf(
        "one_euro" to "calc-spen", "rdp" to "calc-rdp", "ocr" to "calc-ocr", "cdf_sauvola" to "calc-cdf",
        "pca_line" to "calc-pca", "myref" to "calc-myref", "ai_align" to "calc-aihl", "find_near" to "calc-near",
        "prefetch" to "calc-prefetch", "catmull" to "calc-catmull", "two_col" to "calc-column", "law_ctx" to "calc-lawctx",
        "page_snap" to "calc-snap", "odd_even_crop" to "calc-crop", "deskew" to "calc-deskew", "exam_match" to "calc-exam",
        "fsrs" to "calc-fsrs"
    )

    fun normalizeId(id: String): String = LEGACY_IDS[id] ?: id

    // 펼친 카드·식 칸 기억. 앱이 켜져 있는 동안 남고(설정창을 닫았다 열어도 그대로), 처음에는 모두 접혀 있어요.
    private val openCards = HashSet<String>()
    private val openExprs = HashSet<String>()

    fun isCardOpen(id: String): Boolean = synchronized(openCards) { normalizeId(id) in openCards }

    fun setCardOpen(id: String, open: Boolean) {
        val n = normalizeId(id)
        synchronized(openCards) { if (open) openCards.add(n) else openCards.remove(n) }
    }

    fun isExprOpen(key: String): Boolean = synchronized(openExprs) { key in openExprs }

    fun setExprOpen(key: String, open: Boolean) {
        synchronized(openExprs) { if (open) openExprs.add(key) else openExprs.remove(key) }
    }

    /** 펼침 기억을 처음 상태(모두 접힘)로 돌립니다. */
    fun resetOpenState() {
        synchronized(openCards) { openCards.clear() }
        synchronized(openExprs) { openExprs.clear() }
    }

    /** 저장된 값이나 칸에 친 글을 숫자로 읽습니다. 빈 글은 0, 읽을 수 없으면 NaN. */
    fun toNumber(raw: Any?): Double = when (raw) {
        null, JSONObject.NULL -> Double.NaN
        is Number -> raw.toDouble()
        is Boolean -> if (raw) 1.0 else 0.0
        is String -> raw.trim().let { t -> if (t.isEmpty()) 0.0 else t.toDoubleOrNull() ?: Double.NaN }
        else -> Double.NaN
    }

    /** 범위 안으로 맞추고(홀수 칸은 홀수로), 정한 소수 자리로 반올림합니다. 규격에 없는 키는 null. */
    fun clamp(key: String, raw: Any?): Double? {
        val sp = PARAM_SPEC[key] ?: return null
        var v = toNumber(raw)
        if (!v.isFinite()) v = sp.def
        v = max(sp.min, min(sp.max, v))
        if (sp.odd) {
            v = Math.round(v).toDouble()
            if (v % 2.0 == 0.0) v = if (v < sp.max) v + 1 else v - 1
            v = max(sp.min, min(sp.max, v))
        } else if (sp.dec >= 0) {
            val f = 10.0.pow(sp.dec)
            v = Math.round(v * f) / f
        }
        return v
    }

    /** 지금 쓰는 숫자 값(저장된 값이 없으면 처음 값) */
    fun value(snap: JSONObject, key: String): Double = clamp(key, if (snap.has(key)) snap.opt(key) else null) ?: Double.NaN

    /** 저장된 식(없으면 빈 글) */
    fun exprValue(snap: JSONObject, key: String): String = (snap.opt(key) as? String)?.trim().orEmpty()

    /** 식 칸의 기본식(복습 우선순위는 판에 따라 다름) */
    fun defExpr(key: String): String = when (key) {
        "expr_fsrs" -> CalcCfg.defExprFsrs()
        "expr_ocr" -> CalcCfg.DEF_EXPR_OCR
        "expr_myref" -> CalcCfg.DEF_EXPR_MYREF
        "expr_exam" -> CalcCfg.DEF_EXPR_EXAM
        "expr_prefetch" -> CalcCfg.DEF_EXPR_PREFETCH
        "expr_lawctx" -> CalcCfg.DEF_EXPR_LAWCTX
        else -> ""
    }

    /** 카드의 숫자나 식 가운데 처음 값과 다른 것이 있는지 */
    fun isModified(f: FormulaDef, snap: JSONObject = LawSet.calcSnapshot()): Boolean {
        for (p in f.params) {
            val sp = PARAM_SPEC[p.key] ?: continue
            if (abs(value(snap, p.key) - sp.def) > 1e-9) return true
        }
        val ex = f.expr ?: return false
        val cur = exprValue(snap, ex.key)
        return cur.isNotEmpty() && cur != defExpr(ex.key)
    }

    /** 값 고침을 저장합니다. null은 지움, 숫자 칸은 범위·자리를 맞추고, 식은 앞뒤 빈칸을 뗍니다. */
    fun save(patch: Map<String, Any?>) {
        val out = LinkedHashMap<String, Any?>()
        for ((k, v) in patch) {
            when {
                v == null -> out[k] = null
                PARAM_SPEC.containsKey(k) -> out[k] = clamp(k, v)
                v is String -> out[k] = v.trim()
            }
        }
        LawSet.updateCalc(out)
    }

    /** 모든 숫자와 식을 처음 값으로(저장된 계산식 값을 모두 비움) */
    fun resetAll() {
        LawSet.resetAllCalc()
    }

    /** 소수 dec자리 글(가운데 값은 0에서 먼 쪽으로 반올림) */
    fun toFixed(v: Double, dec: Int): String {
        if (!v.isFinite()) return v.toString()
        val s = BigDecimal(v).setScale(dec, RoundingMode.HALF_UP).toPlainString()
        return if (v < 0 && !s.startsWith("-")) "-$s" else s
    }

    /** 숫자 칸에 보일 글(소수 자리 칸은 그 자리까지, 아니면 정수) */
    fun fmtV(key: String, v: Double): String {
        val sp = PARAM_SPEC[key] ?: return jsNum(v)
        return if (sp.dec > 0) toFixed(v, sp.dec) else Math.round(v).toString()
    }

    /** 끝의 0과 소수점을 뗀 숫자 글(0.40 → 0.4, 8.0 → 8) */
    fun jsNum(v: Double): String =
        if (v == Math.rint(v) && abs(v) < 1e15) v.toLong().toString()
        else BigDecimal(v.toString()).stripTrailingZeros().toPlainString()

    /** 숫자 칸 이름 옆 '권장 최소–최대 단위' 글 */
    fun rangeText(p: ParamDef): String =
        "권장 ${jsNum(p.minVal)}–${jsNum(p.maxVal)}${if (p.suffix.isNotEmpty()) " " + p.suffix else ""}"

    /** 장 맨 위 안내 글 */
    fun introText(): String =
        (if (AppEdition.isPublic) "앱이 필기·형광펜·참고 자료·구절 매칭을 계산하는 기준입니다."
        else "앱이 필기·형광펜·참고 자료·복습 순서를 계산하는 기준입니다.") +
            " 기본값 그대로 쓰셔도 충분하며, 원하는 숫자나 계산식을 바꾸면 바로 적용됩니다."
}

// ---------- 화면 조각 ----------

/**
 * 두 칸 줄: 앞 칸(글)은 남는 폭을 모두 쓰고 뒤 칸(단추·숫자 칸)은 제 폭만 씁니다.
 * 앞 칸이 basisPx보다 좁아지면 뒤 칸을 아래 줄 왼쪽으로 내립니다(좁은 창에서 글이 찌그러지지 않게).
 */
internal class CalcFlexRow(ctx: Context, private val basisPx: Int, private val hGapPx: Int, private val vGapPx: Int) : ViewGroup(ctx) {
    var stacked = false
        private set

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val wSize = MeasureSpec.getSize(widthMeasureSpec)
        val padH = paddingLeft + paddingRight
        val padV = paddingTop + paddingBottom
        val a = getChildAt(0)
        val b = getChildAt(1)
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        if (wMode == MeasureSpec.UNSPECIFIED) {
            a.measure(unspec, unspec)
            b.measure(unspec, unspec)
            stacked = false
            setMeasuredDimension(a.measuredWidth + hGapPx + b.measuredWidth + padH, max(a.measuredHeight, b.measuredHeight) + padV)
            return
        }
        val avail = max(0, wSize - padH)
        b.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), unspec)
        val restW = avail - b.measuredWidth - hGapPx
        stacked = restW < basisPx
        val contentH = if (!stacked) {
            a.measure(MeasureSpec.makeMeasureSpec(restW, MeasureSpec.EXACTLY), unspec)
            max(a.measuredHeight, b.measuredHeight)
        } else {
            a.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.EXACTLY), unspec)
            a.measuredHeight + vGapPx + b.measuredHeight
        }
        setMeasuredDimension(wSize, contentH + padV)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val ca = getChildAt(0)
        val cb = getChildAt(1)
        val left = paddingLeft
        val top = paddingTop
        if (!stacked) {
            val h = max(ca.measuredHeight, cb.measuredHeight)
            val ay = top + (h - ca.measuredHeight) / 2
            ca.layout(left, ay, left + ca.measuredWidth, ay + ca.measuredHeight)
            val bx = (r - l) - paddingRight - cb.measuredWidth
            val by = top + (h - cb.measuredHeight) / 2
            cb.layout(bx, by, bx + cb.measuredWidth, by + cb.measuredHeight)
        } else {
            ca.layout(left, top, left + ca.measuredWidth, top + ca.measuredHeight)
            val by = top + ca.measuredHeight + vGapPx
            cb.layout(left, by, left + cb.measuredWidth, by + cb.measuredHeight)
        }
    }
}

/** 점선 한 줄(식 칸 위 나눔선) */
private class CalcDashLine(ctx: Context, color: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = max(1, LawUi.dp(ctx, 1f)).toFloat()
        pathEffect = DashPathEffect(floatArrayOf(LawUi.dp(ctx, 4f).toFloat(), LawUi.dp(ctx, 3f).toFloat()), 0f)
    }

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        canvas.drawLine(0f, y, width.toFloat(), y, paint)
    }
}

/** 숫자 칸 이름 뒤에 붙는 둥근 '권장 범위' 꼬리표(글 줄 안에서 한 덩어리로 그림) */
private class CalcRangePill(
    private val bg: Int,
    private val fg: Int,
    private val textPx: Float,
    private val padHPx: Float,
    private val padVPx: Float,
    private val radiusPx: Float,
    private val marginPx: Float
) : ReplacementSpan() {
    private fun pillPaint(base: Paint): Paint = Paint(base).apply {
        textSize = textPx
        typeface = LawFonts.of(500)
        isFakeBoldText = false
    }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) {
            val b = paint.fontMetricsInt
            fm.ascent = b.ascent; fm.descent = b.descent; fm.top = b.top; fm.bottom = b.bottom; fm.leading = b.leading
        }
        return (marginPx + pillPaint(paint).measureText(text, start, end) + padHPx * 2).roundToInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val p = pillPaint(paint)
        val w = p.measureText(text, start, end)
        val fmx = p.fontMetrics
        val rect = RectF(x + marginPx, y + fmx.ascent - padVPx, x + marginPx + w + padHPx * 2, y + fmx.descent + padVPx)
        canvas.drawRoundRect(rect, radiusPx, radiusPx, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg })
        p.color = fg
        canvas.drawText(text, start, end, x + marginPx + padHPx, y.toFloat(), p)
    }
}

/** 옅은 파랑 테두리(안내 상자·변수 칩·고치기 단추) */
private fun calcBlueLine(): Int = LawUi.blendWithWhite(LawUi.ACCENT, 70)

/** 되돌리기 모양 작은 단추(흰 바탕, 회색 글) */
private fun calcResetBtn(ctx: Context, label: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
    LawFonts.apply(this, 500)
    text = label
    setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
    setTextColor(LawUi.SUBTLE)
    gravity = Gravity.CENTER
    background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 7f)
    setPadding(LawUi.dp(ctx, 9f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 9f), LawUi.dp(ctx, 4f))
    setOnClickListener { onClick() }
}

/** '기본값' / '수정됨' 표시 모양 */
private fun styleCalcBadge(ctx: Context, tv: TextView, mod: Boolean) {
    tv.text = if (mod) "수정됨" else "기본값"
    tv.setTextColor(if (mod) LawUi.FOUND else LawUi.SUBTLE)
    tv.background = if (mod) LawUi.roundBg(ctx, LawUi.ACCENT_TINT, LawUi.blendWithWhite(LawUi.ACCENT, 65), 10f, 1f)
    else LawUi.roundBg(ctx, LawUi.RAISED, 0, 10f)
}

private fun hlq(text: String, q: String): CharSequence = if (q.isNotEmpty()) LawUi.highlightFound(text, q) else text

private fun calcLp(ctx: Context, w: Int, h: Int, top: Float = 0f, bottom: Float = 0f): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(w, h).apply {
        topMargin = LawUi.dp(ctx, top)
        bottomMargin = LawUi.dp(ctx, bottom)
    }

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

// ---------- 저장 ----------

/**
 * 계산식 값을 저장하고(숫자 칸은 범위·자리 맞춤), 열린 PDF·필기 화면에 바로 쓰이게 알립니다.
 * 복습 추천 순 목록 다시 정렬은 CalcCfg 변경 알림을 받는 쪽에서 합니다.
 */
private fun SettingsHost.calcSave(patch: Map<String, Any?>) {
    LawSettingsCalc.save(patch)
    nav.onPdfSettingsChanged()
    calcFlashSaved()
}

/** 값을 저장한 뒤 창 머리의 '저장했어요' 표시를 잠깐 켭니다. */
private fun SettingsHost.calcFlashSaved() {
    flashSaved()
}

/** 다른 장에서 카드 이름표(예전 이름 포함)로 펼쳐 달라고 한 카드를 펼침 기억에 옮깁니다. */
private fun SettingsHost.absorbCalcOpenIds() {
    if (openFormulaIds.isEmpty()) return
    for (id in openFormulaIds) LawSettingsCalc.setCardOpen(id, true)
    openFormulaIds.clear()
}

// ---------- 카드 ----------

/**
 * 계산식 카드 하나(접히는 머리 + 설명·식·기호 풀이·숫자 칸·[이 항목 기본값으로]·식 칸).
 * forceOpen이면(검색 결과) 펼친 채로 그립니다. 접힌 카드는 처음 펼칠 때 속을 만듭니다.
 */
internal fun SettingsHost.buildFormulaCard(parent: LinearLayout, f: FormulaDef, q: String, forceOpen: Boolean = false) {
    absorbCalcOpenIds()
    val id = LawSettingsCalc.normalizeId(f.id)
    val open = forceOpen || LawSettingsCalc.isCardOpen(id)

    val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        tag = "calc_card_$id"
        background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 11f)
        clipToOutline = true
    }

    val head = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        tag = "calc_head_$id"
        isClickable = true
        setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 12f))
    }
    val chev = TextView(ctx).apply {
        LawFonts.apply(this, 400)
        text = if (open) "▾" else "▸"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
        setTextColor(LawUi.FOUND)
        minWidth = LawUi.dp(ctx, 12f)
        tag = "calc_chev_$id"
    }
    val titleTv = TextView(ctx).apply {
        LawFonts.apply(this, 600)
        text = hlq(f.title, q)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13.5f))
        setTextColor(LawUi.TEXT)
    }
    val badge = TextView(ctx).apply {
        LawFonts.apply(this, 600)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
        setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 2f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 2f))
        tag = "calc_badge_$id"
    }
    styleCalcBadge(ctx, badge, LawSettingsCalc.isModified(f))
    head.addView(chev, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = LawUi.dp(ctx, 7f) })
    head.addView(titleTv, LinearLayout.LayoutParams(0, WRAP, 1f))
    head.addView(badge, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = LawUi.dp(ctx, 8f) })
    card.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

    val bodyWrap = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        tag = "calc_body_$id"
        visibility = if (open) View.VISIBLE else View.GONE
    }
    bodyWrap.addView(View(ctx).apply { setBackgroundColor(LawUi.LINE) }, LinearLayout.LayoutParams(MATCH, 1))
    val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 14f))
    }
    bodyWrap.addView(body, LinearLayout.LayoutParams(MATCH, WRAP))
    card.addView(bodyWrap, LinearLayout.LayoutParams(MATCH, WRAP))

    val syncBadge: () -> Unit = { styleCalcBadge(ctx, badge, LawSettingsCalc.isModified(f)) }
    var built = false
    fun ensureBuilt() {
        if (built) return
        built = true
        fillFormulaBody(body, f, q, syncBadge)
    }
    if (open) ensureBuilt()

    head.setOnClickListener {
        val nowOpen = bodyWrap.visibility != View.VISIBLE
        if (nowOpen) ensureBuilt()
        bodyWrap.visibility = if (nowOpen) View.VISIBLE else View.GONE
        LawSettingsCalc.setCardOpen(id, nowOpen)
        chev.text = if (nowOpen) "▾" else "▸"
    }

    parent.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = LawUi.dp(ctx, 8f) })
}

/** 펼친 카드 속: 설명, 식, 기호 풀이, 숫자 칸, [이 항목 기본값으로], 식 칸 */
private fun SettingsHost.fillFormulaBody(body: LinearLayout, f: FormulaDef, q: String, syncBadge: () -> Unit) {
    val snap = LawSet.calcSnapshot()
    val id = LawSettingsCalc.normalizeId(f.id)

    body.addView(TextView(ctx).apply {
        LawFonts.apply(this, 400)
        text = hlq(f.desc, q)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
        setTextColor(LawUi.SUBTLE)
        setLineSpacing(0f, 1.25f)
        tag = "calc_desc_$id"
    }, LinearLayout.LayoutParams(MATCH, WRAP))

    body.addView(TextView(ctx).apply {
        typeface = Typeface.MONOSPACE
        text = hlq(f.eq, q)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
        setTextColor(LawUi.DOC_TEXT)
        setLineSpacing(0f, 1.3f)
        background = LawUi.roundBg(ctx, LawUi.PAPER, LawUi.LINE, 8f)
        setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 10f))
        tag = "calc_eq_$id"
    }, calcLp(ctx, MATCH, WRAP, top = 10f, bottom = 6f))

    if (f.legend.isNotEmpty()) {
        val leg = LawFlowLayout(ctx, hGapDp = 14f, vGapDp = 4f).apply {
            background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 8f)
            setPadding(LawUi.dp(ctx, 11f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 11f), LawUi.dp(ctx, 8f))
            tag = "calc_legend_$id"
        }
        for ((sym, desc) in f.legend) {
            val sb = SpannableStringBuilder(hlq(sym, q))
            val symEnd = sb.length
            sb.setSpan(TypefaceSpan("monospace"), 0, symEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, symEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(LawUi.DOC_TEXT), 0, symEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(" = ").append(hlq(desc, q))
            leg.addView(TextView(ctx).apply {
                LawFonts.apply(this, 400)
                text = sb
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
                setTextColor(LawUi.SUBTLE)
            })
        }
        body.addView(leg, calcLp(ctx, MATCH, WRAP, bottom = 10f))
    }

    for ((i, p) in f.params.withIndex()) {
        body.addView(buildCalcParamRow(p, snap, q, syncBadge), calcLp(ctx, MATCH, WRAP, top = if (i == 0) 0f else 8f))
    }

    val resetRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
    }
    resetRow.addView(calcResetBtn(ctx, "이 항목 기본값으로") {
        val patch = LinkedHashMap<String, Any?>()
        for (p in f.params) patch[p.key] = null
        f.expr?.let { patch[it.key] = null }
        calcSave(patch)
        renderAll()
    }.apply { tag = "calc_reset_$id" })
    body.addView(resetRow, calcLp(ctx, MATCH, WRAP, top = 10f))

    f.expr?.let { buildCalcExprBox(body, it, snap, syncBadge) }
}

/** 숫자 칸 한 줄: 이름 + 권장 범위, 효과 한 줄, [−] 숫자 [+] 단위 */
private fun SettingsHost.buildCalcParamRow(p: ParamDef, snap: JSONObject, q: String, syncBadge: () -> Unit): View {
    val sp = LawSettingsCalc.PARAM_SPEC[p.key]
    val row = CalcFlexRow(ctx, LawUi.dp(ctx, 220f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 8f)).apply {
        tag = "calc_param_${p.key}"
        background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 9f)
        setPadding(LawUi.dp(ctx, 11f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 11f), LawUi.dp(ctx, 8f))
    }

    val info = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val nameSb = SpannableStringBuilder(hlq(p.label, q))
    val rs = nameSb.length
    nameSb.append(LawSettingsCalc.rangeText(p))
    nameSb.setSpan(
        CalcRangePill(
            bg = LawUi.RAISED, fg = LawUi.SUBTLE,
            textPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f), ctx.resources.displayMetrics),
            padHPx = LawUi.dp(ctx, 6f).toFloat(), padVPx = LawUi.dp(ctx, 1f).toFloat(),
            radiusPx = LawUi.dp(ctx, 5f).toFloat(), marginPx = LawUi.dp(ctx, 6f).toFloat()
        ), rs, nameSb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    )
    info.addView(TextView(ctx).apply {
        LawFonts.apply(this, 600)
        text = nameSb
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.TEXT)
        tag = "calc_pname_${p.key}"
    })
    if (p.eff.isNotEmpty()) {
        info.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = hlq(p.eff, q)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.SUBTLE)
            setLineSpacing(0f, 1.15f)
            tag = "calc_peff_${p.key}"
        }, calcLp(ctx, MATCH, WRAP, top = 2f))
    }
    row.addView(info)

    val num = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 8f)
        setPadding(LawUi.dp(ctx, 6f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 6f), LawUi.dp(ctx, 3f))
    }
    val edit = EditText(ctx).apply {
        LawFonts.apply(this, 600)
        setText(LawSettingsCalc.fmtV(p.key, LawSettingsCalc.value(snap, p.key)))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.TEXT)
        gravity = Gravity.CENTER
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        imeOptions = EditorInfo.IME_ACTION_DONE
        isSingleLine = true
        background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 6f)
        setPadding(LawUi.dp(ctx, 4f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 4f), LawUi.dp(ctx, 3f))
        tag = "calc_in_${p.key}"
    }
    var shown = edit.text.toString()
    fun commitNum(raw: Any?) {
        val v = LawSettingsCalc.clamp(p.key, raw) ?: return
        val s = LawSettingsCalc.fmtV(p.key, v)
        shown = s
        edit.setText(s)
        calcSave(mapOf(p.key to v))
        syncBadge()
    }
    edit.setOnEditorActionListener { _, actionId, ev ->
        val enter = actionId == EditorInfo.IME_ACTION_DONE ||
            (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
        if (enter && edit.text.toString() != shown) commitNum(edit.text.toString())
        false
    }
    edit.setOnFocusChangeListener { _, hasFocus ->
        if (!hasFocus && edit.text.toString() != shown) commitNum(edit.text.toString())
    }
    fun stepBtn(label: String, dir: Int): TextView = TextView(ctx).apply {
        LawFonts.apply(this, 700)
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.TEXT)
        gravity = Gravity.CENTER
        background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f)
        tag = if (dir < 0) "calc_minus_${p.key}" else "calc_plus_${p.key}"
        setOnClickListener {
            if (sp == null) return@setOnClickListener
            val cur = LawSettingsCalc.toNumber(edit.text.toString())
            commitNum((if (cur.isFinite()) cur else sp.def) + dir * sp.step)
        }
    }
    val bw = LawUi.dp(ctx, 28f)
    val bh = LawUi.dp(ctx, 26f)
    val gap = LawUi.dp(ctx, 6f)
    num.addView(stepBtn("−", -1), LinearLayout.LayoutParams(bw, bh))
    num.addView(edit, LinearLayout.LayoutParams(LawUi.dp(ctx, 68f), WRAP).apply { leftMargin = gap; rightMargin = gap })
    num.addView(stepBtn("+", 1), LinearLayout.LayoutParams(bw, bh))
    if (p.suffix.isNotEmpty()) {
        num.addView(TextView(ctx).apply {
            LawFonts.apply(this, 400)
            text = p.suffix
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
            setTextColor(LawUi.TEXT)
        }, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = gap })
    }
    row.addView(num)
    return row
}

/** 식 칸: [계산식 직접 고치기 ▾], 식 입력, 변수 넣기, 바꿔 보기 예시, 허용 연산 안내, 미리보기, [적용]·[기본 계산식으로] */
private fun SettingsHost.buildCalcExprBox(body: LinearLayout, ex: ExprDef, snap: JSONObject, syncBadge: () -> Unit) {
    val ek = ex.key
    val isOpen = LawSettingsCalc.isExprOpen(ek)
    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        tag = "calc_expr_box_$ek"
    }
    box.addView(CalcDashLine(ctx, LawUi.LINE), LinearLayout.LayoutParams(MATCH, max(1, LawUi.dp(ctx, 1f))))

    fun togLabel(open: Boolean): CharSequence = LawUi.spacedArrowLabel("계산식 직접 고치기", if (open) "▴" else "▾")
    val tog = TextView(ctx).apply {
        LawFonts.apply(this, 600)
        text = togLabel(isOpen)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
        setTextColor(LawUi.FOUND)
        background = LawUi.roundBg(ctx, LawUi.ACCENT_TINT, calcBlueLine(), 7f)
        setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 5f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 5f))
        tag = "calc_expr_toggle_$ek"
    }
    box.addView(tog, calcLp(ctx, WRAP, WRAP, top = 9f))

    val exBody = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = LawUi.roundBg(ctx, LawUi.DOC_PAPER, LawUi.LINE, 9f)
        setPadding(LawUi.dp(ctx, 12f), LawUi.dp(ctx, 11f), LawUi.dp(ctx, 12f), LawUi.dp(ctx, 11f))
        visibility = if (isOpen) View.VISIBLE else View.GONE
        tag = "calc_expr_body_$ek"
    }
    box.addView(exBody, calcLp(ctx, MATCH, WRAP, top = 9f))

    val inp = EditText(ctx).apply {
        typeface = Typeface.MONOSPACE
        setText(LawSettingsCalc.exprValue(snap, ek).ifEmpty { LawSettingsCalc.defExpr(ek) })
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.DOC_TEXT)
        filters = arrayOf(InputFilter.LengthFilter(240))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        isSingleLine = true
        background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.STRONG_LINE, 7f)
        setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 8f))
        tag = "calc_expr_in_$ek"
    }
    exBody.addView(inp, LinearLayout.LayoutParams(MATCH, WRAP))

    val pre = TextView(ctx).apply {
        LawFonts.apply(this, 400)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12.5f))
        setLineSpacing(0f, 1.2f)
        setPadding(LawUi.dp(ctx, 10f), LawUi.dp(ctx, 7f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 7f))
        tag = "calc_preview_$ek"
        visibility = View.GONE
    }
    val applyBtn = LawUi.pillBtn(ctx, "적용", primary = true, padH = 11f, padV = 5f).apply { tag = "calc_apply_$ek" }

    fun setApplyEnabled(on: Boolean) {
        applyBtn.isEnabled = on
        applyBtn.alpha = if (on) 1f else 0.45f
    }

    fun showPreviewError(msg: String) {
        pre.text = msg
        pre.setTextColor(LawUi.DANGER)
        pre.background = LawUi.roundBg(ctx, LawUi.BG_ERR, LawUi.blendWithWhite(LawUi.DANGER, 70), 7f)
        setApplyEnabled(false)
    }

    fun updatePreview() {
        val raw = inp.text.toString().trim()
        pre.visibility = View.VISIBLE
        val parsed = CalcExpr.compileWithError(raw, ex.vars)
        val node = parsed.node ?: return showPreviewError(parsed.error)
        val ev = CalcExpr.evalWithError(node, ex.sampleVars)
        if (ev.error.isNotEmpty()) return showPreviewError(ev.error)
        val sb = SpannableStringBuilder(ex.sampleDesc).append(" → 미리보기 점수: ")
        val st = sb.length
        sb.append(LawSettingsCalc.toFixed(ev.value, 4))
        sb.setSpan(StyleSpan(Typeface.BOLD), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        pre.text = sb
        pre.setTextColor(LawUi.DOC_TEXT)
        pre.background = LawUi.roundBg(ctx, LawUi.ACCENT_TINT, 0, 7f)
        setApplyEnabled(true)
    }

    fun smallLabel(t: String): TextView = TextView(ctx).apply {
        LawFonts.apply(this, 400)
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(11.5f))
        setTextColor(LawUi.SUBTLE)
    }

    val chips = LawFlowLayout(ctx, hGapDp = 5f, vGapDp = 5f)
    chips.addView(smallLabel("변수 넣기:"))
    for (v in ex.vars) {
        chips.addView(TextView(ctx).apply {
            typeface = Typeface.MONOSPACE
            text = v
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.FOUND)
            background = LawUi.roundBg(ctx, LawUi.ACCENT_TINT, calcBlueLine(), 6f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 3f))
            tag = "calc_chip_${ek}_$v"
            setOnClickListener {
                val ed = inp.text
                var s = inp.selectionStart
                var e = inp.selectionEnd
                if (s < 0) s = ed.length
                if (e < 0) e = ed.length
                val a = min(s, e)
                val b = max(s, e)
                ed.replace(a, b, v)
                inp.requestFocus()
                inp.setSelection(min(a + v.length, inp.text.length))
                updatePreview()
            }
        })
    }
    exBody.addView(chips, calcLp(ctx, MATCH, WRAP, top = 8f, bottom = 6f))

    val presets = LawFlowLayout(ctx, hGapDp = 5f, vGapDp = 5f)
    presets.addView(smallLabel("바꿔 보기 예시:"))
    for ((idx, pr) in ex.presets.withIndex()) {
        presets.addView(TextView(ctx).apply {
            LawFonts.apply(this, 500)
            text = pr.first
            setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(12f))
            setTextColor(LawUi.TEXT)
            background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.LINE, 6f)
            setPadding(LawUi.dp(ctx, 8f), LawUi.dp(ctx, 3f), LawUi.dp(ctx, 8f), LawUi.dp(ctx, 3f))
            tag = "calc_preset_${ek}_$idx"
            setOnClickListener {
                inp.setText(pr.second)
                updatePreview()
            }
        })
    }
    exBody.addView(presets, calcLp(ctx, MATCH, WRAP, top = 4f, bottom = 8f))

    exBody.addView(smallLabel("허용 연산: +, -, *, /, ^, 괄호 · 허용 함수: ln, log, exp, sqrt, abs, min, max, clip"),
        calcLp(ctx, MATCH, WRAP, bottom = 4f))
    exBody.addView(pre, calcLp(ctx, MATCH, WRAP, top = 6f, bottom = 8f))

    val acts = LawFlowLayout(ctx, hGapDp = 7f, vGapDp = 7f)
    applyBtn.setOnClickListener {
        val raw = inp.text.toString().trim()
        val node = CalcExpr.compileWithError(raw, ex.vars).node
        if (node == null) { updatePreview(); return@setOnClickListener }
        if (CalcExpr.evalWithError(node, ex.sampleVars).error.isNotEmpty()) { updatePreview(); return@setOnClickListener }
        calcSave(mapOf(ek to raw))
        syncBadge()
        nav.showNotice("계산식을 적용했어요.", "ok")
    }
    acts.addView(applyBtn)
    acts.addView(calcResetBtn(ctx, "기본 계산식으로") {
        inp.setText(LawSettingsCalc.defExpr(ek))
        calcSave(mapOf(ek to null))
        syncBadge()
        updatePreview()
        nav.showNotice("기본 계산식으로 되돌렸어요.", "ok")
    }.apply { tag = "calc_def_$ek" })
    exBody.addView(acts, LinearLayout.LayoutParams(MATCH, WRAP))

    inp.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) { if (exBody.visibility == View.VISIBLE) updatePreview() }
    })
    tog.setOnClickListener {
        val open = exBody.visibility != View.VISIBLE
        exBody.visibility = if (open) View.VISIBLE else View.GONE
        LawSettingsCalc.setExprOpen(ek, open)
        tog.text = togLabel(open)
        if (open) updatePreview()
    }
    if (isOpen) updatePreview()

    body.addView(box, calcLp(ctx, MATCH, WRAP, top = 10f))
}

// ---------- 장 ----------

/** '계산식' 장: 안내 상자와 [모든 계산식 기본값으로 되돌리기], 그 아래 카드(처음에는 모두 접힘) */
internal fun SettingsHost.renderCalc() {
    absorbCalcOpenIds()
    addHeading(detailCol, "계산식")
    val top = CalcFlexRow(ctx, LawUi.dp(ctx, 260f), LawUi.dp(ctx, 10f), LawUi.dp(ctx, 10f)).apply {
        tag = "calc_top"
        background = LawUi.roundBg(ctx, LawUi.ACCENT_TINT, calcBlueLine(), 11f)
        setPadding(LawUi.dp(ctx, 15f), LawUi.dp(ctx, 13f), LawUi.dp(ctx, 15f), LawUi.dp(ctx, 13f))
    }
    top.addView(TextView(ctx).apply {
        LawFonts.apply(this, 400)
        text = LawSettingsCalc.introText()
        setTextSize(TypedValue.COMPLEX_UNIT_SP, LawUi.sp(13f))
        setTextColor(LawUi.TEXT)
        setLineSpacing(0f, 1.25f)
        tag = "calc_intro"
    })
    top.addView(calcResetBtn(ctx, "모든 계산식 기본값으로 되돌리기") {
        LawSettingsCalc.resetAll()
        nav.onPdfSettingsChanged()
        calcFlashSaved()
        renderAll()
    }.apply { tag = "calc_reset_all" })
    detailCol.addView(top, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = LawUi.dp(ctx, 14f) })
    for (f in LawSettingsCalc.formulas()) buildFormulaCard(detailCol, f, "")
}

/**
 * 계산식 장을 열고 카드 하나를 펼친 채 그 카드가 위에 오도록 부드럽게 내려간 뒤,
 * 카드 테두리를 1.2초 동안 파랗게 굵게 보여 줍니다. 예전 카드 이름표도 받습니다.
 */
internal fun SettingsHost.jumpToCalcCard(cardId: String) {
    val id = LawSettingsCalc.normalizeId(cardId)
    LawSettingsCalc.setCardOpen(id, true)
    goSection("calc")
    // 창에 붙기 전에도 차례대로 돌도록 화면 대신 메인 핸들러에 맡깁니다(장을 다시 그린 뒤 자리 계산).
    main.postDelayed({
        val card = detailCol.findViewWithTag<View>("calc_card_$id") ?: return@postDelayed
        var y = 0
        var v: View? = card
        while (v != null && v !== detailScroll) {
            y += v.top
            v = v.parent as? View
        }
        detailScroll.smoothScrollTo(0, y)
        val old = card.background
        card.background = LawUi.roundBg(ctx, LawUi.PANEL, LawUi.ACCENT, 11f, 2f)
        main.postDelayed({ card.background = old }, 1200L)
    }, 40L)
}
