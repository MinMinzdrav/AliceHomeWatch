package app.watchhome

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object Prefs {
    private fun sp(c: Context) =
        c.applicationContext.getSharedPreferences("watchhome", Context.MODE_PRIVATE)

    /** Избранные устройства (id). */
    fun favorites(c: Context): Set<String> =
        sp(c).getStringSet("favorites", emptySet())?.toSet() ?: emptySet()

    fun setFavorites(c: Context, ids: Set<String>) {
        sp(c).edit().putStringSet("favorites", ids.toSet()).apply()
    }

    /** Для ИК-пультов состояние неизвестно, помним последнюю отправленную команду. */
    fun lastSent(c: Context, id: String): Boolean = sp(c).getBoolean("sent_$id", false)

    fun setLastSent(c: Context, id: String, on: Boolean) {
        sp(c).edit().putBoolean("sent_$id", on)
            .putLong("at_$id", System.currentTimeMillis()).apply()
    }

    /** Команда, отправленная в последние 20 секунд (переживает перезапуск процесса). */
    fun recentCommand(c: Context, id: String): Boolean? {
        val age = System.currentTimeMillis() - sp(c).getLong("at_$id", 0L)
        return if (age in 0 until 20_000L) lastSent(c, id) else null
    }

    fun clearRecentCommands(c: Context) {
        val edit = sp(c).edit()
        sp(c).all.keys.filter { it.startsWith("at_") }.forEach { edit.remove(it) }
        edit.apply()
    }

    fun saveScenarios(c: Context, list: List<Scenario>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        sp(c).edit().putString("scenarios", arr.toString()).apply()
    }

    fun loadScenarios(c: Context): List<Scenario> = try {
        val arr = JSONArray(sp(c).getString("scenarios", "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Scenario(o.getString("id"), o.optString("name"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Кэш списка устройств: приложение и плитка открываются мгновенно. */
    fun saveCache(c: Context, devices: List<Device>) {
        val arr = JSONArray()
        devices.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("name", it.name).put("type", it.type)
                    .put("room", it.room).put("on", it.on).put("assumed", it.assumed)
            )
        }
        sp(c).edit().putString("cache", arr.toString()).apply()
    }

    fun loadCache(c: Context): List<Device> = try {
        val arr = JSONArray(sp(c).getString("cache", "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Device(
                o.getString("id"), o.optString("name"), o.optString("type"),
                o.optString("room"), o.optBoolean("on"), o.optBoolean("assumed"),
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    // Защита плитки от повторного срабатывания одного и того же нажатия.
    fun bumpSeq(c: Context): Long {
        val n = sp(c).getLong("seq", 0L) + 1
        sp(c).edit().putLong("seq", n).apply()
        return n
    }

    /** true, если это новое нажатие на плитке (а не повторный запрос с тем же id). */
    @Synchronized
    fun consumeClick(c: Context, clickId: String): Boolean {
        if (sp(c).getString("consumed_click", null) == clickId) return false
        sp(c).edit().putString("consumed_click", clickId).apply()
        return true
    }

    fun setTileError(c: Context, msg: String?) {
        sp(c).edit().putString("tile_error", msg)
            .putLong("tile_error_at", System.currentTimeMillis()).apply()
    }

    fun tileError(c: Context): String? {
        val age = System.currentTimeMillis() - sp(c).getLong("tile_error_at", 0L)
        return if (age in 0 until 30_000L) sp(c).getString("tile_error", null) else null
    }
}
