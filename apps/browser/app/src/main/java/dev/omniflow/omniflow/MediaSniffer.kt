package dev.omniflow.omniflow

import java.net.URI
import java.util.Locale

/**
 * Passive HTTP(S) media candidate collector for one browser tab.
 * No disk/network IO, no remote JavaScript and no direct access to Views.
 * All request callbacks may arrive on WebView worker threads.
 */
class MediaSniffer {
    enum class Source { REQUEST, DOM, PERFORMANCE, PROBE, MANIFEST }
    enum class Status(val label: String) {
        UNVERIFIED("资源未验证"), VERIFIED("有限验证通过"), EXPIRED("链接失效"),
        NEEDS_CONTEXT("需要登录或来源上下文"), WEB_ONLY("网页内部播放地址"),
        ENCRYPTED("标准加密 · 可尝试播放"), PROTECTED("需要解密或授权上下文"), UNSUPPORTED("当前核验或保存不支持")
    }

    data class Candidate(
        val url: String,
        val kind: String,
        val source: Source,
        val safeHeaders: Map<String, String> = emptyMap(),
        val evidence: String = "",
        val status: Status = Status.UNVERIFIED,
        val pageUrl: String = "",
        val contextIdentity: String = "",
        val pageGeneration: Long = 0L,
        val mimeType: String? = null,
        val sizeBytes: Long? = null,
        val durationSeconds: Double? = null,
        val variants: List<BrowserMediaManifest.Variant> = emptyList(),
        val parentId: String? = null,
        val resolution: String? = null,
        val title: String = "",
        val audioTracks: List<BrowserMediaManifest.AudioTrack> = emptyList(),
        val segmentCount: Int? = null,
        val isLive: Boolean? = null,
        val manifestType: String? = null,
        val audioGroupId: String? = null,
        val isAudioTrack: Boolean = false,
        val titleFromMedia: Boolean = false,
        /** Known non-media, unsafe or non-GET evidence blocks trial as well as downloading. */
        val playbackBlocked: Boolean = false,
        /** Scoped to this exact manifest observation; never inherited from related URLs or groups. */
        val aes128SaveEligible: Boolean = false,
        /** Exact incomplete observation only; not inherited from another URL or context. */
        val needsFullReadForSave: Boolean = false,
        /** Validated document which actually observed this resource, not the top-level tab URL. */
        val sourceDocumentUrl: String = "",
        /** DOM player identity scoped to sourceDocumentUrl; descriptive association only. */
        val playerKey: String = "",
        /** Display-only count. Stored request and cache identities always remain independent. */
        val observationCount: Int = 1,
        /** Descriptive element evidence only; never supplies request headers or verification. */
        val audioElementObserved: Boolean = false,
        val videoElementObserved: Boolean = false
    ) {
        val id: String = key(url, contextIdentity)
        // Children must resolve through handoffCandidate so the master retains external audio.
        val canDownload: Boolean = parentId == null && !playbackBlocked && safeHttpUrl(url) != null &&
            (status == Status.VERIFIED || (status == Status.ENCRYPTED && kind == "HLS" && aes128SaveEligible))
        val canHandoff: Boolean get() = canDownload
        // Actual selection must use playbackCandidate, which also checks the current document and collector evidence.
        val canTryPlayback: Boolean = parentId == null && !playbackBlocked && safeHttpUrl(url) != null &&
            !isFragment(url) && kind in setOf("VIDEO", "AUDIO", "HLS", "DASH", "MEDIA") &&
            status != Status.PROTECTED && status != Status.WEB_ONLY
    }

    data class Potential(val url: String, val safeHeaders: Map<String, String>,
        val contextIdentity: String = "", val pageGeneration: Long = 0L) {
        val id: String = key(url, contextIdentity)
    }
    data class Diagnostic(val host: String, val reason: String, val status: Status = Status.UNVERIFIED)
    private val potentials = LinkedHashMap<String, Potential>()
    private val discardedObservations = linkedSetOf<String>()
    private val diagnostics = LinkedHashMap<String, Diagnostic>()

    private val candidates = LinkedHashMap<String, Candidate>()
    private data class SourceEvidence(val documentUrl: String, val playerKey: String)
    private val sources = LinkedHashMap<String, SourceEvidence>()
    private val fragments = linkedSetOf<String>()
    private val fragmentUrlKeys = linkedSetOf<String>()
    private val protectedUrls = linkedSetOf<String>()
    private val encryptedUrls = linkedSetOf<String>()
    private val nonGetUrls = linkedSetOf<String>()
    private val performanceIds = linkedSetOf<String>()
    private var nonGetOverflow = false
    private data class Attempt(val sequence: Long, val state: Status)
    private val attempted = LinkedHashMap<String, Attempt>()
    private var attemptSequence = 0L
    @Volatile private var epoch = 0L
    private var page = ""
    private var pageTitle = ""

    fun generation(): Long = epoch

    @Synchronized
    fun beginPage(pageUrl: String): Long {
        epoch++
        candidates.clear(); potentials.clear(); diagnostics.clear(); fragments.clear(); protectedUrls.clear(); sources.clear()
        discardedObservations.clear()
        encryptedUrls.clear()
        fragmentUrlKeys.clear(); nonGetUrls.clear(); performanceIds.clear(); nonGetOverflow = false
        attempted.clear(); attemptSequence = 0L
        page = safeHttpUrl(pageUrl).orEmpty()
        pageTitle = ""
        return epoch
    }

