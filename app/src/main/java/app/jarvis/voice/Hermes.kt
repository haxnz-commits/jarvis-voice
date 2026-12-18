package app.jarvis.voice

import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class SignInNeeded : Exception("Sign in needed")

private const val NOT_API =
    "Reached the Hermes web page, not its API. In Cloudflare, the route with path v1 " +
        "(to port 30432) must be above the main route."

private const val VOICE_HINT =
    "The user is talking to you by voice from a phone app and hears your reply read aloud. " +
        "Answer in short, plain spoken sentences. No markdown, tables or code unless asked. " +
        "If you did work, say briefly what you did and the result."

/** One turn against Hermes' OpenAI-compatible API, streamed so Cloudflare doesn't time out long agent runs. */
object Hermes {
    fun chat(
        baseUrl: String,
        apiKey: String,
        sessionId: String?,
        text: String,
        onSession: (String) -> Unit,
        onProgress: () -> Unit,
    ): String {
        val c = URL("$baseUrl/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false // a redirect means Cloudflare Access wants a login
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15_000
            c.readTimeout = 10 * 60_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "text/event-stream")
            c.setRequestProperty("Authorization", "Bearer $apiKey")
            sessionId?.let { c.setRequestProperty("X-Hermes-Session-Id", it) }
            CookieManager.getInstance().getCookie(baseUrl)?.let { c.setRequestProperty("Cookie", it) }

            val messages = JSONArray()
            if (sessionId == null) messages.put(JSONObject().put("role", "system").put("content", VOICE_HINT))
            messages.put(JSONObject().put("role", "user").put("content", text))
            val body = JSONObject().put("model", "hermes-agent").put("stream", true).put("messages", messages)
            c.outputStream.use { it.write(body.toString().toByteArray()) }

            val code = c.responseCode
            val location = c.getHeaderField("Location").orEmpty()
            // Only a redirect to Cloudflare Access means "log in"; anything else HTML-ish is the web app answering
            if (code in 300..399 && "cloudflareaccess.com" in location) throw SignInNeeded()
            if (code in 300..399 || c.contentType?.startsWith("text/html") == true) throw Exception(NOT_API)
            if (code != 200) {
                val err = c.errorStream?.bufferedReader()?.readText().orEmpty()
                if (code == 401 && "API_SERVER_KEY" in err) throw Exception("Wrong API key. Fix it in Settings.")
                if (code == 403) throw SignInNeeded()
                if (code == 404 || code == 405) throw Exception(NOT_API)
                throw Exception("Server said $code: ${err.take(200)}")
            }
            c.getHeaderField("X-Hermes-Session-Id")?.let(onSession)

            val reply = StringBuilder()
            c.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val piece = parseSseDelta(line) ?: continue
                    reply.append(piece)
                    onProgress()
                }
            }
            return reply.toString()
        } finally {
            c.disconnect()
        }
    }
}
