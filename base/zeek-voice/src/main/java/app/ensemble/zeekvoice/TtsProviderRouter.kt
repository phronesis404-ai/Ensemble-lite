/* SPDX-License-Identifier: GPL-3.0-only */
package app.ensemble.zeekvoice

/**
 * Result of routing a synthesis request across the configured online providers.
 */
data class OnlineRouteOutcome(
    val artifact: TtsAudioFile? = null,
    val usedProvider: TtsProvider? = null,
    val fallbackFrom: TtsProvider? = null,
    val error: Throwable? = null,
)

/**
 * Enforces Zeek's strict provider-routing policy:
 * - Never silently falls back from an online provider to offline/system TTS.
 * - Falls back to the *other online provider* ONLY when [autoFallbackOnline] is explicitly enabled
 *   and the secondary online provider is configured.
 */
object TtsProviderRouter {
    fun candidateOrder(
        selected: TtsProvider,
        autoFallbackOnline: Boolean,
        isSecondaryConfigured: (TtsProvider) -> Boolean,
    ): List<TtsProvider> {
        if (!selected.isOnline) return emptyList()
        if (!autoFallbackOnline) return listOf(selected)
        val otherOnline = when (selected) {
            TtsProvider.EDGE_TTS -> TtsProvider.EIST_TTS
            TtsProvider.EIST_TTS -> TtsProvider.EDGE_TTS
        }
        return if (isSecondaryConfigured(otherOnline)) {
            listOf(selected, otherOnline)
        } else {
            listOf(selected)
        }
    }

    suspend fun synthesizeOnline(
        selected: TtsProvider,
        autoFallbackOnline: Boolean,
        providers: Map<TtsProvider, RemoteTtsProvider>,
        request: TtsSynthesisRequest,
        cache: TtsAudioCache,
    ): OnlineRouteOutcome {
        val candidates = candidateOrder(
            selected = selected,
            autoFallbackOnline = autoFallbackOnline,
            isSecondaryConfigured = { p -> providers[p]?.isConfigured == true },
        )
        if (candidates.isEmpty()) {
            return OnlineRouteOutcome(
                error = TtsProviderException("No online provider selected.", selected),
            )
        }
        var firstError: Throwable? = null
        var lastError: Throwable? = null
        for ((index, target) in candidates.withIndex()) {
            val engine = providers[target]
            if (engine == null) {
                val err = TtsProviderException("${target.displayName} is unavailable.", target)
                if (firstError == null) firstError = err
                lastError = err
                continue
            }
            val key = engine.cacheKeyFor(request)
            val result = cache.getOrSynthesize(
                provider = target,
                cacheKey = key,
                extension = engine.outputExtensionFor(request),
                producer = { tmpFile -> engine.synthesizeToFile(request, tmpFile) },
            )
            val audio = result.getOrNull()
            if (audio != null) {
                return OnlineRouteOutcome(
                    artifact = audio,
                    usedProvider = target,
                    fallbackFrom = if (index > 0) selected else null,
                )
            }
            val err = result.exceptionOrNull()
            if (firstError == null) firstError = err
            lastError = err
        }
        return OnlineRouteOutcome(
            error = if (candidates.size > 1) {
                TtsProviderException(
                    message = buildString {
                        append(firstError?.message ?: "${selected.displayName} failed.")
                        if (lastError != null && lastError !== firstError) {
                            append(" Fallback also failed: ")
                            append(lastError.message)
                        }
                    },
                    provider = selected,
                    cause = firstError ?: lastError,
                )
            } else {
                firstError ?: lastError
            },
        )
    }
}
