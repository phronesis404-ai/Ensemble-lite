/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor

/**
 * Microsoft Edge Read-Aloud v2 `Sec-MS-GEC` token & clock-skew handler.
 *
 * Implements the exact v2 CS64 + custom SHA-256 scheme from `rany2/edge-tts` (`drm.py`)
 * with zero extra dependencies.
 */
object EdgeTtsDrm {
    const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
    const val CHROMIUM_MAJOR_VERSION = "143"
    const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"

    const val WSS_BASE_URL =
        "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
    const val VOICE_LIST_BASE_URL =
        "https://speech.platform.bing.com/consumer/speech/synthesize/readaloud/voices/list"

    private const val WIN_EPOCH_SECONDS = 11_644_473_600.0
    private const val U32_MASK = 0xFFFF_FFFFL

    private val SHA256_INITIAL = longArrayOf(
        0x6A09E667L, 0xBB67AE85L, 0x3C6EF372L, 0xA54FF53AL,
        0x510E527FL, 0x9B05688CL, 0x1F83D9ABL, 0x5BE0CD19L,
    )
    private val SHA256_STATE = longArrayOf(
        0xFD9FBEA2L, 0x91243CE7L, 0xBE499094L, 0xCD2E1E0AL,
        0x6C006F49L, 0x04BD35ABL, 0xFEB0A7E4L, 0x03EFFBD2L,
    )
    private val SHA256_SCHEDULE = longArrayOf(
        0xEB24BF9EL, 0x1558691FL, 0xA0C09EE2L, 0x0CFA32BAL,
        0xA622EE8CL, 0xD1DD9491L, 0xC0DD25A0L, 0xF9E70AB6L,
        0xF0C31573L, 0x7058CE4EL, 0x7188E606L, 0x00E5AB33L,
        0xD258B060L, 0x72766564L,
    )
    private val SHA256_ROUND_CONSTANTS = longArrayOf(
        0x428A2F98L, 0x71374491L, 0xB5C0FBCFL, 0xE9B5DBA5L, 0x3956C25BL, 0x59F111F1L, 0x923F82A4L, 0xAB1C5ED5L,
        0xD807AA98L, 0x12835B01L, 0x243185BEL, 0x550C7DC3L, 0x72BE5D74L, 0x80DEB1FEL, 0x9BDC06A7L, 0xC19BF174L,
        0xE49B69C1L, 0xEFBE4786L, 0x0FC19DC6L, 0x240CA1CCL, 0x2DE92C6FL, 0x4A7484AAL, 0x5CB0A9DCL, 0x76F988DAL,
        0x983E5152L, 0xA831C66DL, 0xB00327C8L, 0xBF597FC7L, 0xC6E00BF3L, 0xD5A79147L, 0x06CA6351L, 0x14292967L,
        0x27B70A85L, 0x2E1B2138L, 0x4D2C6DFCL, 0x53380D13L, 0x650A7354L, 0x766A0ABBL, 0x81C2C92EL, 0x92722C85L,
        0xA2BFE8A1L, 0xA81A664BL, 0xC24B8B70L, 0xC76C51A3L, 0xD192E819L, 0xD6990624L, 0xF40E3585L, 0x106AA070L,
        0x19A4C116L, 0x1E376C08L, 0x2748774CL, 0x34B0BCB5L, 0x391C0CB3L, 0x4ED8AA4AL, 0x5B9CCA4FL, 0x682E6FF3L,
        0x748F82EEL, 0x78A5636FL, 0x84C87814L, 0x8CC70208L, 0x90BEFFFAL, 0xA4506CEBL, 0xBEF9A3F7L, 0xC67178F2L,
    )
    private const val SHA256_ADJUSTMENT = 0xC9DC06A7L
    private val SHA256_BLOCK_CONSTANTS = SHA256_ROUND_CONSTANTS.copyOf().also { it[14] = SHA256_ADJUSTMENT }
    private const val SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80L
    private const val SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0L

