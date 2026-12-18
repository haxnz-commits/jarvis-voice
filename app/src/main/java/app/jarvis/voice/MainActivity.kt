package app.jarvis.voice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

private const val LAST_UTTERANCE = "last"

/**
 * Hands-free loop: listen -> send to Hermes -> read the reply aloud -> listen again,
 * until you tap Stop or say "stop" / "goodbye".
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("jarvis", MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var scroll: ScrollView
    private lateinit var talk: Button
    private lateinit var tts: TextToSpeech
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var sessionId: String? = null
    private var beepsMuted = false
    private val updater by lazy { Updater(this) }

    private val baseUrl get() = prefs.getString("url", "").orEmpty().trim().trimEnd('/')
    private val apiKey get() = prefs.getString("key", "").orEmpty().trim()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { textSize = 22f; gravity = Gravity.CENTER; setPadding(24, 64, 24, 24) }
        transcript = TextView(this).apply { textSize = 16f; setPadding(32, 16, 32, 16); setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(transcript) }
        talk = Button(this).apply { textSize = 24f; setOnClickListener { if (active) stopConversation("Stopped") else startConversation() } }
        val buttons = LinearLayout(this).apply {
            addView(button("New chat") { sessionId = null; transcript.text = ""; setStatus("New conversation") }, weighted())
            addView(button("Voice") { pickVoice() }, weighted())
            addView(button("Sign in") { openSignIn() }, weighted())
            addView(button("Settings") { openSettings() }, weighted())
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(talk, LinearLayout.LayoutParams(MATCH_PARENT, 260))
            addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })

        initTts()
        stopConversation("Tap Talk and speak")
        if (baseUrl.isEmpty() || apiKey.isEmpty()) openSettings()
        updater.check()
    }

    override fun onResume() {
        super.onResume()
        updater.resume()
    }

    // ---- voice ----

    /** (Re)creates the speech engine with the saved engine and voice; [then] runs once it is ready. */
    private fun initTts(then: (() -> Unit)? = null) {
        if (::tts.isInitialized) tts.shutdown()
        tts = TextToSpeech(this, { ok ->
            main.post {
                if (ok == TextToSpeech.SUCCESS) {
                    val saved = prefs.getString("voice", null)
                    tts.voices?.firstOrNull { it.name == saved }?.let { tts.voice = it }
                }
                then?.invoke()
            }
        }, prefs.getString("engine", null))
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id == LAST_UTTERANCE) main.post { if (active) listen() } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = onDone(id)
        })
    }

    private fun pickVoice() {
        val voices = tts.voices.orEmpty()
            .filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            .sortedWith(compareBy({ it.locale.language != "en" }, { it.locale.displayName }, { it.name }))
        val labels = voices.map { "${it.locale.displayName} · ${it.name}" + if (it.isNetworkConnectionRequired) " (online)" else "" }
        val current = voices.indexOfFirst { it.name == tts.voice?.name }
        AlertDialog.Builder(this)
            .setTitle(if (voices.isEmpty()) "No voices installed in this engine" else "Tap a voice to hear it")
            .setSingleChoiceItems(labels.toTypedArray(), current) { _, i ->
                tts.voice = voices[i]
                prefs.edit().putString("voice", voices[i].name).apply()
                tts.speak("Hello, I'm Jarvis.", TextToSpeech.QUEUE_FLUSH, null, "preview")
            }
            .setPositiveButton("Done", null)
            .setNeutralButton("Change engine") { _, _ -> pickEngine() }
            .show()
    }

    private fun pickEngine() {
        val engines = tts.engines
        AlertDialog.Builder(this)
            .setTitle("Voice engine")
            .setItems(engines.map { it.label }.toTypedArray()) { _, i ->
                prefs.edit().putString("engine", engines[i].name).remove("voice").apply()
                initTts { pickVoice() }
            }
            .show()
    }

    /** Android's recognizer beeps every time it starts listening; silence system sounds while we listen. */
    private fun muteBeeps(mute: Boolean) {
        if (beepsMuted == mute) return
        beepsMuted = mute
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val direction = if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        for (stream in intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
            try {
                audio.adjustStreamVolume(stream, direction, 0)
            } catch (e: SecurityException) {
                // Do Not Disturb blocks changing some streams; those beeps are already silent then
            }
        }
    }

    override fun onStop() {
        muteBeeps(false) // never leave the phone muted when the app is in the background
        super.onStop()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        tts.shutdown()
        super.onDestroy()
    }

    // ---- conversation loop ----

    private fun startConversation() {
        if (baseUrl.isEmpty() || apiKey.isEmpty()) return openSettings()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return setStatus("No speech recognizer on this phone")
        active = true
        talk.text = "Stop"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        listen()
    }

    private fun stopConversation(message: String) {
        active = false
        recognizer?.cancel()
        muteBeeps(false)
        tts.stop()
        talk.text = "Talk"
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setStatus(message)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startConversation()
        else setStatus("Jarvis needs the microphone permission")
    }

    private fun listen() {
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        muteBeeps(true)
        setStatus("Listening…")
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        })
    }

    private fun restartRecognizer(delayMs: Long) {
        recognizer?.destroy()
        recognizer = null
        main.postDelayed({ if (active) listen() }, delayMs)
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle) {
            if (!active) return
            val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            when {
                text.isBlank() -> listen()
                isStopPhrase(text) -> stopConversation("Stopped")
                else -> ask(text)
            }
        }

        override fun onError(error: Int) {
            if (!active) return
            when (error) {
                // Silence: keep listening, that's what hands-free means
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listen()
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> stopConversation("Microphone permission denied")
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                    setStatus("Speech recognizer lost network, retrying…")
                    restartRecognizer(2000)
                }
                else -> restartRecognizer(500) // busy/client errors: a fresh recognizer fixes them
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() { setStatus("Hearing you…") }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun ask(text: String) {
        append("You", text)
        setStatus("Thinking…")
        val url = baseUrl
        val key = apiKey
        val session = sessionId
        thread {
            try {
                var answering = false
                val reply = Hermes.chat(url, key, session, text,
                    onSession = { id -> main.post { sessionId = id } },
                    onProgress = { if (!answering) { answering = true; main.post { setStatus("Answering…") } } },
                )
                main.post { if (active) speak(reply.ifBlank { "Done." }) }
            } catch (e: SignInNeeded) {
                main.post { stopConversation("Sign in first"); openSignIn() }
            } catch (e: Exception) {
                main.post { stopConversation("Error: ${e.message}") }
            }
        }
    }

    private fun speak(reply: String) {
        append("Jarvis", reply)
        val chunks = splitForTts(cleanForSpeech(reply), TextToSpeech.getMaxSpeechInputLength() - 100)
        if (chunks.isEmpty()) return listen()
        muteBeeps(false) // TTS plays on the music stream
        setStatus("Speaking…  (tap Stop to end)")
        chunks.forEachIndexed { i, chunk ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts.speak(chunk, mode, null, if (i == chunks.lastIndex) LAST_UTTERANCE else "part$i")
        }
    }

    // ---- UI helpers ----

    private fun setStatus(text: String) { status.text = text }

    private fun append(who: String, text: String) {
        transcript.append("$who: $text\n\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply { text = label; setOnClickListener { onClick() } }

    private fun weighted() = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)

    private fun openSignIn() {
        if (baseUrl.isEmpty()) return openSettings()
        startActivity(Intent(this, LoginActivity::class.java).putExtra("url", baseUrl))
    }

    private fun openSettings() {
        val url = EditText(this).apply { hint = "Server URL, e.g. https://example.com"; setText(baseUrl); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        val key = EditText(this).apply {
            hint = "Hermes API key"
            setText(apiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
            addView(url)
            addView(key)
        }
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("url", url.text.toString()).putString("key", key.text.toString()).apply()
                if (baseUrl.isNotEmpty() && !baseUrl.startsWith("https://")) setStatus("Use an https:// address")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
