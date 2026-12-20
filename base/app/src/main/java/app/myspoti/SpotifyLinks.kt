/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti

import java.net.URLDecoder

/**
 * Parses Spotify links and URIs the way the official Android app accepts them:
 *  - `spotify:track:<id>` / `album` / `playlist` / `artist` / `show` / `episode` / `audiobook` / `user`
 *  - legacy `spotify:user:<userId>:playlist:<id>`
 *  - malformed slash variants (`spotify://track/<id>`, `spotify://open.spotify.com/track/<id>`)
 *  - `https://` or `http://` links on `open.spotify.com`, `spotify.com`, `www.spotify.com`, `play.spotify.com`
 *    (with optional `/intl-xx/` or `/embed/` prefixes)
 *  - Branch content-linking wrappers (`spotify.link/content_linking?...&$deeplink_path=...`)
 */
object SpotifyLinks {
    private val WEB_ITEM = Regex(
        """(?:open\.|www\.|play\.)?spotify\.com/(?:intl-[a-z-]+/)?(?:embed/)?(track|album|playlist|artist|show|episode|audiobook)/([A-Za-z0-9]{22})""",
        RegexOption.IGNORE_CASE,
    )
    private val WEB_USER = Regex(
        """(?:open\.|www\.|play\.)?spotify\.com/(?:intl-[a-z-]+/)?user/([A-Za-z0-9._-]+)(?:[/?#]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val LEGACY_USER_PLAYLIST = Regex(
        """^spotify:user:[^:?#/]+:playlist:([A-Za-z0-9]{22})(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val COLON_ITEM = Regex(
        """^spotify:(track|album|playlist|artist|show|episode|audiobook):([A-Za-z0-9]{22})(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val COLON_USER = Regex(
        """^spotify:user:([A-Za-z0-9._-]+)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val SLASH_ITEM = Regex(
        """^spotify://(track|album|playlist|artist|show|episode|audiobook)/([A-Za-z0-9]{22})(?:[/?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val SLASH_USER = Regex(
        """^spotify://user/([A-Za-z0-9._-]+)(?:[/?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val SLASH_HOST = Regex(
        """^spotify://((?:open\.|www\.|play\.)?spotify\.com/.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val EMBEDDED_KEYS = setOf("\$deeplink_path", "deeplink_path", "\$fallback_url", "\$android_url")

    /**
     * Extracts an embedded Spotify target URL or URI from a Branch content-linking wrapper URL
     * (e.g. `https://spotify.link/content_linking?&$deeplink_path=https://open.spotify.com/...`),
     * or returns null when absent. Only accepts Spotify URLs/URIs.
     */
    fun extractEmbeddedLink(link: String): String? {
        val query = link.substringAfter('?', missingDelimiterValue = "").substringBefore('#')
        if (query.isEmpty()) return null
        val normalized = query.replace("&amp;", "&").replace("\\u0026", "&")
        val pairs = normalized.split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val key = decode(part.substring(0, eq)).lowercase()
            val value = decode(part.substring(eq + 1)).trim()
            if (key in EMBEDDED_KEYS && value.isNotEmpty()) key to value else null
        }
        // Prefer $deeplink_path / deeplink_path over fallback URLs.
        val ordered = pairs.sortedBy { (key, _) ->
            when (key) {
                "\$deeplink_path", "deeplink_path" -> 0
                "\$android_url" -> 1
                else -> 2
            }
        }
        return ordered.firstOrNull { (_, value) -> isSpotifyTarget(value) }?.second
    }

    /** Converts any supported Spotify web URL, Branch wrapper, or `spotify:` URI to a canonical `spotify:<kind>:<id>` URI. */
    fun toSpotifyUri(rawLink: String): String? = toSpotifyUri(rawLink, depth = 0)

    private fun toSpotifyUri(rawLink: String, depth: Int): String? {
        val link = rawLink.trim()
        if (link.isEmpty() || depth > 2) return null
        extractEmbeddedLink(link)?.let { embedded ->
            if (embedded != link) {
                toSpotifyUri(embedded, depth + 1)?.let { return it }
            }
        }
        SLASH_HOST.matchEntire(link)?.let { m ->
            return toSpotifyUri("https://${m.groupValues[1]}", depth + 1)
        }
        LEGACY_USER_PLAYLIST.matchEntire(link)?.let { m ->
            return "spotify:playlist:${m.groupValues[1]}"
        }
        COLON_ITEM.matchEntire(link)?.let { m ->
            return "spotify:${m.groupValues[1].lowercase()}:${m.groupValues[2]}"
        }
        COLON_USER.matchEntire(link)?.let { m ->
            return "spotify:user:${m.groupValues[1]}"
        }
        SLASH_ITEM.matchEntire(link)?.let { m ->
            return "spotify:${m.groupValues[1].lowercase()}:${m.groupValues[2]}"
        }
        SLASH_USER.matchEntire(link)?.let { m ->
            return "spotify:user:${m.groupValues[1]}"
        }
        WEB_ITEM.find(link)?.let { m ->
            return "spotify:${m.groupValues[1].lowercase()}:${m.groupValues[2]}"
        }
        WEB_USER.find(link)?.let { m ->
            return "spotify:user:${m.groupValues[1]}"
        }
        return null
    }

    /**
     * Builds a search query for `MEDIA_PLAY_FROM_SEARCH` when callers omit `SearchManager.QUERY`
     * and populate structured `EXTRA_MEDIA_TITLE` / `EXTRA_MEDIA_ARTIST` / `EXTRA_MEDIA_ALBUM` extras.
     */
    fun buildSearchQuery(
        query: String?,
        title: String? = null,
        artist: String? = null,
        album: String? = null,
    ): String {
        val direct = query?.trim().orEmpty()
        if (direct.isNotEmpty()) return direct
        val primary = listOfNotNull(
            title?.trim()?.takeIf { it.isNotEmpty() },
            artist?.trim()?.takeIf { it.isNotEmpty() },
        )
        if (primary.isNotEmpty()) return primary.joinToString(" ")
        return album?.trim().orEmpty()
    }

    private fun isSpotifyTarget(value: String): Boolean {
        val lower = value.lowercase()
        return lower.startsWith("spotify:") ||
            lower.startsWith("https://open.spotify.com/") ||
            lower.startsWith("http://open.spotify.com/") ||
            lower.startsWith("https://spotify.com/") ||
            lower.startsWith("http://spotify.com/") ||
            lower.startsWith("https://www.spotify.com/") ||
            lower.startsWith("http://www.spotify.com/") ||
            lower.startsWith("https://play.spotify.com/") ||
            lower.startsWith("http://play.spotify.com/")
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
