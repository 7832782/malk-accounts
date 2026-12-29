package com.malk.accounts

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter

val D_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
val T_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

val SUBS = listOf(
    "早餐", "午餐", "晚餐", "餐饮", "聚餐", "请客", "零食", "饮品", "外卖", "水果", "宵夜",
    "家居用品", "水电费", "日常生活", "日用品", "话费",
    "交通", "公共交通", "共享单车", "打车", "地铁", "校巴",
    "服饰鞋帽", "护肤品", "化妆品",
    "电影", "游戏", "美容", "礼物", "数码产品", "书籍", "会员", "亲情卡", "其他",
    "在线课程", "教育", "手机费", "药品",
    "工资", "理发", "额度", "打印", "购物", "网购", "团购"
)

val EXPENSE = Color(0xFFE0473C)
val INCOME = Color(0xFF2E9E6B)

fun fmtAmount(v: Double): String =
    if (v == Math.floor(v)) v.toLong().toString() else String.format(java.util.Locale.CHINA, "%.2f", v)

fun fmtSignedCurrency(v: Double): String =
    if (v < -0.004) "-¥${fmtAmount(-v)}" else "¥${fmtAmount(kotlin.math.abs(v))}"

val LocalActiveSheetCount = compositionLocalOf<MutableIntState?> { null }

/**
 * 简洁易用的底部弹层：
 *  - 点遮罩空白处或按系统返回键关闭；不做纵向/横向拖拽关闭，避免与滚轮和表单滚动冲突。
 *  - 顶部标题栏 + 可选滚动内容区 + 底部固定操作栏，单手操作直观不误触。
 *  - 进场：遮罩淡入 + 卡片平滑上滑；退场：遮罩淡出 + 卡片平滑下滑后再回调关闭。
 */
@Composable
fun SimpleSheet(
    title: String,
    onDismiss: () -> Unit,
    scrollable: Boolean = true,
    dismissEnabled: Boolean = true,
    showHeaderCancel: Boolean = true,
    footer: (@Composable RowScope.(dismissWith: (() -> Unit) -> Unit) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val activeSheetCount = LocalActiveSheetCount.current
    val progress = remember { Animatable(0f) }
    var cardHeightPx by remember { mutableFloatStateOf(0f) }
    var isClosing by remember { mutableStateOf(false) }

    DisposableEffect(activeSheetCount) {
        activeSheetCount?.let { it.intValue += 1 }
        onDispose {
            activeSheetCount?.let { it.intValue = (it.intValue - 1).coerceAtLeast(0) }
        }
    }

    LaunchedEffect(Unit) {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)
        )
    }

    fun dismissWith(afterClose: () -> Unit) {
        if (isClosing) return
        isClosing = true
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        scope.launch {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing)
            )
            afterClose()
        }
    }

    fun dismiss() {
        if (!dismissEnabled || isClosing) return
        dismissWith(onDismiss)
    }

    BackHandler(enabled = dismissEnabled && !isClosing) { dismiss() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val p = progress.value
        // 半透明遮罩：跟随动效淡入淡出，点空白处直接关闭并挡住底层点击
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.40f * p))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { dismiss() }
                )
        )

        Surface(
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 10.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = maxHeight * 0.92f)
                .onSizeChanged { cardHeightPx = it.height.toFloat() }
                .graphicsLayer {
                    val travel = if (cardHeightPx > 0f) cardHeightPx else 720f
                    translationY = (1f - p) * travel
                    alpha = (p * 1.6f).coerceIn(0f, 1f)
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                // 顶部柔和把手条（仅视觉提示）
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0xFFD6DAE4))
                    )
                }

                // 顶部标题栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 20.dp,
                            end = if (showHeaderCancel) 8.dp else 20.dp,
                            top = if (showHeaderCancel) 6.dp else 10.dp,
                            bottom = if (showHeaderCancel) 4.dp else 8.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (showHeaderCancel) {
                        TextButton(
                            onClick = { dismiss() },
                            enabled = dismissEnabled && !isClosing
                        ) {
                            Text("取消", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                // 内容区
                val bodyModifier = if (scrollable) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(top = 6.dp, bottom = 14.dp)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(top = 4.dp, bottom = 10.dp)
                }
                Column(bodyModifier) {
                    content()
                }

                // 底部固定操作栏
                if (footer != null) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        footer(::dismissWith)
                    }
                }
            }
        }
    }
}

/**
 * 纯 Compose 滚轮列：滚动吸附到中间项，选中项深色加粗、其余灰色，颜色始终一致。
 * 支持直接点按任意项平滑滚动居中，并在滚过刻度时提供轻触感反馈。
 */
