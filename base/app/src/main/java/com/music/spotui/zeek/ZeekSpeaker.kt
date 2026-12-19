/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.zeek

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import java.util.UUID

/**
 * Local-only speech for Zeek. It selects an installed offline system voice and never calls a
 * network TTS service. Enhanced local voices remain optional device TTS data; the OS can install
 * them through [installVoiceDataIntent].
 */
class ZeekSpeaker(context: Context) : AutoCloseable {
    data class LocalVoice(val name: String, val localeLabel: String, val quality: Int)

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    @Volatile private var engine: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var requestedVoice = prefs.getString(KEY_VOICE, "").orEmpty()

    init {
        engine = TextToSpeech(appContext) { status ->
            val tts = engine ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            tts.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            tts.setSpeechRate(prefs.getFloat(KEY_RATE, DEFAULT_RATE).coerceIn(MIN_RATE, MAX_RATE))
            tts.setPitch(prefs.getFloat(KEY_PITCH, DEFAULT_PITCH).coerceIn(MIN_PITCH, MAX_PITCH))
            ready = true
            selectVoice(requestedVoice)
        }
    }

    val enabled: Boolean get() = prefs.getBoolean(KEY_ENABLED, false)
    val selectedVoiceName: String get() = requestedVoice
    val rate: Float get() = prefs.getFloat(KEY_RATE, DEFAULT_RATE).coerceIn(MIN_RATE, MAX_RATE)

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        if (!value) stop()
    }

    /** Commentary is opt-in and uses QUEUE_FLUSH so it cannot pile up over music. */
    @Synchronized
    fun speak(text: String): Boolean {
        val tts = engine ?: return false
        if (!enabled || !ready || text.isBlank()) return false
        val localVoice = tts.voice?.takeUnless { it.isNetworkConnectionRequired }
        if (localVoice == null && !selectVoice(requestedVoice)) return false
        if (tts.voice?.isNetworkConnectionRequired != false) return false
        return tts.speak(text.take(MAX_UTTERANCE_CHARS), TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString()) == TextToSpeech.SUCCESS
    }

    fun stop() { engine?.stop() }

    @Synchronized
    fun localVoices(): List<LocalVoice> = engine?.voices.orEmpty()
        .filterNot { it.isNetworkConnectionRequired }
        .map { LocalVoice(it.name, it.locale.getDisplayName(it.locale), it.quality) }
        .distinctBy { it.name }
        .sortedWith(compareByDescending<LocalVoice> { it.quality }.thenBy { it.localeLabel }.thenBy { it.name })

    @Synchronized
    fun selectVoice(name: String): Boolean {
        val tts = engine ?: return false
        if (!ready) { requestedVoice = name; return false }
        val voices = tts.voices.orEmpty().filterNot { it.isNetworkConnectionRequired }
        val desiredLocale = Locale.getDefault()
        val chosen = voices.firstOrNull { it.name == name }
            ?: voices.filter { it.locale.language == desiredLocale.language }.maxByOrNull { it.quality }
            ?: voices.firstOrNull { it.locale.language == Locale.US.language }
            ?: voices.firstOrNull()
            ?: return false
        if (tts.setVoice(chosen) != TextToSpeech.SUCCESS) return false
        requestedVoice = chosen.name
        prefs.edit().putString(KEY_VOICE, chosen.name).apply()
        return true
    }

    fun setRate(value: Float) {
        val clamped = value.coerceIn(MIN_RATE, MAX_RATE)
        prefs.edit().putFloat(KEY_RATE, clamped).apply()
        if (ready) engine?.setSpeechRate(clamped)
    }

    fun setPitch(value: Float) {
        val clamped = value.coerceIn(MIN_PITCH, MAX_PITCH)
        prefs.edit().putFloat(KEY_PITCH, clamped).apply()
        if (ready) engine?.setPitch(clamped)
    }

    /** Lets the user install optional voices from their device's speech engine, not from a paid API. */
    fun installVoiceDataIntent(): Intent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)

    @Synchronized
    override fun close() {
        ready = false
        engine?.stop()
        engine?.shutdown()
        engine = null
    }

    private companion object {
        const val PREFS = "zeek_voice"
        const val KEY_ENABLED = "enabled"
        const val KEY_VOICE = "local_voice"
        const val KEY_RATE = "speech_rate"
        const val KEY_PITCH = "speech_pitch"
        const val DEFAULT_RATE = 1.0f
        const val DEFAULT_PITCH = 1.0f
        const val MIN_RATE = 0.75f
        const val MAX_RATE = 1.25f
        const val MIN_PITCH = 0.85f
        const val MAX_PITCH = 1.15f
        const val MAX_UTTERANCE_CHARS = 220
    }
}
