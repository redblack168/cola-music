package com.colamusic.core.lyrics

import android.content.Context
import com.colamusic.core.common.Logx
import com.colamusic.core.lyrics.normalize.Similarity
import com.colamusic.core.lyrics.normalize.TextNormalizer
import com.colamusic.core.model.Lyrics
import com.colamusic.core.model.LyricsSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

@Singleton
class LyricsResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val normalizer: TextNormalizer,
    private val providers: Set<@JvmSuppressWildcards LyricsProvider>,
    private val enabledGate: LyricsSourcesEnabled,
) {

    suspend fun allCandidates(request: LyricsRequest): List<Pair<LyricsCandidate, Float>> {
        val enabled = providers.filter { enabledGate.isEnabled(it.source) }
            .sortedByDescending { it.providerPriority() }
        if (enabled.isEmpty()) return emptyList()
        val fetched = fetchConcurrently(enabled, request)
        return withContext(Dispatchers.Default) {
            fetched.map { c -> c to score(request, c).total }
                .sortedByDescending { it.second }
        }
    }

    suspend fun resolve(request: LyricsRequest): Lyrics? {
        val enabledProviders = providers.filter { enabledGate.isEnabled(it.source) }
            .sortedByDescending { it.providerPriority() }
        if (enabledProviders.isEmpty()) {
            Logx.w("resolver", "no enabled providers — check Settings → Lyrics sources")
            return null
        }
        Logx.i(
            "resolver",
            "resolving \"${request.title}\" / \"${request.artist}\" across ${enabledProviders.size} providers",
        )

        val (localProviders, externalProviders) = enabledProviders.partition {
            it.source == LyricsSource.Navidrome || it.source == LyricsSource.NavidromeLegacy
        }

        // Local-first: query Navidrome first so embedded/server synced lyrics return immediately
        // without blocking on or contacting external services.
        val localCandidates = if (localProviders.isNotEmpty()) {
            fetchConcurrently(localProviders, request)
        } else emptyList()
        val localScored = withContext(Dispatchers.Default) {
            localCandidates.map { c -> score(request, c) }
        }
        val bestLocal = localScored.maxByOrNull { it.total }
        if (bestLocal != null && bestLocal.candidate.isSynced && bestLocal.total >= LOCAL_FAST_PATH_THRESHOLD) {
            Logx.i(
                "resolver",
                "local-first hit: ${bestLocal.candidate.source} score=${"%.3f".format(bestLocal.total)}",
            )
            return Lyrics(
                songId = request.songId,
                source = bestLocal.candidate.source,
                isSynced = bestLocal.candidate.isSynced,
                lines = bestLocal.candidate.lines,
                confidence = bestLocal.total,
                fetchedAtMs = System.currentTimeMillis(),
                raw = bestLocal.candidate.raw,
            )
        }

        val externalCandidates = if (externalProviders.isNotEmpty()) {
            fetchConcurrently(externalProviders, request)
        } else emptyList()
        val allScored = withContext(Dispatchers.Default) {
            localScored + externalCandidates.map { c ->
                score(request, c).also { scored ->
                    Logx.d(
                        "resolver",
                        "${c.source} candidate score=${"%.3f".format(scored.total)} " +
                            "title=\"${c.title}\" artist=\"${c.artist}\" synced=${c.isSynced}",
                    )
                }
            }
        }

        if (allScored.isEmpty()) {
            Logx.i("resolver", "no candidates returned by any provider for songId=${request.songId}")
            return null
        }
        val best = allScored.maxBy { it.total }

        Logx.i(
            "resolver",
            "best match: ${best.candidate.source} score=${"%.3f".format(best.total)} " +
                "synced=${best.candidate.isSynced}",
        )

        if (best.total < THRESHOLD_MINIMUM) {
            Logx.w(
                "resolver",
                "best score ${"%.3f".format(best.total)} below minimum $THRESHOLD_MINIMUM — dropping",
            )
            return null
        }

        return Lyrics(
            songId = request.songId,
            source = best.candidate.source,
            isSynced = best.candidate.isSynced,
            lines = best.candidate.lines,
            confidence = best.total,
            fetchedAtMs = System.currentTimeMillis(),
            raw = best.candidate.raw,
        )
    }

    private suspend fun fetchConcurrently(
        enabledProviders: List<LyricsProvider>,
        request: LyricsRequest,
    ): List<LyricsCandidate> = coroutineScope {
        enabledProviders.map { p ->
            async(Dispatchers.IO) {
                try {
                    withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                        p.lookup(request)
                    }.orEmpty()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logx.w(
                        "resolver",
                        "provider ${p.source} failed: ${e::class.java.simpleName}: ${e.message}",
                    )
                    emptyList()
                }
            }
        }.awaitAll().flatten()
    }

    private fun score(req: LyricsRequest, c: LyricsCandidate): Scored {
        val ctx = context
        val rTitle = normalizer.normalize(req.title, ctx)
        val rArtist = normalizer.normalizeArtist(req.artist, ctx)
        val rAlbum = normalizer.normalize(req.album, ctx)
        val cTitle = normalizer.normalize(c.title, ctx)
        val cArtist = normalizer.normalizeArtist(c.artist, ctx)
        val cAlbum = normalizer.normalize(c.album, ctx)

        val titleSim = Similarity.jaroWinkler(rTitle, cTitle)
        val artistSim = if (rArtist.isEmpty() || cArtist.isEmpty()) 0.5f
            else Similarity.jaroWinkler(rArtist, cArtist)
        val albumSim = if (rAlbum.isEmpty() || cAlbum.isEmpty()) 0.5f
            else Similarity.jaroWinkler(rAlbum, cAlbum)
        val durSim = if (req.durationSec != null && c.durationSec != null)
            Similarity.durationProximity(req.durationSec, c.durationSec) else 0.5f

        var total = 0.45f * titleSim + 0.30f * artistSim + 0.15f * albumSim + 0.10f * durSim
        if (c.isSynced) total = (total + 0.05f).coerceAtMost(1f)
        total = max(total, c.providerScore * 0.5f) // floor so a high-confidence provider isn't buried
        return Scored(c, total)
    }

    private fun LyricsProvider.providerPriority(): Int = when (source) {
        LyricsSource.Navidrome, LyricsSource.NavidromeLegacy -> 100
        LyricsSource.Lrclib -> 75
        LyricsSource.Netease -> 65
        LyricsSource.QQMusic -> 60
        LyricsSource.Manual -> 10
        LyricsSource.None -> 0
    }

    private data class Scored(val candidate: LyricsCandidate, val total: Float)

    companion object {
        private const val THRESHOLD_MINIMUM = 0.40f
        private const val LOCAL_FAST_PATH_THRESHOLD = 0.70f
        private const val PROVIDER_TIMEOUT_MS = 8_000L
    }
}

/** Injected user-settings gate for which sources to query. */
interface LyricsSourcesEnabled {
    fun isEnabled(source: LyricsSource): Boolean
}
