package com.malk.accounts

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime

@Composable
fun EditRecordSheet(
    rec: Rec,
    cfg: Config,
    onFinished: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var type by remember { mutableStateOf(if (rec.type == "收入") "收入" else "支出") }
    var sub by remember { mutableStateOf(rec.sub) }
    var amount by remember { mutableStateOf(fmtAmount(rec.amount)) }
    var note by remember { mutableStateOf(rec.note) }
    var date by remember { mutableStateOf(runCatching { LocalDate.parse(rec.date) }.getOrElse { LocalDate.now() }) }
    var time by remember { mutableStateOf(runCatching { LocalTime.parse(rec.time) }.getOrElse { LocalTime.now() }) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    fun save(onDone: () -> Unit) {
        if (busy) return
        val a = amount.trim().toDoubleOrNull()
        if (sub.isBlank() || a == null || a <= 0) {
            err = "请填写有效次类和金额"
            return
        }
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        busy = true
        err = ""
        scope.launch {
            try {
                val dateStr = date.format(D_FMT)
                val timeStr = time.format(T_FMT)
                withContext(Dispatchers.IO) {
                    Wps.update(cfg, rec.id, type, sub.trim(), a, note.trim(), dateStr, timeStr)
                }
                RecordCache.applyLocalUpdate(
                    ctx,
                    rec.copy(
                        date = dateStr,
                        time = timeStr,
                        type = type,
                        sub = sub.trim(),
                        amount = a,
                        note = note.trim()
                    )
                )
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onDone()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                err = "保存失败：${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun doDelete() {
        busy = true
        err = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Wps.delete(cfg, listOf(rec.id)) }
                RecordCache.applyLocalDelete(ctx, rec.id)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onFinished()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                err = "删除失败：${e.message}"
            } finally {
                busy = false
            }
        }
    }

    SimpleSheet(
        title = "编辑记录",
        onDismiss = onDismiss,
        scrollable = true,
        dismissEnabled = !busy && !showDate && !showTime && !confirmDelete,
        footer = { dismissWith ->
            OutlinedButton(
                onClick = { confirmDelete = true },
                enabled = !busy,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, EXPENSE.copy(alpha = 0.5f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = EXPENSE),
                modifier = Modifier.weight(1f).height(46.dp)
            ) {
                Text("删除")
            }
            Button(
                onClick = { save { dismissWith(onFinished) } },
                enabled = !busy,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1.6f).height(46.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (busy) "保存中…" else "保存", fontWeight = FontWeight.SemiBold)
            }
        }
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("支出", "收入").forEach { t ->
                val sel = type == t
                val bgColor by animateColorAsState(
                    targetValue = if (sel) (if (t == "支出") EXPENSE else INCOME) else MaterialTheme.colorScheme.surfaceVariant,
                    animationSpec = tween(180),
                    label = "editTypeBg"
                )
                val fgColor by animateColorAsState(
                    targetValue = if (sel) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = tween(180),
                    label = "editTypeFg"
                )
                Surface(
                    onClick = { type = t },
                    shape = RoundedCornerShape(12.dp),
                    color = bgColor,
                    modifier = Modifier.weight(1f).height(42.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            t,
                            color = fgColor,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(sub, { sub = it }, label = { Text("次类") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            amount, { amount = it },
            label = { Text("金额") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(note, { note = it }, label = { Text("备注（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PickerField("日期", date.format(D_FMT), Modifier.weight(1f)) { showDate = true }
            PickerField("时间", time.format(T_FMT), Modifier.weight(1f)) { showTime = true }
        }
        if (err.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(err, color = EXPENSE, fontSize = 13.sp)
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这条记录？") },
            text = { Text("删除后不可恢复。") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; doDelete() }) { Text("删除", color = EXPENSE) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }

    if (showDate) DateWheelSheet(date, onDismiss = { showDate = false }, onConfirm = { date = it; showDate = false })
    if (showTime) TimeWheelSheet(time, onDismiss = { showTime = false }, onConfirm = { time = it; showTime = false })
}
