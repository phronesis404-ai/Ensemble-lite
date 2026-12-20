/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class TtsProvidersTest {
    @After
    fun tearDown() {
        EdgeTtsDrm.resetClockSkewForTests()
    }

    @Test
    fun edgeDrmTokenFormatWindowDeterminismAndSkewParsing() {
        val pattern = Regex("^[0-9A-F]{16}-[0-9A-F]{64}$")
        val t1 = EdgeTtsDrm.generateSecMsGecV2(1_700_000_100.0)
        val t2 = EdgeTtsDrm.generateSecMsGecV2(1_700_000_250.0)
        // 1_700_000_100 + 11644473600 = 13344473700 (divisible by 300). 1_700_000_400 starts next window.
        val tNextWindow = EdgeTtsDrm.generateSecMsGecV2(1_700_000_400.0)

        assertTrue("Expected v2 token format, got $t1", pattern.matches(t1))
        assertEquals(
            "0919602B5750900A-EC9DD394F23CB5635CF62A0E8E24136DCD32B26D10C543B10082E482D7516397",
            t1,
        )
        assertEquals("Tokens within the same 5-minute window must match", t1, t2)
        assertNotEquals("Tokens across a 5-minute boundary must differ", t1, tNextWindow)

        val parsedDate = EdgeTtsDrm.parseRfc2616Date("Tue, 14 Nov 2023 22:13:20 GMT")
        assertNotNull(parsedDate)
        assertEquals(1_700_000_000.0, parsedDate!!, 0.001)
        assertNull(EdgeTtsDrm.parseRfc2616Date("not-a-date"))

        val muid = EdgeTtsDrm.generateMuid()
        assertTrue(Regex("^[0-9A-F]{32}$").matches(muid))

        assertTrue(EdgeTtsDrm.adjustClockSkewFromDateHeader("Tue, 14 Nov 2023 22:13:20 GMT"))
        assertEquals(1_700_000_000.0, EdgeTtsDrm.unixTimestampSeconds(), 2.0)
    }

    @Test
    fun edgeSsmlFormattingFrameParsingAndVoiceList() {
        assertEquals(
            "Microsoft Server Speech Text to Speech Voice (en-US, AndrewMultilingualNeural)",
            EdgeTtsProvider.formatVoiceFullName("en-US-AndrewMultilingualNeural"),
        )
        assertEquals(
            "Microsoft Server Speech Text to Speech Voice (en-AU, WilliamMultilingualNeural)",
            EdgeTtsProvider.formatVoiceFullName("en-AU-WilliamMultilingualNeural"),
        )
        assertEquals(
            "Microsoft Server Speech Text to Speech Voice (en-GB, RyanNeural)",
            EdgeTtsProvider.formatVoiceFullName("en-GB-RyanNeural"),
        )
        val wssHeaders = EdgeTtsDrm.wssHeaders()
        assertFalse("OkHttp must manage Sec-WebSocket-Version itself", wssHeaders.containsKey("Sec-WebSocket-Version"))
        assertFalse("WS upgrade must not send manual Accept-Encoding", wssHeaders.containsKey("Accept-Encoding"))
        assertFalse("HTTP voice list must let OkHttp manage gzip Accept-Encoding", EdgeTtsDrm.voiceListHeaders().containsKey("Accept-Encoding"))

        val speechConfig = EdgeTtsProvider.buildSpeechConfigMessage("Tue Nov 14 2023 22:13:20 GMT+0000 (Coordinated Universal Time)")
        assertTrue(speechConfig.contains("\"sentenceBoundaryEnabled\":\"true\""))
        assertTrue(speechConfig.contains("\"wordBoundaryEnabled\":\"false\""))

        val resetErr = TtsProviderException(
            message = "reset",
            provider = TtsProvider.EDGE_TTS,
            errorCode = "connection_reset",
            cause = java.net.SocketException("Connection reset"),
        )
        assertTrue(EdgeTtsProvider.isRetryableError(resetErr))
        assertTrue(EdgeTtsProvider.isRetryableError(TtsProviderException("closed", TtsProvider.EDGE_TTS, errorCode = "stream_closed_early")))
        assertTrue(EdgeTtsProvider.isRetryableError(TtsProviderException("busy", TtsProvider.EDGE_TTS, httpCode = 503)))
        assertFalse(EdgeTtsProvider.isRetryableError(TtsProviderException("forbidden", TtsProvider.EDGE_TTS, httpCode = 403, errorCode = "forbidden")))
        assertTrue(
            EdgeTtsProvider.formatFailureMessage(java.net.SocketException("Connection reset"))
                .contains("connection was reset", ignoreCase = true),
        )
        assertEquals("Up next: Rock &amp; Roll &lt;Live&gt; &quot;99&quot; &apos;s", EdgeTtsProvider.escapeXml("Up next: Rock & Roll <Live> \"99\" 's"))
        assertEquals("hello world", EdgeTtsProvider.removeIncompatibleCharacters("hello\u000Bworld"))
        assertEquals("+15%", EdgeTtsSettings.formatRatePercent(15))
        assertEquals("-50%", EdgeTtsSettings.formatRatePercent(-80))
        assertEquals("+100%", EdgeTtsSettings.formatRatePercent(150))
        assertEquals("-12Hz", EdgeTtsSettings.formatPitchHz(-12))

        val ssmlMsg = EdgeTtsProvider.buildSsmlMessage("req123", "Tue Nov 14 2023 22:13:20 GMT+0000 (Coordinated Universal Time)", "<speak/>")
        assertTrue(ssmlMsg.contains("X-RequestId:req123\r\n"))
        assertTrue(ssmlMsg.contains("Time)Z\r\n"))
        assertTrue(ssmlMsg.contains("Path:ssml\r\n\r\n<speak/>"))

        // Match Edge's real wire format: 2-byte headerLength + header bytes (ending in \r\n) + payload.
        // In edge-tts communicate.py, body starts at data[header_length + 2:].
        val header = "X-RequestId:abc\r\nContent-Type:audio/mpeg\r\nPath:audio\r\n".toByteArray(Charsets.UTF_8)
        val payload = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        val frame = ByteArray(2 + header.size + payload.size)
        frame[0] = ((header.size ushr 8) and 0xFF).toByte()
        frame[1] = (header.size and 0xFF).toByte()
        System.arraycopy(header, 0, frame, 2, header.size)
        System.arraycopy(payload, 0, frame, 2 + header.size, payload.size)
        assertArrayEquals(payload, EdgeTtsProvider.parseBinaryAudioFrame(frame))

        val badHeader = "Path:audio.metadata\r\n".toByteArray(Charsets.UTF_8)
        val nonAudioFrame = ByteArray(2 + badHeader.size + payload.size)
        nonAudioFrame[0] = 0
        nonAudioFrame[1] = badHeader.size.toByte()
        System.arraycopy(badHeader, 0, nonAudioFrame, 2, badHeader.size)
        assertNull(EdgeTtsProvider.parseBinaryAudioFrame(nonAudioFrame))

        val voicesJson = """
            [
              {"ShortName":"en-US-AriaNeural","FriendlyName":"Microsoft Aria Online (Natural) - English (United States)","Locale":"en-US","Gender":"Female"},
              {"ShortName":"en-US-GuyNeural","FriendlyName":"Microsoft Guy Online (Natural) - English (United States)","Locale":"en-US","Gender":"Male"}
            ]
        """.trimIndent()
        val parsed = EdgeTtsProvider.parseVoiceListJson(voicesJson)
        assertEquals(2, parsed.size)
        assertEquals("en-US-GuyNeural", parsed.first().shortName)
        assertEquals("Guy", parsed.first().displayName)

        val chunks = EdgeTtsProvider.splitTextForSsml("One two three four five six seven eight nine ten.", 20)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.toByteArray(Charsets.UTF_8).size <= 20 })
    }

    @Test
    fun eistRequestFormatErrorParsingVoicesAndUsage() {
        val settings = EistTtsSettings(apiKey = "eist_test", voice = "am_michael", format = EistAudioFormat.OPUS)
        assertTrue(settings.isConfigured)
        assertFalse(EistTtsSettings(apiKey = "").isConfigured)
        assertEquals("AI voice by Éist (eist.app)", EistTtsSettings.ATTRIBUTION_LINE)
        assertEquals(EistAudioFormat.PCM, EistAudioFormat.fromApiValue("pcm"))
        assertEquals(EistAudioFormat.MP3, EistAudioFormat.fromApiValue("unknown"))

        val body = JSONObject(EistTtsProvider.buildSpeechRequestJson(settings, "Now playing Midnight Drive."))
        assertEquals("eist-1", body.getString("model"))
        assertEquals("am_michael", body.getString("voice"))
        assertEquals("opus", body.getString("response_format"))
        assertFalse("speed must be omitted so Éist never returns HTTP 400", body.has("speed"))

        val dailyErr = EistTtsProvider.parseErrorResponse(
            httpCode = 429,
            retryAfterHeader = "120",
            requestId = "req-1",
            rawBody = """{"error":{"message":"Quota exceeded","code":"daily_limit_reached","eist":{"resets_at_ms":1900000000000,"fit_s":0}}}""",
        )
        assertEquals("daily_limit_reached", dailyErr.errorCode)
        assertEquals(120L, dailyErr.retryAfterSeconds)
        assertEquals(1_900_000_000_000L, dailyErr.resetsAtMs)

        val authErr = EistTtsProvider.parseErrorResponse(
            httpCode = 401,
            retryAfterHeader = null,
            requestId = null,
            rawBody = """{"error":{"message":"Bad key","code":"invalid_api_key"}}""",
        )
        assertTrue(authErr.userActionRequired)

        val voices = EistTtsProvider.parseVoicesJson(
            """{"data":[{"id":"af_heart","name":"Heart","language":"en","accent":"American","gender":"female"},{"id":"bm_daniel","name":"Daniel","language":"en","accent":"British","gender":"male"}]}""",
        )
        assertEquals(listOf("bm_daniel", "af_heart"), voices.map { it.id })

        val usage = EistTtsProvider.parseUsageJson(
            """{"used_seconds":42.5,"left_seconds":557.5,"limit_seconds":600.0,"extra_ready_seconds":0.0,"resets_at":"2026-12-17T00:00:00Z","resets_at_ms":1900000000000}""",
        )
        assertEquals(42.5, usage.usedSeconds, 0.01)
        assertEquals(557.5, usage.leftSeconds, 0.01)
        assertEquals(600.0, usage.limitSeconds, 0.01)
    }

    @Test
    fun eistRejectsNonAudioAndValidatesMagicBytes() {
        // Test JSON-on-200 rejection, text/html rejection, magic-byte validation, override extension,
        // and permissive Accept header via an in-memory OkHttp interceptor.
        val dir = Files.createTempDirectory("zeek-eist-test").toFile()
        try {
            var seenAccept: String? = null
            var respContentType = "application/json; charset=utf-8"
            var respBody = """{"error":{"message":"Quota exceeded","code":"daily_limit_reached"}}""".toByteArray()
            val mockClient = okhttp3.OkHttpClient.Builder()
                .addInterceptor { chain ->
                    seenAccept = chain.request().header("Accept")
                    okhttp3.Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", respContentType)
                        .body(respBody.toResponseBody(null))
                        .build()
                }
                .build()
            val savedMp3 = EistTtsSettings(apiKey = "eist_test", voice = "am_michael", format = EistAudioFormat.MP3)
            val provider = EistTtsProvider(settingsProvider = { savedMp3 }, client = mockClient)

            // 1. JSON error returned with HTTP 200 is rejected and not kept on disk.
            val jsonOut = File(dir, "json200.mp3")
            val jsonRes = kotlinx.coroutines.runBlocking {
                provider.synthesizeToFile(TtsSynthesisRequest("Hello"), jsonOut)
            }
            assertTrue(jsonRes.isFailure)
            assertFalse(jsonOut.exists())
            assertEquals("audio/*, */*;q=0.1", seenAccept)

            // 2. HTML returned with HTTP 200 on a fresh provider (not rate-limited by daily_limit_reached).
            val provider2 = EistTtsProvider(settingsProvider = { savedMp3 }, client = mockClient)
            respContentType = "text/html"
            respBody = "<html>oops</html>".toByteArray()
            val htmlRes = kotlinx.coroutines.runBlocking {
                provider2.synthesizeToFile(TtsSynthesisRequest("Hello"), File(dir, "html200.mp3"))
            }
            assertTrue(htmlRes.isFailure)
            assertEquals("unexpected_content_type", (htmlRes.exceptionOrNull() as? TtsProviderException)?.errorCode)

            // 3. Magic-byte mismatch (random bytes when MP3 requested) is rejected.
            respContentType = "audio/mpeg"
            respBody = "not-an-mp3-header".toByteArray()
            val badMp3 = kotlinx.coroutines.runBlocking {
                provider2.synthesizeToFile(TtsSynthesisRequest("Hello"), File(dir, "bad.mp3"))
            }
            assertTrue(badMp3.isFailure)
            assertEquals("invalid_audio_header", (badMp3.exceptionOrNull() as? TtsProviderException)?.errorCode)

            // 4. Override format resolution (saved MP3, overridden PCM) routes to .pcm instead of .mp3.
            val pcmOverride = savedMp3.copy(format = EistAudioFormat.PCM)
            assertEquals("pcm", provider2.outputExtensionFor(TtsSynthesisRequest("Hi", eistSettingsOverride = pcmOverride)))
            assertEquals("mp3", provider2.outputExtensionFor(TtsSynthesisRequest("Hi")))
            respContentType = "audio/pcm"
            respBody = ByteArray(16) { it.toByte() }
            val cache = TtsAudioCache(File(dir, "cache"))
            val routed = kotlinx.coroutines.runBlocking {
                TtsProviderRouter.synthesizeOnline(
                    selected = TtsProvider.EIST_TTS,
                    autoFallbackOnline = false,
                    providers = mapOf(TtsProvider.EIST_TTS to provider2),
                    request = TtsSynthesisRequest("Hi", eistSettingsOverride = pcmOverride),
                    cache = cache,
                )
            }
            assertNotNull(routed.artifact)
            assertEquals("pcm", routed.artifact!!.format)
            assertTrue(routed.artifact!!.file.name.endsWith(".pcm"))

            // 5. Streamed WAV header with 0xFFFFFFFF sizes is patched to actual file length.
            val wavFile = File(dir, "streamed.wav")
            val pcmPayload = ByteArray(32) { 0x11 }
            val wav = ByteArray(44 + pcmPayload.size)
            System.arraycopy("RIFF".toByteArray(), 0, wav, 0, 4)
            wav[4] = 0xFF.toByte(); wav[5] = 0xFF.toByte(); wav[6] = 0xFF.toByte(); wav[7] = 0xFF.toByte()
            System.arraycopy("WAVEfmt ".toByteArray(), 0, wav, 8, 8)
            wav[16] = 16 // PCM fmt chunk size
            wav[20] = 1  // PCM
            wav[22] = 1  // mono
            System.arraycopy("data".toByteArray(), 0, wav, 36, 4)
            wav[40] = 0; wav[41] = 0; wav[42] = 0; wav[43] = 0
            System.arraycopy(pcmPayload, 0, wav, 44, pcmPayload.size)
            wavFile.writeBytes(wav)
            assertTrue(EistTtsProvider.patchStreamedWavHeader(wavFile))
            val patched = wavFile.readBytes()
            val riffSize = (patched[4].toInt() and 0xFF) or ((patched[5].toInt() and 0xFF) shl 8)
            val dataSize = (patched[40].toInt() and 0xFF) or ((patched[41].toInt() and 0xFF) shl 8)
            assertEquals(wav.size - 8, riffSize)
            assertEquals(pcmPayload.size, dataSize)
            assertFalse("Already-valid WAV header should not be modified", EistTtsProvider.patchStreamedWavHeader(wavFile))

            // 6. Cache rejects silent format mismatch and evicts poisoned files cleanly.
            val mismatch = kotlinx.coroutines.runBlocking {
                cache.getOrSynthesize(TtsProvider.EIST_TTS, "mismatch", "mp3") { f ->
                    f.writeBytes(byteArrayOf(1, 2, 3, 4))
                    Result.success(TtsAudioFile(f, "pcm", TtsProvider.EIST_TTS))
                }
            }
            assertTrue(mismatch.isFailure)
            assertEquals("format_mismatch", (mismatch.exceptionOrNull() as? TtsProviderException)?.errorCode)
            val outside = File(dir, "outside.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            assertFalse(cache.evict(outside))
            assertTrue(outside.exists())
            assertTrue(cache.evict(routed.artifact!!.file))
            assertFalse(routed.artifact!!.file.exists())
            assertEquals(0L, cache.sizeBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun audioCacheDeduplicatesAndEvictsLruEntries() = runTest {
        val dir = Files.createTempDirectory("zeek-tts-cache-test").toFile()
        try {
            val cache = TtsAudioCache(dir, maxTotalBytes = 100L, maxEntries = 2, maxFileBytes = 60L)
            val calls = AtomicInteger(0)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()

            val d1 = async {
                cache.getOrSynthesize(TtsProvider.EDGE_TTS, "same", "mp3") { file ->
                    calls.incrementAndGet()
                    started.complete(Unit)
                    release.await()
                    file.writeBytes(ByteArray(30) { 1 })
                    Result.success(TtsAudioFile(file, "mp3", TtsProvider.EDGE_TTS))
                }
            }
            started.await()
            val d2 = async {
                cache.getOrSynthesize(TtsProvider.EDGE_TTS, "same", "mp3") { file ->
                    calls.incrementAndGet()
                    file.writeBytes(ByteArray(30) { 1 })
                    Result.success(TtsAudioFile(file, "mp3", TtsProvider.EDGE_TTS))
                }
            }
            release.complete(Unit)
            val r1 = d1.await().getOrThrow()
            val r2 = d2.await().getOrThrow()
            assertEquals("Concurrent identical requests must coalesce to one synthesis", 1, calls.get())
            assertEquals(r1.file.absolutePath, r2.file.absolutePath)

            val hit = cache.getOrSynthesize(TtsProvider.EDGE_TTS, "same", "mp3") { file ->
                calls.incrementAndGet()
                file.writeBytes(ByteArray(10))
                Result.success(TtsAudioFile(file, "mp3", TtsProvider.EDGE_TTS))
            }.getOrThrow()
            assertTrue(hit.fromCache)
            assertEquals(1, calls.get())

            // Exceed maxEntries=2 -> oldest entry deterministically evicted.
            val sameFile = File(dir, "same.mp3").apply { setLastModified(1_000L) }
            cache.getOrSynthesize(TtsProvider.EDGE_TTS, "k2", "mp3") { f ->
                f.writeBytes(ByteArray(20) { 2 })
                Result.success(TtsAudioFile(f, "mp3", TtsProvider.EDGE_TTS))
            }.getOrThrow().file.setLastModified(2_000L)
            sameFile.setLastModified(1_000L)
            cache.getOrSynthesize(TtsProvider.EDGE_TTS, "k3", "mp3") { f ->
                f.writeBytes(ByteArray(20) { 3 })
                Result.success(TtsAudioFile(f, "mp3", TtsProvider.EDGE_TTS))
            }.getOrThrow()
            assertFalse(sameFile.exists())
            assertTrue(cache.sizeBytes() <= 100L)

            val oversized = cache.getOrSynthesize(TtsProvider.EDGE_TTS, "big", "mp3") { f ->
                f.writeBytes(ByteArray(80) { 4 })
                Result.success(TtsAudioFile(f, "mp3", TtsProvider.EDGE_TTS))
            }
            assertTrue(oversized.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun routerOnlyUsesOtherOnlineWhenEnabledAndMapsLegacySystemToEdge() = runTest {
        assertEquals(TtsProvider.EDGE_TTS, TtsProvider.fromId("system"))
        assertEquals(TtsProvider.EDGE_TTS, TtsProvider.fromId(null))
        assertEquals(TtsProvider.EDGE_TTS, TtsProvider.fromId("unknown"))
        assertEquals(
            listOf(TtsProvider.EDGE_TTS),
            TtsProviderRouter.candidateOrder(TtsProvider.EDGE_TTS, false) { true },
        )
        assertEquals(
            listOf(TtsProvider.EDGE_TTS),
            TtsProviderRouter.candidateOrder(TtsProvider.EDGE_TTS, true) { false },
        )
        assertEquals(
            listOf(TtsProvider.EDGE_TTS, TtsProvider.EIST_TTS),
            TtsProviderRouter.candidateOrder(TtsProvider.EDGE_TTS, true) { true },
        )
        assertEquals(
            listOf(TtsProvider.EIST_TTS, TtsProvider.EDGE_TTS),
            TtsProviderRouter.candidateOrder(TtsProvider.EIST_TTS, true) { true },
        )

        val dir = Files.createTempDirectory("zeek-tts-router-test").toFile()
        try {
            val cache = TtsAudioCache(dir)
            val failingEist = fakeProvider(TtsProvider.EIST_TTS, configured = true, shouldFail = true)
            val workingEdge = fakeProvider(TtsProvider.EDGE_TTS, configured = true, shouldFail = false)
            val providers = mapOf(
                TtsProvider.EIST_TTS to failingEist,
                TtsProvider.EDGE_TTS to workingEdge,
            )

            val noFallback = TtsProviderRouter.synthesizeOnline(
                selected = TtsProvider.EIST_TTS,
                autoFallbackOnline = false,
                providers = providers,
                request = TtsSynthesisRequest("Hello Zeek"),
                cache = cache,
            )
            assertNull(noFallback.artifact)
            assertNotNull(noFallback.error)

            val withFallback = TtsProviderRouter.synthesizeOnline(
                selected = TtsProvider.EIST_TTS,
                autoFallbackOnline = true,
                providers = providers,
                request = TtsSynthesisRequest("Hello Zeek"),
                cache = cache,
            )
            assertNotNull(withFallback.artifact)
            assertEquals(TtsProvider.EDGE_TTS, withFallback.usedProvider)
            assertEquals(TtsProvider.EIST_TTS, withFallback.fallbackFrom)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun fakeProvider(
        provider: TtsProvider,
        configured: Boolean,
        shouldFail: Boolean,
    ): RemoteTtsProvider = object : RemoteTtsProvider {
        override val provider: TtsProvider = provider
        override val isConfigured: Boolean = configured
        override val outputExtension: String = "mp3"
        override fun cacheKeyFor(request: TtsSynthesisRequest): String = sha256Hex("${provider.id}|${request.text}")
        override suspend fun synthesizeToFile(request: TtsSynthesisRequest, targetFile: File): Result<TtsAudioFile> {
            return if (shouldFail) {
                Result.failure(TtsProviderException("${provider.displayName} unavailable", provider))
            } else {
                targetFile.writeBytes(byteArrayOf(1, 2, 3, 4))
                Result.success(TtsAudioFile(targetFile, "mp3", provider))
            }
        }
        override fun cancelActive() {}
    }
}
