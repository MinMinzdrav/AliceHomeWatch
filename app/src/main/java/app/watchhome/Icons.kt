package app.watchhome

fun iconFor(type: String): String = when {
    type.startsWith("devices.types.light") -> "💡"
    type == "devices.types.socket" -> "🔌"
    type.contains("media_device.tv") -> "📺"
    type.contains("media_device") -> "🎛️"
    type.contains("thermostat") -> "❄️"
    type.contains("humidifier") -> "💧"
    type.contains("purifier") -> "🌬️"
    type.contains("fan") -> "🌀"
    type.contains("vacuum") -> "🤖"
    type.contains("cooking.kettle") -> "🫖"
    type.contains("cooking.coffee_maker") -> "☕"
    type.contains("cooking") -> "🍳"
    type.contains("openable") -> "🪟"
    type.contains("camera") -> "📷"
    type.contains("washing") -> "🧺"
    type.contains("smart_speaker") -> "🔊"
    type.contains("hub") -> "📡"
    else -> "🏠"
}

const val MAX_FAVORITES = 4

/** «?» = устройство не сообщает состояние, это лишь последняя команда. */
fun statusText(d: Device): String = (if (d.on) "Вкл" else "Выкл") + if (d.assumed) "?" else ""
