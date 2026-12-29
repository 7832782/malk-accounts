package com.malk.accounts

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class ParsedCandidate(
    val label: String,
    val score: Double,
    val source: String,
    val matched: List<String>,
)

data class ParsedAccountResult(
    val ok: Boolean,
    val input: String,
    val normalized: String,
    val type: String,
    val subCategory: String,
    val amount: Double?,
    val note: String,
    val date: LocalDate,
    val time: LocalTime,
    val explicitDate: Boolean,
    val explicitTime: Boolean,
    val needsReview: Boolean,
    val reviewReasons: List<String>,
    val overallConfidence: Double,
    val candidates: List<ParsedCandidate>,
    val error: String? = null,
)

/**
 * 本地零依赖自然语言记账解析器（移植自 query-accounts-local，并补强口语/语音输入边界）。
 *
 * 三层混合结构：
 * 1. 正则 + 中文数字解析日期、时间、金额（含「三块半」「十五点五」「晚上20点」及量词「一块蛋糕」防误判）；
 * 2. 加权标签词典 + 渠道优先 + 饭点时段先验 + 字符模糊兜底选次类；
 * 3. 原句残差法抽备注，不凭空编造原话中没有的内容。
 */
class AccountParser(taxonomyJson: String) {

    private data class PatternRule(val regex: Regex, val weight: Double)

    private data class LabelConfig(
        val aliases: List<String>,
        val equivalent: List<String>,
        val patterns: List<PatternRule>,
        val aliasGuards: Map<String, Regex>,
        val equivalentGuards: Map<String, String>,
        val excludeIf: List<Regex>,
        val channelBoost: Double,
        val fallback: Boolean,
    )

    private data class DateInfo(
        var date: LocalDate? = null,
        var time: LocalTime? = null,
        var period: String? = null,
        val spans: MutableList<IntRange> = mutableListOf(),
        val issues: MutableList<String> = mutableListOf(),
        val dateSpans: MutableList<IntRange> = mutableListOf(),
        val timeSpans: MutableList<IntRange> = mutableListOf(),
        var sourceDate: String? = null,
        var sourceTime: String? = null,
    )

    private data class DateCandidate(
        val start: Int,
        val end: Int,
        val value: LocalDate,
        val hint: String,
        val priority: Int,
    )

    private data class TimeCandidate(
        val start: Int,
        val end: Int,
        val value: LocalTime,
        val period: String?,
        val text: String,
    )

    private data class AmountCandidate(
        val start: Int,
        val end: Int,
        val value: BigDecimal,
        val explicit: Boolean,
        val reason: String,
        var total: Boolean = false,
        var spendMarker: Boolean = false,
    )

    private data class AmountResult(
        val value: Double?,
        val start: Int?,
        val end: Int?,
        val ambiguous: Boolean,
        val confidence: Double,
        val candidates: List<Double>,
        val reason: String?,
        val explicitSpans: List<IntRange>,
    )

    private data class EvidenceEntry(
        val label: String,
        val score: Double,
        val source: String,
        val matched: MutableList<String>,
        val phase: String,
    )

    private data class SubEval(
        val label: String,
        val score: Double,
        val margin: Double,
        val confidence: Double,
        val source: String,
        val phase: String,
        val candidates: List<ParsedCandidate>,
    )

    private val labelsOrder: List<String>
    private val labelConfigs: Map<String, LabelConfig>
    private val genericTerms: List<String>
    private val genericPatterns: List<Regex>
    private val genericScore: Double
    private val mealPeriods: Map<String, List<String>>
    private val incomeTerms: List<String>
    private val incomeExclusions: List<String>
    private val prefixStrip: Map<String, List<String>>
    private val leadingFillers: List<String>
    private val trailingFillers: List<String>
    private val ignoreTerms: List<String>
    private val ignoreTermRegexes: List<Regex>
    private val labelEquivalentSet: Map<String, Set<String>>
    private val labelEquivalentRegexes: Map<String, List<Regex>>
    private val bareVerbs: List<String>
    private val fallbackLabel: String
    private val mealLabels: Set<String>
    private val cueTerms: List<String>
    private val rightCueTerms: List<String>

    init {
        val root = JSONObject(taxonomyJson)
        fallbackLabel = root.optString("fallback_label", "其他")

        val labelsObj = root.getJSONObject("labels")
        val order = mutableListOf<String>()
        val cfgMap = LinkedHashMap<String, LabelConfig>()
        val keys = labelsObj.keys()
        while (keys.hasNext()) {
            val label = keys.next()
            order.add(label)
            val obj = labelsObj.getJSONObject(label)
            val aliases = obj.optJSONArray("aliases").toStringList().map { compact(it) }
            val eq = obj.optJSONArray("equivalent")?.toStringList() ?: listOf(label)
            val patterns = buildList {
                val arr = obj.optJSONArray("patterns") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    add(PatternRule(Regex(p.getString("regex"), RegexOption.IGNORE_CASE), p.optDouble("weight", 4.0)))
                }
            }
            val aliasGuards = buildMap {
                val gObj = obj.optJSONObject("alias_guards")
                if (gObj != null) {
                    val gk = gObj.keys()
                    while (gk.hasNext()) {
                        val k = gk.next()
                        put(compact(k), Regex(gObj.getString(k), RegexOption.IGNORE_CASE))
                    }
                }
            }
            val eqGuards = buildMap {
                val gObj = obj.optJSONObject("equivalent_guards")
                if (gObj != null) {
                    val gk = gObj.keys()
                    while (gk.hasNext()) {
                        val k = gk.next()
                        put(k, gObj.getString(k))
                    }
                }
            }
            val excludeIf = obj.optJSONArray("exclude_if").toStringList().map {
                Regex(it, RegexOption.IGNORE_CASE)
            }
            cfgMap[label] = LabelConfig(
                aliases = aliases,
                equivalent = eq,
                patterns = patterns,
                aliasGuards = aliasGuards,
                equivalentGuards = eqGuards,
                excludeIf = excludeIf,
                channelBoost = obj.optDouble("channel_boost", 0.0),
                fallback = obj.optBoolean("fallback", false),
            )
        }
        labelsOrder = order
        labelConfigs = cfgMap

        val gmObj = root.getJSONObject("generic_meals")
        genericTerms = gmObj.optJSONArray("terms").toStringList().map { it.lowercase() }
        genericPatterns = buildList {
            val arr = gmObj.optJSONArray("patterns") ?: JSONArray()
            for (i in 0 until arr.length()) {
                add(Regex(arr.getJSONObject(i).getString("regex"), RegexOption.IGNORE_CASE))
            }
        }
        genericScore = gmObj.optDouble("score", 3.2)

        val mpObj = root.getJSONObject("meal_periods")
        mealPeriods = buildMap {
            val mk = mpObj.keys()
            while (mk.hasNext()) {
                val k = mk.next()
                put(k, mpObj.optJSONArray(k).toStringList())
            }
        }
        mealLabels = mealPeriods.keys + setOf("餐饮", "聚餐", "请客", "外卖")

