package app.taiga

import android.content.Context
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FirebaseFirestore
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Writes stories from this phone with the person's own API key. The key never leaves the device except to its provider. */
object StoryWriter {
    val providers = listOf("GEMINI" to "gemini-flash-latest", "CLAUDE" to "claude-sonnet-5-5", "OPENROUTER" to "openrouter/auto")

    /** Match id to "writing" or "error: why". */
    val jobs = mutableStateMapOf<Long, String>()

    fun prefs(ctx: Context) = ctx.getSharedPreferences("story_writer", Context.MODE_PRIVATE)
    fun provider(ctx: Context) = prefs(ctx).getString("provider", null) ?: "GEMINI"
    fun key(ctx: Context) = prefs(ctx).getString("key_${provider(ctx)}", "").orEmpty()
    fun model(ctx: Context) = prefs(ctx).getString("model_${provider(ctx)}", null)?.takeIf { it.isNotBlank() }
        ?: providers.first { it.first == provider(ctx) }.second

    fun write(ctx: Context, m: LoggedMatch, by: String, slang: Boolean) {
        if (jobs[m.id] == "writing") return
        jobs[m.id] = "writing"
        val app = ctx.applicationContext
        val facts = storyFacts(m)
        val main = android.os.Handler(app.mainLooper)
        thread {
            runCatching {
                fun asset(name: String) = app.assets.open("story/$name").bufferedReader().use { it.readText() }
                val system = asset("system-prompt.md") + if (slang) asset("voice-slang.md") else ""
                val model = model(app)
                val raw = ask(provider(app), model, key(app), system, facts).replace("**", "").trim()
                val titled = Regex("^TITLE:\\s*(.+)", RegexOption.IGNORE_CASE).find(raw)
                val title = titled?.groupValues?.get(1)?.trim()?.trim('"', '.')?.take(80).orEmpty()
                val body = (if (titled != null) raw.substring(titled.range.last + 1) else raw).trim()
                check(body.length >= 40) { "The model returned almost nothing" }
                mapOf(
                    "title" to title, "text" to body, "model" to model, "hash" to facts.hashCode().toString(),
                    "by" to by, "voice" to if (slang) "slang" else "journal", "at" to System.currentTimeMillis(),
                )
            }.onSuccess { story ->
                main.post {
                    FirebaseFirestore.getInstance().collection("stories").document(m.id.toString()).set(story)
                        .addOnSuccessListener { jobs.remove(m.id) }
                        .addOnFailureListener { jobs[m.id] = "error: written, but it could not be saved" }
                }
            }.onFailure { e -> main.post { jobs[m.id] = "error: ${e.message?.take(160)}" } }
        }
    }

    private fun ask(provider: String, model: String, key: String, system: String, facts: String): String {
        fun msg(role: String, text: String) = JSONObject().put("role", role).put("content", text)
        val (url, headers, body) = when (provider) {
            "CLAUDE" -> Triple(
                "https://api.anthropic.com/v1/messages",
                mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"),
                JSONObject().put("model", model).put("max_tokens", 4000).put("system", system)
                    .put("messages", JSONArray().put(msg("user", facts))),
            )
            "OPENROUTER" -> Triple(
                "https://openrouter.ai/api/v1/chat/completions",
                mapOf("Authorization" to "Bearer $key"),
                JSONObject().put("model", model).put("messages", JSONArray().put(msg("system", system)).put(msg("user", facts))),
            )
            else -> {
                fun parts(t: String) = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t)))
                Triple(
                    "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
                    mapOf("x-goog-api-key" to key),
                    JSONObject().put("systemInstruction", parts(system)).put("contents", JSONArray().put(parts(facts).put("role", "user"))),
                )
            }
        }
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 20_000
        c.readTimeout = 120_000
        c.doOutput = true
        c.setRequestProperty("content-type", "application/json")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val ok = c.responseCode in 200..299
        val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        check(ok) { "${c.responseCode}: ${runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text)}" }
        val json = JSONObject(text)
        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        return when (provider) {
            "CLAUDE" -> json.getJSONArray("content").objects().filter { it.optString("type") == "text" }.joinToString("") { it.getString("text") }
            "OPENROUTER" -> json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            else -> json.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                .objects().filterNot { it.optBoolean("thought") }.joinToString("") { it.optString("text") }
        }
    }
}

/** Provider, model and key, saved on this phone as they are typed. */
@Composable
fun StoryWriterSetup(ctx: Context) {
    var provider by remember { mutableStateOf(StoryWriter.provider(ctx)) }
    val store = StoryWriter.prefs(ctx)
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        StoryWriter.providers.forEach { (name, _) ->
            BasicText(
                name,
                Modifier.pointerInput(name) { detectTapGestures { provider = name; store.edit().putString("provider", name).apply() } }.padding(vertical = 6.dp),
                style = sans(800, 10.sp, if (provider == name) Orange else Paper.copy(alpha = 0.5f), tracking = 1.sp),
            )
        }
    }
    val hint = StoryWriter.providers.first { it.first == provider }.second
    listOf("key" to "Paste your API key", "model" to "Model (blank for $hint)").forEach { (field, label) ->
        var value by remember(provider) { mutableStateOf(store.getString("${field}_$provider", "").orEmpty()) }
        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).border(1.dp, Paper.copy(alpha = 0.25f)).padding(10.dp)) {
            if (value.isEmpty()) BasicText(label, style = sans(500, 12.sp, Paper.copy(alpha = 0.4f)))
            BasicTextField(
                value,
                { value = it.trim(); store.edit().putString("${field}_$provider", value).apply() },
                Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = sans(500, 12.sp, Paper),
                cursorBrush = SolidColor(Orange),
                visualTransformation = if (field == "key") PasswordVisualTransformation() else VisualTransformation.None,
            )
        }
    }
}
