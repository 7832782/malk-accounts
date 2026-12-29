package com.malk.accounts

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

private val BAR_COLORS = listOf(
    Color(0xFF4C5BD4), Color(0xFF5B8DEF), Color(0xFF3AA981), Color(0xFFE0A500),
    Color(0xFFE0473C), Color(0xFF9B6DD6), Color(0xFF2AA6C2), Color(0xFFD96BA3)
)

private data class MonthSummary(
    val expense: Double,
    val income: Double,
    val bySub: List<Pair<String, Double>>,
    val maxSub: Double,
    val byDate: List<Pair<String, List<Rec>>>,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookScreen(
    cfg: Config,
    externalRefreshKey: Int = 0,
    onLedgerChanged: () -> Unit = {}
) {
    val ctx = LocalContext.current
    var month by remember { mutableStateOf(YearMonth.now()) }
    var records by remember { mutableStateOf(RecordCache.getMonth(ctx, YearMonth.now()).orEmpty()) }
    var loading by remember { mutableStateOf(records.isEmpty()) }
    var refreshing by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var pullRefreshKey by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Rec?>(null) }

    LaunchedEffect(month, reloadKey, externalRefreshKey, pullRefreshKey) {
        val cached = RecordCache.getMonth(ctx, month)
        if (cached != null) {
            records = cached
            loading = false
        } else {
            records = emptyList()
            loading = true
        }
        err = null
        try {
            val fresh = withContext(Dispatchers.IO) { Wps.queryMonth(cfg, month.year, month.monthValue) }
            RecordCache.saveMonth(ctx, month, fresh)
            records = RecordCache.getMonth(ctx, month) ?: fresh
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            err = e.message
        } finally {
            loading = false
            refreshing = false
        }
    }

    val summary = remember(records) {
        var exp = 0.0
        var inc = 0.0
        val subTotals = HashMap<String, Double>()
        for (r in records) {
            if (r.type == "支出") {
                exp += r.amount
                subTotals[r.sub] = (subTotals[r.sub] ?: 0.0) + r.amount
            } else if (r.type == "收入") {
                inc += r.amount
            }
        }
        val bySub = subTotals.entries.map { it.key to it.value }.sortedByDescending { it.second }
        val maxSub = bySub.firstOrNull()?.second ?: 0.0
        val byDate = records
            .groupBy { it.date }
            .entries
            .sortedByDescending { it.key }
            .map { (d, list) -> d to list.sortedByDescending { it.time } }
        MonthSummary(exp, inc, bySub, maxSub, byDate)
    }

    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            refreshing = true
            pullRefreshKey++
        },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp + navBottom),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "month_switcher") {
                MonthSwitcher(
                    month,
                    onPrev = { month = month.minusMonths(1) },
                    onNext = { if (month < YearMonth.now()) month = month.plusMonths(1) }
                )
            }

            if (err != null) {
                item(key = "book_err") { Text("读取失败：$err", color = EXPENSE, fontSize = 13.sp) }
            }

            item(key = "overview") { OverviewRow(summary.expense, summary.income) }

            if (summary.bySub.isNotEmpty()) {
                item(key = "category_card") {
                    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("支出构成（按次类）", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(12.dp))
                            summary.bySub.take(8).forEachIndexed { i, pair ->
                                CategoryBar(pair.first, pair.second, summary.maxSub, summary.expense, BAR_COLORS[i % BAR_COLORS.size])
                                Spacer(Modifier.height(10.dp))
                            }
                        }
                    }
                }
            }

            item(key = "details_header") {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("明细", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text("共 ${records.size} 笔 · 点条目可改删", fontSize = 12.sp, color = Color.Gray)
                }
            }

            if (records.isEmpty() && !loading) {
                item(key = "book_empty") {
                    Text("本月还没有记录 · 下拉可刷新", fontSize = 13.sp, color = Color.Gray, modifier = Modifier.padding(vertical = 16.dp))
                }
            }

            summary.byDate.forEach { (d, list) ->
                item(key = "day_$d") { DayHeader(d, list.filter { it.type == "支出" }.sumOf { it.amount }) }
                items(list, key = { it.id }) { r ->
                    val synced = !r.id.startsWith("local_")
                    BookRow(
                        r = r,
                        synced = synced,
                        modifier = Modifier.animateItem(),
                        onClick = if (synced) { { editing = r } } else null
                    )
                }
            }
        }
    }

    editing?.let { rec ->
        EditRecordSheet(
            rec = rec,
            cfg = cfg,
            onFinished = {
                editing = null
                records = RecordCache.getMonth(ctx, month).orEmpty()
                reloadKey++
                onLedgerChanged()
            },
            onDismiss = { editing = null }
        )
    }
}