    @Synchronized
    fun clear() {
        beginPage("")
    }

    /** Revoke only this observed main-navigation context; unrelated GET subresources remain intact. */
    @Synchronized internal fun discardObservation(url: String, contextIdentity: String, generation: Long) {
        if (generation != epoch) return
        val id = key(url.substringBefore('#'), contextIdentity)
        val removedCandidate = candidates.remove(id)
        val removedPotential = potentials.remove(id)
        if (removedCandidate != null || removedPotential != null) {
            sources.remove(id); attempted.remove(id); diagnostics.remove(id)
            if (discardedObservations.size < MAX_CANDIDATES + MediaProbePolicy.MAX_PENDING_REQUESTS) discardedObservations += id
        }
    }

    /** The caller must validate frame ownership before binding this already-observed resource. */
    @Synchronized
    fun observeSource(url: String, contextIdentity: String, generation: Long,
        sourceDocumentUrl: String, playerKey: String = ""): Boolean {
        if (generation != epoch || playerKey.length > 256 || playerKey.any { it < ' ' || it == '\u007f' }) return false
        val document = safeHttpUrl(sourceDocumentUrl) ?: return false
        val id = key(url.substringBefore('#'), contextIdentity)
        val candidate = candidates[id]
        if (candidate == null && id !in potentials) return false
        if (id !in sources && sources.size >= MAX_CANDIDATES + MediaProbePolicy.MAX_PENDING_REQUESTS) {
            sources.keys.removeAll { it !in candidates && it !in potentials }
            if (sources.size >= MAX_CANDIDATES + MediaProbePolicy.MAX_PENDING_REQUESTS) return false
        }
        val previous = sources[id]
        if (previous != null && (previous.documentUrl != document ||
            (previous.playerKey.isNotEmpty() && playerKey.isNotEmpty() && previous.playerKey != playerKey))) return false
        val evidence = SourceEvidence(document, playerKey.ifEmpty { previous?.playerKey.orEmpty() })
        if (previous == evidence) return false
        sources[id] = evidence
        if (candidate != null) candidates[id] = candidate.copy(sourceDocumentUrl = document, playerKey = evidence.playerKey)
        return true
    }

    /**
     * Request callbacks only collect evidence. The bounded probe controller decides
     * when to verify these already-observed, media-looking GET requests.
     */
    @Synchronized
    fun observePotentialRequest(
        url: String, mainFrame: Boolean, method: String,
        safeHeaders: Map<String, String> = emptyMap(),
        contextIdentity: String = "", expectedGeneration: Long = generation()
    ): Boolean {
        if (expectedGeneration != epoch || potentials.size >= MediaProbePolicy.MAX_PENDING_REQUESTS) return false
        MediaProbePolicy.potentialUri(url, method, mainFrame) ?: return false
        val safe = url.substringBefore('#')
        val id = key(safe, contextIdentity)
        if (id in fragments || potentials.containsKey(id)) {
            return false
        }
        potentials[id] = Potential(safe, MediaRequestContext.safeHeaders(safeHeaders), contextIdentity, epoch)
        return true
    }

    /** ResourceTiming omits methods. A native non-GET observation must prevent replay of its hint. */
    @Synchronized
    fun observeRequestMethod(url: String, method: String, expectedGeneration: Long = generation()): Boolean {
        if (expectedGeneration != epoch || method.equals("GET", true)) return false
        val resource = BrowserDynamicMediaSources.resource(url) ?: return false
        if (nonGetUrls.size < BrowserDynamicMediaSources.MAX_NON_GET_URLS) nonGetUrls += resource.url
        else if (resource.url !in nonGetUrls) nonGetOverflow = true
        var changed = false
        for ((id, candidate) in candidates.toMap()) {
            if (candidate.source == Source.PERFORMANCE && candidate.status != Status.PROTECTED && performanceBlocked(candidate.url)) {
                candidates[id] = candidate.copy(status = Status.UNSUPPORTED, playbackBlocked = true,
                    evidence = if (nonGetOverflow) "请求方式记录已达上限，暂不核验资源记录中的地址" else
                        "资源记录未包含请求方式；已观察到非 GET 请求，不核验此地址")
                changed = true
            }
        }
        return changed
    }

    /** Accept only bounded media-shaped history hints; never associate these with a blob element. */
    @Synchronized
    fun observePerformance(url: String, safeHeaders: Map<String, String> = emptyMap(),
        contextIdentity: String = "", expectedGeneration: Long = generation()): Boolean {
        if (expectedGeneration != epoch) return false
        val resource = BrowserDynamicMediaSources.resource(url) ?: return false
        val safe = resource.url
        if (performanceBlocked(safe) || safe in protectedUrls || knownHistoryFragment(safe)) return false
        // Native request/DOM evidence is stronger. Do not duplicate it or copy headers across contexts.
        if (candidates.values.any { it.url == safe } || potentials.values.any { it.url == safe }) return false
        val id = key(safe, contextIdentity)
        if (id in fragments) return false
        if (id in discardedObservations) return false
        if (performanceIds.size >= BrowserDynamicMediaSources.MAX_HISTORY_RESOURCES) return false
        val changed = record(safe, resource.kind, Source.PERFORMANCE, safeHeaders, contextIdentity, expectedGeneration)
        if (changed) {
            performanceIds += id
            candidates[id] = candidates.getValue(id).copy(
                evidence = "网页资源记录中的媒体地址；格式与可用性待核验，未与网页内部地址建立关联")
        }
        return changed
    }