    private val CS64_COEFF_A = longArrayOf(
        0xE82E91B1L, 0x44DE24C6L, 0x3BEB65BCL, 0xC89C5933L, 0x8D1EC211L, 0x314EF5D5L, 0xE92491B1L,
        0xF0A5B9D5L, 0x06064CF3L, 0xDA79FA60L, 0xBED20560L, 0x89F9C9F8L, 0x35FA38C6L, 0xCB49E3C6L,
    )
    private val CS64_COEFF_B = longArrayOf(
        0xB32700D0L, 0x88DFF51DL, 0x29514038L, 0xB328CBDFL, 0xD405B4D5L, 0x26E55F3CL, 0x607801C6L,
        0x82B2C1FBL, 0xFA51A3DAL, 0x207CC464L, 0x3C3C74F3L, 0xD2D14B61L, 0xBB04A2C1L, 0xC5626167L,
    )
    private const val CS64_FACTOR = 0x82893933L
    private const val CS64_ADJUSTMENT0 = 0xF2F90B1AL
    private const val CS64_ADJUSTMENT1 = 0x0B1A0000L

    private val random = SecureRandom()

    @Volatile
    var clockSkewSeconds: Double = 0.0
        private set

    fun resetClockSkewForTests() {
        clockSkewSeconds = 0.0
    }

    fun unixTimestampSeconds(): Double = (System.currentTimeMillis() / 1000.0) + clockSkewSeconds

    /** Adjusts internal clock skew using an HTTP `Date` header. Returns true if updated. */
    fun adjustClockSkewFromDateHeader(dateHeader: String?): Boolean {
        val serverSeconds = parseRfc2616Date(dateHeader) ?: return false
        val clientSeconds = unixTimestampSeconds()
        clockSkewSeconds += (serverSeconds - clientSeconds)
        return true
    }

