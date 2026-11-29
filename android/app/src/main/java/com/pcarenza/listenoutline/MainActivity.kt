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
        const val VERSION = "1.0.0"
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

        root.addView(label("OUTLINE", 12f, Color.parseColor("#8b93a7")))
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
        status.text = "Stopped. Generating outline…"
        generateOutline()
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