    private fun performanceBlocked(url: String): Boolean = nonGetOverflow || url in nonGetUrls

    private fun knownHistoryFragment(url: String): Boolean = MediaRequestContext.sha256(url) in fragmentUrlKeys

    private fun blockedPerformance(id: String, url: String): Boolean =
        (candidates[id]?.source == Source.PERFORMANCE || (candidates[id] == null && id in performanceIds)) &&
            (performanceBlocked(url) || knownHistoryFragment(url))

    @Synchronized
    fun canProbe(url: String, contextIdentity: String, expectedGeneration: Long): Boolean {
        if (expectedGeneration != epoch) return false
        val safe = safeHttpUrl(url) ?: return false
        val id = key(safe, contextIdentity)
        val candidate = candidates[id]
        if (candidate == null && id !in potentials) return false
        return allowedKnownCandidate(id, safe, candidate?.status ?: attempted[id]?.state)
    }

    @Synchronized
    fun canProbeForSave(url: String, contextIdentity: String, expectedGeneration: Long): Boolean {
        if (expectedGeneration != epoch) return false
        val safe = safeHttpUrl(url) ?: return false
        val id = key(safe, contextIdentity)
        val candidate = candidates[id] ?: return false
        if (candidate.playbackBlocked) return false
        val state = if (candidate.status == Status.UNSUPPORTED && candidate.kind == "HLS" &&
            candidate.needsFullReadForSave) Status.UNVERIFIED else candidate.status
        if (state !in setOf(Status.UNVERIFIED, Status.ENCRYPTED)) return false
        return allowedKnownCandidate(id, safe, state)
    }

    /** Only called under this collector's lock for URLs validated at collection time. */
    private fun allowedKnownCandidate(id: String, url: String, state: Status?): Boolean =
        url !in protectedUrls && id !in fragments && !blockedPerformance(id, url) &&
            state != Status.PROTECTED && state != Status.WEB_ONLY && state != Status.UNSUPPORTED

    @Synchronized
    fun probeTargets(): List<Potential> {
        val ordered = LinkedHashMap<String, Potential>()
        for (entry in rankedSnapshot()) {
            if (entry.status !in setOf(Status.VERIFIED, Status.ENCRYPTED) && allowedKnownCandidate(entry.id, entry.url, entry.status)) {
                ordered[entry.id] = Potential(entry.url, entry.safeHeaders, entry.contextIdentity, epoch)
            }
        }
        for ((id, candidate) in potentials) {
            val state = candidates[id]?.status ?: attempted[id]?.state
            if (state !in setOf(Status.VERIFIED, Status.ENCRYPTED) && allowedKnownCandidate(id, candidate.url, state))
                ordered.putIfAbsent(id, candidate)
        }
        // Failed unknown URLs used to occupy the same first 12 slots forever. Always advance
        // through unseen evidence before allowing a later explicit scan to retry old failures.
        val unseen = ordered.filterKeys { it !in attempted }.values
        if (unseen.isNotEmpty()) return unseen.take(MediaProbePolicy.MAX_PROBES_PER_SCAN)
        return ordered.entries.sortedBy { attempted[it.key]?.sequence ?: Long.MIN_VALUE }
            .take(MediaProbePolicy.MAX_PROBES_PER_SCAN).map { it.value }
    }

    @Synchronized
    fun diagnostics(): List<Diagnostic> = diagnostics.values.toList()

