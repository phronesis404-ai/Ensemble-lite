/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Secondary online TTS provider backed by Éist (`POST https://speech.eist.app/v1/audio/speech`).
 *
 * Uses model `"eist-1"`, user-supplied Bearer API keys (never hardcoded), streaming disk writes
 * with bounded size, strict rate-limit / `Retry-After` / `daily_limit_reached` handling, and
 * full support for Éist's voices, formats (`mp3`, `opus`, `wav`, `pcm`), and usage endpoint.
 */
class EistTtsProvider(
    private val settingsProvider: () -> EistTtsSettings,
    private val client: OkHttpClient = defaultHttpClient(),
) : RemoteTtsProvider {
    override val provider: TtsProvider = TtsProvider.EIST_TTS

    override val isConfigured: Boolean
        get() = settingsProvider().normalized().isConfigured

    override val outputExtension: String
        get() = settingsProvider().normalized().format.fileExtension

    override fun outputExtensionFor(request: TtsSynthesisRequest): String =
        (request.eistSettingsOverride ?: settingsProvider()).normalized().format.fileExtension

    private val requestMutex = Mutex()
    private val activeCall = AtomicReference<Call?>(null)
    private val cooldownUntilMs = AtomicLong(0L)
    private val dailyResetAtMs = AtomicLong(0L)

    @Volatile
    private var cachedVoices: List<EistTtsVoice> = emptyList()

    @Volatile
    private var cachedVoicesAtMs: Long = 0L

    override fun cacheKeyFor(request: TtsSynthesisRequest): String {
        val settings = (request.eistSettingsOverride ?: settingsProvider()).normalized()
        val normalized = request.text.trim().replace(Regex("\\s+"), " ")
        return sha256Hex("eist|${settings.model}|${settings.voice}|${settings.format.apiValue}|$normalized")
    }

    override suspend fun synthesizeToFile(
        request: TtsSynthesisRequest,
        targetFile: File,
    ): Result<TtsAudioFile> {
        val settings = (request.eistSettingsOverride ?: settingsProvider()).normalized()
        if (settings.apiKey.isBlank()) {
            return Result.failure(
                TtsProviderException(
                    message = "Add your free Éist API key from eist.app/text-to-speech first.",
                    provider = provider,
                    errorCode = "invalid_api_key",
                    userActionRequired = true,
                ),
            )
        }
        val cleanText = request.text.trim()
        if (cleanText.isEmpty()) {
            return Result.failure(TtsProviderException("Nothing to speak.", provider))
        }
        if (cleanText.length > EistTtsSettings.MAX_INPUT_CHARS) {
            return Result.failure(
                TtsProviderException(
                    message = "Text exceeds Éist's ${EistTtsSettings.MAX_INPUT_CHARS}-character limit.",
                    provider = provider,
                    errorCode = "input_too_long",
                ),
            )
        }

        val now = System.currentTimeMillis()
        val resetMs = dailyResetAtMs.get()
        if (resetMs > now) {
            val mins = ((resetMs - now) / 60_000L).coerceAtLeast(1L)
            return Result.failure(
                TtsProviderException(
                    message = "Éist daily allowance reached. Resets in about $mins min.",
                    provider = provider,
                    httpCode = 429,
                    errorCode = "daily_limit_reached",
                    resetsAtMs = resetMs,
                ),
            )
        }
        val waitMs = cooldownUntilMs.get() - now
        if (waitMs > 0L) {
            val secs = ((waitMs + 999L) / 1000L).coerceAtLeast(1L)
            return Result.failure(
                TtsProviderException(
                    message = "Éist requested a pause — retry in ${secs}s.",
                    provider = provider,
                    httpCode = 429,
                    errorCode = "rate_limited",
                    retryAfterSeconds = secs,
                ),
            )
        }

        return requestMutex.withLock {
            try {
                val responseContentType = withTimeout(TOTAL_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        val payload = buildSpeechRequestJson(settings, cleanText)
                        val req = Request.Builder()
                            .url(EistTtsSettings.ENDPOINT)
                            .header("Authorization", "Bearer ${settings.apiKey}")
                            // Permissive Accept avoids CDN/proxy rejections while response_format selects the codec.
                            .header("Accept", "audio/*, */*;q=0.1")
                            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                            .build()
                        val call = client.newCall(req)
                        activeCall.set(call)
                        try {
                            call.execute().use { resp ->
                                val contentType = resp.header("Content-Type")?.trim().orEmpty()
                                if (!resp.isSuccessful) {
                                    val body = resp.body?.string().orEmpty()
                                    val parsedErr = parseErrorResponse(
                                        httpCode = resp.code,
                                        retryAfterHeader = resp.header("Retry-After"),
                                        requestId = resp.header("x-request-id"),
                                        rawBody = body,
                                    )
                                    recordCooldowns(parsedErr)
                                    throw parsedErr
                                }
                                val body = resp.body
                                    ?: throw TtsProviderException("Éist returned an empty response.", provider, httpCode = resp.code)
                                if (isNonAudioContentType(contentType)) {
                                    val snippet = readBoundedUtf8(body.byteStream(), 8192)
                                    val media = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
                                    val parsedErr = parseErrorResponse(
                                        httpCode = resp.code,
                                        retryAfterHeader = resp.header("Retry-After"),
                                        requestId = resp.header("x-request-id"),
                                        rawBody = snippet,
                                    )
                                    val parsedMsg = parsedErr.message.orEmpty()
                                    val err = if (parsedErr.errorCode != null ||
                                        (parsedMsg.isNotBlank() && !parsedMsg.startsWith("Éist request failed (HTTP"))
                                    ) {
                                        parsedErr
                                    } else {
                                        TtsProviderException(
                                            message = "Éist returned $media instead of ${settings.format.apiValue} audio.",
                                            provider = provider,
                                            httpCode = resp.code,
                                            errorCode = "unexpected_content_type",
                                        )
                                    }
                                    recordCooldowns(err)
                                    throw err
                                }
                                val stream = body.byteStream()
                                val header = ByteArray(12)
                                var headerLen = 0
                                var total = 0L
                                BufferedOutputStream(FileOutputStream(targetFile), 8192).use { out ->
                                    val buf = ByteArray(8192)
                                    while (true) {
                                        val read = stream.read(buf)
                                        if (read == -1) break
                                        total += read
                                        if (total > TtsAudioCache.DEFAULT_MAX_FILE_BYTES) {
                                            throw TtsProviderException(
                                                "Éist audio exceeded 2 MB safety limit.",
                                                provider = provider,
                                            )
                                        }
                                        if (headerLen < header.size) {
                                            val copy = minOf(read, header.size - headerLen)
                                            System.arraycopy(buf, 0, header, headerLen, copy)
                                            headerLen += copy
                                        }
                                        out.write(buf, 0, read)
                                    }
                                    out.flush()
                                    if (total <= 0L) {
                                        throw TtsProviderException("Éist returned empty audio.", provider)
                                    }
                                }
                                if (!hasValidMagicBytes(settings.format, header, headerLen)) {
                                    throw TtsProviderException(
                                        message = "Éist returned invalid ${settings.format.apiValue} audio (${total}B, ${contentType.ifBlank { "unknown type" }}).",
                                        provider = provider,
                                        httpCode = resp.code,
                                        errorCode = "invalid_audio_header",
                                    )
                                }
                                if (settings.format == EistAudioFormat.WAV) {
                                    patchStreamedWavHeader(targetFile)
                                }
                                contentType.ifBlank { null }
                            }
                        } finally {
                            activeCall.compareAndSet(call, null)
                        }
                    }
                }
                Result.success(
                    TtsAudioFile(
                        file = targetFile,
                        format = settings.format.fileExtension,
                        provider = provider,
                        fromCache = false,
                        contentType = responseContentType,
                    ),
                )
            } catch (ce: CancellationException) {
                targetFile.delete()
                cancelActive()
                throw ce
            } catch (e: TtsProviderException) {
                targetFile.delete()
                Result.failure(e)
            } catch (t: Throwable) {
                targetFile.delete()
                Result.failure(
                    TtsProviderException(
                        message = t.message?.take(160) ?: "Éist request failed.",
                        provider = provider,
                        cause = t,
                    ),
                )
            }
        }
    }

    /** Fetches live voices from `GET https://speech.eist.app/v1/voices` (no API key required). */
    suspend fun fetchVoices(forceRefresh: Boolean = false): Result<List<EistTtsVoice>> {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedVoices.isNotEmpty() && now - cachedVoicesAtMs < VOICE_LIST_TTL_MS) {
            return Result.success(cachedVoices)
        }
        return withContext(Dispatchers.IO) {
            val req = Request.Builder().url(EistTtsSettings.VOICES_ENDPOINT).get().build()
            val call = client.newCall(req)
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(
                            TtsProviderException(
                                message = "Could not load Éist voices (HTTP ${resp.code}).",
                                provider = provider,
                                httpCode = resp.code,
                            ),
                        )
                    }
                    val parsed = parseVoicesJson(resp.body?.string().orEmpty())
                    if (parsed.isEmpty()) {
                        return@withContext Result.failure(
                            TtsProviderException("Éist returned an empty voice list.", provider),
                        )
                    }
                    cachedVoices = parsed
                    cachedVoicesAtMs = System.currentTimeMillis()
                    Result.success(parsed)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(
                    TtsProviderException(
                        message = t.message?.take(140) ?: "Failed to reach Éist voices endpoint.",
                        provider = provider,
                        cause = t,
                    ),
                )
            }
        }
    }

    /** Reads the user's current daily allowance via `GET https://speech.eist.app/v1/usage`. */
    suspend fun fetchUsage(): Result<EistUsageInfo> {
        val key = settingsProvider().normalized().apiKey
        if (key.isBlank()) {
            return Result.failure(
                TtsProviderException(
                    message = "Enter your Éist API key to check today's allowance.",
                    provider = provider,
                    errorCode = "invalid_api_key",
                    userActionRequired = true,
                ),
            )
        }
        return withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url(EistTtsSettings.USAGE_ENDPOINT)
                .header("Authorization", "Bearer $key")
                .get()
                .build()
            try {
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(
                            parseErrorResponse(
                                httpCode = resp.code,
                                retryAfterHeader = resp.header("Retry-After"),
                                requestId = resp.header("x-request-id"),
                                rawBody = raw,
                            ),
                        )
                    }
                    Result.success(parseUsageJson(raw))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(
                    TtsProviderException(
                        message = t.message?.take(140) ?: "Could not load Éist usage.",
                        provider = provider,
                        cause = t,
                    ),
                )
            }
        }
    }

    fun availableVoices(): List<EistTtsVoice> = cachedVoices.ifEmpty { FALLBACK_VOICES }

    override fun cancelActive() {
        activeCall.getAndSet(null)?.cancel()
    }

    private fun recordCooldowns(error: TtsProviderException) {
        val now = System.currentTimeMillis()
        if (error.errorCode == "daily_limit_reached") {
            val resetMs = error.resetsAtMs ?: error.retryAfterSeconds?.let { now + it * 1000L } ?: (now + 60_000L)
            dailyResetAtMs.set(resetMs)
        } else if (error.retryAfterSeconds != null && error.retryAfterSeconds > 0L) {
            cooldownUntilMs.set(now + error.retryAfterSeconds * 1000L)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val TOTAL_TIMEOUT_MS = 35_000L
        private const val VOICE_LIST_TTL_MS = 24L * 60L * 60L * 1000L

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        private fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Int): String {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(1024)
            var remaining = maxBytes
            while (remaining > 0) {
                val read = stream.read(buf, 0, minOf(buf.size, remaining))
                if (read <= 0) break
                out.write(buf, 0, read)
                remaining -= read
            }
            return out.toString(Charsets.UTF_8.name())
        }

        internal fun isNonAudioContentType(contentType: String?): Boolean {
            if (contentType.isNullOrBlank()) return false
            val media = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
            return media.startsWith("text/") || media == "application/json" || media.endsWith("+json")
        }

        internal fun hasValidMagicBytes(
            format: EistAudioFormat,
            header: ByteArray,
            length: Int = header.size,
        ): Boolean {
            val len = minOf(length, header.size)
            fun asciiAt(offset: Int, expected: String): Boolean {
                if (offset + expected.length > len) return false
                for (i in expected.indices) {
                    if (header[offset + i].toInt() != expected[i].code) return false
                }
                return true
            }
            return when (format) {
                EistAudioFormat.PCM -> true
                EistAudioFormat.WAV -> asciiAt(0, "RIFF") && asciiAt(8, "WAVE")
                EistAudioFormat.OPUS -> asciiAt(0, "OggS")
                EistAudioFormat.MP3 -> asciiAt(0, "ID3") || (
                    len >= 2 &&
                        (header[0].toInt() and 0xFF) == 0xFF &&
                        (header[1].toInt() and 0xE0) == 0xE0
                    )
            }
        }

        /**
         * Streamed TTS WAV responses often leave RIFF and `data` chunk sizes as `0` or `0xFFFFFFFF`,
         * which makes Android's `MediaPlayer` fail to prepare. Patch both sizes to match [file].
         */
        internal fun patchStreamedWavHeader(file: File): Boolean {
            val fileLen = file.length()
            if (fileLen < 44L) return false
            var patched = false
            RandomAccessFile(file, "rw").use { raf ->
                val riff = ByteArray(12)
                if (raf.read(riff) < 12 || !hasValidMagicBytes(EistAudioFormat.WAV, riff, 12)) return false
                val expectedRiff = fileLen - 8L
                val riffSize = readLeUInt32(riff, 4)
                if (riffSize == 0L || riffSize == 0xFFFFFFFFL || riffSize > expectedRiff) {
                    raf.seek(4L)
                    writeLeUInt32(raf, expectedRiff)
                    patched = true
                }
                var pos = 12L
                val chunkHdr = ByteArray(8)
                while (pos + 8L <= fileLen) {
                    raf.seek(pos)
                    if (raf.read(chunkHdr) < 8) break
                    val isData = chunkHdr[0] == 'd'.code.toByte() &&
                        chunkHdr[1] == 'a'.code.toByte() &&
                        chunkHdr[2] == 't'.code.toByte() &&
                        chunkHdr[3] == 'a'.code.toByte()
                    val chunkSize = readLeUInt32(chunkHdr, 4)
                    if (isData) {
                        val expectedData = fileLen - (pos + 8L)
                        if (chunkSize == 0L || chunkSize == 0xFFFFFFFFL || chunkSize > expectedData) {
                            raf.seek(pos + 4L)
                            writeLeUInt32(raf, expectedData)
                            patched = true
                        }
                        break
                    }
                    if (chunkSize == 0xFFFFFFFFL) break
                    pos += 8L + chunkSize + (chunkSize and 1L)
                }
            }
            return patched
        }

        private fun readLeUInt32(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xFFL) or
                ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
                ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

        private fun writeLeUInt32(raf: RandomAccessFile, value: Long) {
            raf.write((value and 0xFFL).toInt())
            raf.write(((value ushr 8) and 0xFFL).toInt())
            raf.write(((value ushr 16) and 0xFFL).toInt())
            raf.write(((value ushr 24) and 0xFFL).toInt())
        }

        /**
         * Builds the documented Éist JSON body. `speed` is deliberately omitted because
         * Éist returns HTTP 400 for any speed value other than `1`.
         */
        internal fun buildSpeechRequestJson(settings: EistTtsSettings, text: String): String =
            JSONObject()
                .put("model", EistTtsSettings.MODEL_ID)
                .put("input", text)
                .put("voice", settings.voice)
                .put("response_format", settings.format.apiValue)
                .toString()

        internal fun parseErrorResponse(
            httpCode: Int,
            retryAfterHeader: String?,
            requestId: String?,
            rawBody: String,
        ): TtsProviderException {
            val retryAfter = retryAfterHeader?.trim()?.toLongOrNull()?.takeIf { it >= 0L }
            var code: String? = null
            var apiMessage: String? = null
            var resetsAtMs: Long? = null
            try {
                val errObj = JSONObject(rawBody).optJSONObject("error")
                if (errObj != null) {
                    code = errObj.optString("code").takeIf(String::isNotBlank)
                    apiMessage = errObj.optString("message").takeIf(String::isNotBlank)
                    val eistObj = errObj.optJSONObject("eist")
                    if (eistObj != null && eistObj.has("resets_at_ms")) {
                        resetsAtMs = eistObj.optLong("resets_at_ms").takeIf { it > 0L }
                    }
                }
            } catch (_: Throwable) {
            }
            val friendly = when (code) {
                "invalid_api_key" -> "Invalid Éist API key. Check your key from eist.app."
                "daily_limit_reached" -> "Éist daily allowance reached for today."
                "rate_limited", "too_many_at_once" -> "Éist rate limit hit — waiting before retrying."
                "busy", "voices_offline" -> "Éist voices are temporarily busy. Try again shortly."
                "unsupported_voice" -> "Selected Éist voice is no longer available."
                "unsupported_format" -> "Selected audio format was rejected by Éist."
                "input_too_long" -> "Speech text is too long for Éist."
                "server_error" -> if (!requestId.isNullOrBlank()) {
                    "Éist server error (ref $requestId)."
                } else {
                    "Éist server error."
                }
                else -> apiMessage?.take(160) ?: "Éist request failed (HTTP $httpCode)."
            }
            return TtsProviderException(
                message = friendly,
                provider = TtsProvider.EIST_TTS,
                httpCode = httpCode,
                errorCode = code,
                retryAfterSeconds = retryAfter,
                resetsAtMs = resetsAtMs,
                userActionRequired = code == "invalid_api_key" || httpCode == 401,
            )
        }

        internal fun parseVoicesJson(raw: String): List<EistTtsVoice> {
            if (raw.isBlank()) return emptyList()
            val data: JSONArray = JSONObject(raw).optJSONArray("data") ?: return emptyList()
            val out = ArrayList<EistTtsVoice>(data.length())
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                if (id.isBlank()) continue
                out += EistTtsVoice(
                    id = id,
                    name = obj.optString("name").trim().ifBlank { id },
                    language = obj.optString("language").trim().ifBlank { "en" },
                    accent = obj.optString("accent").trim(),
                    gender = obj.optString("gender").trim(),
                )
            }
            return out.sortedWith(compareBy<EistTtsVoice>({ it.language }, { !it.isMale }, { it.accent }, { it.name }))
        }

        internal fun parseUsageJson(raw: String): EistUsageInfo {
            val obj = JSONObject(raw)
            return EistUsageInfo(
                usedSeconds = obj.optDouble("used_seconds", 0.0),
                leftSeconds = obj.optDouble("left_seconds", 0.0),
                limitSeconds = obj.optDouble("limit_seconds", 0.0),
                extraReadySeconds = obj.optDouble("extra_ready_seconds", 0.0),
                resetsAt = obj.optString("resets_at").orEmpty(),
                resetsAtMs = if (obj.has("resets_at_ms")) obj.optLong("resets_at_ms").takeIf { it > 0L } else null,
            )
        }

        /** Verified snapshot from `GET https://speech.eist.app/v1/voices` for offline initial display. */
        val FALLBACK_VOICES: List<EistTtsVoice> = listOf(
            EistTtsVoice("am_michael", "Michael", "en", "American", "male"),
            EistTtsVoice("am_adam", "Adam", "en", "American", "male"),
            EistTtsVoice("am_echo", "Echo", "en", "American", "male"),
            EistTtsVoice("am_eric", "Eric", "en", "American", "male"),
            EistTtsVoice("am_liam", "Liam", "en", "American", "male"),
            EistTtsVoice("am_onyx", "Onyx", "en", "American", "male"),
            EistTtsVoice("bm_daniel", "Daniel", "en", "British", "male"),
            EistTtsVoice("bm_george", "George", "en", "British", "male"),
            EistTtsVoice("bm_fable", "Fable", "en", "British", "male"),
            EistTtsVoice("bm_lewis", "Lewis", "en", "British", "male"),
            EistTtsVoice("af_heart", "Heart", "en", "American", "female"),
            EistTtsVoice("af_bella", "Bella", "en", "American", "female"),
            EistTtsVoice("af_nova", "Nova", "en", "American", "female"),
            EistTtsVoice("af_sarah", "Sarah", "en", "American", "female"),
            EistTtsVoice("bf_emma", "Emma", "en", "British", "female"),
            EistTtsVoice("em_alex", "Alex", "es", "Spanish", "male"),
            EistTtsVoice("ef_dora", "Dora", "es", "Spanish", "female"),
            EistTtsVoice("ff_siwis", "Siwis", "fr", "French", "female"),
            EistTtsVoice("im_nicola", "Nicola", "it", "Italian", "male"),
            EistTtsVoice("pm_alex", "Alex", "pt", "Brazilian", "male"),
            EistTtsVoice("hm_omega", "Omega", "hi", "Hindi", "male"),
            EistTtsVoice("zm_yunxi", "Yunxi", "zh", "Mandarin", "male"),
        )
    }
}