@Composable
private fun MonthSwitcher(month: YearMonth, onPrev: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onPrev) { Text("‹ 上月") }
        AnimatedContent(
            targetState = month,
            transitionSpec = {
                val forward = targetState > initialState
                (slideInHorizontally(tween(220)) { if (forward) it / 3 else -it / 3 } + fadeIn(tween(220)))
                    .togetherWith(slideOutHorizontally(tween(180)) { if (forward) -it / 3 else it / 3 } + fadeOut(tween(180)))
            },
            modifier = Modifier.weight(1f),
            label = "monthTitle"
        ) { ym ->
            Text(
                "${ym.year} 年 ${ym.monthValue} 月",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        TextButton(onClick = onNext, enabled = month < YearMonth.now()) { Text("下月 ›") }
    }
}

@Composable
private fun OverviewRow(expense: Double, income: Double) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MetricCard("支出", expense, EXPENSE, Modifier.weight(1f))
        MetricCard("收入", income, INCOME, Modifier.weight(1f))
        MetricCard("结余", income - expense, MaterialTheme.colorScheme.primary, Modifier.weight(1f))
    }
}

@Composable
private fun MetricCard(label: String, value: Double, color: Color, modifier: Modifier = Modifier) {
    val animatedValue by animateFloatAsState(
        targetValue = value.toFloat(),
        animationSpec = tween(durationMillis = 320),
        label = "metricValue"
    )
    val text = fmtSignedCurrency(animatedValue.toDouble())
    val fontSize = when {
        text.length <= 6 -> 17.sp
        text.length <= 8 -> 14.5.sp
        text.length <= 9 -> 13.sp
        else -> 11.5.sp
    }
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 12.dp)) {
            Text(label, fontSize = 12.sp, color = Color.Gray)
            Spacer(Modifier.height(4.dp))
            Text(
                text = text,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun CategoryBar(sub: String, amount: Double, maxAmount: Double, total: Double, color: Color) {
    val fraction = if (maxAmount > 0) (amount / maxAmount).toFloat().coerceIn(0.04f, 1f) else 0f
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow),
        label = "barFraction"
    )
    val pct = if (total > 0) (amount / total * 100).toInt() else 0
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(sub, fontSize = 13.sp, modifier = Modifier.width(64.dp), maxLines = 1)
        Box(
            Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                Modifier.fillMaxWidth(animatedFraction.coerceIn(0.02f, 1f)).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(color)
            )
        }
        Text("¥${fmtAmount(amount)}", fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.width(72.dp))
        Text("$pct%", fontSize = 11.sp, color = Color.Gray, textAlign = TextAlign.End, modifier = Modifier.width(34.dp))
    }
}

@Composable
private fun DayHeader(date: String, dayExpense: Double) {
    val wd = remember(date) {
        try {
            val ld = LocalDate.parse(date)
            listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[ld.dayOfWeek.value - 1]
        } catch (_: Exception) {
            ""
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (date.length >= 10) "${date.substring(5)}  $wd" else date,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text("支出 ¥${fmtAmount(dayExpense)}", fontSize = 12.sp, color = Color.Gray)
    }
}

@Composable
private fun BookRow(
    r: Rec,
    synced: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(r.time, fontSize = 12.sp, color = Color.Gray, modifier = Modifier.width(44.dp))
            Column(Modifier.weight(1f)) {
                Text(r.sub, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                val subtitle = when {
                    !synced && r.note.isNotBlank() -> "${r.note} · 同步中"
                    !synced -> "同步中"
                    else -> r.note
                }
                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = Color.Gray, maxLines = 1)
            }
            Text(
                (if (r.type == "支出") "-" else "+") + "¥" + fmtAmount(r.amount),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (r.type == "支出") EXPENSE else INCOME
            )
        }
    }
}
