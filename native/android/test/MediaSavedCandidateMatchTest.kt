package dev.omniflow.omniflow

import org.junit.Assert.*
import org.junit.Test

class MediaSavedCandidateMatchTest {
    @Test fun changedSignedQueryCanOnlySuggestSameLocation() {
        val old = "https://CDN.example.org:443/video/ep1/master.m3u8?sig=old&expires=1"
        assertTrue(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep1/master.m3u8?sig=new&expires=2", old))
        assertTrue(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep1/master.m3u8", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(old, old))
    }

    @Test fun disallowCrossOriginChangedMediaAndUnsafePaths() {
        val old = "https://cdn.example.org/video/ep1/main.mp4?sign=old"
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://other.example.org/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep2/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "http://cdn.example.org/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org:8443/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/video/ep1/%2e%2e/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://person:secret@cdn.example.org/video/ep1/main.mp4?sign=new", old))
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/?sign=new", "https://cdn.example.org/?sign=old"))
    }

    @Test fun noImplicitIdentityAssumptionWhenPathDiffers() {
        assertFalse(MediaSavedCandidateMatch.sameLocationDifferentQuery(
            "https://cdn.example.org/assets/renewed.mp4?token=b",
            "https://cdn.example.org/assets/old.mp4?token=a"))
    }
}
