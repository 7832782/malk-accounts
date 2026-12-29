package com.malk.accounts

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.YearMonth

data class Rec(
    val id: String,
    val date: String,
    val time: String,
    val type: String,
    val sub: String,
    val category: String,
    val amount: Double,
    val note: String,
)

object Wps {

    private fun post(cfg: Config, argv: JSONObject): JSONObject {
        val body = JSONObject().put("Context", JSONObject().put("argv", argv))
        val conn = URL(cfg.endpoint).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("AirScript-Token", cfg.token)
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw RuntimeException("WPS 拒绝请求（HTTP $code）")
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun unwrap(body: JSONObject): JSONObject {
        val data = body.optJSONObject("data")
        if (data != null) {
            if (data.has("error") && !data.isNull("error")) throw RuntimeException(data.optString("error"))
            val result = data.optJSONObject("result")
            if (result != null) {
                if (result.has("success") && !result.optBoolean("success", true))
                    throw RuntimeException(result.optString("error", "WPS 未确认成功"))
                return result
            }
        }
        if (body.has("success")) {
            if (!body.optBoolean("success", true)) throw RuntimeException(body.optString("error"))
            return body
        }
        throw RuntimeException("WPS 返回格式无法识别")
    }

    private fun num(value: Double): Any =
        if (value == Math.floor(value) && !value.isInfinite()) value.toLong() else value

    fun add(cfg: Config, type: String, sub: String, amount: Double, note: String, date: String, time: String) {
        val argv = JSONObject()
            .put("type", type)
            .put("subCategory", sub)
            .put("amount", num(amount))
            .put("date", date)
            .put("time", time)
        if (note.isNotBlank()) argv.put("note", note)
        unwrap(post(cfg, argv))
    }

    fun update(
        cfg: Config,
        recordId: String,
        type: String,
        sub: String,
        amount: Double,
        note: String,
        date: String,
        time: String
    ) {
        val argv = JSONObject()
            .put("action", "update")
            .put("recordId", recordId)
            .put("type", type)
            .put("subCategory", sub)
            .put("amount", num(amount))
            .put("date", date)
            .put("time", time)
            .put("note", note)
        unwrap(post(cfg, argv))
    }

    fun delete(cfg: Config, ids: List<String>) {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        val argv = JSONObject().put("action", "delete").put("recordIds", arr)
        unwrap(post(cfg, argv))
    }

    private fun parseRecords(result: JSONObject): List<Rec> {
        val data = result.optJSONObject("data") ?: JSONObject()
        val arr = data.optJSONArray("records") ?: result.optJSONArray("records") ?: JSONArray()
        val list = ArrayList<Rec>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val f = r.optJSONObject("fields") ?: JSONObject()
            list.add(
                Rec(
                    id = r.optString("id"),
                    date = f.optString("日期").substringBefore(' ').substringBefore('T'),
                    time = f.optString("时间").take(5),
                    type = f.optString("收支"),
                    sub = f.optString("次类"),
                    category = f.optString("分类"),
                    amount = f.optDouble("金额", 0.0),
                    note = f.optString("备注")
                )
            )
        }
        list.sortWith(compareByDescending<Rec> { it.date }.thenByDescending { it.time })
        return list
    }

    private fun queryByFilter(cfg: Config, filter: JSONObject): List<Rec> {
        val argv = JSONObject().put("action", "query").put("filter", filter)
        return parseRecords(unwrap(post(cfg, argv)))
    }

    private fun todayFilter(): JSONObject = JSONObject()
        .put("mode", "AND")
        .put(
            "criteria",
            JSONArray().put(
                JSONObject()
                    .put("field", "日期")
                    .put("op", "Equals")
                    .put(
                        "values",
                        JSONArray().put(JSONObject().put("dynamicType", "today").put("type", "DynamicSimple"))
                    )
            )
        )

    fun queryToday(cfg: Config): Pair<List<Rec>, Double> {
        val list = queryByFilter(cfg, todayFilter())
        var spent = 0.0
        for (r in list) if (r.type == "支出") spent += r.amount
        return list to spent
    }

    fun queryMonth(cfg: Config, year: Int, month: Int): List<Rec> {
        val ym = YearMonth.of(year, month)
        val start = String.format("%04d/%02d/01", year, month)
        val end = String.format("%04d/%02d/%02d", year, month, ym.lengthOfMonth())
        val filter = JSONObject()
            .put("mode", "AND")
            .put(
                "criteria",
                JSONArray().put(
                    JSONObject()
                        .put("field", "日期")
                        .put("op", "GreaterEquAndLessEqu")
                        .put("values", JSONArray().put(start).put(end))
                )
            )
        return queryByFilter(cfg, filter)
    }
}