    @Synchronized
    fun observeProbeResult(url: String, result: MediaProbePolicy.Result,
        contextIdentity: String = "", expectedGeneration: Long = generation()): Boolean {
        val safe = safeHttpUrl(url) ?: return false
        if (expectedGeneration != epoch) return false
        val id = key(safe, contextIdentity)
        if (id in fragments || id in discardedObservations) return false
        val potential = potentials[id]
        val existing = candidates[id]
        if (existing?.status == Status.PROTECTED || safe in protectedUrls || blockedPerformance(id, safe)) return false
        val manifest = result.manifest
        val resultState = when {
            manifest?.protectedContent == true -> Status.PROTECTED
            result.state == Status.PROTECTED -> Status.PROTECTED
            manifest?.supported == false || result.state == Status.UNSUPPORTED -> Status.UNSUPPORTED
            manifest?.standardEncryption == true -> Status.ENCRYPTED
            result.state != Status.VERIFIED -> result.state
            safe in encryptedUrls || existing?.status == Status.ENCRYPTED -> Status.ENCRYPTED
            else -> result.state
        }
        if (id !in attempted && attempted.size >= MAX_CANDIDATES + MediaProbePolicy.MAX_PENDING_REQUESTS) {
            val oldest = attempted.entries.minByOrNull { it.value.sequence }?.key
            if (oldest != null) attempted.remove(oldest)
        }
        attempted[id] = Attempt(++attemptSequence, resultState)
        // An observed media-shaped GET can require cookies before revealing its type.
        // Keep that specific clue selectable without promoting arbitrary 401/403 pages.
        val contextualPotential = existing == null && result.kind == null && result.state == Status.NEEDS_CONTEXT &&
            potential != null && !knownHistoryFragment(safe)
        if (result.kind == null && !contextualPotential) {
            if (diagnostics.size < MediaProbePolicy.MAX_PROBES_PER_SCAN) {
                val host = try { URI(safe).host.orEmpty() } catch (_: Exception) { "" }
                diagnostics[id] = Diagnostic(host, result.evidence, resultState)
            }
            if (existing != null) candidates[id] = existing.copy(status = resultState, evidence = result.evidence, aes128SaveEligible = false,
                needsFullReadForSave = false,
                playbackBlocked = existing.playbackBlocked || result.state == Status.UNSUPPORTED)
            return false
        }
        val kind = result.kind ?: existing?.kind ?: "MEDIA"
        val label = result.evidence +
            (if (result.playlistType.isNotEmpty()) " · " + result.playlistType else "") +
            (if (contextualPotential) "；已观察到疑似媒体 GET 请求，实际格式和可播放性尚未确认" else "")
        if (existing == null && candidates.size >= MAX_CANDIDATES) return false
        candidates[id] = Candidate(
            safe, kind, existing?.source ?: if (potential != null) Source.REQUEST else Source.PROBE,
            existing?.safeHeaders ?: potential?.safeHeaders ?: emptyMap(), label,
            resultState, page, contextIdentity, epoch,
            if (contextualPotential) existing?.mimeType else result.mimeType, result.sizeBytes,
            if (manifest != null) manifest.durationSeconds else existing?.durationSeconds,
            manifest?.variants.orEmpty(), existing?.parentId, existing?.resolution,
            title = existing?.title ?: pageTitle,
            audioTracks = manifest?.audioTracks.orEmpty(), segmentCount = manifest?.segmentCount,
            isLive = manifest?.isLive, manifestType = manifest?.type,
            audioGroupId = existing?.audioGroupId, isAudioTrack = existing?.isAudioTrack ?: false,
            titleFromMedia = existing?.titleFromMedia ?: false,
            playbackBlocked = existing?.playbackBlocked ?: false,
            aes128SaveEligible = resultState == Status.ENCRYPTED && result.kind == "HLS" && manifest?.aes128SaveEligible == true,
            needsFullReadForSave = resultState == Status.UNSUPPORTED && result.kind == "HLS" && manifest?.needsFullReadForSave == true,
            sourceDocumentUrl = existing?.sourceDocumentUrl ?: sources[id]?.documentUrl.orEmpty(),
            playerKey = existing?.playerKey ?: sources[id]?.playerKey.orEmpty(),
            audioElementObserved = existing?.audioElementObserved ?: false,
            videoElementObserved = existing?.videoElementObserved ?: false
        )
        if (resultState == Status.PROTECTED || resultState == Status.ENCRYPTED) {
            if (resultState == Status.PROTECTED) protectedUrls += safe else encryptedUrls += safe
            for ((candidateId, candidate) in candidates.toMap()) {
                if (candidate.status != Status.PROTECTED &&
                    (candidate.url == safe || candidateId == existing?.parentId || candidate.parentId == id))
                    candidates[candidateId] = candidate.copy(status = resultState,
                        aes128SaveEligible = candidate.aes128SaveEligible && resultState != Status.PROTECTED,
                        needsFullReadForSave = candidate.needsFullReadForSave && resultState != Status.PROTECTED,
                        evidence = if (candidateId == id || resultState == Status.PROTECTED) result.evidence else
                            "该资源或同组清单声明标准 AES-128；保存需要检查当前清单与配套 Media 能力")
            }
        }
        diagnostics.remove(id)
        if (manifest != null) {
            for (fragment in manifest.segmentUrls) {
                val fragmentId = key(fragment, contextIdentity)
                if (fragmentId == id) continue
                fragments += fragmentId
                if (BrowserDynamicMediaSources.resource(fragment) != null)
                    fragmentUrlKeys += MediaRequestContext.sha256(fragment)
                // A history hint lacks the stronger context evidence of an actual GET or DOM element.
                // Drop matching history-only initialization files in any context once identified as fragments.
                val historyFragments = candidates.values.filter { it.source == Source.PERFORMANCE && it.url == fragment }
                for (historyFragment in historyFragments) {
                    candidates.remove(historyFragment.id); potentials.remove(historyFragment.id)
                    attempted.remove(historyFragment.id)
                }
                candidates.remove(fragmentId); potentials.remove(fragmentId)
                attempted.remove(fragmentId)
            }
            for (variant in manifest.variants) {
                val variantId = key(variant.url, contextIdentity)
                val previous = candidates[variantId]
                if (previous == null && candidates.size >= MAX_CANDIDATES) break
                val inheritedState = when (resultState) {
                    Status.PROTECTED, Status.ENCRYPTED -> resultState
                    else -> Status.UNVERIFIED
                }
                if (variantId == id || hasAncestor(id, variantId)) continue
                candidates[variantId] = previous?.copy(parentId = previous.parentId ?: id, resolution = variant.resolution,
                    audioGroupId = variant.audioGroupId,
                    status = when {
                        previous.status == Status.PROTECTED -> previous.status
                        inheritedState == Status.PROTECTED || inheritedState == Status.ENCRYPTED -> inheritedState
                        else -> previous.status
                    })
                    ?: Candidate(variant.url, "HLS", Source.MANIFEST,
                        MediaRequestContext.forRedirect(result.effectiveHeaders,
                            result.finalUrl ?: safe, variant.url),
                        "主清单声明的清晰度；尚未验证该子清单", inheritedState,
                        page, contextIdentity, epoch, "application/vnd.apple.mpegurl", parentId = id,
                        resolution = variant.resolution, title = pageTitle, audioGroupId = variant.audioGroupId,
                        sourceDocumentUrl = candidates[id]?.sourceDocumentUrl.orEmpty(), playerKey = candidates[id]?.playerKey.orEmpty())
            }
            for (audio in manifest.audioTracks) {
                val audioUrl = audio.url ?: continue
                val audioId = key(audioUrl, contextIdentity)
                if (audioId == id || hasAncestor(id, audioId)) continue
                val previous = candidates[audioId]
                if (previous == null && candidates.size >= MAX_CANDIDATES) break
                val state = when {
                    previous?.status == Status.PROTECTED || resultState == Status.PROTECTED -> Status.PROTECTED
                    resultState == Status.ENCRYPTED -> Status.ENCRYPTED
                    else -> previous?.status ?: Status.UNVERIFIED
                }
                candidates[audioId] = previous?.copy(parentId = previous.parentId ?: id,
                    audioGroupId = audio.groupId, isAudioTrack = true, status = state)
                    ?: Candidate(audioUrl, "HLS", Source.MANIFEST,
                        MediaRequestContext.forRedirect(result.effectiveHeaders, result.finalUrl ?: safe, audioUrl),
                        "主清单声明的独立音轨；尚未验证该音轨清单", state,
                        page, contextIdentity, epoch, "application/vnd.apple.mpegurl", parentId = id,
                        title = pageTitle, audioGroupId = audio.groupId, isAudioTrack = true,
                        sourceDocumentUrl = candidates[id]?.sourceDocumentUrl.orEmpty(), playerKey = candidates[id]?.playerKey.orEmpty())
            }
        }
        propagateProtection()
        return true
    }

