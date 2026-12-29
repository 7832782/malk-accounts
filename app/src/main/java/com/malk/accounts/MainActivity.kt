package com.malk.accounts

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val AppScheme = lightColorScheme(
    primary = Color(0xFF4C5BD4),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4E6FF),
    onPrimaryContainer = Color(0xFF14175A),
    secondary = Color(0xFF2E9E6B),
    background = Color(0xFFF5F6FA),
    onBackground = Color(0xFF1B1D28),
    surface = Color.White,
    onSurface = Color(0xFF1B1D28),
    surfaceVariant = Color(0xFFEDEFF6),
    onSurfaceVariant = Color(0xFF5A5F70),
    outline = Color(0xFFB9BECF)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        // 后台预热自然语言解析器与词典，首帧 0 阻塞
        val appCtx = applicationContext
        Thread { runCatching { AccountParser.getInstance(appCtx) } }.start()
        val cfg = Config.load(this)
        setContent {
            MaterialTheme(colorScheme = AppScheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (cfg == null) SetupScreen(onSaved = { recreate() }) else AppRoot(cfg)
                }
            }
        }
    }
}

@Composable
private fun AppRoot(cfg: Config) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val activeSheets = remember { mutableIntStateOf(0) }
    var ledgerRefreshKey by remember { mutableIntStateOf(0) }
    val tabDimAlpha by animateFloatAsState(
        targetValue = if (activeSheets.intValue > 0) 0.40f else 0f,
        animationSpec = tween(200),
        label = "tabDimAlpha"
    )

    CompositionLocalProvider(LocalActiveSheetCount provides activeSheets) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Box(Modifier.background(MaterialTheme.colorScheme.surface).statusBarsPadding()) {
                TabRow(
                    selectedTabIndex = pagerState.currentPage,
                    containerColor = MaterialTheme.colorScheme.surface,
                    indicator = { tabPositions ->
                        if (tabPositions.size == 2) {
                            val fraction = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)
                            val left0 = tabPositions[0].left
                            val left1 = tabPositions[1].left
                            val w0 = tabPositions[0].width
                            val w1 = tabPositions[1].width
                            val currentLeft = left0 + (left1 - left0) * fraction
                            val currentWidth = w0 + (w1 - w0) * fraction
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .wrapContentSize(Alignment.BottomStart)
                                    .offset(x = currentLeft)
                                    .width(currentWidth)
                                    .padding(horizontal = 36.dp)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                        }
                    }
                ) {
                    listOf("记账", "账本").forEachIndexed { idx, label ->
                        val selected = pagerState.currentPage == idx
                        val textColor by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            animationSpec = tween(180),
                            label = "tabTextColor"
                        )
                        Tab(
                            selected = selected,
                            onClick = { scope.launch { pagerState.animateScrollToPage(idx) } },
                            text = {
                                Text(
                                    label,
                                    color = textColor,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        )
                    }
                }
                if (activeSheets.intValue > 0 || tabDimAlpha > 0.005f) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .background(Color.Black.copy(alpha = tabDimAlpha))
                            .then(
                                if (activeSheets.intValue > 0) {
                                    Modifier.pointerInput(Unit) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                awaitPointerEvent().changes.forEach { it.consume() }
                                            }
                                        }
                                    }
                                } else Modifier
                            )
                    )
                }
            }
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = activeSheets.intValue == 0,
                modifier = Modifier.weight(1f)
            ) { page ->
                Box(Modifier.fillMaxSize()) {
                    when (page) {
                        0 -> RecordScreen(
                            cfg = cfg,
                            externalRefreshKey = ledgerRefreshKey,
                            onLedgerChanged = { ledgerRefreshKey++ }
                        )
                        else -> BookScreen(
                            cfg = cfg,
                            externalRefreshKey = ledgerRefreshKey,
                            onLedgerChanged = { ledgerRefreshKey++ }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupScreen(onSaved: () -> Unit) {
    val ctx = LocalContext.current
    var endpoint by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("首次配置", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("粘贴 WPS 接口地址与 Token，只保存在本机。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(endpoint, { endpoint = it }, label = { Text("接口地址") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(token, { token = it }, label = { Text("Token") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                if (endpoint.isNotBlank() && token.isNotBlank()) {
                    Config.savePrefs(ctx, endpoint.trim(), token.trim())
                    onSaved()
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("保存") }
    }
}
