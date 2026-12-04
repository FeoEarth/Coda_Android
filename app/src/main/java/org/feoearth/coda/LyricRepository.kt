// SPDX-License-Identifier: AGPL-3.0-or-later
package org.feoearth.coda

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONException
import java.io.IOException

internal data class LyricResolution(val selection: LyricSelection? = null, val failed: Boolean = false)

internal interface LyricResolver {
    suspend fun resolve(request: LyricRequest, refresh: Boolean, update: (LyricSelection) -> Unit): LyricResolution
    suspend fun manualSearch(track: Track, source: LyricSource, query: String): List<LyricHit>
}

internal class LyricRepository(
    private val gateway: LyricGateway,
    private val cache: LyricCache,
    private val local: (Track, String?) -> LocalLyricInputs,
    private val now: () -> Long = System::currentTimeMillis,
    private val connected: () -> Boolean = { true },
) : LyricResolver {
    private val artistNames = mutableMapOf<Long, List<String>>()

    override suspend fun resolve(
        request: LyricRequest, refresh: Boolean, update: (LyricSelection) -> Unit,
    ): LyricResolution {
        val source = request.choice.source
        val track = request.track
        val cached = withContext(Dispatchers.IO) { cache.read(request.cacheKey) }
        var best = cached?.selection
        var hadFailure = false
        best?.let(update)
        if (source == LyricSource.Imported) {
            val document = withContext(Dispatchers.IO) { cache.imported(track.id) }
            return LyricResolution(document?.let { localSelection(source, it, track.duration) })
        }
        if (track.localUri == null && !refresh && cached?.fresh(now()) == true) return LyricResolution(best)
        val localInputs = if (track.localUri != null) runInterruptible(Dispatchers.IO) { local(track, request.folder) }
            else LocalLyricInputs(track, emptyMap())
        val identity = localInputs.track
        val native = LyricSource.native(identity)
        val candidates = ArrayList<LyricSelection>()
        best?.let(candidates::add)

        var fetchedCurrent = false
        suspend fun consider(incoming: List<LyricSelection>) {
            if (incoming.isEmpty()) return
            fetchedCurrent = true
            val selected = withContext(Dispatchers.Default) {
                // A refresh of the same catalog result can improve timing
                // without changing its aggregate score.
                candidates.removeAll { old -> incoming.any {
                    refresh && old == cached?.selection && it.source == old.source && it.recording?.id == old.recording?.id
                } }
                candidates += incoming
                val direct = candidates.firstOrNull { it.document.instrumental && it.match.confidence == LyricConfidence.Direct }
                val trusted = candidates.firstOrNull { it.match.confidence == LyricConfidence.Direct &&
                    it.document.lines.size >= 5 && it.quality.completeness >= .55 }
                val winner = direct ?: candidates.asSequence().filter { contender ->
                    contender === trusted || trusted == null || contender.match.confidence == LyricConfidence.Direct ||
                        contender.document.lines.isEmpty() || LyricFusion.agrees(trusted.document, contender.document) ||
                        (contender.match.confidence == LyricConfidence.Recording && sharedText(trusted.document, contender.document))
                }.sortedWith(compareBy<LyricSelection> { it.document.instrumental }
                    .thenByDescending { it.score }
                    .thenBy { LyricSource.online.indexOf(it.source) }
                    .thenBy { it.recording?.id.orEmpty() }).firstOrNull() ?: return@withContext null
                var combined = winner
                for (extra in candidates) if (extra !== winner && !extra.document.instrumental) {
                    combined = LyricFusion.supplement(combined, extra, identity.duration)
                }
                combined
            } ?: return
            val old = best
            val refreshed = refresh && old != null && old == cached?.selection && old.source == selected.source &&
                old.recording?.id == selected.recording?.id && selected.score >= old.score - 1
            // Avoid bouncing between equal full lyrics as additional providers
            // arrive. A genuinely improved document or precise match can advance.
            if (old == null || selected.document.instrumental && selected.match.confidence == LyricConfidence.Direct ||
                old.document.instrumental && !selected.document.instrumental || refreshed ||
                selected.score >= old.score + 1.25 || selected.source == old.source &&
                (selected.document != old.document && selected.score >= old.score)) {
                if (selected != old) update(selected)
                best = selected
            }
        }

        suspend fun finish(): LyricResolution {
            val result = best
            currentCoroutineContext().ensureActive()
            if (result != null && (result != cached?.selection || (fetchedCurrent && !hadFailure))) withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                // A stale cache served after a network failure keeps its age.
                runCatching { cache.write(request.cacheKey, result, now()) }
            }
            return LyricResolution(result, hadFailure && result == null)
        }

        suspend fun <T> attempt(action: suspend () -> T): T? = try {
            action()
        } catch (_: TimeoutCancellationException) {
            hadFailure = true
            null
        } catch (_: IOException) {
            hadFailure = true
            null
        } catch (_: JSONException) {
            hadFailure = true
            null
        } catch (_: IllegalArgumentException) {
            hadFailure = true
            null
        }

        if (source != LyricSource.Automatic) {
            val selected = localInputs.documents[source]?.let { localSelection(source, it, identity.duration) }
                ?: if (source !in LyricSource.online || !connected()) {
                    if (source in LyricSource.online) hadFailure = true
                    null
                } else attempt {
                    withContext(Dispatchers.Default) {
                        val manual = request.choice.recording
                        if (manual != null) {
                            selection(identity, LyricHit(source, manual), LyricMatch(104.0, LyricConfidence.Manual), manual.duration)
                        } else provider(identity, source, native == source).firstOrNull()
                    }
                }
            if (selected != null) {
                fetchedCurrent = true
                best = selected
                update(selected)
            }
            return finish()
        }

        // Local data is progressive just like the provider's own response.
        consider(localInputs.documents.map { (origin, document) -> localSelection(origin, document, identity.duration) })
        if (!request.onlineAllowed) return finish()
        if (!connected()) {
            hadFailure = true
            return finish()
        }
        if (!refresh && cached?.fresh(now()) == true && best?.canFinishEarly == true) return LyricResolution(best)
        if (best?.canFinishEarly == true && best?.source !in LyricSource.online && !refresh) return finish()

        // Keep the source preference predictable without treating it as a
        // quality bonus. LRCLIB is tried only after the platform catalogs.
        val ordered = listOfNotNull(native, LyricSource.QQ, LyricSource.Kugou,
            LyricSource.Netease, LyricSource.Bodian, LyricSource.Qishui, LyricSource.Lrclib).distinct()
        attempt {
            withTimeout(47_000) {
                for (origin in ordered) {
                    val fetched = attempt {
                        withTimeout(17_000) { withContext(Dispatchers.Default) { provider(identity, origin, origin == native) } }
                    }.orEmpty()
                    consider(fetched)
                    if (best?.canFinishEarly == true && (fetched.isNotEmpty() || !refresh)) break
                }
            }
        }
        return finish()
    }

    private fun sharedText(primary: LyricDocument, contender: LyricDocument): Boolean {
        val first = LyricAlignment.keys(primary.lines).filter { it.length >= 4 }
        val second = LyricAlignment.keys(contender.lines).filter { it.length >= 4 }
        if (first.isEmpty() || second.isEmpty()) return false
        val flat = second.joinToString("")
        return first.count(flat::contains) * 2 >= first.size
    }

    private suspend fun provider(track: Track, source: LyricSource, native: Boolean): List<LyricSelection> {
        var nativeError: Exception? = null
        if (native) {
            try {
                val direct = selection(track, LyricHit(source, track), LyricMatch(104.0, LyricConfidence.Direct, 0))
                if (direct != null) return listOf(direct)
            } catch (error: IOException) {
                nativeError = error
            } catch (error: JSONException) {
                nativeError = error
            }
            // A catalog can retain the same recording under another ID.
        }
        val terms = LyricMatching.keywords(track)
        val hits = linkedMapOf<String, LyricHit>()
        val aliases = aliasesFor(track, load = false)
        var failed: Exception? = null
        var success = false
        for (keyword in terms.take(4)) {
            val batch = try {
                gateway.search(source, keyword)
            } catch (error: TimeoutCancellationException) {
                failed = error
                continue
            } catch (error: IOException) {
                failed = error
                continue
            } catch (error: JSONException) {
                failed = error
                continue
            }
            success = true
            for (hit in batch) if (hit.recording.id != track.id || !native) hits.putIfAbsent(hit.recording.id, hit)
            val eligible = hits.values.count { LyricMatching.match(track, it.recording, aliases, instrumental = false) != null }
            if (eligible >= 2 || (eligible == 1 && source == LyricSource.Lrclib)) break
        }
        if (!success && failed != null) throw failed
        fun ranked(names: Map<Long, List<String>>) = hits.values.mapNotNull { hit ->
            LyricMatching.match(track, hit.recording, names)?.let { hit to it }
        }.sortedByDescending { it.second.score }
        var matches = ranked(aliases)
        val needsAlias = matches.none { (hit, _) -> LyricMatching.match(track, hit.recording, aliases, false) != null }
        if (needsAlias && hits.values.any { LyricMatching.titleMatches(track, it.recording) }) {
            matches = ranked(aliasesFor(track, load = true))
        }
        val ranked = matches.take(4)
        var lastFailure: Exception? = null
        val results = mutableListOf<LyricSelection>()
        for (group in ranked.chunked(2)) {
            val replies = coroutineScope {
                group.map { (hit, initial) -> async {
                    try {
                        val response = gateway.fetch(hit)
                        val doc = Lyrics.document(response, track.duration, allowPlain = source == LyricSource.Lrclib)
                        val match = if (doc.instrumental) initial else LyricMatching.match(track, hit.recording, aliasesFor(track, false), false)
                        if (match != null && doc.hasContent) Result.success(toSelection(hit, doc, match, track.duration))
                        else Result.success(null)
                    } catch (error: TimeoutCancellationException) {
                        Result.failure(error)
                    } catch (error: IOException) {
                        Result.failure(error)
                    } catch (error: JSONException) {
                        Result.failure(error)
                    } catch (error: IllegalArgumentException) {
                        Result.failure(error)
                    }
                } }.awaitAll()
            }
            replies.forEach { reply -> reply.getOrNull()?.let(results::add)
                ?: reply.exceptionOrNull()?.let { lastFailure = it as Exception } }
            if (results.any(LyricSelection::canFinishEarly)) break
        }
        if (results.isEmpty()) (lastFailure ?: nativeError)?.let { throw it }
        return results.sortedWith(compareBy<LyricSelection> { it.document.instrumental }.thenByDescending { it.score })
    }

    override suspend fun manualSearch(track: Track, source: LyricSource, query: String): List<LyricHit> =
        withContext(Dispatchers.Default) {
            gateway.search(source, query.trim().take(220)).distinctBy { it.recording.id }
                .sortedByDescending { LyricMatching.match(track, it.recording, instrumental = false)?.score ?: 0.0 }
        }

    private suspend fun aliasesFor(track: Track, load: Boolean): Map<Long, List<String>> {
        if (LyricSource.native(track) != LyricSource.Netease) return emptyMap()
        val ids = track.artists.map(TrackArtist::id).distinct().filter { it > 0 }.take(3)
        for (id in ids) {
            if (!load || synchronized(artistNames) { id in artistNames }) continue
            val aliases = try {
                gateway.artistAliases(id)
            } catch (_: TimeoutCancellationException) {
                emptyList()
            } catch (_: IOException) {
                emptyList()
            } catch (_: JSONException) {
                emptyList()
            }
            synchronized(artistNames) {
                if (artistNames.size >= 160) artistNames.remove(artistNames.keys.first())
                artistNames[id] = aliases
            }
        }
        return synchronized(artistNames) { ids.mapNotNull { id -> artistNames[id]?.let { id to it } }.toMap() }
    }

    private suspend fun selection(track: Track, hit: LyricHit, match: LyricMatch, duration: Long = track.duration): LyricSelection? {
        val document = Lyrics.document(gateway.fetch(hit), duration, allowPlain = hit.source == LyricSource.Lrclib)
        return document.takeIf(LyricDocument::hasContent)?.let { toSelection(hit, it, match, duration) }
    }

    private fun toSelection(hit: LyricHit, doc: LyricDocument, match: LyricMatch, duration: Long) =
        LyricSelection(hit.source, hit.recording.lyricReference(), doc, match, LyricQuality.evaluate(doc, duration))

    private fun localSelection(source: LyricSource, document: LyricDocument, duration: Long) =
        LyricSelection(source, null, document, LyricMatch(104.0, LyricConfidence.Direct, 0), LyricQuality.evaluate(document, duration))
}