        incomeTerms = root.optJSONArray("income_terms").toStringList()
        incomeExclusions = root.optJSONArray("income_exclusions").toStringList()

        val psObj = root.optJSONObject("prefix_strip")
        prefixStrip = buildMap {
            if (psObj != null) {
                val pk = psObj.keys()
                while (pk.hasNext()) {
                    val k = pk.next()
                    put(k, psObj.optJSONArray(k).toStringList().sortedByDescending { it.length })
                }
            }
        }

        val noteObj = root.getJSONObject("note")
        leadingFillers = noteObj.optJSONArray("leading_fillers").toStringList().sortedByDescending { it.length }
        trailingFillers = noteObj.optJSONArray("trailing_fillers").toStringList().sortedByDescending { it.length }
        ignoreTerms = noteObj.optJSONArray("ignore_terms").toStringList().sortedByDescending { it.length }
        ignoreTermRegexes = ignoreTerms.map { Regex(Regex.escape(it), RegexOption.IGNORE_CASE) }
        bareVerbs = noteObj.optJSONArray("bare_verbs").toStringList().sortedByDescending { it.length }

        val eqSetMap = HashMap<String, Set<String>>(labelConfigs.size)
        val eqRegexMap = HashMap<String, List<Regex>>(labelConfigs.size)
        for ((label, cfg) in labelConfigs) {
            val eqList = (cfg.equivalent + label + ignoreTerms)
                .distinct()
                .sortedByDescending { it.length }
            eqSetMap[label] = eqList.toSet()
            eqRegexMap[label] = eqList.map { term ->
                val guard = cfg.equivalentGuards[term]
                val pat = Regex.escape(term) + if (guard != null) "(?!$guard)" else ""
                Regex(pat, RegexOption.IGNORE_CASE)
            }
        }
        labelEquivalentSet = eqSetMap
        labelEquivalentRegexes = eqRegexMap