    /** Exact duplicate URLs share a display row only; explicit manifest references still own their children. */
    @Synchronized
    fun groupedSnapshot(): List<Candidate> = BrowserMediaRouting.grouped(visibleRoots()) { playbackCandidate(it.id) != null }

    private fun visibleRoots(): List<Candidate> = rankedSnapshot().filter { entry ->
        val parent = entry.parentId?.let(candidates::get)
        parent == null || parent.contextIdentity != entry.contextIdentity || parent.pageGeneration != epoch
    }

    /** Resolve a stale display row without borrowing another request's authentication context. */
    @Synchronized
    fun displayCandidate(id: String, expectedGeneration: Long = generation()): Candidate? {
        if (expectedGeneration != epoch) return null
        val selected = handoffCandidate(id) ?: return null
        return BrowserMediaRouting.display(selected, visibleRoots()) { playbackCandidate(it.id, expectedGeneration) != null }
    }

    /** A bounded default failover queue. Each returned entry still owns its original ID and headers. */
    @Synchronized
    fun automaticPlaybackCandidates(id: String, expectedGeneration: Long = generation()): List<Candidate> {
        val displayed = displayCandidate(id, expectedGeneration) ?: return emptyList()
        val selected = playbackCandidate(displayed.id, expectedGeneration) ?: return emptyList()
        val roots = visibleRoots()
        val playable = roots.filter { !it.isAudioTrack && playbackCandidate(it.id, expectedGeneration)?.id == it.id }
        return BrowserMediaRouting.automatic(selected, playable, candidates.values.toList()).map { BrowserMediaRouting.metadata(it, roots) }
    }

    /** Return the authoritative master even when it is blocked, so callers can show its real state. */
    @Synchronized
    fun handoffCandidate(id: String): Candidate? {
        var current = candidates[id] ?: return null
        val seen = hashSetOf<String>()
        while (current.parentId != null) {
            if (!seen.add(current.id)) return null
            val parent = candidates[current.parentId] ?: return null
            if (parent.contextIdentity != current.contextIdentity || parent.pageGeneration != epoch) return null
            current = parent
        }
        return current.takeIf { it.pageGeneration == epoch }
    }

    /** A playback attempt is distinct from successful probe/download eligibility. */
    @Synchronized
    fun playbackCandidate(id: String, expectedGeneration: Long = generation()): Candidate? {
        if (expectedGeneration != epoch) return null
        val selected = candidates[id] ?: return null
        if (selected.pageGeneration != epoch || selected.id in fragments || knownHistoryFragment(selected.url) ||
            selected.url in protectedUrls || blockedPerformance(selected.id, selected.url)) return null
        val candidate = handoffCandidate(id) ?: return null
        if (!candidate.canTryPlayback || candidate.id in fragments || knownHistoryFragment(candidate.url) ||
            candidate.url in protectedUrls || blockedPerformance(candidate.id, candidate.url)) return null
        return candidate
    }

