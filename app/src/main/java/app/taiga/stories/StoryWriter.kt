package app.taiga

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    val providers = listOf("GEMINI" to "gemini-flash-latest", "CLAUDE" to "claude-sonnet-5-5", "GROQ" to "openai/gpt-oss-120b", "OPENROUTER" to "openrouter/auto")

    /** What was just written, so it shows even when it could not be shared. */
    val texts = mutableStateMapOf<Long, String>()

    /** Which game these facts describe, so the writer gets that game's brief and no other. */
    private fun guide(facts: String): String? = when {
        facts.contains("Pots, shooter") || facts.contains("Cutthroat", ignoreCase = true) && !facts.startsWith("Pool,") -> "cutthroat"
        facts.startsWith("A hand cricket tournament") -> "tournament"
        facts.contains("cricket", ignoreCase = true) || facts.contains("handc") -> "cricket"
        facts.startsWith("Dots and Boxes") -> "dots"
        facts.startsWith("Pool,") -> "pool3d"
        facts.contains("ludo", ignoreCase = true) -> "ludo"
        else -> null
    }

    private class Refused(val code: Int, why: String) : Exception("$code: $why")

    /** Match id to "writing" or "error: why". */
    val jobs = mutableStateMapOf<Long, String>()

    fun prefs(ctx: Context) = ctx.getSharedPreferences("story_writer", Context.MODE_PRIVATE)
    fun provider(ctx: Context) = prefs(ctx).getString("provider", null) ?: "GEMINI"
    fun key(ctx: Context, p: String = provider(ctx)) = prefs(ctx).getString("key_$p", "").orEmpty()
    fun model(ctx: Context, p: String = provider(ctx)) = prefs(ctx).getString("model_$p", null)?.takeIf { it.isNotBlank() }
        ?: providers.first { it.first == p }.second

    fun write(ctx: Context, m: LoggedMatch, by: String, slang: Boolean) = write(ctx, m.id, storyFacts(m), by, slang)

    /** Busy servers get three tries, then a lighter Gemini model, then any other provider with a saved key. */
    private fun generate(ctx: Context, system: String, facts: String): Pair<String, String> {
        var last: Throwable = IllegalStateException("Add an API key first")
        val mine = provider(ctx)
        for (p in (listOf(mine) + providers.map { it.first }).distinct().filter { key(ctx, it).isNotBlank() }) {
            val models = listOfNotNull(model(ctx, p), "gemini-flash-lite-latest".takeIf { p == "GEMINI" }).distinct()
            for (model in models) for (wait in listOf(0L, 4_000L, 15_000L)) {
                Thread.sleep(wait)
                try {
                    return ask(p, model, key(ctx, p), system, facts) to model
                } catch (e: Exception) {
                    last = e
                    val busy = e is java.io.IOException || (e is Refused && e.code in listOf(429, 500, 502, 503, 529))
                    if (!busy) break
                }
            }
        }
        throw last
    }

    fun write(ctx: Context, id: Long, facts: String, by: String, slang: Boolean) {
        if (jobs[id] == "writing") return
        jobs[id] = "writing"
        val app = ctx.applicationContext
        val main = android.os.Handler(app.mainLooper)
        thread {
            runCatching {
                fun asset(name: String) = app.assets.open("story/$name").bufferedReader().use { it.readText() }
                val system = asset("system-prompt.md") + guide(facts)?.let { "\n\n" + asset("guide-$it.md") }.orEmpty() + if (slang) asset("voice-slang.md") else ""
                val (answer, model) = generate(app, system, facts)
                val raw = answer.replace("**", "").trim()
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
                    texts[id] = story["text"].toString()
                    FirebaseFirestore.getInstance().collection("stories").document(id.toString()).set(story)
                        .addOnSuccessListener { jobs.remove(id) }
                        .addOnFailureListener { jobs[id] = "error: written, but it could not be saved" }
                }
            }.onFailure { e -> main.post { jobs[id] = "error: ${e.message?.take(160)}" } }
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
            "GROQ", "OPENROUTER" -> Triple(
                if (provider == "GROQ") "https://api.groq.com/openai/v1/chat/completions" else "https://openrouter.ai/api/v1/chat/completions",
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
        if (!ok) throw Refused(c.responseCode, "${runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault(text)}")
        val json = JSONObject(text)
        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        return when (provider) {
            "CLAUDE" -> json.getJSONArray("content").objects().filter { it.optString("type") == "text" }.joinToString("") { it.getString("text") }
            "GROQ", "OPENROUTER" -> json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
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

/** The story of anything with a result: what has been written, the button to write it, and the writer's settings. */
@Composable
fun StoryPanel(id: Long, facts: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var saved by remember(id) { mutableStateOf("") }
    var setup by remember(id) { mutableStateOf(false) }
    DisposableEffect(id) {
        val sub = FirebaseFirestore.getInstance().collection("stories").document(id.toString())
            .addSnapshotListener { doc, _ -> saved = doc?.getString("text").orEmpty() }
        onDispose { sub.remove() }
    }
    val status = StoryWriter.jobs[id]
    val text = StoryWriter.texts[id] ?: saved
    Column(Modifier.fillMaxWidth().background(Black).padding(16.dp)) {
        if (text.isNotEmpty()) BasicText(text, Modifier.padding(bottom = 12.dp), style = sans(500, 14.sp, Paper, line = 21.sp))
        BasicText(
            if (status == "writing") "WRITING…" else if (text.isEmpty()) "WRITE THE STORY" else "REWRITE",
            Modifier.pointerInput(id, status) {
                detectTapGestures {
                    if (StoryWriter.key(ctx).isBlank()) setup = true
                    else Cloud.myName { by -> StoryWriter.write(ctx, id, facts, by.orEmpty(), StoryVoice.slang) }
                }
            }.padding(vertical = 8.dp),
            style = sans(800, 12.sp, Orange, tracking = 1.sp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf("JOURNAL" to false, "SLANG" to true).forEach { (label, slang) ->
                BasicText(
                    label,
                    Modifier.pointerInput(label) { detectTapGestures { StoryVoice.slang = slang } }.padding(vertical = 6.dp),
                    style = sans(800, 10.sp, if (StoryVoice.slang == slang) Orange else Paper.copy(alpha = 0.45f), tracking = 1.sp),
                )
            }
        }
        if (status?.startsWith("error") == true) BasicText(status.removePrefix("error: "), style = sans(500, 11.sp, Paper.copy(alpha = 0.6f)))
        BasicText(
            "WRITER SETTINGS",
            Modifier.pointerInput(id) { detectTapGestures { setup = !setup } }.padding(vertical = 6.dp),
            style = sans(800, 9.sp, Paper.copy(alpha = 0.45f), tracking = 1.sp),
        )
        if (setup) StoryWriterSetup(ctx)
    }
}

/** For result screens with no room for the whole story: a button that opens it over the game. */
@Composable
fun StoryButton(id: Long, facts: String, modifier: Modifier = Modifier) {
    var open by remember(id) { mutableStateOf(false) }
    BasicText(
        "STORY",
        modifier.padding(16.dp).background(Black).pointerInput(id) { detectTapGestures { open = true } }.padding(horizontal = 14.dp, vertical = 9.dp),
        style = sans(800, 11.sp, Orange, tracking = 1.4.sp),
    )
    if (open) androidx.compose.ui.window.Dialog(onDismissRequest = { open = false }) {
        Column(Modifier.verticalScroll(rememberScrollState())) { StoryPanel(id, facts) }
    }
}