    /** Parses RFC 2616 / RFC 1123 / HTTP-date strings into UTC Unix epoch seconds. */
    fun parseRfc2616Date(dateHeader: String?): Double? {
        val trimmed = dateHeader?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val patterns = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        )
        for (pattern in patterns) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = true
                    timeZone = TimeZone.getTimeZone("GMT")
                }
                val parsed = fmt.parse(trimmed) ?: continue
                return parsed.time / 1000.0
            } catch (_: Throwable) {
            }
        }
        return null
    }

    /** Generates a 32-char uppercase hex MUID cookie token. */
    fun generateMuid(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return toUpperHex(bytes)
    }

    /** Builds base browser-compatible headers required by Edge TTS endpoints. */
    fun baseHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36 " +
            "Edg/$CHROMIUM_MAJOR_VERSION.0.0.0",
        "Accept-Language" to "en-US,en;q=0.9",
    )

    fun wssHeaders(): Map<String, String> = buildMap {
        put("Pragma", "no-cache")
        put("Cache-Control", "no-cache")
        put("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
        // Do not set Sec-WebSocket-Version or Accept-Encoding manually: OkHttp manages the
        // HTTP/1.1 WebSocket upgrade headers and compression negotiation itself.
        putAll(baseHeaders())
        put("Cookie", "muid=${generateMuid()};")
    }

    fun voiceListHeaders(): Map<String, String> = buildMap {
        put("Authority", "speech.platform.bing.com")
        put(
            "Sec-CH-UA",
            "\" Not;A Brand\";v=\"99\", \"Microsoft Edge\";v=\"$CHROMIUM_MAJOR_VERSION\", " +
                "\"Chromium\";v=\"$CHROMIUM_MAJOR_VERSION\"",
        )
        put("Sec-CH-UA-Mobile", "?0")
        put("Accept", "*/*")
        put("Sec-Fetch-Site", "none")
        put("Sec-Fetch-Mode", "cors")
        put("Sec-Fetch-Dest", "empty")
        putAll(baseHeaders())
        put("Cookie", "muid=${generateMuid()};")
    }

    /**
     * Generates a v2 `Sec-MS-GEC` token (`"<16 uppercase hex>-<64 uppercase hex>"`)
     * rounded down to the current 5-minute Windows FILETIME window.
     */
    fun generateSecMsGecV2(unixTimestamp: Double = unixTimestampSeconds()): String {
        // Exact integer step using Long avoids Double rounding drift on 100ns FILETIME ticks.
        val fiveMinSeconds = floor((unixTimestamp + WIN_EPOCH_SECONDS) / 300.0).toLong() * 300L
        val ticks100ns = fiveMinSeconds * 10_000_000L
        val payload = "$ticks100ns$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII)
        val digest = sha256Digest(payload)
        val (csA, csB) = cs64Digest(payload, digest)
        val csBytes = ByteArray(8)
        writeLe32(csBytes, 0, csA)
        writeLe32(csBytes, 4, csB)
        return "${toUpperHex(csBytes)}-${toUpperHex(digest)}"
    }

    private fun rotr32(v: Long, n: Int): Long {
        val x = v and U32_MASK
        return ((x ushr n) or (x shl (32 - n))) and U32_MASK
    }

    private fun rol16(v: Long): Long {
        val x = v and U32_MASK
        return ((x shl 16) or (x ushr 16)) and U32_MASK
    }

    private fun sigma0(v: Long): Long = (rotr32(v, 7) xor rotr32(v, 18) xor ((v and U32_MASK) ushr 3)) and U32_MASK

    private fun sigma1(v: Long): Long = (rotr32(v, 17) xor rotr32(v, 19) xor ((v and U32_MASK) ushr 10)) and U32_MASK

    private fun expandSha256Schedule(words: LongArray, firstWord: Int = 16) {
        for (i in firstWord until 64) {
            val s1 = sigma1(words[i - 2])
            val s0 = sigma0(words[i - 15])
            words[i] = (s1 + words[i - 7] + s0 + words[i - 16]) and U32_MASK
        }
    }

    private fun sha256Rounds(state: LongArray, words: LongArray, firstRound: Int = 0): LongArray {
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        var e = state[4]
        var f = state[5]
        var g = state[6]
        var h = state[7]
        val constants = if (firstRound == 14) SHA256_BLOCK_CONSTANTS else SHA256_ROUND_CONSTANTS
        for (i in firstRound until 64) {
            val bigS1 = rotr32(e, 6) xor rotr32(e, 11) xor rotr32(e, 25)
            val ch = g xor (e and (f xor g))
            val t1 = (h + bigS1 + ch + constants[i] + words[i]) and U32_MASK
            val bigS0 = rotr32(a, 2) xor rotr32(a, 13) xor rotr32(a, 22)
            val maj = (a and b) or (c and (a or b))
            val t2 = (bigS0 + maj) and U32_MASK
            h = g
            g = f
            f = e
            e = (d + t1) and U32_MASK
            d = c
            c = b
            b = a
            a = (t1 + t2) and U32_MASK
        }
        return longArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun sha256Init(salt: ByteArray): LongArray {
        val words = LongArray(64)
        words[14] = ((salt[0].toLong() and 0xFFL) shl 16) or
            ((salt[1].toLong() and 0xFFL) shl 8) or
            (salt[2].toLong() and 0xFFL)
        words[15] = readBe32(salt, 3)
        for (i in 16 until 30) {
            var value = SHA256_SCHEDULE[i - 16]
            if (i - 2 >= 14) {
                val s1 = sigma1(words[i - 2])
                value += if (i == 16) (s1 xor SHA256_SIGMA1_ADJUSTMENT) else s1
            }
            if (i - 7 >= 14) value += words[i - 7]
            if (i - 15 >= 14) {
                val s0 = sigma0(words[i - 15])
                value += if (i == 29) (s0 xor SHA256_SIGMA0_ADJUSTMENT) else s0
            }
            words[i] = value and U32_MASK
        }
        words[30] = (
            sigma1(words[28]) +
                words[23] +
                sigma0(words[15]) +
                words[14] +
                SHA256_ADJUSTMENT -
                SHA256_ROUND_CONSTANTS[14]
            ) and U32_MASK
        expandSha256Schedule(words, 31)
        val working = sha256Rounds(SHA256_STATE, words, 14)
        return LongArray(8) { idx -> (SHA256_INITIAL[idx] + working[idx]) and U32_MASK }
    }

    internal fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "Token payload must contain at least 7 bytes" }
        val length = 57 + data.size
        val zerosCount = (((55 - length) % 64) + 64) % 64
        val tailSize = data.size - 7
        val padded = ByteArray(tailSize + 1 + zerosCount + 8)
        System.arraycopy(data, 7, padded, 0, tailSize)
        padded[tailSize] = 0x80.toByte()
        val bitLen = length.toLong() * 8L
        val lenOffset = padded.size - 8
        for (i in 0 until 8) {
            padded[lenOffset + i] = ((bitLen ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        var state = sha256Init(data.copyOfRange(0, 7))
        val words = LongArray(64)
        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until 16) {
                words[i] = readBe32(padded, offset + i * 4)
            }
            expandSha256Schedule(words, 16)
            val working = sha256Rounds(state, words, 0)
            state = LongArray(8) { idx -> (state[idx] + working[idx]) and U32_MASK }
            offset += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            writeBe32(out, i * 4, state[i])
        }
        return out
    }

    internal fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<Long, Long> {
        val keyA = readLe32(digest, 0) or 1L
        val keyB = readLe32(digest, 4) or 1L
        val factorA = (keyA * CS64_FACTOR) and U32_MASK
        val factorB = (keyB * CS64_FACTOR) and U32_MASK

        val dataWithZero = ByteArray(data.size + 1)
        System.arraycopy(data, 0, dataWithZero, 1, data.size)
        val padLen = (4 - (dataWithZero.size % 4)) % 4
        val padded = dataWithZero.copyOf(dataWithZero.size + padLen)
        val rawWordCount = padded.size / 4
        val evenWordCount = if (rawWordCount % 2 == 0) rawWordCount else rawWordCount + 1

        val totalTerms = CS64_COEFF_A.size + evenWordCount
        val terms = LongArray(totalTerms)
        val offsets = LongArray(totalTerms)
        for (i in CS64_COEFF_A.indices) {
            terms[i] = (CS64_COEFF_A[i] * if (i % 2 == 0) factorA else factorB) and U32_MASK
            offsets[i] = CS64_COEFF_B[i]
        }
        val base = CS64_COEFF_A.size
        for (i in 0 until evenWordCount) {
            val word = if (i < rawWordCount) readLe32(padded, i * 4) else 0L
            var term = word * if (i % 2 == 0) keyA else keyB
            var offset = rol16(word) * if (i % 2 == 0) 0xEF0569FBL else 0xC31713DBL
            if (i == 0) {
                term += CS64_ADJUSTMENT0 * factorA
                offset += CS64_ADJUSTMENT1
            }
            terms[base + i] = term and U32_MASK
            offsets[base + i] = offset and U32_MASK
        }

        var swapAcc = 0L
        var swapLast = 0L
        var state = 0L
        var acc = 0L
        var i = 0
        while (i < totalTerms) {
            val x = terms[i]
            val y = terms[i + 1]
            var t = rol16((offsets[i] + x) and U32_MASK)
            var q = (t * 0x76F50F34L) and U32_MASK
            swapAcc = (swapAcc + ((rol16(q) * 0xC3EFEA97L + q) and U32_MASK)) and U32_MASK

            t = rol16((offsets[i + 1] + y) and U32_MASK)
            q = (t * 0x1881CE3CL) and U32_MASK
            swapLast = (rol16(q) * 0x35BD1EC9L + q) and U32_MASK
            swapAcc = (swapAcc + swapLast) and U32_MASK

            state = (state * keyA + x) and U32_MASK
            state = (rol16(state) * 0xCF98B111L) and U32_MASK
            state = (rol16(state) * 0x87085B9FL) and U32_MASK
            state = (rol16(state) * 0x12CEB96DL) and U32_MASK
            state = (rol16(state) * 0x257E1D83L) and U32_MASK
            acc = (acc + state) and U32_MASK

            var inner = (state * keyB + y) and U32_MASK
            inner = (rol16(inner) * 0xA27416F5L) and U32_MASK
            inner = (rol16(inner) * 0xD38396FFL) and U32_MASK
            state = (rol16((rol16(inner) * 0x7C932B89L) and U32_MASK) * 0xBFA49F69L) and U32_MASK
            acc = (acc + state) and U32_MASK
            i += 2
        }
        return (swapLast xor state) to (swapAcc xor acc)
    }

    private fun readBe32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)

    private fun readLe32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun writeBe32(out: ByteArray, offset: Int, value: Long) {
        out[offset] = ((value ushr 24) and 0xFFL).toByte()
        out[offset + 1] = ((value ushr 16) and 0xFFL).toByte()
        out[offset + 2] = ((value ushr 8) and 0xFFL).toByte()
        out[offset + 3] = (value and 0xFFL).toByte()
    }

    private fun writeLe32(out: ByteArray, offset: Int, value: Long) {
        out[offset] = (value and 0xFFL).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        out[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun toUpperHex(bytes: ByteArray): String {
        val hex = "0123456789ABCDEF"
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(hex[v ushr 4])
            out.append(hex[v and 0x0F])
        }
        return out.toString()
    }
}
