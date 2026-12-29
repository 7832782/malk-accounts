package com.malk.accounts

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.ConcurrentHashMap

/**
 * 极轻量内存 + 磁盘 JSON 缓存：
 * - 首屏/切月 0ms 秒开，后台静默同步 WPS 最新数据。
 * - 支持记账/改删乐观更新，避免用户傻等二次网络往返。
 */
object RecordCache {
    private val monthMemory = ConcurrentHashMap<String, List<Rec>>()
    @Volatile
    private var todayMemoryDate: String? = null
    @Volatile
    private var todayMemory: List<Rec>? = null

    private fun cacheDir(ctx: Context): File =
        File(ctx.cacheDir, "ledger_cache").apply { if (!exists()) mkdirs() }

    private fun monthKey(ym: YearMonth): String =
        String.format("%04d-%02d", ym.year, ym.monthValue)

    private fun sortRecords(list: List<Rec>): List<Rec> =
        list.sortedWith(compareByDescending<Rec> { it.date }.thenByDescending { it.time })

    fun spentOf(list: List<Rec>): Double =
        list.sumOf { if (it.type == "支出") it.amount else 0.0 }

    fun getToday(ctx: Context): List<Rec>? {
        val today = LocalDate.now().format(D_FMT)
        if (todayMemoryDate == today) todayMemory?.let { return it }
        val file = File(cacheDir(ctx), "today_$today.json")
        val loaded = readFile(file) ?: return null
        todayMemoryDate = today
        todayMemory = loaded
        return loaded
    }

    fun saveToday(ctx: Context, list: List<Rec>) {
        val today = LocalDate.now().format(D_FMT)
        val sorted = sortRecords(list)
        todayMemoryDate = today
        todayMemory = sorted
        writeFile(File(cacheDir(ctx), "today_$today.json"), sorted)
        // 顺手清理过期的旧日期 today 缓存文件
        cacheDir(ctx).listFiles()?.forEach { f ->
            if (f.name.startsWith("today_") && f.name != "today_$today.json") f.delete()
        }
    }

    fun getMonth(ctx: Context, ym: YearMonth): List<Rec>? {
        val key = monthKey(ym)
        monthMemory[key]?.let { return it }
        val loaded = readFile(File(cacheDir(ctx), "month_$key.json")) ?: return null
        monthMemory[key] = loaded
        return loaded
    }

    fun saveMonth(ctx: Context, ym: YearMonth, list: List<Rec>) {
        val key = monthKey(ym)
        val sorted = sortRecords(list)
        monthMemory[key] = sorted
        writeFile(File(cacheDir(ctx), "month_$key.json"), sorted)
    }

    /** 乐观新增：立刻插入本地缓存，待后台刷新用服务端真实 id 覆盖 */
    fun applyLocalAdd(
        ctx: Context,
        date: String,
        time: String,
        type: String,
        sub: String,
        amount: Double,
        note: String,
    ) {
        val temp = Rec(
            id = "local_${System.nanoTime()}",
            date = date,
            time = time,
            type = type,
            sub = sub,
            category = "",
            amount = amount,
            note = note,
        )
        val today = LocalDate.now().format(D_FMT)
        if (date == today) {
            val base = getToday(ctx).orEmpty()
            saveToday(ctx, listOf(temp) + base)
        }
        runCatching { YearMonth.from(LocalDate.parse(date)) }.getOrNull()?.let { ym ->
            val base = getMonth(ctx, ym)
            if (base != null) saveMonth(ctx, ym, listOf(temp) + base)
        }
    }

    /** 乐观更新：同步更新今日缓存与所有已加载月份缓存 */
    fun applyLocalUpdate(ctx: Context, updated: Rec) {
        val today = LocalDate.now().format(D_FMT)
        getToday(ctx)?.let { list ->
            val filtered = list.filterNot { it.id == updated.id }
            val next = if (updated.date == today) listOf(updated) + filtered else filtered
            saveToday(ctx, next)
        }
        val targetYm = runCatching { YearMonth.from(LocalDate.parse(updated.date)) }.getOrNull()
        val targetKey = targetYm?.let { monthKey(it) }
        for (key in monthMemory.keys.toList()) {
            val cur = monthMemory[key] ?: continue
            val hadIt = cur.any { it.id == updated.id }
            if (hadIt || key == targetKey) {
                val filtered = cur.filterNot { it.id == updated.id }
                val next = if (key == targetKey) listOf(updated) + filtered else filtered
                val ym = runCatching { YearMonth.parse(key) }.getOrNull() ?: continue
                saveMonth(ctx, ym, next)
            }
        }
    }

    /** 乐观删除：同步从今日缓存与月份缓存移除 */
    fun applyLocalDelete(ctx: Context, id: String) {
        getToday(ctx)?.let { list ->
            if (list.any { it.id == id }) saveToday(ctx, list.filterNot { it.id == id })
        }
        for (key in monthMemory.keys.toList()) {
            val cur = monthMemory[key] ?: continue
            if (cur.any { it.id == id }) {
                val ym = runCatching { YearMonth.parse(key) }.getOrNull() ?: continue
                saveMonth(ctx, ym, cur.filterNot { it.id == id })
            }
        }
    }

    private fun readFile(file: File): List<Rec>? {
        if (!file.exists()) return null
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<Rec>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Rec(
                        id = o.optString("id"),
                        date = o.optString("date"),
                        time = o.optString("time"),
                        type = o.optString("type"),
                        sub = o.optString("sub"),
                        category = o.optString("category"),
                        amount = o.optDouble("amount", 0.0),
                        note = o.optString("note"),
                    )
                )
            }
            out
        }.getOrNull()
    }

    private fun writeFile(file: File, list: List<Rec>) {
        runCatching {
            val arr = JSONArray()
            for (r in list) {
                arr.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("date", r.date)
                        .put("time", r.time)
                        .put("type", r.type)
                        .put("sub", r.sub)
                        .put("category", r.category)
                        .put("amount", r.amount)
                        .put("note", r.note)
                )
            }
            file.writeText(arr.toString(), Charsets.UTF_8)
        }
    }
}
