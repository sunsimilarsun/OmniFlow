package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaHlsScopeTest {
    @Test fun scopeMatchesOnlySameHttpsOriginAndDirectory() {
        val scope = MediaHlsScope.scopeForManifest(
            "https://cdn.example.org/video/ep01/master.m3u8?token=secret")!!
        assertTrue(MediaHlsScope.matches(scope,
            "https://cdn.example.org/video/ep01/chunk01.ts"))
        assertTrue(MediaHlsScope.matches(scope,
            "https://cdn.example.org/video/ep01/720p/playlist.m3u8?sig=private"))
        assertFalse(MediaHlsScope.matches(scope,
            "https://cdn.example.org/video/ep02/chunk01.ts"))
        assertFalse(MediaHlsScope.matches(scope,
            "https://evil.example.org/video/ep01/chunk01.ts"))
        assertFalse(MediaHlsScope.matches(scope,
            "http://cdn.example.org/video/ep01/chunk01.ts"))
        assertFalse(MediaHlsScope.matches(scope,
            "https://cdn.example.org:8443/video/ep01/chunk01.ts"))
    }

    @Test fun rootAndUnsafeScopesNotAuthorized() {
        assertNull(MediaHlsScope.scopeForManifest("https://cdn.example.org/master.m3u8"))
        assertNull(MediaHlsScope.scopeForManifest("http://cdn.example.org/video/master.m3u8"))
        assertNull(MediaHlsScope.scopeForManifest("https://name:pwd@cdn.example.org/video/master.m3u8"))
        assertNull(MediaHlsScope.scopeForManifest("https://cdn.example.org/a/../b/master.m3u8"))
        assertNull(MediaHlsScope.scopeForManifest("https://cdn.example.org/a/%2e%2e/b/master.m3u8"))
        val allowed = MediaHlsScope.scopeForManifest("https://cdn.example.org/a/b/master.m3u8")!!
        assertFalse(MediaHlsScope.matches(allowed,
            "https://cdn.example.org/a/b/%2fother/seg.ts"))
        // Terminal dot-segments are not caught by /../ or /./ substring checks.
        // They must never inherit the playlist's scoped request headers.
        assertFalse(MediaHlsScope.matches(allowed,
            "https://cdn.example.org/a/b/.."))
        assertFalse(MediaHlsScope.matches(allowed,
            "https://cdn.example.org/a/b/."))
        assertFalse(MediaHlsScope.matches(allowed,
            "https://cdn.example.org/a/b/sub/.."))
        assertFalse(MediaHlsScope.matches(allowed,
            "https://cdn.example.org/a/b/sub/."))
        assertNull(MediaHlsScope.scopeForManifest(
            "https://cdn.example.org/a/b/.."))
        assertNull(MediaHlsScope.scopeForManifest(
            "https://cdn.example.org/a/b/."))
        // Ordinary children and nested playlists stay accessible.
        assertTrue(MediaHlsScope.matches(allowed,
            "https://cdn.example.org/a/b/sub/chunk01.ts"))
    }
}