    private fun hasAncestor(id: String, possibleAncestor: String): Boolean {
        var next = candidates[id]?.parentId
        val seen = hashSetOf<String>()
        while (next != null && seen.add(next)) {
            if (next == possibleAncestor) return true
            next = candidates[next]?.parentId
        }
        return false
    }

    private fun propagateProtection() {
        // Include sibling and shared-audio relationships: no verified child may reopen a protected group.
        repeat(MAX_CANDIDATES) {
            var changed = false
            for ((id, parent) in candidates.toMap()) {
                val related = (parent.variants.map { it.url } + parent.audioTracks.mapNotNull { it.url })
                    .map { key(it, parent.contextIdentity) }.toSet() +
                    candidates.values.filter { it.parentId == id }.map { it.id }
                val protection = when {
                    parent.status == Status.PROTECTED || related.any { candidates[it]?.status == Status.PROTECTED } -> Status.PROTECTED
                    parent.status == Status.ENCRYPTED || related.any { candidates[it]?.status == Status.ENCRYPTED } -> Status.ENCRYPTED
                    else -> null
                }
                if (protection != null) {
                    for (member in related + id) {
                        val item = candidates[member] ?: continue
                        if (item.status != protection && item.status != Status.PROTECTED) {
                            candidates[member] = item.copy(status = protection,
                                aes128SaveEligible = item.aes128SaveEligible && protection != Status.PROTECTED,
                                needsFullReadForSave = item.needsFullReadForSave && protection != Status.PROTECTED,
                                evidence = if (protection == Status.PROTECTED)
                                    "该资源关联的清单组含解密或授权声明；当前播放器未接入所需上下文，请在网页播放"
                                else "该资源关联的清单组包含标准 AES-128；关联状态不代表当前清单已满足保存条件")
                            changed = true
                        }
                    }
                }
            }
            if (!changed) return
        }
    }

    @Synchronized
    fun setPageTitle(title: String) {
        pageTitle = cleanTitle(title)
        for ((id, entry) in candidates.toMap()) {
            if (!entry.titleFromMedia) candidates[id] = entry.copy(title = pageTitle)
        }
    }

    /** DOM metadata is descriptive evidence only; it never changes verification or protection. */
    @Synchronized
    fun observeDomMetadata(url: String, title: String, width: Int, height: Int,
        contextIdentity: String = "", expectedGeneration: Long = generation()): Boolean {
        if (expectedGeneration != epoch) return false
        val entry = candidates[key(url.substringBefore('#'), contextIdentity)] ?: return false
        val mediaTitle = cleanTitle(title)
        val dimensions = if (width in 1..65535 && height in 1..65535) "${width}x${height}" else null
        val updated = entry.copy(title = mediaTitle.ifBlank { entry.title },
            titleFromMedia = entry.titleFromMedia || mediaTitle.isNotBlank(), resolution = entry.resolution ?: dimensions)
        if (updated == entry) return false
        candidates[entry.id] = updated
        return true
    }

    @Synchronized
    fun snapshot(): List<Candidate> = candidates.values.toList()

    @Synchronized
    fun candidateCount(): Int = candidates.size

    @Synchronized
    fun rankedSnapshot(): List<Candidate> = candidates.values.sortedByDescending { entry ->
        val kind = when (entry.kind) {
            "HLS" -> 120
            "DASH" -> 115
            "VIDEO" -> 80
            "AUDIO" -> 40
            else -> 0
        }
        kind + (if (entry.parentId == null) 100 else 0) + (if (entry.manifestType == "MASTER") 100 else 0) +
            (if (entry.evidence.isNotEmpty()) 30 else 0) +
            (if (entry.source == Source.DOM) 10 else 0)
    }

    /** Only media-looking request paths qualify; do not collect every subresource. */
    fun observeRequest(
        url: String,
        isMainFrame: Boolean,
        safeHeaders: Map<String, String> = emptyMap(),
        acceptHeader: String? = null,
        contextIdentity: String = "", expectedGeneration: Long = generation()
    ): Boolean {
        if (expectedGeneration != epoch) return false
        val uri = httpUri(url) ?: return false
        val extension = pathExtension(uri)
        val detected = kindForExtension(extension)
        if (isFragmentExtension(extension) || (isMainFrame && detected == null)) return false
        val kind = detected ?: kindFromAccept(acceptHeader) ?: return false
        return record(url.substringBefore('#'), kind, Source.REQUEST, safeHeaders, contextIdentity, expectedGeneration)
    }

    /** URLs come solely from user-triggered video/audio/source DOM inspection. */
    fun observeDom(
        url: String, hint: String, safeHeaders: Map<String, String> = emptyMap(),
        contextIdentity: String = "", expectedGeneration: Long = generation()
    ): Boolean {
        if (expectedGeneration != epoch) return false
        if (hint !in domHints) return false
        if (url.startsWith("blob:")) return recordWebOnly(url, contextIdentity, expectedGeneration, hint == "protected")
        val uri = httpUri(url) ?: return false
        val extension = pathExtension(uri)
        if (isFragmentExtension(extension)) return false
        val extensionKind = kindForExtension(extension)
        // An audio element can use an MP4/WebM container. Keep its positive audio
        // hint without changing the transport kind of an adaptive manifest.
        val kind = when {
            extensionKind == "HLS" -> "HLS"
            extensionKind == "DASH" -> "DASH"
            hint == "hls" -> "HLS"
            hint == "dash" -> "DASH"
            hint == "audio" -> "AUDIO"
            else -> extensionKind ?: "VIDEO"
        }
        val safe = url.substringBefore('#')
        val changed = record(safe, kind, Source.DOM, safeHeaders, contextIdentity, expectedGeneration,
            audioElement = hint == "audio", videoElement = hint == "video" || hint == "source")
        if (hint == "protected") markProtected(safe, expectedGeneration)
        return changed
    }

