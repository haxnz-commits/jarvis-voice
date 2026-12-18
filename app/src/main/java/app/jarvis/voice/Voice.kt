package app.jarvis.voice

import org.json.JSONObject

/** The answer text in one OpenAI-style SSE line, or null (reasoning, role, [DONE], keepalives). */
fun parseSseDelta(line: String): String? {
    if (!line.startsWith("data:")) return null
    val data = line.removePrefix("data:").trim()
    if (data.isEmpty() || data == "[DONE]") return null
    return try {
        val delta = JSONObject(data).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return null
        if (delta.has("content") && !delta.isNull("content")) delta.getString("content") else null
    } catch (e: Exception) {
        null
    }
}

private val STOP_PHRASES = setOf("stop", "stop listening", "goodbye", "bye", "that's all", "that is all", "cancel")

fun isStopPhrase(text: String) = text.lowercase().trim().trimEnd('.', '!', '?') in STOP_PHRASES

/** Turns markdown into something that sounds right when read aloud. */
fun cleanForSpeech(md: String): String = md
    .replace(Regex("```[\\s\\S]*?```"), " (code omitted) ")
    .replace(Regex("`([^`]*)`"), "$1")
    .replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
    .replace(Regex("https?://\\S+"), "link")
    .replace(Regex("(?m)^\\s*(#{1,6}|>|[-*+]|\\d+[.)])\\s+"), "")
    .replace(Regex("[*_~|]+"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

/** Splits text at sentence ends into pieces the TTS engine accepts (it has an input length limit). */
fun splitForTts(text: String, max: Int = 3000): List<String> {
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    for (sentence in text.split(Regex("(?<=[.!?])\\s+"))) {
        if (cur.isNotEmpty() && cur.length + sentence.length + 1 > max) {
            out += cur.toString()
            cur.clear()
        }
        var rest = sentence
        while (rest.length > max) {
            out += rest.take(max)
            rest = rest.drop(max)
        }
        if (cur.isNotEmpty()) cur.append(' ')
        cur.append(rest)
    }
    if (cur.isNotBlank()) out += cur.toString()
    return out
}
