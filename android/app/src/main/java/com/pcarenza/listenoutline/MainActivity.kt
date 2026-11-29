package com.pcarenza.listenoutline

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {

    companion object {
        const val VERSION = "1.1.1"
        const val MODEL = "claude-haiku-5-5"
        const val REQ_MIC = 1
        const val PREFS = "listen_outline"
    }

    private val ui = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var startedAt = 0L

    private val finals = ArrayList<Pair<Long, String>>()
    private val notes = ArrayList<Pair<Long, String>>()

    private lateinit var status: TextView
    private lateinit var transcriptView: TextView
    private lateinit var notesView: TextView
    private lateinit var outlineView: TextView
    private lateinit var localView: TextView
    private lateinit var startBtn: Button
    private lateinit var offlineSwitch: Switch
    private lateinit var noteBox: EditText
    private lateinit var keyBox: EditText

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 14f, color: Int = Color.WHITE) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setTextIsSelectable(true)
        setPadding(0, dp(4), 0, dp(4))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
            setBackgroundColor(Color.parseColor("#0f1115"))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0f1115"))
            addView(root)
        }
        setContentView(scroll)

        root.addView(label("Listen & Outline  v$VERSION", 20f))
        status = label("Ready.", 13f, Color.parseColor("#8b93a7"))
        root.addView(status)

        startBtn = Button(this).apply {
            text = "Start"
            setOnClickListener { if (running) stopRecording() else startRecording() }
        }
        root.addView(startBtn)

        offlineSwitch = Switch(this).apply {
            text = "Prefer on-device recognition"
            setTextColor(Color.WHITE)
        }
        root.addView(offlineSwitch)

        root.addView(label("LIVE TRANSCRIPT", 12f, Color.parseColor("#8b93a7")))
        transcriptView = label("Transcript will appear here as you speak.")
        root.addView(transcriptView)

        root.addView(label("NOTES", 12f, Color.parseColor("#8b93a7")))
        notesView = label("")
        root.addView(notesView)
        noteBox = EditText(this).apply {
            hint = "Type a note"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        root.addView(noteBox)
        root.addView(Button(this).apply {
            text = "Add note"
            setOnClickListener {
                val t = noteBox.text.toString().trim()
                if (t.isNotEmpty()) {
                    notes.add(Pair(elapsed(), t))
                    noteBox.setText("")
                    renderNotes()
                }
            }
        })

        root.addView(label("OUTLINE (LOCAL, FREE)", 12f, Color.parseColor("#8b93a7")))
        root.addView(Button(this).apply {
            text = "Build local outline"
            setOnClickListener { localView.text = buildLocalOutline() }
        })
        localView = label("The local outline appears here when you stop recording.")
        root.addView(localView)

        root.addView(label("AI OUTLINE", 12f, Color.parseColor("#8b93a7")))
        keyBox = EditText(this).apply {
            hint = "Anthropic API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setText(getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("key", ""))
        }
        root.addView(keyBox)
        root.addView(Button(this).apply {
            text = "Save key"
            setOnClickListener {
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("key", keyBox.text.toString().trim()).apply()
                status.text = "API key saved on this device."
            }
        })
        root.addView(Button(this).apply {
            text = "Generate AI outline"
            setOnClickListener { generateOutline() }
        })
        outlineView = label("The outline appears here after you stop recording.")
        root.addView(outlineView)

        status.text = if (SpeechRecognizer.isRecognitionAvailable(this))
            "Ready. Speech recognition is available."
        else
            "No speech recognition service found on this phone."
    }

    private fun elapsed() = if (startedAt == 0L) 0L else System.currentTimeMillis() - startedAt

    // ---------- recording ----------

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        finals.clear()
        notes.clear()
        transcriptView.text = ""
        renderNotes()
        outlineView.text = ""
        localView.text = ""
        running = true
        startedAt = System.currentTimeMillis()
        startBtn.text = "Stop"
        listenOnce()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == REQ_MIC && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording()
        } else {
            status.text = "Microphone permission was denied."
        }
    }

    private fun listenOnce() {
        if (!running) return
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offlineSwitch.isChecked)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        r.startListening(intent)
    }

    private fun restartSoon(delay: Long) {
        ui.postDelayed({ listenOnce() }, delay)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            status.text = "Listening… speak now."
        }
        override fun onBeginningOfSpeech() {
            status.text = "Speech detected…"
        }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!p.isNullOrBlank()) renderTranscript(p)
        }

        override fun onResults(results: Bundle?) {
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) finals.add(Pair(elapsed(), t.trim()))
            renderTranscript(null)
            if (running) restartSoon(200)
        }

        override fun onError(error: Int) {
            val name = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "audio capture problem"
                SpeechRecognizer.ERROR_CLIENT -> "client error"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "missing permission"
                SpeechRecognizer.ERROR_NETWORK -> "network error"
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
                SpeechRecognizer.ERROR_NO_MATCH -> "no words recognized"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
                SpeechRecognizer.ERROR_SERVER -> "server error"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no speech heard"
                else -> "error"
            }
            status.text = "Recognizer: $name (code $error)"
            if (running && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                restartSoon(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 300 else 1000)
            }
        }
    }

    private fun stopRecording() {
        running = false
        ui.removeCallbacksAndMessages(null)
        recognizer?.stopListening()
        ui.postDelayed({
            recognizer?.destroy()
            recognizer = null
        }, 800)
        startBtn.text = "Start"
        status.text = "Stopped."
        // Wait briefly so the recognizer can deliver its last result first.
        ui.postDelayed({
            localView.text = buildLocalOutline()
            status.text = "Stopped. Tap Generate AI outline when you want one."
        }, 900)
    }

    // ---------- local outline (no AI, no network) ----------

    private val stopWords = ("a an and are as at be but by for from has have had he her his if in is it its me my of on or " +
        "our she so that the their them then there these they this to was we were what when which who will with would you " +
        "your not no do does did just about also can could into than out up over more very been being am all any some " +
        "such only other how get got like yes okay know think going want really one two uh um yeah gonna").split(" ").toSet()

    private fun words(s: String): List<String> =
        Regex("[\\p{L}\\p{N}']+").findAll(s.lowercase())
            .map { it.value.trim('\'') }
            .filter { it.length > 2 && it !in stopWords }
            .toList()

    private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }

    private fun buildLocalOutline(): String {
        data class U(val t: Long, val text: String)
        val units = ArrayList<U>()
        for ((t, text) in finals) {
            text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }
                .filter { it.split(" ").size >= 3 }
                .forEach { units.add(U(t, it)) }
        }
        if (units.isEmpty() && notes.isEmpty()) return "Nothing to outline yet."

        val n = maxOf(units.size, 1)
        val tf = HashMap<String, Int>()
        val df = HashMap<String, Int>()
        val terms = units.map { u ->
            val all = words(u.text)
            all.forEach { tf[it] = (tf[it] ?: 0) + 1 }
            val uniq = all.toSet()
            uniq.forEach { df[it] = (df[it] ?: 0) + 1 }
            uniq
        }
        fun weight(w: String) = (tf[w] ?: 0) * Math.log(1.0 + n.toDouble() / (df[w] ?: 1))
        val scores = units.indices.map { i ->
            terms[i].sumOf { weight(it) } / Math.sqrt(terms[i].size + 1.0)
        }

        // Split into sections at pauses, topic shifts or length limits.
        val groups = ArrayList<List<Int>>()
        var cur = ArrayList<Int>()
        var vocab = HashSet<String>()
        for (i in units.indices) {
            val gap = i > 0 && units[i].t - units[i - 1].t > 8000
            val shift = cur.size >= 4 && terms[i].isNotEmpty() && terms[i].none { it in vocab }
            if (cur.isNotEmpty() && (cur.size >= 8 || (cur.size >= 3 && (gap || shift)))) {
                groups.add(cur); cur = ArrayList(); vocab = HashSet()
            }
            cur.add(i)
            vocab.addAll(terms[i])
        }
        if (cur.isNotEmpty()) groups.add(cur)

        val sb = StringBuilder()
        sb.append("Session outline (").append(fmt(elapsed())).append(")\n")

        if (units.isNotEmpty()) {
            sb.append("\nSUMMARY\n")
            units.indices.sortedByDescending { scores[it] }.take(minOf(5, units.size)).sorted()
                .forEach { sb.append("- ").append(units[it].text).append("\n") }

            val topTerms = tf.keys.sortedByDescending { weight(it) }.take(12)
            if (topTerms.isNotEmpty()) sb.append("\nKEY TERMS\n").append(topTerms.joinToString(", ") { cap(it) }).append("\n")
        }

        val usedNotes = HashSet<Int>()
        groups.forEachIndexed { k, ids ->
            val local = HashMap<String, Int>()
            ids.forEach { i -> terms[i].forEach { local[it] = (local[it] ?: 0) + 1 } }
            val head = local.keys.sortedByDescending { (local[it] ?: 0) * weight(it) }.take(3)
                .joinToString(" / ") { cap(it) }.ifEmpty { "Part ${k + 1}" }
            val start = units[ids.first()].t
            val end = units[ids.last()].t
            sb.append("\n${k + 1}. ").append(head).append("  (${fmt(start)}-${fmt(end)})\n")
            val count = minOf(5, maxOf(2, (ids.size + 2) / 3))
            ids.sortedByDescending { scores[it] }.take(count).sorted()
                .forEach { sb.append("   - ").append(units[it].text).append("\n") }
            val nextStart = if (k + 1 < groups.size) units[groups[k + 1].first()].t else Long.MAX_VALUE
            notes.forEachIndexed { ni, nt ->
                if (ni !in usedNotes && nt.first >= start && nt.first < nextStart) {
                    usedNotes.add(ni)
                    sb.append("   * [${fmt(nt.first)}] ").append(nt.second).append("\n")
                }
            }
        }

        val leftover = notes.filterIndexed { i, _ -> i !in usedNotes }
        if (leftover.isNotEmpty()) {
            sb.append("\nNOTES\n")
            leftover.forEach { sb.append("- [${fmt(it.first)}] ").append(it.second).append("\n") }
        }

        val action = Regex("\\b(need to|needs to|must|should|have to|has to|action item|follow up|todo|to do|remember to|make sure|plan to|will need)\\b", RegexOption.IGNORE_CASE)
        val actions = units.map { it.text }.filter { action.containsMatchIn(it) }.distinct().take(8)
        if (actions.isNotEmpty()) {
            sb.append("\nACTION ITEMS\n")
            actions.forEach { sb.append("[ ] ").append(it).append("\n") }
        }
        return sb.toString()
    }

    override fun onDestroy() {
        running = false
        recognizer?.destroy()
        super.onDestroy()
    }

    // ---------- display ----------

    private fun renderTranscript(interim: String?) {
        val sb = StringBuilder()
        finals.forEach { sb.append("[").append(fmt(it.first)).append("] ").append(it.second).append("\n\n") }
        if (!interim.isNullOrBlank()) sb.append(interim)
        transcriptView.text = sb.toString()
    }

    private fun renderNotes() {
        notesView.text = notes.joinToString("\n") { "[${fmt(it.first)}] ${it.second}" }
    }

    // ---------- AI outline ----------

    private fun generateOutline() {
        val key = keyBox.text.toString().trim()
        val transcript = finals.joinToString("\n") { "[${fmt(it.first)}] ${it.second}" }
        val noteText = notes.joinToString("\n") { "[${fmt(it.first)}] ${it.second}" }
        if (key.isEmpty()) {
            status.text = "Paste your Anthropic API key and tap Save key to get an AI outline."
            return
        }
        if (transcript.isEmpty() && noteText.isEmpty()) {
            status.text = "Nothing to outline yet."
            return
        }
        status.text = "Generating AI outline…"
        val prompt = """You are turning a raw speech transcript into a detailed, well-organized outline.

Format the output as plain text (no Markdown symbols other than simple hyphens):
- A title line.
- A short overview paragraph (2-4 sentences).
- Numbered main sections with headings, each with nested bullets for key points, details, examples, decisions and open questions.
- Keep [m:ss] timestamps where they help locate something.
- Mark the speaker's own notes with a star.
- End with an "Action items" list if any tasks or follow-ups came up.

Only use information from the transcript and notes. The transcript comes from speech recognition and may contain errors; interpret them sensibly without inventing content.

SPEAKER NOTES:
${if (noteText.isEmpty()) "(none)" else noteText}

TRANSCRIPT:
${if (transcript.isEmpty()) "(empty)" else transcript}"""

        Thread {
            val result = try {
                val body = JSONObject()
                    .put("model", MODEL)
                    .put("max_tokens", 4000)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
                val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 20000
                conn.readTimeout = 120000
                conn.doOutput = true
                conn.setRequestProperty("content-type", "application/json")
                conn.setRequestProperty("x-api-key", key)
                conn.setRequestProperty("anthropic-version", "2023-06-01")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    .bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                if (code !in 200..299) {
                    Pair(false, json.optJSONObject("error")?.optString("message") ?: "HTTP $code")
                } else {
                    val content = json.getJSONArray("content")
                    val sb = StringBuilder()
                    for (i in 0 until content.length()) {
                        val b = content.getJSONObject(i)
                        if (b.optString("type") == "text") sb.append(b.getString("text"))
                    }
                    Pair(true, sb.toString().trim())
                }
            } catch (e: Exception) {
                Pair(false, e.message ?: "unknown error")
            }
            ui.post {
                if (result.first) {
                    outlineView.text = result.second
                    status.text = "AI outline ready."
                } else {
                    status.text = "AI outline failed: ${result.second}"
                }
            }
        }.start()
    }
}
