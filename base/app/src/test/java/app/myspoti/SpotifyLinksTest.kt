/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyLinksTest {
    private val id = "0sNOF9WDwhWunNAHPD3Baj"

    @Test fun parsesStandardAndLocalizedWebLinks() {
        assertEquals("spotify:album:$id", SpotifyLinks.toSpotifyUri("https://open.spotify.com/album/$id"))
        assertEquals("spotify:album:$id", SpotifyLinks.toSpotifyUri("http://open.spotify.com/intl-fr/album/$id?si=abc"))
        assertEquals("spotify:track:$id", SpotifyLinks.toSpotifyUri("https://open.spotify.com/embed/track/$id"))
        assertEquals("spotify:playlist:$id", SpotifyLinks.toSpotifyUri("https://play.spotify.com/playlist/$id"))
        assertEquals("spotify:artist:$id", SpotifyLinks.toSpotifyUri("https://spotify.com/artist/$id"))
        assertEquals("spotify:user:spotify", SpotifyLinks.toSpotifyUri("https://open.spotify.com/user/spotify?si=xyz"))
    }

    @Test fun parsesSpotifySchemeUris() {
        assertEquals("spotify:track:$id", SpotifyLinks.toSpotifyUri("spotify:track:$id"))
        assertEquals("spotify:track:$id", SpotifyLinks.toSpotifyUri("spotify:track:$id?si=123"))
        assertEquals("spotify:playlist:$id", SpotifyLinks.toSpotifyUri("spotify:user:123456:playlist:$id"))
        assertEquals("spotify:user:alice.smith", SpotifyLinks.toSpotifyUri("spotify:user:alice.smith"))
        assertEquals("spotify:album:$id", SpotifyLinks.toSpotifyUri("spotify://album/$id"))
        assertEquals("spotify:track:$id", SpotifyLinks.toSpotifyUri("spotify://open.spotify.com/track/$id?si=1"))
    }

    @Test fun unwrapsBranchContentLinkingUrls() {
        val raw = "https://spotify.link/content_linking?~campaign=com.example&\$deeplink_path=https://open.spotify.com/album/$id&\$fallback_url=https://open.spotify.com/album/$id"
        assertEquals("spotify:album:$id", SpotifyLinks.toSpotifyUri(raw))

        val encoded = "https://spotify.app.link/abc?%24deeplink_path=spotify%3Atrack%3A$id"
        assertEquals("spotify:track:$id", SpotifyLinks.toSpotifyUri(encoded))

        val nonSpotify = "https://spotify.link/content_linking?\$fallback_url=https://evil.example/track/$id"
        assertNull(SpotifyLinks.extractEmbeddedLink(nonSpotify))

        val recursive = "https://spotify.link/content_linking?\$deeplink_path=https://open.spotify.com/?\$deeplink_path=https://open.spotify.com/track/$id"
        assertEquals("spotify:track:$id", SpotifyLinks.toSpotifyUri(recursive))
    }

    @Test fun buildsMediaPlayFromSearchQueryFromFallbackExtras() {
        assertEquals("Daft Punk", SpotifyLinks.buildSearchQuery("Daft Punk", title = "One More Time"))
        assertEquals("One More Time Daft Punk", SpotifyLinks.buildSearchQuery("", title = "One More Time", artist = "Daft Punk"))
        assertEquals("Discovery", SpotifyLinks.buildSearchQuery(null, album = "Discovery"))
        assertEquals("", SpotifyLinks.buildSearchQuery("  "))
    }
}