    @Synchronized
    private fun recordWebOnly(raw: String, contextIdentity: String, expectedGeneration: Long, protected: Boolean): Boolean {
        if (expectedGeneration != epoch || raw.length > MAX_URL_LENGTH) return false
        val id = key(raw, contextIdentity)
        if (protected) {
            // A blob cannot be mapped to unrelated requests merely because they share a page.
            markProtected(raw, expectedGeneration)
        }
        if (id in candidates) return false
        if (candidates.size >= MAX_CANDIDATES) {
            if (!protected) return false
            // Keep explicit protection evidence visible without changing unrelated candidates' state.
            val replace = candidates.values.lastOrNull { it.status != Status.PROTECTED } ?: return false
            candidates.remove(replace.id)
        }
        candidates[id] = Candidate(raw, "WEB", Source.DOM, evidence =
            if (protected || raw in protectedUrls) "此网页播放器已关联 MediaKeys 解密组件；内部地址需保留在原网页，不据此标记同页其他资源" else
                "blob/MSE 是网页内部播放地址，不能直接导出；同页其他资源将独立核验，不自动视为同一视频",
            status = if (protected || raw in protectedUrls) Status.PROTECTED else Status.WEB_ONLY,
            pageUrl = page, contextIdentity = contextIdentity, pageGeneration = epoch, title = pageTitle)
        return true
    }

    @Synchronized
    private fun markProtected(url: String, expectedGeneration: Long) {
        if (expectedGeneration != epoch) return
        protectedUrls += url
        for ((id, entry) in candidates.toMap()) if (entry.url == url)
            candidates[id] = entry.copy(status = Status.PROTECTED, aes128SaveEligible = false, needsFullReadForSave = false,
                evidence = "此媒体地址对应的网页播放器已关联 MediaKeys 解密组件；当前不交接该地址，其他无关联资源不受影响")
        propagateProtection()
    }

    @Synchronized
    private fun record(
        url: String, kind: String, source: Source, safeHeaders: Map<String, String>,
        contextIdentity: String, expectedGeneration: Long,
        audioElement: Boolean = false, videoElement: Boolean = false
    ): Boolean {
        if (expectedGeneration != epoch) return false
        val id = key(url, contextIdentity)
        if (id in fragments) return false
        if (source == Source.REQUEST) discardedObservations.remove(id)
        val existing = candidates[id]
        if (existing != null && source != Source.DOM && !(source == Source.REQUEST && existing.source != Source.REQUEST) &&
            (existing.safeHeaders.isNotEmpty() || safeHeaders.isEmpty())) return false
        val headers = MediaRequestContext.safeHeaders(safeHeaders)
        if (existing != null) {
            // DOM adds player metadata, but a native request remains the authoritative request context.
            if (source == Source.DOM || source == Source.REQUEST || (existing.safeHeaders.isEmpty() && safeHeaders.isNotEmpty())) {
                val hasAudioElement = existing.audioElementObserved || audioElement
                val hasVideoElement = existing.videoElementObserved || videoElement
                val effectiveKind = if ((source == Source.DOM && existing.source == Source.REQUEST &&
                    kind in setOf("AUDIO", "VIDEO", "MEDIA")) ||
                    existing.status == Status.VERIFIED ||
                    (existing.kind in setOf("HLS", "DASH") && kind in setOf("VIDEO", "AUDIO"))) existing.kind else kind
                val descriptiveKind = if (existing.source != Source.REQUEST && source != Source.REQUEST &&
                    hasAudioElement && hasVideoElement && effectiveKind in setOf("AUDIO", "VIDEO", "MEDIA"))
                    detectKind(url) ?: "MEDIA" else effectiveKind
                val effectiveSource = when {
                    source == Source.REQUEST || existing.source == Source.REQUEST -> Source.REQUEST
                    source == Source.DOM -> source
                    else -> existing.source
                }
                val effectiveHeaders = if (source == Source.DOM && existing.source == Source.REQUEST) existing.safeHeaders
                    else if (headers.isNotEmpty()) headers else existing.safeHeaders
                if (existing.kind != descriptiveKind || existing.source != effectiveSource || existing.safeHeaders != effectiveHeaders ||
                    existing.audioElementObserved != hasAudioElement || existing.videoElementObserved != hasVideoElement)
                    candidates[id] = existing.copy(kind = descriptiveKind, source = effectiveSource, safeHeaders = effectiveHeaders,
                        aes128SaveEligible = existing.aes128SaveEligible && existing.safeHeaders == effectiveHeaders && existing.kind == descriptiveKind,
                        needsFullReadForSave = existing.needsFullReadForSave && existing.safeHeaders == effectiveHeaders && existing.kind == descriptiveKind,
                        audioElementObserved = hasAudioElement, videoElementObserved = hasVideoElement)
            }
            return false
        }
        if (candidates.size >= MAX_CANDIDATES) return false
        val relatedEvidence = candidates.values.firstOrNull { it.url == url &&
            (it.status == Status.PROTECTED || it.status == Status.ENCRYPTED) }?.evidence
        candidates[id] = Candidate(url, kind, source, headers,
            evidence = relatedEvidence ?: when (url) {
                in protectedUrls -> "该媒体地址已观察到解密或授权声明；当前播放器未接入所需上下文"
                in encryptedUrls -> "该媒体地址已观察到标准 AES-128；当前上下文仍需单独检查保存条件"
                else -> ""
            },
            status = when (url) {
                in protectedUrls -> Status.PROTECTED
                in encryptedUrls -> Status.ENCRYPTED
                else -> Status.UNVERIFIED
            }, pageUrl = page,
            contextIdentity = contextIdentity, pageGeneration = epoch, title = pageTitle,
            audioElementObserved = audioElement, videoElementObserved = videoElement)
        return true
    }

