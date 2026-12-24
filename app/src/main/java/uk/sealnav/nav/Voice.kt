package uk.sealnav.nav

import android.content.Context
import android.media.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Speaks over music the way navigation should: music dips, the prompt plays, music returns. */
class Voice(c: Context) {
    private val audio = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    private val focus =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .build()
    private var ready = false
    private val waiting = ArrayList<String>()
    private var id = 0
    @Volatile private var last = 0
    private val tts: TextToSpeech = TextToSpeech(c.applicationContext) { ok(it) }

    private fun ok(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        tts.language = Locale.UK
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(u: String) {}

                override fun onDone(u: String) = end(u)

                @Deprecated("Deprecated in Java") override fun onError(u: String) = end(u)

                override fun onStop(u: String, interrupted: Boolean) = end(u)

                private fun end(u: String) {
                    if (u == last.toString()) audio.abandonAudioFocusRequest(focus)
                }
            }
        )
        ready = true
        waiting.forEach { speak(it, false) }
        waiting.clear()
    }

    fun say(text: String, urgent: Boolean) {
        if (!ready) {
            if (waiting.size < 2) waiting.add(text)
        } else speak(text, urgent)
    }

    private fun speak(text: String, urgent: Boolean) {
        audio.requestAudioFocus(focus)
        last = ++id
        if (urgent)
            runCatching {
                val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 85)
                tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 250)
                android.os
                    .Handler(android.os.Looper.getMainLooper())
                    .postDelayed({ tone.release() }, 500)
            }
        tts.speak(text.replace(" / ", ", "), TextToSpeech.QUEUE_ADD, null, last.toString())
    }

    fun hush() {
        if (ready) tts.stop()
        audio.abandonAudioFocusRequest(focus)
    }
}
