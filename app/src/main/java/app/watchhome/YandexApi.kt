package app.watchhome

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class Device(
    val id: String,
    val name: String,
    val type: String,
    val room: String,
    val on: Boolean,
    /** true = устройство не сообщает состояние (ИК), показываем последнюю команду */
    val assumed: Boolean = false,
) {
    /** 1 = свет и розетки, 2 = пульты и прочее, 0 = не показывать по умолчанию */
    val defaultSlot: Int
        get() = when {
            type.startsWith("devices.types.light") || type == "devices.types.socket" -> 1
            type.startsWith("devices.types.smart_speaker") || type == "devices.types.hub" -> 0
            else -> 2
        }
}

data class Scenario(val id: String, val name: String)

data class Home(val devices: List<Device>, val scenarios: List<Scenario>)

object YandexApi {
    private const val BASE = "https://api.iot.yandex.net/v1.0"
    private const val QUICK_CONNECT_MS = 3_000
    private const val QUICK_READ_MS = 5_000
    private const val ON_OFF = "devices.capabilities.on_off"

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

    private fun request(
        method: String, path: String, body: String? = null, quick: Boolean = false,
    ): String = try {
        send(method, path, body, quick)
    } catch (e: IOException) {
        error("Нет связи")
    }

    private fun send(method: String, path: String, body: String?, quick: Boolean): String {
        val token = BuildConfig.YANDEX_TOKEN
        if (token.isBlank()) error("Нет токена: добавь YANDEX_TOKEN в local.properties")
        val conn = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = if (quick) QUICK_CONNECT_MS else 10_000
            conn.readTimeout = if (quick) QUICK_READ_MS else 15_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            if (method == "POST") {
                conn.doOutput = true
                conn.outputStream.use { if (body != null) it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 401 || code == 403) error("Токен недействителен")
            if (code !in 200..299) error("Сервер Яндекса: ошибка $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    suspend fun fetchHome(context: Context): Home = withContext(Dispatchers.IO) {
        val root = JSONObject(request("GET", "/user/info"))

        val rooms = HashMap<String, String>()
        for (r in root.optJSONArray("rooms").objects()) {
            rooms[r.optString("id")] = r.optString("name")
        }

        val devices = root.optJSONArray("devices").objects().mapNotNull { d ->
            val cap = d.optJSONArray("capabilities").objects()
                .firstOrNull { it.optString("type") == ON_OFF } ?: return@mapNotNull null
            val id = d.getString("id")
            val retrievable = cap.optBoolean("retrievable", true)
            val reported = cap.optJSONObject("state")?.optBoolean("value", false) ?: false
            // Облако обновляется с задержкой, поэтому недавняя команда важнее ответа.
            val on = if (!retrievable) Prefs.lastSent(context, id)
            else (Prefs.recentCommand(context, id) ?: reported)
            Device(
                id = id,
                name = d.optString("name"),
                type = d.optString("type"),
                room = rooms[d.optString("room")].orEmpty(),
                on = on,
                assumed = !retrievable,
            )
        }.sortedBy { it.name.lowercase() }
        Prefs.saveCache(context, devices)

        val scenarios = root.optJSONArray("scenarios").objects()
            .map { Scenario(it.getString("id"), it.optString("name")) }

        Prefs.saveScenarios(context, scenarios)

        Home(devices, scenarios)
    }

    suspend fun setOn(
        context: Context, device: Device, on: Boolean, quick: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        val action = JSONObject()
            .put("type", ON_OFF)
            .put("state", JSONObject().put("instance", "on").put("value", on))
        val body = JSONObject().put(
            "devices",
            JSONArray().put(
                JSONObject().put("id", device.id).put("actions", JSONArray().put(action))
            )
        )
        val response = request("POST", "/devices/actions", body.toString(), quick)
        if (response.contains("\"ERROR\"")) error("Устройство не ответило")
        Prefs.setLastSent(context, device.id, on)
        val cached = Prefs.loadCache(context)
        if (cached.isNotEmpty()) {
            Prefs.saveCache(context, cached.map { if (it.id == device.id) it.copy(on = on) else it })
        }
    }

    suspend fun runScenario(context: Context, id: String) = withContext(Dispatchers.IO) {
        request("POST", "/scenarios/$id/actions")
        // Сценарий мог изменить что угодно: старые команды больше не считаем актуальными.
        Prefs.clearRecentCommands(context)
    }
}