        cueTerms = buildList {
            addAll(genericTerms)
            for (cfg in labelConfigs.values) {
                for (a in cfg.aliases) if (a.length >= 2) add(a)
                for (t in cfg.equivalent) add(t.lowercase())
            }
        }.filter { it.isNotEmpty() }
        rightCueTerms = (cueTerms + genericTerms).filter { it.isNotEmpty() }.sortedByDescending { it.length }
    }

    fun parse(text: String, now: LocalDateTime = LocalDateTime.now().withSecond(0).withNano(0)): ParsedAccountResult {
        val norm = normalizeText(text)
        val nowDate = now.toLocalDate()
        val nowTime = now.toLocalTime().withSecond(0).withNano(0)
        if (norm.isEmpty()) {
            return ParsedAccountResult(
                ok = false,
                input = text,
                normalized = norm,
                type = "支出",
                subCategory = fallbackLabel,
                amount = null,
                note = "",
                date = nowDate,
                time = nowTime,
                explicitDate = false,
                explicitTime = false,
                needsReview = true,
                reviewReasons = listOf("empty_input"),
                overallConfidence = 0.0,
                candidates = emptyList(),
                error = "输入为空",
            )
        }

        val dt = extractDateTime(norm, now)
        val maskedForAmount = maskSpans(norm, dt.spans)
        val amount = extractAmount(maskedForAmount)

        val removeForContent = mutableListOf<IntRange>()
        removeForContent.addAll(dt.spans)
        if (amount.start != null && amount.end != null) {
            removeForContent.add(amount.start until amount.end)
        }
        val contentText = maskSpans(norm, removeForContent)

        val subEval = scoreSubcategories(norm, contentText, now, dt)
        var label = subEval.label
        val (recordType, typeConf) = detectType(norm, label)
        var overrideReason: String? = null
        if (recordType == "收入" && label != "工资") {
            label = fallbackLabel
            overrideReason = "income_without_salary_label"
        }

        val noteRemoveSpans = mutableListOf<IntRange>()
        noteRemoveSpans.addAll(dt.spans)
        noteRemoveSpans.addAll(amount.explicitSpans)
        if (amount.start != null && amount.end != null) {
            noteRemoveSpans.add(amount.start until amount.end)
        }
        val note = extractNote(norm, label, noteRemoveSpans)

        val reasons = linkedSetOf<String>()
        if (amount.value == null) reasons.add("missing_amount")
        if (amount.ambiguous) reasons.add("ambiguous_amount")
        if (amount.value != null && amount.confidence < 0.6) reasons.add("low_confidence_amount")
        if (subEval.source == "fallback") reasons.add("fallback_subcategory")
        if (subEval.phase == "fuzzy") reasons.add("fuzzy_subcategory")
        if (subEval.source != "fallback" && subEval.margin < 0.45) reasons.add("ambiguous_subcategory")
        if (overrideReason != null) reasons.add(overrideReason)
        reasons.addAll(dt.issues)

        var overall = if (amount.value == null) {
            minOf(typeConf, subEval.confidence, 0.6)
        } else {
            minOf(typeConf, subEval.confidence, amount.confidence, 0.98)
        }
        if (reasons.isNotEmpty()) overall = min(overall, 0.68)
        overall = round3(overall.coerceIn(0.0, 1.0))

        return ParsedAccountResult(
            ok = true,
            input = text,
            normalized = norm,
            type = recordType,
            subCategory = label,
            amount = amount.value,
            note = note,
            date = dt.date ?: nowDate,
            time = dt.time ?: nowTime,
            explicitDate = dt.date != null,
            explicitTime = dt.time != null,
            needsReview = reasons.isNotEmpty(),
            reviewReasons = reasons.toList(),
            overallConfidence = overall,
            candidates = subEval.candidates,
        )
    }

    private fun extractDateTime(text: String, now: LocalDateTime): DateInfo {
        val info = DateInfo()
        val dateCands = dateCandidates(text, now)
        for (cand in dateCands) {
            val follow = text.substring(cand.end, min(text.length, cand.end + 8))
            if (cand.hint in FUTURE_HINTS && FUTURE_MEAL_FOLLOW_RE.containsMatchIn(follow)) {
                if ("future_date_may_be_note" !in info.issues) {
                    info.issues.add("future_date_may_be_note")
                }
            }
        }
        if (dateCands.map { it.value }.toSet().size > 1) {
            info.issues.add("multiple_dates")
        }
        for (c in dateCands) info.dateSpans.add(c.start until c.end)
        if (dateCands.isNotEmpty()) {
            val chosen = dateCands.first()
            info.date = chosen.value
            info.sourceDate = chosen.hint
        }

        val timeCands = timeCandidates(text)
        if (timeCands.map { it.value }.toSet().size > 1) {
            info.issues.add("multiple_times")
        }
        for (c in timeCands) info.timeSpans.add(c.start until c.end)
        if (timeCands.isNotEmpty()) {
            val chosen = timeCands.first()
            info.time = chosen.value
            info.sourceTime = chosen.text
            if (chosen.period != null) {
                info.period = detectPeriod(chosen.period)
            }
        }

        if (info.period == null) {
            info.period = detectPeriod(text)
        }
        for (cand in dateCands) {
            if (info.period != null) break
            when (cand.hint) {
                "昨晚", "昨夜", "今晚", "明晚" -> info.period = "晚餐"
                "今早", "明早" -> info.period = "早餐"
            }
        }

        info.spans.addAll(mergeSpans(info.dateSpans + info.timeSpans))
        return info
    }

    private fun dateCandidates(text: String, now: LocalDateTime): List<DateCandidate> {
        val candidates = mutableListOf<DateCandidate>()
        val today = now.toLocalDate()

        fun add(start: Int, end: Int, value: LocalDate?, hint: String, priority: Int) {
            if (value != null) {
                candidates.add(DateCandidate(start, end, value, hint, priority))
            }
        }

        // 2026-12-13 / 2026/12/13 / 2026.12.13 / 2026年12月13日
        for (m in DATE_YMD_RE.findAll(text)) {
            val y = m.groupValues[1].toIntOrNull() ?: continue
            val mo = m.groupValues[2].toIntOrNull() ?: continue
            val d = m.groupValues[3].toIntOrNull() ?: continue
            val value = runCatching { LocalDate.of(y, mo, d) }.getOrNull() ?: continue
            add(m.range.first, m.range.last + 1, value, m.value, 10)
        }

        // 明年1月2日 / 12月13日
        for (m in DATE_MD_RE.findAll(text)) {
            var y = today.year
            when (m.groupValues[1]) {
                "去年" -> y -= 1
                "明年" -> y += 1
            }
            val mo = m.groupValues[2].toIntOrNull() ?: continue
            val d = m.groupValues[3].toIntOrNull() ?: continue
            val value = runCatching { LocalDate.of(y, mo, d) }.getOrNull() ?: continue
            add(m.range.first, m.range.last + 1, value, m.value, 8)
        }

        // 上个月13号 / 这个月5号 / 下个月1号
        for (m in DATE_REL_MONTH_RE.findAll(text)) {
            val offset = when (m.groupValues[1]) {
                "上个月" -> -1
                "下个月" -> 1
                else -> 0
            }
            var y = today.year
            var mo = today.monthValue + offset
            while (mo <= 0) {
                mo += 12
                y -= 1
            }
            while (mo > 12) {
                mo -= 12
                y += 1
            }
            val d = m.groupValues[2].toIntOrNull() ?: continue
            val value = runCatching { LocalDate.of(y, mo, d) }.getOrNull() ?: continue
            add(m.range.first, m.range.last + 1, value, m.value, 7)
        }

        for ((word, delta) in RELATIVE_DAYS_SORTED) {
            var pos = 0
            while (true) {
                val idx = text.indexOf(word, pos)
                if (idx < 0) break
                add(idx, idx + word.length, today.plusDays(delta.toLong()), word, 5)
                pos = idx + word.length
            }
        }

        for (m in DATE_N_DAYS_RE.findAll(text)) {
            val days = m.groupValues[1].toIntOrNull() ?: continue
            if (days > 3650) continue
            val delta = if (m.groupValues[2] == "前") -days else days
            add(m.range.first, m.range.last + 1, today.plusDays(delta.toLong()), m.value, 6)
        }

        for (m in DATE_WEEKDAY_RE.findAll(text)) {
            val prefix = m.groupValues[1].ifEmpty { null }
            val target = m.groupValues[2]
            val value = weekdayDate(today, prefix, target)
            add(m.range.first, m.range.last + 1, value, m.value, 4)
        }

        val filtered = candidates.filter { cand ->
            val follow = text.substring(cand.end, min(text.length, cand.end + 8))
            !(cand.hint in FUTURE_HINTS && LOGISTICS_FOLLOW_RE.containsMatchIn(follow))
        }

        val sorted = filtered.sortedWith(
            compareBy<DateCandidate> { -(it.end - it.start) }
                .thenBy { -it.priority }
                .thenBy { it.start }
        )
        val selected = mutableListOf<DateCandidate>()
        for (cand in sorted) {
            val span = cand.start until cand.end
            if (overlaps(span, selected.map { it.start until it.end })) continue
            selected.add(cand)
        }
        selected.sortBy { it.start }
        return selected
    }

    private fun timeCandidates(text: String): List<TimeCandidate> {
        val candidates = mutableListOf<TimeCandidate>()

        for (m in TIME_COLON_RE.findAll(text)) {
            val period = m.groupValues[1].ifEmpty { null }
            val hour = m.groupValues[2].toIntOrNull() ?: continue
            val minute = m.groupValues[3].toIntOrNull() ?: continue
            val value = clockTime(hour, minute, period) ?: continue
            candidates.add(TimeCandidate(m.range.first, m.range.last + 1, value, period, m.value))
        }

        for (m in TIME_DIAN_RE.findAll(text)) {
            val period = m.groupValues[1].ifEmpty { null }
            val hourRaw = m.groupValues[2]
            val unitChar = m.groupValues[3]
            val half = m.groupValues[4]
            val quarter = m.groupValues[5]
            val minRaw = m.groupValues[6].trim()
            val hasFen = m.groupValues[7].isNotEmpty()
            val hasDetail = half.isNotEmpty() || quarter.isNotEmpty() || minRaw.isNotEmpty()

            val hourIsDigits = hourRaw.all { it.isDigit() }
            if (!hourIsDigits && period == null && !hasDetail) {
                // 避免「一点/两点」等口语被当成时间
                continue
            }
            val end = m.range.last + 1
            val following = if (end < text.length) text[end] else null
            // "十五点五元" 是中文小数金额，不是 15:05
            if (following != null && following in "元块圆钱毛角") {
                continue
            }
            // 口语修复：无时段词、无「分」、用「点」、纯中文数词 + 单个中文数字（如「十五点五」「十二点八」）视为小数金额而非 15:05
            if (period == null && unitChar == "点" && !hasFen && half.isEmpty() && quarter.isEmpty() &&
                !hourIsDigits && minRaw.length == 1 && minRaw[0] in CN_DIGITS
            ) {
                continue
            }
            val hour = if (hourIsDigits) hourRaw.toIntOrNull() else parseCnNumber(hourRaw)
            if (hour == null) continue

            val minute = when {
                half == "半" -> 30
                quarter == "一刻" -> 15
                quarter == "三刻" -> 45
                minRaw.isNotEmpty() -> {
                    val v = if (minRaw.all { it.isDigit() }) minRaw.toIntOrNull() else parseCnNumber(minRaw)
                    v ?: continue
                }
                else -> 0
            }

            // 口语修复：允许「晚上20点 / 下午14点」，仅拦截与上午/凌晨冲突的 >12 小时
            if (period != null && period in MORNING_PERIODS && hour > 12) {
                continue
            }
            val value = clockTime(hour, minute, period) ?: continue
            candidates.add(TimeCandidate(m.range.first, end, value, period, m.value))
        }

        val sorted = candidates.sortedWith(
            compareBy<TimeCandidate> { -(it.end - it.start) }.thenBy { it.start }
        )
        val selected = mutableListOf<TimeCandidate>()
        for (cand in sorted) {
            val span = cand.start until cand.end
            if (overlaps(span, selected.map { it.start until it.end })) continue
            selected.add(cand)
        }
        selected.sortBy { it.start }
        return selected
    }

    private fun detectPeriod(text: String): String? {
        var bestStart = Int.MAX_VALUE
        var bestNegLen = 0
        var bestLabel: String? = null
        for ((label, words) in mealPeriods) {
            for (word in words) {
                val start = text.indexOf(word)
                if (start >= 0) {
                    val negLen = -word.length
                    if (start < bestStart || (start == bestStart && negLen < bestNegLen)) {
                        bestStart = start
                        bestNegLen = negLen
                        bestLabel = label
                    }
                }
            }
        }
        return bestLabel
    }

    private fun extractAmount(masked: String): AmountResult {
        val explicit = mutableListOf<AmountCandidate>()
        val occupied = mutableListOf<IntRange>()

        for ((reason, regex) in EXPLICIT_AMOUNT_PATTERNS) {
            for (m in regex.findAll(masked)) {
                val span = m.range.first until (m.range.last + 1)
                if (overlaps(span, occupied)) continue
                val rawNum = m.groupValues[1]
                if (rawNum.isEmpty()) continue

                if (reason == "unit") {
                    val unitText = m.value
                    if ("块" in unitText && "钱" !in unitText) {
                        val end = span.last + 1
                        val following = masked.substring(end, min(masked.length, end + 4))
                        if (following.isNotEmpty() && following[0] in "去来走吃喝玩乐做看买儿") {
                            continue
                        }
                        // 口语量词保护：「一块蛋糕 25」「两块肥皂 10」中的「块」是量词而非货币
                        if (KUAI_MEASURE_FOLLOW_RE.containsMatchIn(following)) {
                            continue
                        }
                    }
                }
                if (reason == "cn_decimal" && isQuantityFollow(masked, span.last + 1)) {
                    continue
                }

                var value = toDecimal(rawNum) ?: continue
                if (reason == "yuan_jiao") {
                    val jiaoRaw = m.groupValues[2]
                    val jiao = when {
                        jiaoRaw == "半" -> 5
                        jiaoRaw.all { it.isDigit() } -> jiaoRaw.toIntOrNull() ?: -1
                        else -> CN_DIGIT_MAP[jiaoRaw[0]] ?: -1
                    }
                    if (jiao !in 0..9) continue
                    value = value.add(BigDecimal(jiao).divide(BigDecimal.TEN))
                    if (isQuantityFollow(masked, span.last + 1)) continue
                } else if (reason == "jiao") {
                    value = value.divide(BigDecimal.TEN)
                }
                if (value < BigDecimal.ZERO) continue

                explicit.add(
                    AmountCandidate(
                        start = span.first,
                        end = span.last + 1,
                        value = value,
                        explicit = true,
                        reason = reason,
                    )
                )
                occupied.add(span)
            }
        }

        explicit.sortBy { it.start }

        val bareText = maskSpans(masked, explicit.map { it.start until it.end })
        val bareCandidates = mutableListOf<AmountCandidate>()
        for (m in BARE_NUMBER_RE.findAll(bareText)) {
            val end = m.range.last + 1
            if (isQuantityFollow(bareText, end)) continue
            val value = toDecimal(m.groupValues[1]) ?: continue
            bareCandidates.add(
                AmountCandidate(
                    start = m.range.first,
                    end = end,
                    value = value,
                    explicit = false,
                    reason = "bare",
                )
            )
        }

        val all = (explicit + bareCandidates).sortedBy { it.start }
        for (cand in all) {
            val pre = masked.substring(max(0, cand.start - 14), cand.start)
            cand.spendMarker = SPEND_MARKER_RE.containsMatchIn(pre)
            cand.total = TOTAL_MARKER_RE.containsMatchIn(pre)
        }

        val totalCands = explicit.filter { it.total } + bareCandidates.filter { it.total }
        var ambiguous = false
        val chosen: AmountCandidate? = when {
            totalCands.isNotEmpty() -> {
                val sorted = totalCands.sortedWith(compareBy<AmountCandidate> { it.spendMarker }.thenBy { it.start })
                if (totalCands.map { it.value.stripTrailingZeros() }.toSet().size > 1) ambiguous = true
                sorted.last()
            }
            explicit.isNotEmpty() -> {
                val sorted = explicit.sortedWith(compareBy<AmountCandidate> { it.spendMarker }.thenBy { it.start })
                if (explicit.map { it.value.stripTrailingZeros() }.toSet().size > 1) ambiguous = true
                sorted.last()
            }
            bareCandidates.isNotEmpty() -> {
                val sorted = bareCandidates.sortedWith(
                    compareBy<AmountCandidate> { it.spendMarker }
                        .thenBy { it.value.compareTo(BigDecimal.ZERO) != 0 }
                        .thenBy { it.start }
                )
                if (bareCandidates.count { it.spendMarker } > 1) ambiguous = true
                sorted.last()
            }
            else -> null
        }

        val values = mutableListOf<Double>()
        val seenKeys = mutableSetOf<String>()
        for (c in all) {
            val key = c.value.stripTrailingZeros().toPlainString()
            if (seenKeys.add(key)) values.add(plainAmount(c.value))
        }

        if (chosen == null) {
            return AmountResult(
                value = null,
                start = null,
                end = null,
                ambiguous = false,
                confidence = 0.0,
                candidates = values,
                reason = null,
                explicitSpans = emptyList(),
            )
        }

        var conf = when {
            chosen.total -> 0.95
            chosen.explicit -> 0.98
            chosen.reason == "decimal" -> 0.86
            else -> 0.72
        }
        if (ambiguous) conf = min(conf, 0.55)

        return AmountResult(
            value = plainAmount(chosen.value),
            start = chosen.start,
            end = chosen.end,
            ambiguous = ambiguous,
            confidence = conf,
            candidates = values,
            reason = chosen.reason,
            explicitSpans = explicit.map { it.start until it.end },
        )
    }

    private fun aliasMatches(label: String, matchText: String, start: Int, end: Int): Boolean {
        val guard = labelConfigs[label]?.aliasGuards?.get(matchText.substring(start, end).lowercase()) ?: return true
        val window = matchText.substring(max(0, start - 6), min(matchText.length, end + 8))
        return !guard.containsMatchIn(window)
    }

    private fun scoreSubcategories(
        text: String,
        contentText: String,
        now: LocalDateTime,
        dt: DateInfo,
    ): SubEval {
        val textLower = text.lowercase()
        val matchText = compact(text)
        val scores = HashMap<String, Double>()
        val evidence = HashMap<String, EvidenceEntry>()

        fun note(label: String, score: Double, source: String, term: String, phase: String) {
            val prev = evidence[label]
            if (prev == null || score > prev.score) {
                evidence[label] = EvidenceEntry(label, round3(score), source, mutableListOf(term), phase)
            } else if (term !in prev.matched) {
                prev.matched.add(term)
            }
            scores[label] = max(scores[label] ?: 0.0, score)
        }

        for ((label, cfg) in labelConfigs) {
            if (cfg.excludeIf.any { it.containsMatchIn(textLower) }) continue
            val eqTerms = cfg.equivalent.map { compact(it) }.toMutableSet().apply { add(compact(label)) }
            val compactLabel = compact(label)

            for (alias in cfg.aliases) {
                if (alias.isEmpty()) continue
                var pos = 0
                while (true) {
                    val idx = matchText.indexOf(alias, pos)
                    if (idx < 0) break
                    pos = idx + max(1, alias.length)
                    if (!aliasMatches(label, matchText, idx, idx + alias.length)) continue

                    var score = 2.6 + 0.55 * min(alias.length, 4)
                    var source = when {
                        alias == compactLabel -> {
                            score += 2.5
                            "exact"
                        }
                        alias in eqTerms -> {
                            score += 0.3
                            "equivalent"
                        }
                        else -> "alias"
                    }
                    if (cfg.channelBoost != 0.0) {
                        score += cfg.channelBoost
                        source = "channel"
                    }
                    note(label, score, source, alias, "alias")
                }
            }

            for (rule in cfg.patterns) {
                val m = rule.regex.find(textLower)
                if (m != null) {
                    note(label, rule.weight, "pattern", m.value, "pattern")
                }
            }
        }

        val explicitMeal = mealLabels.any { (scores[it] ?: 0.0) > 0.0 }
        if (!explicitMeal) {
            val hitTerms = mutableListOf<String>()
            for (term in genericTerms) {
                if (term in matchText) hitTerms.add(term)
            }
            for (p in genericPatterns) {
                val m = p.find(textLower)
                if (m != null) hitTerms.add(m.value)
            }
            if (hitTerms.isNotEmpty()) {
                val meal = resolveMeal(now, dt)
                note(meal, genericScore, "generic_meal", hitTerms.first(), "generic")
            }
        }

        val hasStrong = scores.values.any { it >= 2.6 }
        if (!hasStrong) {
            val query = FUZZY_STRIP_RE.replace(contentText.lowercase(), "")
            var bestLabel: String? = null
            var bestSim = 0.0
            var bestAlias = ""
            for (label in labelsOrder) {
                val cfg = labelConfigs[label] ?: continue
                if (cfg.fallback) continue
                val cands = listOf(label.lowercase()) + cfg.aliases
                for (alias in cands) {
                    if (alias.length < 2) continue
                    val sim = fuzzySimilarity(query, alias)
                    if (sim > bestSim) {
                        bestLabel = label
                        bestSim = sim
                        bestAlias = alias
                    }
                }
            }
            if (bestLabel != null && bestSim >= 0.5) {
                note(bestLabel, 1.0 + bestSim * 2.0, "fuzzy", bestAlias, "fuzzy")
            }
        }

        if (scores.isEmpty()) {
            scores[fallbackLabel] = 0.4
            evidence[fallbackLabel] = EvidenceEntry(fallbackLabel, 0.4, "fallback", mutableListOf(), "fallback")
        }

        val ranked = scores.entries.sortedWith(
            compareByDescending<Map.Entry<String, Double>> { it.value }
                .thenBy { labelsOrder.indexOf(it.key) }
        )
        val topLabel = ranked[0].key
        val topScore = ranked[0].value
        val secondScore = if (ranked.size > 1) ranked[1].value else 0.0
        val margin = topScore - secondScore
        val ev = evidence.getValue(topLabel)

        var conf = when {
            ev.source == "fallback" -> 0.30
            ev.phase == "fuzzy" -> 0.50
            ev.phase == "generic" -> if (margin >= 0.4) 0.72 else 0.58
            margin >= 0.8 -> if (ev.source in setOf("exact", "channel", "pattern")) 0.95 else 0.90
            margin >= 0.45 -> 0.78
            else -> 0.62
        }
        if (margin < 0.45 && ev.source != "fallback") conf = min(conf, 0.62)

        val topCandidates = ranked.take(3).map { (lbl, sc) ->
            val e = evidence.getValue(lbl)
            ParsedCandidate(lbl, round3(sc), e.source, e.matched.toList())
        }

        return SubEval(
            label = topLabel,
            score = round3(topScore),
            margin = round3(margin),
            confidence = round3(conf),
            source = ev.source,
            phase = ev.phase,
            candidates = topCandidates,
        )
    }

    private fun resolveMeal(now: LocalDateTime, dt: DateInfo): String {
        val t = dt.time
        if (t != null) return hourToMeal(t.hour)
        if (dt.period != null) return dt.period!!
        return hourToMeal(now.hour)
    }

    private fun hourToMeal(hour: Int): String = when (hour) {
        in 5..9 -> "早餐"
        in 10..15 -> "午餐"
        in 16..21 -> "晚餐"
        else -> "宵夜"
    }

    private fun extractNote(text: String, label: String, removeSpans: List<IntRange>): String {
        val merged = mergeSpans(removeSpans)
        val chars = text.toCharArray()
        for (r in merged) {
            for (i in r) {
                if (i in chars.indices) chars[i] = '|'
            }
        }
        val marked = String(chars)
        val segments = NOTE_SPLIT_RE.split(marked)
        val cleaned = mutableListOf<String>()
        for (rawSeg in segments) {
            val seg = rawSeg.trim()
            if (seg.isEmpty()) continue
            val value = cleanNoteSegment(seg, label)
            if (value.isNotEmpty()) cleaned.add(value)
        }
        return MULTI_SPACE_RE.replace(cleaned.joinToString(" "), " ").trim(' ', '，', '。', '、', '；', ';')
    }

    private fun cleanNoteSegment(segment: String, label: String): String {
        var seg = stripEdges(segment.trim())
        if (seg.isEmpty()) return ""

        val equivalents = labelEquivalentSet[label] ?: (ignoreTerms + label).toSet()
        val eqRegexes = labelEquivalentRegexes[label] ?: listOf(Regex(Regex.escape(label), RegexOption.IGNORE_CASE))
        val prefixTerms = prefixStrip[label].orEmpty()

        for (re in eqRegexes) {
            seg = re.replace(seg, "")
        }
        seg = stripEdges(seg)
        if (seg.isEmpty()) return ""

        var changed = true
        while (changed && seg.isNotEmpty()) {
            changed = false
            for (term in prefixTerms) {
                if (seg.startsWith(term, ignoreCase = true)) {
                    seg = stripEdges(seg.substring(term.length))
                    changed = true
                    break
                }
            }
            if (seg.isEmpty()) break
            for (term in leadingFillers) {
                if (seg.startsWith(term, ignoreCase = true)) {
                    seg = stripEdges(seg.substring(term.length))
                    changed = true
                    break
                }
            }
            if (seg.isEmpty()) break
            for (term in ignoreTerms) {
                if (seg.startsWith(term, ignoreCase = true)) {
                    seg = stripEdges(seg.substring(term.length))
                    changed = true
                    break
                }
            }
        }

        repeat(2) {
            var removed = false
            for (verb in bareVerbs) {
                if (!seg.startsWith(verb) || seg.length <= verb.length) continue
                val rest = stripEdges(seg.substring(verb.length))
                val restCompact = compact(rest)
                if (rest.isNotEmpty() && cueTerms.any { restCompact.startsWith(it) }) {
                    seg = rest
                    removed = true
                    break
                }
            }
            if (!removed) return@repeat
        }

        if ("买" in seg) {
            var pos = seg.indexOf('买')
            while (pos >= 0) {
                val left = seg.substring(0, pos)
                val rightEdge = stripEdges(seg.substring(pos + 1))
                val rightCompact = compact(rightEdge)
                if (left.isNotEmpty() && rightEdge.isNotEmpty() && rightCueTerms.any { rightCompact.startsWith(it) }) {
                    seg = left + rightEdge
                    break
                }
                pos = seg.indexOf('买', pos + 1)
            }
        }

        changed = true
        while (changed && seg.isNotEmpty()) {
            changed = false
            for (term in trailingFillers) {
                if (seg.endsWith(term, ignoreCase = true)) {
                    seg = stripEdges(seg.substring(0, seg.length - term.length))
                    changed = true
                    break
                }
            }
            if (changed) continue
            for (verb in TRAILING_SINGLE_VERBS) {
                if (seg.endsWith(verb) && seg.length > 1) {
                    seg = stripEdges(seg.substring(0, seg.length - verb.length))
                    changed = true
                    break
                }
            }
        }

        while (seg.isNotEmpty() && seg.last() in PARTICLES) {
            seg = seg.dropLast(1)
        }
        seg = stripEdges(seg)
        while (seg.isNotEmpty() && (seg.first() == '的' || seg.first() == '了')) {
            seg = seg.drop(1).trimStart()
        }
        seg = stripEdges(seg)

        for (re in ignoreTermRegexes) {
            seg = re.replace(seg, "")
        }
        seg = MULTI_SPACE_RE.replace(seg, " ").trim()

        if (seg in equivalents || seg == label || seg == "的" || seg == "了") return ""
        if (seg in bareVerbs || seg in EMPTY_NOTE_RESIDUALS) return ""
        return seg
    }

    private fun detectType(text: String, label: String): Pair<String, Double> {
        val lower = text.lowercase()
        var foundIncome = false
        for (term in incomeTerms) {
            val termLower = term.lowercase()
            var start = 0
            while (true) {
                val idx = lower.indexOf(termLower, start)
                if (idx < 0) break
                start = idx + max(1, termLower.length)
                val window = lower.substring(max(0, idx - 4), min(lower.length, idx + termLower.length + 6))
                if (incomeExclusions.any { it.lowercase() in window }) continue
                if (term in SALARY_LIKE_TERMS) {
                    val spendGuard = SALARY_SPEND_GUARDS[term]
                    if (spendGuard != null && spendGuard.containsMatchIn(window)) continue
                }
                foundIncome = true
                break
            }
            if (foundIncome) break
        }
        // 补强口语「收到报销 / 报销了」
        if (!foundIncome && REIMBURSE_INCOME_RE.containsMatchIn(lower)) {
            foundIncome = true
        }
        if (foundIncome) return "收入" to 0.95
        if (label == "工资") return "收入" to 0.96
        return "支出" to 0.98
    }

    companion object {
        @Volatile
        private var cachedInstance: AccountParser? = null

        fun getInstance(context: Context): AccountParser {
            cachedInstance?.let { return it }
            return synchronized(this) {
                cachedInstance ?: AccountParser(
                    context.assets.open("taxonomy.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                ).also { cachedInstance = it }
            }
        }

        private val PERIOD_WORDS = listOf(
            "凌晨", "早上", "早晨", "上午", "中午", "下午", "傍晚", "晚上",
            "夜里", "深夜", "半夜", "今晚", "昨晚", "明晚",
        )
        private val MORNING_PERIODS = setOf("早上", "早晨", "上午", "今早", "明早", "凌晨")
        private val PERIOD_RE = PERIOD_WORDS.joinToString("|")
        private const val CN_DIGITS = "零〇一二两三四五六七八九"
        private const val CN_NUMBER_CHARS = "零〇一二两三四五六七八九十百千万"
        private val CN_DIGIT_MAP = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2,
            '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        )
        private val CN_UNIT_MAP = mapOf('十' to 10, '百' to 100, '千' to 1000, '万' to 10000)

        private const val PUNCT_CHARS = " \t\r\n，。！？、,.!?;；:：~～（）()【】[]《》<>\"'“”‘’"
        private val COMPACT_STRIP_RE = Regex("[\\s，。！？、,.!?;；:：~～\"'“”‘’（）()【】\\[\\]《》<>]+")
        private val MULTI_SPACE_RE = Regex("[ \t]+")
        private val FUZZY_STRIP_RE = Regex("[\\d\\s，。！？,.!?]+")
        private val NOTE_SPLIT_RE = Regex("\\|+|[，,。；;！!？?:：]+")

        private val QUANTITY_WORDS = listOf(
            "个", "只", "件", "杯", "碗", "份", "瓶", "斤", "克", "公斤", "千克",
            "张", "次", "人", "晚", "天", "盒", "包", "袋", "本", "台", "部", "双",
            "套", "支", "把", "位", "站", "代", "寸", "年", "月", "日", "号", "点",
            "%", "％", "km", "公里", "米", "ml", "毫升", "升", "kg", "g", "GB",
            "TB", "Gb", "Mb", "mAh", "毫安", "瓦", "W", "w",
        ).sortedByDescending { it.length }

        private val QUANTITY_RE = Regex(
            "^[^\\S\\r\\n]{0,2}(?:" + QUANTITY_WORDS.joinToString("|") { Regex.escape(it) } + ")"
        )

        private val KUAI_MEASURE_FOLLOW_RE = Regex(
            "^\\s*(?:蛋糕|面包|肥皂|香皂|豆腐|巧克力|披萨|鸡排|牛排|猪排|手表|电池|曲奇|芝士|黄油|奶酪|饼|糕|糖|肉|瓜|布|板|砖|玉|石头|木头|玻璃|毛巾|抹布)"
        )

        private const val MONEY_UNIT = "(?:块钱|块|元|圆)"
        private const val NUM_PAT = "(?:(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d{1,2})?)"
        private const val CN_NUM_PAT = "(?:[$CN_NUMBER_CHARS]+(?:点[$CN_DIGITS]+)?)"
        private const val MONEY_NUM_PAT = "(?:$NUM_PAT|$CN_NUM_PAT)"

        private val EXPLICIT_AMOUNT_PATTERNS: List<Pair<String, Regex>> = listOf(
            // 15块5 / 15元5角 / 十五块五毛 / 三块半
            "yuan_jiao" to Regex(
                "(?<![A-Za-z0-9.])(\\d{1,6}|[$CN_NUMBER_CHARS]+)\\s*(?:块钱|块|元|圆)\\s*([0-9${CN_DIGITS}半])\\s*(?:毛|角)?(?![A-Za-z0-9])"
            ),
            // ¥15 / ￥15.5 / RMB 15
            "prefix" to Regex("(?:¥|￥|RMB|rmb)\\s*(\\d{1,6}(?:\\.\\d{1,2})?)(?!\\d)"),
            // 15元 / 15块 / 十五块 / 十五点五元 / 1,500 元
            "unit" to Regex("(?<![A-Za-z0-9.])($MONEY_NUM_PAT)\\s*$MONEY_UNIT(?:钱)?"),
            // 五毛 / 5角
            "jiao" to Regex("(?<![A-Za-z0-9.])(\\d{1,2}|[$CN_DIGITS])\\s*(?:毛|角)(?![A-Za-z0-9])"),
            // 15.5
            "decimal" to Regex("(?<![A-Za-z0-9._])(\\d{1,6}\\.\\d{1,2})(?![A-Za-z0-9.])"),
            // 十五点五（无元/块时的中文小数）
            "cn_decimal" to Regex("(?<![A-Za-z0-9._])([$CN_NUMBER_CHARS]+点[$CN_DIGITS]+)(?![A-Za-z0-9.])"),
            // 15RMB
            "suffix" to Regex("(?<![A-Za-z0-9.])(\\d{1,6}(?:\\.\\d{1,2})?)\\s*(?:RMB|rmb)(?![A-Za-z0-9])"),
        )

        private val BARE_NUMBER_RE = Regex("(?<![A-Za-z0-9._])(\\d{1,6}(?:\\.\\d{1,2})?)(?![A-Za-z0-9.])")
        private val SPEND_MARKER_RE = Regex(
            "(?:花了|花|付了|付|支付|用了|消费|买了|买|吃了|吃|喝了|喝|充了|充|交了|交|订了|订|点了|点|收了|收到|一共|总共|合计|总计)"
        )
        private val TOTAL_MARKER_RE = Regex("(?:一共|总共|合计|总计|总价|共)\\s*(?:花了|花|用了|付了)?\\s*$")

        private val DATE_YMD_RE = Regex("(?<!\\d)(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*[日号]?(?!\\d)")
        private val DATE_MD_RE = Regex("(去年|今年|明年)?\\s*(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]?")
        private val DATE_REL_MONTH_RE = Regex("(上个月|这个月|本月|下个月)\\s*(\\d{1,2})\\s*[日号]")
        private val DATE_N_DAYS_RE = Regex("(\\d+)\\s*天(前|后)")
        private val DATE_WEEKDAY_RE = Regex("(上|这|本|下)?(?:周|星期|礼拜)([一二三四五六日天])")
        private val FUTURE_HINTS = setOf("明天", "明日", "明晚", "明早", "后天")
        private val LOGISTICS_FOLLOW_RE = Regex("^\\s*(?:才|会|能|可以)?\\s*(?:送到|到货|发货|送达|到|送来|配送)")
        private val FUTURE_MEAL_FOLLOW_RE = Regex("^\\s*的?\\s*(?:早餐|午餐|晚餐|早饭|午饭|晚饭|聚餐|请客)")

        private val RELATIVE_DAYS_SORTED = listOf(
            "大前天" to -3, "前天" to -2, "昨天" to -1, "昨日" to -1, "昨晚" to -1, "昨夜" to -1,
            "今天" to 0, "今日" to 0, "今晚" to 0, "今早" to 0,
            "明天" to 1, "明日" to 1, "明晚" to 1, "明早" to 1,
            "后天" to 2,
        ).sortedByDescending { it.first.length }

        private val TIME_COLON_RE = Regex("(?:($PERIOD_RE)\\s*)?(?:(\\d{1,2})\\s*:\\s*(\\d{2}))(?!\\d)")
        private val TIME_DIAN_RE = Regex(
            "(?:($PERIOD_RE)\\s*)?(\\d{1,2}|[$CN_NUMBER_CHARS]{1,4})\\s*(点|时)(?:(半)|(一刻|三刻)|(\\d{1,2}|[$CN_NUMBER_CHARS]{1,4})\\s*(分)?)?"
        )

        private val CN_SHORTHAND_RE = Regex("([一二两三四五六七八九])([百千万])([一二三四五六七八九])")
        private val SALARY_LIKE_TERMS = setOf("工资", "奖金", "绩效", "年终奖", "补贴", "津贴", "薪水", "薪资", "月薪")
        private val SALARY_SPEND_GUARDS: Map<String, Regex> = SALARY_LIKE_TERMS.associateWith { term ->
            Regex(
                "(?:用|拿|花|靠)${Regex.escape(term)}|${Regex.escape(term)}(?:买了|买|花了|花|交了|交|付了|付|吃|充)",
                RegexOption.IGNORE_CASE,
            )
        }
        private val REIMBURSE_INCOME_RE = Regex("(?:收到|发了|打来|转来|退回)?报销(?!单|发票|凭证|材料|流程|失败)")
        private val TRAILING_SINGLE_VERBS = listOf("吃", "喝", "买", "看", "用", "做", "打")
        private val PARTICLES = setOf('了', '的', '啊', '呀', '吧', '呢', '哈', '啦', '哦', '嘛')
        private val EMPTY_NOTE_RESIDUALS = setOf(
            "开", "续", "充", "交", "付", "买", "点", "订", "报", "办", "花", "用",
            "换", "送", "坐", "骑", "搭", "乘", "一共", "总共", "共", "把", "备注",
            "记一笔", "记账", "送到", "到货",
        )

        fun normalizeText(text: String): String {
            val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replace('\u00a0', ' ')
                .replace('\u3000', ' ')
            return MULTI_SPACE_RE.replace(nfkc, " ").trim()
        }

        private fun compact(text: String): String =
            COMPACT_STRIP_RE.replace(text.lowercase(), "")

        private fun stripEdges(s: String): String {
            var start = 0
            var end = s.length
            while (start < end && (s[start].isWhitespace() || s[start] in PUNCT_CHARS)) start++
            while (end > start && (s[end - 1].isWhitespace() || s[end - 1] in PUNCT_CHARS)) end--
            return s.substring(start, end)
        }

        private fun parseCnNumber(text: String): Int? {
            if (text.isEmpty() || text.any { it !in CN_NUMBER_CHARS }) return null
            val short = CN_SHORTHAND_RE.matchEntire(text)
            if (short != null && '零' !in text && '〇' !in text) {
                val first = CN_DIGIT_MAP[short.groupValues[1][0]] ?: return null
                val unit = CN_UNIT_MAP[short.groupValues[2][0]] ?: return null
                val last = CN_DIGIT_MAP[short.groupValues[3][0]] ?: return null
                return first * unit + last * (unit / 10)
            }
            var total = 0
            var section = 0
            var number = 0
            for (ch in text) {
                val d = CN_DIGIT_MAP[ch]
                if (d != null) {
                    number = d
                    continue
                }
                val unit = CN_UNIT_MAP[ch] ?: return null
                if (unit == 10000) {
                    section = (section + number) * unit
                    total += section
                    section = 0
                    number = 0
                } else {
                    if (number == 0) number = 1
                    section += number * unit
                    number = 0
                }
            }
            return total + section + number
        }

        private fun parseCnDecimal(text: String): BigDecimal? {
            val dotIdx = text.indexOf('点')
            if (dotIdx < 0) {
                val v = parseCnNumber(text) ?: return null
                return BigDecimal(v)
            }
            val whole = text.substring(0, dotIdx)
            val frac = text.substring(dotIdx + 1)
            val wholeValue = parseCnNumber(whole) ?: return null
            if (frac.isEmpty() || frac.any { it !in CN_DIGITS }) return null
            val fracDigits = buildString {
                for (ch in frac) append(CN_DIGIT_MAP[ch] ?: return null)
            }
            return runCatching { BigDecimal("$wholeValue.$fracDigits") }.getOrNull()
        }

        private fun toDecimal(raw: String): BigDecimal? {
            val cleaned = raw.replace(",", "").trim()
            if (cleaned.isEmpty()) return null
            if (cleaned.any { it in CN_NUMBER_CHARS }) return parseCnDecimal(cleaned)
            return runCatching { BigDecimal(cleaned) }.getOrNull()
        }

        private fun plainAmount(value: BigDecimal): Double =
            value.setScale(2, RoundingMode.HALF_UP).toDouble()

        private fun isQuantityFollow(text: String, end: Int): Boolean {
            if (end >= text.length) return false
            val slice = text.substring(end, min(text.length, end + 8))
            return QUANTITY_RE.containsMatchIn(slice)
        }

        private fun mergeSpans(spans: List<IntRange>): List<IntRange> {
            val valid = spans.filter { !it.isEmpty() }.sortedBy { it.first }
            val merged = mutableListOf<IntRange>()
            for (r in valid) {
                val last = merged.lastOrNull()
                if (last != null && r.first <= last.last + 1) {
                    merged[merged.lastIndex] = last.first..max(last.last, r.last)
                } else {
                    merged.add(r)
                }
            }
            return merged
        }

        private fun overlaps(span: IntRange, spans: List<IntRange>): Boolean {
            if (span.isEmpty()) return false
            return spans.any { !it.isEmpty() && span.first <= it.last && it.first <= span.last }
        }

        private fun maskSpans(text: String, spans: List<IntRange>): String {
            val chars = text.toCharArray()
            for (r in mergeSpans(spans)) {
                for (i in r) {
                    if (i in chars.indices) chars[i] = ' '
                }
            }
            return String(chars)
        }

        private fun weekdayDate(nowDate: LocalDate, prefix: String?, target: String): LocalDate {
            val targetIdx = when (target) {
                "一" -> 0
                "二" -> 1
                "三" -> 2
                "四" -> 3
                "五" -> 4
                "六" -> 5
                else -> 6
            }
            val monday = nowDate.minusDays((nowDate.dayOfWeek.value - 1).toLong())
            return when (prefix) {
                "上" -> monday.minusDays(7).plusDays(targetIdx.toLong())
                "下" -> monday.plusDays(7).plusDays(targetIdx.toLong())
                "这", "本" -> monday.plusDays(targetIdx.toLong())
                else -> {
                    val cand = monday.plusDays(targetIdx.toLong())
                    if (cand.isAfter(nowDate)) cand.minusDays(7) else cand
                }
            }
        }

        private fun adjustHour(hour: Int, period: String?): Int = when (period) {
            "晚上", "傍晚", "今晚", "昨晚", "明晚", "夜里" -> when {
                hour == 12 -> 0
                hour in 1..11 -> hour + 12
                else -> hour
            }
            "下午" -> if (hour in 1..11) hour + 12 else hour
            "中午" -> if (hour in 1..5) hour + 12 else hour
            "早上", "早晨", "上午", "今早", "明早", "凌晨" -> if (hour == 12) 0 else hour
            "深夜", "半夜" -> when {
                hour == 12 -> 0
                hour in 7..11 -> hour + 12
                else -> hour
            }
            else -> hour
        }

        private fun clockTime(hour: Int, minute: Int, period: String?): LocalTime? {
            val h = adjustHour(hour, period)
            if (h !in 0..23 || minute !in 0..59) return null
            return LocalTime.of(h, minute)
        }

        private fun charNgrams(text: String, n: Int): Set<String> {
            val s = text.filter { !it.isWhitespace() }
            if (s.length < n) return if (s.isNotEmpty() && n == 1) setOf(s) else emptySet()
            val out = HashSet<String>()
            for (i in 0..(s.length - n)) out.add(s.substring(i, i + n))
            return out
        }

        private fun dice(a: String, b: String, n: Int): Double {
            val ga = charNgrams(a, n)
            val gb = charNgrams(b, n)
            if (ga.isEmpty() || gb.isEmpty()) return 0.0
            val inter = ga.count { it in gb }
            return 2.0 * inter / (ga.size + gb.size)
        }

        private fun fuzzySimilarity(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val m = a.length
            val n = b.length
            var prev = IntArray(n + 1) { it }
            for (i in 1..m) {
                val cur = IntArray(n + 1)
                cur[0] = i
                val ca = a[i - 1]
                for (j in 1..n) {
                    val cost = if (ca == b[j - 1]) 0 else 1
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                }
                prev = cur
            }
            val edit = 1.0 - prev[n].toDouble() / max(m, n)
            val uni = dice(a, b, 1)
            val bi = dice(a, b, 2)
            return max(edit, 0.7 * uni + 0.3 * bi)
        }

        private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0

        private fun JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            val list = ArrayList<String>(length())
            for (i in 0 until length()) list.add(optString(i))
            return list
        }

        fun reasonLabel(code: String): String = when (code) {
            "empty_input" -> "输入为空"
            "missing_amount" -> "还没说到金额"
            "ambiguous_amount" -> "出现多个金额，请确认最终金额"
            "low_confidence_amount" -> "金额不太确定"
            "fallback_subcategory" -> "未命中常见次类，已暂归「其他」"
            "fuzzy_subcategory" -> "按近似词猜测的次类，请确认"
            "ambiguous_subcategory" -> "命中多个相近次类，请点选确认"
            "income_without_salary_label" -> "非工资类收入，已暂归「其他」"
            "future_date_may_be_note" -> "含未来日期，请确认是否记在当天"
            "multiple_dates" -> "出现多个日期"
            "multiple_times" -> "出现多个时间"
            else -> code
        }
    }
}