    companion object {
        const val MAX_CANDIDATES = 40
        const val MAX_URL_LENGTH = 2048
        private val domHints = setOf("video", "audio", "source", "hls", "dash", "protected", "blob")
        private fun key(url: String, context: String): String = MediaRequestContext.sha256(url + "\u0000" + context)
        private fun cleanTitle(value: String): String = value.filter { it >= ' ' && it != '\u007f' }.trim().take(160)
        private val extensions = mapOf(
            "m3u8" to "HLS",
            "mpd" to "DASH",
            "mp4" to "VIDEO",
            "m4v" to "VIDEO",
            "webm" to "VIDEO",
            "mp3" to "AUDIO",
            "m4a" to "AUDIO",
            "aac" to "AUDIO",
            "ogg" to "AUDIO",
            "oga" to "AUDIO",
            "wav" to "AUDIO",
            "flac" to "AUDIO",
            "opus" to "AUDIO"
        )

        /** Exact MIME evidence only; generic wildcards are not server format proof. */
        fun kindForMimeType(value: String?): String? = when (
            value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        ) {
            "application/vnd.apple.mpegurl", "application/x-mpegurl", "application/mpegurl",
            "audio/mpegurl", "audio/x-mpegurl" -> "HLS"
            "application/dash+xml" -> "DASH"
            "video/mp4", "video/webm", "video/quicktime" -> "VIDEO"
            "audio/mpeg", "audio/mp3", "audio/x-mp3", "audio/mp4", "audio/x-m4a",
            "audio/aac", "audio/aacp", "audio/x-aac", "audio/ogg", "audio/opus",
            "audio/flac", "audio/x-flac", "audio/webm", "audio/wav", "audio/wave",
            "audio/x-wav", "audio/vnd.wave" -> "AUDIO"
            else -> null
        }

        /** Strict scheme/host validation; userinfo and fragment are not forwarded. */
        fun safeHttpUrl(raw: String): String? {
            return httpUri(raw)?.let { raw.substringBefore('#') }
        }

        /** Shared validation avoids reparsing the same URL within each observation/policy check. */
        internal fun httpUri(raw: String): URI? {
            if (raw.length > MAX_URL_LENGTH || raw.isBlank() ||
                raw.any { it <= ' ' || it == '\u007f' }) return null
            return try {
                val uri = URI(raw)
                val scheme = uri.scheme?.lowercase(Locale.ROOT)
                if ((scheme != "https" && scheme != "http") || uri.host.isNullOrBlank() ||
                    uri.rawUserInfo != null || uri.port > 65535 || uri.port == 0 || uri.port < -1) null
                else uri
            } catch (_: Exception) {
                null
            }
        }

        fun detectKind(raw: String): String? {
            val uri = httpUri(raw) ?: return null
            // Never label HLS .ts segments or generic CDN/API requests as a video.
            return kindForExtension(pathExtension(uri))
        }

        internal fun pathExtension(uri: URI): String = uri.path.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
        internal fun kindForExtension(extension: String): String? = extensions[extension]

        private val fragmentExtensions = setOf("ts", "m4s", "m4f", "cmfv", "cmfa", "vtt")
        fun isFragment(raw: String): Boolean {
            val uri = httpUri(raw) ?: return false
            return isFragmentExtension(pathExtension(uri))
        }
        internal fun isFragmentExtension(extension: String): Boolean = extension in fragmentExtensions

        fun kindFromAccept(value: String?): String? {
            val accept = value?.lowercase(Locale.ROOT)?.take(256) ?: return null
            val types = accept.split(',').filterNot { entry ->
                entry.split(';').drop(1).any { parameter ->
                    val pair = parameter.trim().split('=', limit = 2)
                    pair.size == 2 && pair[0].trim() == "q" && pair[1].trim().toDoubleOrNull() == 0.0
                }
            }.map { it.substringBefore(';').trim() }
            val kinds = types.mapNotNull(::kindForMimeType)
            return listOf("HLS", "DASH", "VIDEO", "AUDIO").firstOrNull { it in kinds }
                ?: "AUDIO".takeIf { "audio/*" in types }
        }

        /** Bounded DOM and passive resource-history snapshots; returns a JSON string. */
        val DOM_SCAN_JS = BrowserDynamicMediaSources.SCAN_JS
    }
}
