package dev.omniflow.omniflow

/** Presentation grouping never supplies playback proof or changes request/cache identity. */
internal object BrowserMediaRouting {
    private fun sameDisplayGroup(a: MediaSniffer.Candidate, b: MediaSniffer.Candidate): Boolean =
        a.id == b.id || (!a.isAudioTrack && !b.isAudioTrack && MediaSniffer.safeHttpUrl(a.url) != null &&
            a.url == b.url && a.pageGeneration == b.pageGeneration && a.pageUrl == b.pageUrl)

    fun grouped(entries: List<MediaSniffer.Candidate>, playable: (MediaSniffer.Candidate) -> Boolean): List<MediaSniffer.Candidate> {
        val groups = mutableListOf<MutableList<MediaSniffer.Candidate>>()
        for (entry in entries) {
            val group = groups.firstOrNull { sameDisplayGroup(entry, it.first()) }
            if (group == null) groups += mutableListOf(entry) else group += entry
        }
        return groups.map { group -> metadata(group.maxByOrNull { preference(it, playable(it)) }!!, group) }
    }

    // Document attribution limits fallback; it must not replace an observed request with synthetic DOM context.
    private fun preference(candidate: MediaSniffer.Candidate, playable: Boolean): Int =
        (if (playable) 10000 else 0) + (if (candidate.status == MediaSniffer.Status.EXPIRED) -5000 else 0) +
            (when (candidate.source) {
                MediaSniffer.Source.REQUEST -> 1000
                MediaSniffer.Source.PROBE -> 700
                MediaSniffer.Source.DOM -> 500
                else -> 0
            }) +
            (if (candidate.status == MediaSniffer.Status.VERIFIED) 100 else 0)

    /** Only unambiguous descriptive metadata may cross a duplicate display group. */
    fun metadata(selected: MediaSniffer.Candidate, entries: List<MediaSniffer.Candidate>): MediaSniffer.Candidate {
        val group = entries.filter { sameDisplayGroup(selected, it) }
        val descriptive = group.filter { it.sourceDocumentUrl == selected.sourceDocumentUrl &&
            (selected.playerKey.isEmpty() || it.playerKey.isEmpty() || it.playerKey == selected.playerKey) }
        val title = descriptive.filter { it.titleFromMedia }.map { it.title }.filter { it.isNotBlank() }.distinct().singleOrNull()
        val resolution = descriptive.mapNotNull { it.resolution }.distinct().singleOrNull()
        val audioDescription = selected.sourceDocumentUrl.isNotEmpty() &&
            descriptive.any { it.audioElementObserved } && descriptive.none { it.videoElementObserved }
        return selected.copy(kind = if (audioDescription && selected.kind in setOf("VIDEO", "MEDIA")) "AUDIO" else selected.kind,
            title = if (!selected.titleFromMedia && title != null) title else selected.title,
            titleFromMedia = selected.titleFromMedia || title != null,
            resolution = selected.resolution ?: resolution, observationCount = group.size.coerceAtLeast(1))
    }

    fun display(selected: MediaSniffer.Candidate, entries: List<MediaSniffer.Candidate>,
        playable: (MediaSniffer.Candidate) -> Boolean): MediaSniffer.Candidate {
        // A request selected earlier remains that exact request, even if another account sees the same URL.
        val upgraded = if (selected.source in setOf(MediaSniffer.Source.DOM, MediaSniffer.Source.PERFORMANCE) &&
            selected.sourceDocumentUrl.isNotEmpty()) entries.filter {
                sameDisplayGroup(selected, it) && it.source == MediaSniffer.Source.REQUEST && playable(it) &&
                    (it.status != MediaSniffer.Status.EXPIRED || selected.status == MediaSniffer.Status.EXPIRED) &&
                    it.sourceDocumentUrl == selected.sourceDocumentUrl &&
                    (selected.playerKey.isEmpty() || it.playerKey.isEmpty() || selected.playerKey == it.playerKey)
            }.singleOrNull() else null
        return metadata(upgraded ?: selected, entries)
    }

    fun automatic(selected: MediaSniffer.Candidate, playable: List<MediaSniffer.Candidate>,
        observed: List<MediaSniffer.Candidate>): List<MediaSniffer.Candidate> {
        if (selected.isAudioTrack) return emptyList()
        val document = selected.sourceDocumentUrl
        if (document.isEmpty()) return listOf(selected)
        val scoped = observed.filter { it.pageGeneration == selected.pageGeneration && it.sourceDocumentUrl == document }
        // A request may inherit only an unambiguous association from the exact URL's DOM evidence.
        fun player(candidate: MediaSniffer.Candidate): String = candidate.playerKey.ifEmpty {
            scoped.filter { it.url == candidate.url }.map { it.playerKey }.filter { it.isNotEmpty() }.distinct().singleOrNull().orEmpty()
        }
        val selectedPlayer = player(selected)
        // A separately observed child URL must not bypass its master's external audio in another context.
        val manifestChildren = observed.flatMap { entry ->
            entry.variants.map { it.url } + entry.audioTracks.mapNotNull { it.url } +
                if (entry.parentId != null || entry.isAudioTrack) listOf(entry.url) else emptyList()
        }.toSet()
        val backups = playable.filter { entry ->
            if (entry.id == selected.id || entry.url == selected.url || entry.parentId != null || entry.isAudioTrack ||
                entry.url in manifestChildren ||
                entry.status == MediaSniffer.Status.EXPIRED || entry.sourceDocumentUrl != document ||
                entry.pageGeneration != selected.pageGeneration) return@filter false
            val entryPlayer = player(entry)
            if (selectedPlayer.isNotEmpty() && entryPlayer.isNotEmpty() && selectedPlayer != entryPlayer) return@filter false
            val samePlayer = selectedPlayer.isNotEmpty() && selectedPlayer == entryPlayer
            // Sharing a page is not evidence of sharing a video. Unassociated URLs
            // remain separate page resources, available through explicit selection.
            samePlayer && mediaClass(entry.kind) == mediaClass(selected.kind)
        }.sortedWith(compareByDescending<MediaSniffer.Candidate> {
            selectedPlayer.isNotEmpty() && player(it) == selectedPlayer
        }.thenByDescending { preference(it, true) })
        return (listOf(selected) + backups).distinctBy { it.url }.take(5)
    }

    private fun mediaClass(kind: String): String = when (kind) {
        "HLS", "DASH", "VIDEO" -> "video"
        else -> kind
    }
}
