package dev.couchside.tv

import android.content.Context
import androidx.annotation.Keep
import com.anthropic.models.beta.messages.BetaOutputConfig.Effort

@Keep
enum class ModelChoice(val id: String, val label: String, val note: String, val hasFallback: Boolean) {
    OPUS("claude-opus-5-6", "Opus 5.6", "recommended", true),
    SONNET("claude-sonnet-5-6", "Sonnet 5.6", "half the price", true),
    // Haiku 5.5 has no server-side refusal fallback.
    HAIKU("claude-haiku-5-5", "Haiku 5.5", "cheapest", false),
}

@Keep
enum class Depth(val label: String) {
    QUICK("Quick"), BALANCED("Balanced"), DEEP("Deep");

    val effort: Effort
        get() = when (this) {
            QUICK -> Effort.LOW
            BALANCED -> Effort.MEDIUM
            DEEP -> Effort.HIGH
        }
}

@Keep
enum class TextSize(val label: String, val sp: Float) { SMALL("Small", 17f), MEDIUM("Medium", 20f), LARGE("Large", 25f) }

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private inline fun <reified T : Enum<T>> read(key: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == sp.getString(key, null) } ?: default

    var model: ModelChoice
        get() = read("model", ModelChoice.OPUS)
        set(v) = sp.edit().putString("model", v.name).apply()
    var depth: Depth
        get() = read("depth", Depth.BALANCED)
        set(v) = sp.edit().putString("depth", v.name).apply()
    var textSize: TextSize
        get() = read("textSize", TextSize.MEDIUM)
        set(v) = sp.edit().putString("textSize", v.name).apply()
    var webSearch: Boolean
        get() = sp.getBoolean("webSearch", true)
        set(v) = sp.edit().putBoolean("webSearch", v).apply()
}
