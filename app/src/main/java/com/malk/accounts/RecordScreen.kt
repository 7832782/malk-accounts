package com.malk.accounts

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RecordScreen(
    cfg: Config,
    externalRefreshKey: Int = 0,
    onLedgerChanged: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var quickText by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<ParsedAccountResult?>(null) }

    var type by remember { mutableStateOf("支出") }
    var subText by remember { mutableStateOf("午餐") }
    var amount by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var time by remember { mutableStateOf(LocalTime.now().withSecond(0).withNano(0)) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }
    var subExpanded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Rec?>(null) }

    // 0ms 首屏秒开：先读本地磁盘/内存缓存
    var records by remember { mutableStateOf(RecordCache.getToday(ctx).orEmpty()) }
    val spent = remember(records) { RecordCache.spentOf(records) }

    // 语音/一句话后台防抖解析，不阻塞主线程与输入法吐字
    LaunchedEffect(quickText) {
        val raw = quickText.trim()
        if (raw.isEmpty()) {
            parsed = null
            return@LaunchedEffect
        }
        delay(80)
        val res = withContext(Dispatchers.Default) {
            AccountParser.getInstance(ctx).parse(raw, LocalDateTime.now().withSecond(0).withNano(0))
        }
        parsed = res
        if (res.ok) {
            type = res.type
            subText = res.subCategory
            amount = res.amount?.let { fmtAmount(it) }.orEmpty()
            note = res.note
            date = if (res.explicitDate) res.date else LocalDate.now()
            time = if (res.explicitTime) res.time else LocalTime.now().withSecond(0).withNano(0)
        }
    }

    fun refresh(showIndicator: Boolean = false) {
        scope.launch {
            if (showIndicator) refreshing = true
            try {
                val p = withContext(Dispatchers.IO) { Wps.queryToday(cfg) }
                RecordCache.saveToday(ctx, p.first)
                records = RecordCache.getToday(ctx) ?: p.first
                isError = false
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                isError = true
                status = "读取失败：${e.message}"
            } finally {
                if (showIndicator) refreshing = false
            }
        }
    }

    // 外部账本改删同步时立刻刷本地缓存并静默拉取服务端
    LaunchedEffect(externalRefreshKey) {
        RecordCache.getToday(ctx)?.let { records = it }
        refresh(showIndicator = false)
    }

    fun submit() {
        val a = amount.trim().toDoubleOrNull()
        val s = subText.trim()
        if (s.isEmpty()) { isError = true; status = "请选择或输入次类"; return }
        if (a == null || a <= 0) { isError = true; status = "请输入有效金额"; return }
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        busy = true
        val reqType = type
        val reqNote = note.trim()
        val reqDate = date.format(D_FMT)
        val reqTime = time.format(T_FMT)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    Wps.add(cfg, reqType, s, a, reqNote, reqDate, reqTime)
                }
                // 乐观更新本地缓存，单次网络往返即可秒出结果，后台静默对齐服务端 ID
                RecordCache.applyLocalAdd(ctx, reqDate, reqTime, reqType, s, a, reqNote)
                records = RecordCache.getToday(ctx).orEmpty()
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                quickText = ""
                parsed = null
                amount = ""
                note = ""
                date = LocalDate.now()
                time = LocalTime.now().withSecond(0).withNano(0)
                isError = false
                status = "记好了：$s ${fmtAmount(a)} 元"
                onLedgerChanged()
                refresh(showIndicator = false)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                isError = true
                status = "记账失败：${e.message}"
            } finally {
                busy = false
            }
        }
    }

    val filteredSubs = remember(subText) {
        val q = subText.trim()
        if (q.isEmpty()) SUBS else SUBS.filter { it.contains(q) }
    }
    val menuOpen = subExpanded && filteredSubs.isNotEmpty()
    val submitBtnColor by animateColorAsState(
        targetValue = if (type == "支出") EXPENSE else INCOME,
        animationSpec = tween(220),
        label = "submitBtnColor"
    )
    val canQuickSubmit = !busy && subText.isNotBlank() && (amount.trim().toDoubleOrNull()?.let { it > 0 } == true)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { refresh(showIndicator = true) },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp + navBottom),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 一句话快记（语音输入）卡片
            item(key = "quick_card") {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("一句话快记", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    "语音 / 口述",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (quickText.isNotEmpty()) {
                                TextButton(
                                    onClick = { quickText = ""; parsed = null },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("清空", fontSize = 12.sp)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = quickText,
                            onValueChange = { quickText = it },
                            placeholder = {
                                Text(
                                    "用键盘语音说一句，如：刚才吃晚饭15块 / 昨天打车28.5",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                )
                            },
                            minLines = 1,
                            maxLines = 3,
                            shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    focusManager.clearFocus(force = true)
                                    keyboardController?.hide()
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        AnimatedVisibility(
                            visible = parsed != null && quickText.isNotBlank(),
                            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                            exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
                        ) {
                            val res = parsed
                            if (res != null) {
                                Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        val isExp = type == "支出"
                                        QuickTagChip(
                                            text = type,
                                            bg = (if (isExp) EXPENSE else INCOME).copy(alpha = 0.12f),
                                            fg = if (isExp) EXPENSE else INCOME
                                        )
                                        QuickTagChip(
                                            text = subText.ifBlank { "未分类" },
                                            bg = MaterialTheme.colorScheme.primaryContainer,
                                            fg = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                        QuickTagChip(
                                            text = if (amount.isNotBlank()) "¥$amount" else "待补金额",
                                            bg = if (amount.isNotBlank()) Color(0xFFEDF7F2) else Color(0xFFFFF3E0),
                                            fg = if (amount.isNotBlank()) INCOME else Color(0xFFC77700)
                                        )
                                        if (res.explicitDate) {
                                            QuickTagChip(
                                                text = date.format(D_FMT),
                                                bg = MaterialTheme.colorScheme.surfaceVariant,
                                                fg = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (res.explicitTime) {
                                            QuickTagChip(
                                                text = time.format(T_FMT),
                                                bg = MaterialTheme.colorScheme.surfaceVariant,
                                                fg = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (note.isNotBlank()) {
                                            QuickTagChip(
                                                text = "备注：$note",
                                                bg = MaterialTheme.colorScheme.surfaceVariant,
                                                fg = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    if (res.needsReview && res.reviewReasons.isNotEmpty()) {
                                        val hint = res.reviewReasons.joinToString(" · ") { AccountParser.reasonLabel(it) }
                                        Text(
                                            text = "请核对：$hint",
                                            fontSize = 12.sp,
                                            color = Color(0xFFC77700),
                                            modifier = Modifier.padding(top = 6.dp)
                                        )
                                    }

                                    val altCandidates = res.candidates.filter { it.label != subText }
                                    if (altCandidates.isNotEmpty() && (res.needsReview || res.candidates.size > 1)) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text("候选次类：", fontSize = 11.sp, color = Color.Gray)
                                            altCandidates.take(3).forEach { cand ->
                                                Surface(
                                                    onClick = {
                                                        subText = cand.label
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    },
                                                    shape = RoundedCornerShape(50),
                                                    color = MaterialTheme.colorScheme.surface,
                                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                                                ) {
                                                    Text(
                                                        cand.label,
                                                        fontSize = 12.sp,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = { submit() },
                                        enabled = canQuickSubmit,
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = submitBtnColor),
                                        modifier = Modifier.fillMaxWidth().height(42.dp)
                                    ) {
                                        if (busy) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text(
                                            when {
                                                busy -> "提交中…"
                                                !canQuickSubmit -> "请在下方补全金额后再记"
                                                res.needsReview -> "核对无误，记这笔（$subText ¥$amount）"
                                                else -> "一键记这笔（$subText ¥$amount）"
                                            },
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 标准明细表单卡片
            item(key = "form_card") {
                Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf("支出", "收入").forEach { t ->
                                val sel = type == t
                                val bg by animateColorAsState(
                                    targetValue = if (sel) (if (t == "支出") EXPENSE else INCOME) else MaterialTheme.colorScheme.surfaceVariant,
                                    animationSpec = tween(180),
                                    label = "recTypeBg"
                                )
                                val fg by animateColorAsState(
                                    targetValue = if (sel) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    animationSpec = tween(180),
                                    label = "recTypeFg"
                                )
                                Surface(
                                    onClick = {
                                        if (type != t) {
                                            type = t
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = bg,
                                    modifier = Modifier.weight(1f).height(44.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            t,
                                            color = fg,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))

                        ExposedDropdownMenuBox(
                            expanded = menuOpen,
                            onExpandedChange = { subExpanded = it }
                        ) {
                            OutlinedTextField(
                                value = subText,
                                onValueChange = { subText = it; subExpanded = true },
                                label = { Text("次类") },
                                singleLine = true,
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuOpen)
                                },
                                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryEditable).fillMaxWidth()
                            )
                            if (filteredSubs.isNotEmpty()) {
                                ExposedDropdownMenu(
                                    expanded = subExpanded,
                                    onDismissRequest = { subExpanded = false }
                                ) {
                                    filteredSubs.forEach { s ->
                                        DropdownMenuItem(
                                            text = { Text(s) },
                                            onClick = { subText = s; subExpanded = false }
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))

                        OutlinedTextField(
                            value = amount,
                            onValueChange = { amount = it },
                            label = { Text("金额") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    focusManager.clearFocus(force = true)
                                    keyboardController?.hide()
                                }
                            ),
                            textStyle = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = note,
                            onValueChange = { note = it },
                            label = { Text("备注（可选）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    focusManager.clearFocus(force = true)
                                    keyboardController?.hide()
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            PickerField("日期", date.format(D_FMT), Modifier.weight(1f)) { showDate = true }
                            PickerField("时间", time.format(T_FMT), Modifier.weight(1f)) { showTime = true }
                        }
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = { submit() },
                            enabled = !busy,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = submitBtnColor),
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            if (busy) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(if (busy) "提交中…" else "记一笔", fontSize = 16.sp)
                        }
                        AnimatedVisibility(
                            visible = status.isNotBlank(),
                            enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                            exit = fadeOut(tween(140)) + shrinkVertically(tween(140))
                        ) {
                            Text(
                                status,
                                fontSize = 13.sp,
                                color = if (isError) EXPENSE else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 10.dp)
                            )
                        }
                    }
                }
            }

            item(key = "today_header") {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("今日记录", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("支出 ¥${fmtAmount(spent)}", fontSize = 14.sp, color = EXPENSE, fontWeight = FontWeight.Medium)
                    TextButton(onClick = { refresh(showIndicator = true) }) { Text("刷新") }
                }
            }

            if (records.isEmpty()) {
                item(key = "today_empty") {
                    Text("今天还没有记录 · 下拉可刷新", fontSize = 13.sp, color = Color.Gray, modifier = Modifier.padding(vertical = 12.dp))
                }
            } else {
                items(records, key = { it.id }) { r ->
                    val synced = !r.id.startsWith("local_")
                    RecordRow(
                        r = r,
                        synced = synced,
                        modifier = Modifier.animateItem(),
                        onClick = if (synced) { { editing = r } } else null
                    )
                }
            }
        }
    }

    if (showDate) DateWheelSheet(date, onDismiss = { showDate = false }, onConfirm = { date = it; showDate = false })
    if (showTime) TimeWheelSheet(time, onDismiss = { showTime = false }, onConfirm = { time = it; showTime = false })
    editing?.let { rec ->
        EditRecordSheet(
            rec = rec,
            cfg = cfg,
            onFinished = {
                editing = null
                records = RecordCache.getToday(ctx).orEmpty()
                onLedgerChanged()
                refresh(showIndicator = false)
            },
            onDismiss = { editing = null }
        )
    }
}

@Composable
private fun QuickTagChip(text: String, bg: Color, fg: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun RecordRow(
    r: Rec,
    synced: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(if (r.note.isNotBlank()) "${r.sub} · ${r.note}" else r.sub, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(if (synced) r.time else "${r.time} · 同步中", fontSize = 12.sp, color = Color.Gray)
            }
            Text(
                (if (r.type == "支出") "-" else "+") + "¥" + fmtAmount(r.amount),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (r.type == "支出") EXPENSE else INCOME
            )
        }
    }
}