@Composable
fun WheelColumn(
    values: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelected: (Int) -> Unit
) {
    if (values.isEmpty()) {
        Box(modifier.height(200.dp))
        return
    }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val itemHeight = 40.dp
    val maxIndex = values.size - 1
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceIn(0, maxIndex))
    val fling = rememberSnapFlingBehavior(lazyListState = listState)

    LaunchedEffect(selectedIndex, values.size) {
        val target = selectedIndex.coerceIn(0, maxIndex)
        if (listState.firstVisibleItemIndex != target) listState.scrollToItem(target)
    }
    LaunchedEffect(listState, values.size) {
        var firstEmit = true
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { idx ->
                if (!firstEmit && listState.isScrollInProgress) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                firstEmit = false
                onSelected(idx.coerceIn(0, maxIndex))
            }
    }

    Box(modifier.height(itemHeight * 5), contentAlignment = Alignment.Center) {
        LazyColumn(
            state = listState,
            flingBehavior = fling,
            contentPadding = PaddingValues(vertical = itemHeight * 2),
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(values) { idx, label ->
                val selected = idx == listState.firstVisibleItemIndex
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            scope.launch { listState.animateScrollToItem(idx) }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        label,
                        fontSize = if (selected) 20.sp else 16.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) Color(0xFF1B1D28) else Color(0xFFB0B4C0),
                        maxLines = 1
                    )
                }
            }
        }
        Column(Modifier.fillMaxWidth()) {
            androidx.compose.material3.HorizontalDivider(color = Color(0x334C5BD4))
            Spacer(Modifier.height(itemHeight))
            androidx.compose.material3.HorizontalDivider(color = Color(0x334C5BD4))
        }
    }
}

@Composable
fun PickerField(label: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
        modifier = modifier.height(58.dp)
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp).fillMaxHeight(),
            verticalArrangement = Arrangement.Center
        ) {
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun DateWheelSheet(initial: LocalDate, onDismiss: () -> Unit, onConfirm: (LocalDate) -> Unit) {
    val thisYear = LocalDate.now().year
    val years = remember { ((thisYear - 8)..(thisYear + 1)).toList() }
    var year by remember { mutableStateOf(initial.year.coerceIn(years.first(), years.last())) }
    var month by remember { mutableStateOf(initial.monthValue) }
    var day by remember { mutableStateOf(initial.dayOfMonth) }

    fun clampDay() {
        val maxD = YearMonth.of(year, month).lengthOfMonth()
        if (day > maxD) day = maxD
    }

    SimpleSheet(
        title = "选择日期",
        onDismiss = onDismiss,
        scrollable = false,
        showHeaderCancel = false,
        footer = { dismissWith ->
            OutlinedButton(
                onClick = { dismissWith(onDismiss) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(46.dp)
            ) { Text("取消") }
            Button(
                onClick = { dismissWith { onConfirm(LocalDate.of(year, month, day)) } },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1.4f).height(46.dp)
            ) { Text("确定", fontWeight = FontWeight.SemiBold) }
        }
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WheelColumn(years.map { "$it 年" }, years.indexOf(year), Modifier.weight(1.5f)) { idx ->
                year = years[idx]; clampDay()
            }
            WheelColumn((1..12).map { "$it 月" }, month - 1, Modifier.weight(1f)) { idx ->
                month = idx + 1; clampDay()
            }
            WheelColumn(
                (1..YearMonth.of(year, month).lengthOfMonth()).map { "$it 日" },
                day - 1,
                Modifier.weight(1f)
            ) { idx -> day = idx + 1 }
        }
    }
}

@Composable
fun TimeWheelSheet(initial: LocalTime, onDismiss: () -> Unit, onConfirm: (LocalTime) -> Unit) {
    var hour by remember { mutableStateOf(initial.hour) }
    var minute by remember { mutableStateOf(initial.minute) }
    SimpleSheet(
        title = "选择时间",
        onDismiss = onDismiss,
        scrollable = false,
        showHeaderCancel = false,
        footer = { dismissWith ->
            OutlinedButton(
                onClick = { dismissWith(onDismiss) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(46.dp)
            ) { Text("取消") }
            Button(
                onClick = { dismissWith { onConfirm(LocalTime.of(hour, minute)) } },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1.4f).height(46.dp)
            ) { Text("确定", fontWeight = FontWeight.SemiBold) }
        }
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WheelColumn((0..23).map { String.format("%02d 时", it) }, hour, Modifier.weight(1f)) { hour = it }
            WheelColumn((0..59).map { String.format("%02d 分", it) }, minute, Modifier.weight(1f)) { minute = it }
        }
    }
}
