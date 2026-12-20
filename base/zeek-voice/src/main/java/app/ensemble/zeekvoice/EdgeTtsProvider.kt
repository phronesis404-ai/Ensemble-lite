/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Primary online TTS provider implementing Microsoft Edge's Read-Aloud WebSocket protocol
 * (`rany2/edge-tts` compatible), streaming MP3 bytes straight to disk with low memory usage.
 */
class EdgeTtsProvider(
    private val settingsProvider: () -> EdgeTtsSettings,
    private val client: OkHttpClient = defaultHttpClient(),
) : RemoteTtsProvider {
    override val provider: TtsProvider = TtsProvider.EDGE_TTS
    override val isConfigured: Boolean = true
    override val outputExtension: String = "mp3"

    private val activeSocket = AtomicReference<WebSocket?>(null)
    private val activeVoiceCall = AtomicReference<okhttp3.Call?>(null)

    @Volatile
    private var cachedVoices: List<EdgeTtsVoice> = emptyList()

    @Volatile
    private var cachedVoicesAtMs: Long = 0L

    override fun cacheKeyFor(request: TtsSynthesisRequest): String {
        val settings = (request.edgeSettingsOverride ?: settingsProvider()).normalized()
        val ratePct = effectiveRatePercent(settings, request.rateMultiplier)
        val pitchHz = effectivePitchHz(settings, request.pitchMultiplier)
        val normalized = request.text.trim().replace(Regex("\\s+"), " ")
        return sha256Hex("edge|${settings.voice}|$ratePct|$pitchHz|$OUTPUT_FORMAT|$normalized")
    }

    override suspend fun synthesizeToFile(
        request: TtsSynthesisRequest,
        targetFile: File,
    ): Result<TtsAudioFile> {
        val cleanText = removeIncompatibleCharacters(request.text).trim()
        if (cleanText.isEmpty()) {
            return Result.failure(TtsProviderException("Nothing to speak.", provider))
        }
        val settings = (request.edgeSettingsOverride ?: settingsProvider()).normalized()
        val rateStr = EdgeTtsSettings.formatRatePercent(effectiveRatePercent(settings, request.rateMultiplier))
        val pitchStr = EdgeTtsSettings.formatPitchHz(effectivePitchHz(settings, request.pitchMultiplier))
        val chunks = splitTextForSsml(cleanText, MAX_CHUNK_BYTES)
        val partFile = File(targetFile.absoluteFile.parentFile, ".${targetFile.name}.part")

        return try {
            withTimeout(TOTAL_TIMEOUT_MS) {
                var retriedClockSkew = false
                withContext(Dispatchers.IO) {
                    BufferedOutputStream(FileOutputStream(targetFile), 8192).use { out ->
                        var totalBytes = 0L
                        for (chunk in chunks) {
                            var transientRetries = 0
                            while (true) {
                                partFile.delete()
                                try {
                                    val chunkBytes = BufferedOutputStream(FileOutputStream(partFile), 8192).use { chunkOut ->
                                        val written = streamChunk(
                                            text = chunk,
                                            voiceShortName = settings.voice,
                                            rate = rateStr,
                                            pitch = pitchStr,
                                            volume = "+0%",
                                            output = chunkOut,
                                            alreadyWrittenBytes = totalBytes,
                                        )
                                        chunkOut.flush()
                                        written
                                    }
                                    if (chunkBytes > 0L) {
                                        FileInputStream(partFile).use { input ->
                                            val buf = ByteArray(8192)
                                            while (true) {
                                                val read = input.read(buf)
                                                if (read <= 0) break
                                                out.write(buf, 0, read)
                                            }
                                        }
                                        totalBytes += chunkBytes
                                    }
                                    break
                                } catch (e: TtsProviderException) {
                                    partFile.delete()
                                    if (!retriedClockSkew && e.httpCode == 403 && e.errorCode == "clock_skew_adjusted") {
                                        retriedClockSkew = true
                                        continue
                                    }
                                    if (isRetryableError(e) && transientRetries < MAX_TRANSIENT_RETRIES) {
                                        delay(RETRY_BASE_DELAY_MS * (1L shl transientRetries))
                                        transientRetries++
                                        continue
                                    }
                                    throw e
                                }
                            }
                        }
                        out.flush()
                        if (totalBytes <= 0L) {
                            throw TtsProviderException("Microsoft Edge TTS returned empty audio.", provider)
                        }
                    }
                }
            }
            Result.success(
                TtsAudioFile(
                    file = targetFile,
                    format = outputExtension,
                    provider = provider,
                    fromCache = false,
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
                    message = formatFailureMessage(t),
                    provider = provider,
                    cause = t,
                ),
            )
        } finally {
            partFile.delete()
        }
    }

    /**
     * Fetches the live Microsoft Edge neural voice catalog with a 24 h memory cache,
     * one automatic clock-skew retry on HTTP 403, and one retry on transient network reset.
     */
    suspend fun fetchVoices(forceRefresh: Boolean = false): Result<List<EdgeTtsVoice>> {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedVoices.isNotEmpty() && now - cachedVoicesAtMs < VOICE_LIST_TTL_MS) {
            return Result.success(cachedVoices)
        }
        return withContext(Dispatchers.IO) {
            var clockSkewRetried = false
            var transientRetries = 0
            var attempt = 0
            while (attempt < 4) {
                attempt++
                val gec = EdgeTtsDrm.generateSecMsGecV2()
                val url = "${EdgeTtsDrm.VOICE_LIST_BASE_URL}" +
                    "?trustedclienttoken=${EdgeTtsDrm.TRUSTED_CLIENT_TOKEN}" +
                    "&Sec-MS-GEC=$gec&Sec-MS-GEC-Version=${EdgeTtsDrm.SEC_MS_GEC_VERSION}"
                val reqBuilder = Request.Builder().url(url).get()
                EdgeTtsDrm.voiceListHeaders().forEach { (k, v) -> reqBuilder.header(k, v) }
                val call = client.newCall(reqBuilder.build())
                activeVoiceCall.set(call)
                try {
                    call.execute().use { resp ->
                        if (resp.code == 403 && !clockSkewRetried &&
                            EdgeTtsDrm.adjustClockSkewFromDateHeader(resp.header("Date"))
                        ) {
                            clockSkewRetried = true
                            return@use
                        }
                        if (!resp.isSuccessful) {
                            return@withContext Result.failure(
                                TtsProviderException(
                                    message = "Could not load Edge voices (HTTP ${resp.code}).",
                                    provider = provider,
                                    httpCode = resp.code,
                                ),
                            )
                        }
                        val body = resp.body?.string().orEmpty()
                        val parsed = parseVoiceListJson(body)
                        if (parsed.isEmpty()) {
                            return@withContext Result.failure(
                                TtsProviderException("Edge returned an empty voice list.", provider),
                            )
                        }
                        cachedVoices = parsed
                        cachedVoicesAtMs = System.currentTimeMillis()
                        return@withContext Result.success(parsed)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    if (t is IOException && transientRetries < 1) {
                        transientRetries++
                        delay(400L)
                        continue
                    }
                    return@withContext Result.failure(
                        TtsProviderException(
                            message = t.message?.take(140) ?: "Failed to load Edge voice list.",
                            provider = provider,
                            cause = t,
                        ),
                    )
                } finally {
                    activeVoiceCall.compareAndSet(call, null)
                }
            }
            Result.failure(TtsProviderException("Edge voice list request was rejected (HTTP 403).", provider, httpCode = 403))
        }
    }

    /** Returns the last fetched live Edge voices, or the curated starter set before first refresh. */
    fun availableVoices(): List<EdgeTtsVoice> = cachedVoices.ifEmpty { FALLBACK_VOICES }

    override fun cancelActive() {
        // Only cancel active synthesis sockets so previewing a voice never aborts voice-list fetches.
        activeSocket.getAndSet(null)?.cancel()
    }

    private suspend fun streamChunk(
        text: String,
        voiceShortName: String,
        rate: String,
        pitch: String,
        volume: String,
        output: BufferedOutputStream,
        alreadyWrittenBytes: Long,
    ): Long = suspendCancellableCoroutine { cont ->
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val gec = EdgeTtsDrm.generateSecMsGecV2()
        val wssUrl = "${EdgeTtsDrm.WSS_BASE_URL}" +
            "?TrustedClientToken=${EdgeTtsDrm.TRUSTED_CLIENT_TOKEN}" +
            "&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=$gec" +
            "&Sec-MS-GEC-Version=${EdgeTtsDrm.SEC_MS_GEC_VERSION}"

        val reqBuilder = Request.Builder().url(wssUrl)
        EdgeTtsDrm.wssHeaders().forEach { (k, v) -> reqBuilder.header(k, v) }

        val finished = AtomicBoolean(false)
        val turnEnded = AtomicBoolean(false)
        val written = AtomicLong(0L)

        fun fail(webSocket: WebSocket?, err: Throwable) {
            if (finished.compareAndSet(false, true)) {
                if (webSocket != null) activeSocket.compareAndSet(webSocket, null) else activeSocket.set(null)
                if (cont.isActive) cont.resumeWithException(err)
            }
        }

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val timestamp = formatEdgeTimestamp()
                val speechConfig = buildSpeechConfigMessage(timestamp)
                val ssml = buildSsml(
                    voiceFullName = formatVoiceFullName(voiceShortName),
                    rate = rate,
                    pitch = pitch,
                    volume = volume,
                    escapedText = escapeXml(text),
                )
                val ssmlMsg = buildSsmlMessage(requestId = requestId, timestamp = timestamp, ssml = ssml)
                if (!webSocket.send(speechConfig) || !webSocket.send(ssmlMsg)) {
                    fail(webSocket, TtsProviderException("Failed to send synthesis request to Edge TTS.", provider))
                    webSocket.cancel()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end")) {
                    turnEnded.set(true)
                    if (finished.compareAndSet(false, true)) {
                        activeSocket.compareAndSet(webSocket, null)
                        webSocket.close(1000, "done")
                        if (cont.isActive) cont.resume(written.get())
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val frame = parseBinaryAudioFrame(bytes.toByteArray()) ?: return
                val totalNow = alreadyWrittenBytes + written.get() + frame.size
                if (totalNow > TtsAudioCache.DEFAULT_MAX_FILE_BYTES) {
                    webSocket.cancel()
                    fail(
                        webSocket,
                        TtsProviderException(
                            "Microsoft Edge TTS audio exceeded 2 MB limit.",
                            provider = provider,
                        ),
                    )
                    return
                }
                try {
                    output.write(frame)
                    written.addAndGet(frame.size.toLong())
                } catch (io: Throwable) {
                    webSocket.cancel()
                    fail(webSocket, TtsProviderException("Failed to cache Edge TTS audio.", provider, cause = io))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (turnEnded.get() && written.get() > 0L) {
                    if (finished.compareAndSet(false, true)) {
                        activeSocket.compareAndSet(webSocket, null)
                        if (cont.isActive) cont.resume(written.get())
                    }
                } else {
                    fail(
                        webSocket,
                        TtsProviderException(
                            message = reason.ifBlank { "Edge TTS closed stream before completing ($code)." },
                            provider = provider,
                            errorCode = "stream_closed_early",
                        ),
                    )
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                if (code == 403) {
                    val adjusted = EdgeTtsDrm.adjustClockSkewFromDateHeader(response.header("Date"))
                    fail(
                        webSocket,
                        TtsProviderException(
                            message = if (adjusted) "Clock skew adjusted; retrying Edge TTS." else "Edge TTS rejected handshake (HTTP 403).",
                            provider = provider,
                            httpCode = 403,
                            errorCode = if (adjusted) "clock_skew_adjusted" else "forbidden",
                            cause = t,
                        ),
                    )
                } else {
                    val retryAfter = response?.header("Retry-After")?.trim()?.toLongOrNull()
                    val isReset = code == null && (
                        t is SocketException ||
                            t is EOFException ||
                            t is SSLException ||
                            t.message?.contains("Connection reset", ignoreCase = true) == true
                        )
                    val msg = when (code) {
                        429 -> "Microsoft Edge TTS is rate-limiting requests right now."
                        503 -> "Microsoft Edge TTS is temporarily busy."
                        null -> formatFailureMessage(t)
                        else -> "Microsoft Edge TTS error (HTTP $code)."
                    }
                    fail(
                        webSocket,
                        TtsProviderException(
                            message = msg,
                            provider = provider,
                            httpCode = code,
                            errorCode = when {
                                isReset -> "connection_reset"
                                code == 503 -> "busy"
                                else -> null
                            },
                            retryAfterSeconds = retryAfter,
                            cause = t,
                        ),
                    )
                }
            }
        }

        val socket = client.newWebSocket(reqBuilder.build(), listener)
        activeSocket.set(socket)
        cont.invokeOnCancellation {
            finished.set(true)
            activeSocket.compareAndSet(socket, null)
            socket.cancel()
        }
    }

    companion object {
        const val OUTPUT_FORMAT = "audio-24khz-48kbitrate-mono-mp3"
        private const val TOTAL_TIMEOUT_MS = 35_000L
        private const val MAX_CHUNK_BYTES = 3_500
        private const val MAX_TRANSIENT_RETRIES = 2
        private const val RETRY_BASE_DELAY_MS = 600L
        private const val VOICE_LIST_TTL_MS = 24L * 60L * 60L * 1000L

        private val SHORT_NAME_REGEX = Regex("^([a-z]{2,}(?:-[A-Z][a-z]{3})?)-([A-Z]{2,})-(.+)$")

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

        internal fun isRetryableError(e: TtsProviderException): Boolean =
            e.errorCode == "connection_reset" ||
                e.errorCode == "stream_closed_early" ||
                e.errorCode == "busy" ||
                e.httpCode == 503 ||
                (e.httpCode == null && e.cause is IOException)

        internal fun formatFailureMessage(t: Throwable): String {
            val raw = t.message.orEmpty()
            return if (
                t is SocketException ||
                t is EOFException ||
                t is SSLException ||
                raw.contains("Connection reset", ignoreCase = true)
            ) {
                "Edge TTS connection was reset. Try another voice, check your network/VPN, or switch to Éist TTS."
            } else {
                raw.take(160).ifBlank { "Microsoft Edge TTS connection failed." }
            }
        }

        internal fun effectiveRatePercent(settings: EdgeTtsSettings, rateMultiplier: Float): Int =
            (settings.ratePercent + EdgeTtsSettings.ratePercentDelta(rateMultiplier))
                .coerceIn(EdgeTtsSettings.MIN_RATE_PERCENT, EdgeTtsSettings.MAX_RATE_PERCENT)

        internal fun effectivePitchHz(settings: EdgeTtsSettings, pitchMultiplier: Float): Int =
            (settings.pitchHz + EdgeTtsSettings.pitchHzDelta(pitchMultiplier))
                .coerceIn(EdgeTtsSettings.MIN_PITCH_HZ, EdgeTtsSettings.MAX_PITCH_HZ)

        /** Converts short Edge voice IDs (`en-US-AndrewMultilingualNeural`) into SSML full names. */
        internal fun formatVoiceFullName(voice: String): String {
            val trimmed = voice.trim()
            if (trimmed.startsWith("Microsoft Server Speech Text to Speech Voice")) return trimmed
            val match = SHORT_NAME_REGEX.matchEntire(trimmed) ?: return trimmed
            val (lang, region, name) = match.destructured
            val fullName = if ('-' in name) {
                val subRegion = name.substringBefore('-')
                val baseName = name.substringAfter('-')
                "Microsoft Server Speech Text to Speech Voice ($lang-$region-$subRegion, $baseName)"
            } else {
                "Microsoft Server Speech Text to Speech Voice ($lang-$region, $name)"
            }
            return fullName
        }

        /** Replaces XML-incompatible ASCII control characters (`0..8`, `11..12`, `14..31`) with spaces. */
        internal fun removeIncompatibleCharacters(text: String): String {
            val out = StringBuilder(text.length)
            for (ch in text) {
                val code = ch.code
                if (code in 0..8 || code in 11..12 || code in 14..31) {
                    out.append(' ')
                } else {
                    out.append(ch)
                }
            }
            return out.toString()
        }

        internal fun escapeXml(text: String): String = buildString(text.length + 16) {
            for (ch in text) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(ch)
                }
            }
        }

        internal fun buildSpeechConfigMessage(timestamp: String): String =
            "X-Timestamp:$timestamp\r\n" +
                "Content-Type:application/json; charset=utf-8\r\n" +
                "Path:speech.config\r\n\r\n" +
                "{\"context\":{\"synthesis\":{\"audio\":{" +
                "\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"true\",\"wordBoundaryEnabled\":\"false\"}," +
                "\"outputFormat\":\"$OUTPUT_FORMAT\"" +
                "}}}}\r\n"

        internal fun buildSsml(
            voiceFullName: String,
            rate: String,
            pitch: String,
            volume: String,
            escapedText: String,
        ): String =
            "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
                "<voice name='${escapeXml(voiceFullName)}'>" +
                "<prosody pitch='$pitch' rate='$rate' volume='$volume'>" +
                escapedText +
                "</prosody></voice></speak>"

        internal fun buildSsmlMessage(requestId: String, timestamp: String, ssml: String): String =
            "X-RequestId:$requestId\r\n" +
                "Content-Type:application/ssml+xml\r\n" +
                "X-Timestamp:${timestamp}Z\r\n" + // Deliberate Edge protocol quirk.
                "Path:ssml\r\n\r\n" +
                ssml

        internal fun formatEdgeTimestamp(date: Date = Date()): String =
            SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("GMT") }
                .format(date)

        /**
         * Parses an Edge binary WebSocket frame: 2-byte big-endian header length, `\r\n`-delimited headers,
         * `\r\n` separator, then raw `audio/mpeg` payload.
         */
        internal fun parseBinaryAudioFrame(data: ByteArray): ByteArray? {
            if (data.size < 2) return null
            val headerLength = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
            val bodyStart = headerLength + 2
            if (headerLength <= 0 || bodyStart > data.size) return null
            val headerStr = String(data, 2, headerLength, Charsets.UTF_8)
            val headers = HashMap<String, String>(6)
            for (line in headerStr.split("\r\n")) {
                val sep = line.indexOf(':')
                if (sep <= 0) continue
                headers[line.substring(0, sep).trim()] = line.substring(sep + 1).trim()
            }
            if (headers["Path"] != "audio") return null
            val contentType = headers["Content-Type"]
            if (contentType != "audio/mpeg") return null
            if (bodyStart >= data.size) return null
            return data.copyOfRange(bodyStart, data.size)
        }

        internal fun parseVoiceListJson(raw: String): List<EdgeTtsVoice> {
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val out = ArrayList<EdgeTtsVoice>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val shortName = obj.optString("ShortName").trim()
                if (shortName.isBlank()) continue
                val locale = obj.optString("Locale").trim().ifBlank { EdgeTtsSettings.deriveLocaleFromVoice(shortName) }
                val friendly = obj.optString("FriendlyName").trim().ifBlank { shortName }
                val gender = obj.optString("Gender").trim()
                val catsArr = obj.optJSONObject("VoiceTag")?.optJSONArray("ContentCategories")
                val categories = if (catsArr != null) {
                    List(catsArr.length()) { idx -> catsArr.optString(idx) }.filter(String::isNotBlank)
                } else {
                    emptyList()
                }
                out += EdgeTtsVoice(
                    shortName = shortName,
                    friendlyName = friendly,
                    locale = locale,
                    gender = gender,
                    categories = categories,
                )
            }
            return out.sortedWith(compareBy<EdgeTtsVoice>({ it.locale }, { !it.isMale }, { it.displayName }))
        }

        internal fun splitTextForSsml(text: String, maxBytes: Int): List<String> {
            val encoded = text.toByteArray(Charsets.UTF_8)
            if (encoded.size <= maxBytes) return listOf(text)
            val out = ArrayList<String>()
            var remaining = text
            while (remaining.isNotEmpty()) {
                val bytes = remaining.toByteArray(Charsets.UTF_8)
                if (bytes.size <= maxBytes) {
                    out += remaining.trim()
                    break
                }
                var end = remaining.length.coerceAtMost(maxBytes)
                while (end > 1 && remaining.substring(0, end).toByteArray(Charsets.UTF_8).size > maxBytes) {
                    end--
                }
                val slice = remaining.substring(0, end)
                val breakIdx = slice.lastIndexOf('\n')
                    .takeIf { it > 0 }
                    ?: slice.lastIndexOf(". ").takeIf { it > end / 3 }?.plus(1)
                    ?: slice.lastIndexOf(' ').takeIf { it > 0 }
                    ?: end
                val chunk = remaining.substring(0, breakIdx).trim()
                if (chunk.isNotEmpty()) out += chunk
                remaining = remaining.substring(breakIdx).trim()
            }
            return out.ifEmpty { listOf(text) }
        }

        /** Curated built-in Edge neural voices shown before the live voice list finishes refreshing. */
        val FALLBACK_VOICES: List<EdgeTtsVoice> = listOf(
            EdgeTtsVoice("en-US-AndrewMultilingualNeural", "Andrew Multilingual", "en-US", "Male"),
            EdgeTtsVoice("en-US-BrianMultilingualNeural", "Brian Multilingual", "en-US", "Male"),
            EdgeTtsVoice("en-US-GuyNeural", "Guy", "en-US", "Male"),
            EdgeTtsVoice("en-US-ChristopherNeural", "Christopher", "en-US", "Male"),
            EdgeTtsVoice("en-US-EricNeural", "Eric", "en-US", "Male"),
            EdgeTtsVoice("en-US-EmmaMultilingualNeural", "Emma Multilingual", "en-US", "Female"),
            EdgeTtsVoice("en-US-AvaMultilingualNeural", "Ava Multilingual", "en-US", "Female"),
            EdgeTtsVoice("en-GB-RyanNeural", "Ryan", "en-GB", "Male"),
            EdgeTtsVoice("en-GB-ThomasNeural", "Thomas", "en-GB", "Male"),
            EdgeTtsVoice("en-GB-SoniaNeural", "Sonia", "en-GB", "Female"),
            EdgeTtsVoice("en-AU-WilliamNeural", "William", "en-AU", "Male"),
            EdgeTtsVoice("es-ES-AlvaroNeural", "Alvaro", "es-ES", "Male"),
            EdgeTtsVoice("fr-FR-HenriNeural", "Henri", "fr-FR", "Male"),
            EdgeTtsVoice("de-DE-ConradNeural", "Conrad", "de-DE", "Male"),
            EdgeTtsVoice("it-IT-DiegoNeural", "Diego", "it-IT", "Male"),
            EdgeTtsVoice("pt-BR-AntonioNeural", "Antonio", "pt-BR", "Male"),
            EdgeTtsVoice("hi-IN-MadhurNeural", "Madhur", "hi-IN", "Male"),
            EdgeTtsVoice("ja-JP-KeitaNeural", "Keita", "ja-JP", "Male"),
            EdgeTtsVoice("zh-CN-YunxiNeural", "Yunxi", "zh-CN", "Male"),
        )
    }
}
