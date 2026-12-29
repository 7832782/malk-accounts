package com.malk.accounts

import android.content.Context
import org.json.JSONObject
import java.io.File

data class Config(val endpoint: String, val token: String) {
    companion object {
        private const val PREF = "cfg"

        fun load(ctx: Context): Config? {
            // 1) 优先读取 adb 写入的私有配置文件
            try {
                val f = File(ctx.filesDir, "config.json")
                if (f.exists()) {
                    val o = JSONObject(f.readText())
                    val e = o.optString("endpoint").trim()
                    val t = o.optString("token").trim()
                    if (e.isNotBlank() && t.isNotBlank()) {
                        savePrefs(ctx, e, t)
                        return Config(e, t)
                    }
                }
            } catch (_: Exception) {
            }
            // 2) 回退到 SharedPreferences
            val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val e = p.getString("endpoint", "").orEmpty()
            val t = p.getString("token", "").orEmpty()
            return if (e.isNotBlank() && t.isNotBlank()) Config(e, t) else null
        }

        fun savePrefs(ctx: Context, endpoint: String, token: String) {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("endpoint", endpoint)
                .putString("token", token)
                .apply()
        }
    }
}
