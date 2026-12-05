package org.feoearth.coda

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.TreeSet

@OptIn(UnstableApi::class)
internal class StreamingAudioCache private constructor(context: Context) {
    private val directory = File(context.cacheDir, "official-audio")
    private val database = StandaloneDatabaseProvider(context)
    private val index = context.getSharedPreferences("official-audio-index", Context.MODE_PRIVATE)
    private val settings = Library(context).preferences
    private val eviction = SizedEvictor(directory) {
        if (settings.getBoolean("automatic-audio-cache", true)) null
        else settings.getInt("audio-cache-megabytes", 5000).toLong() * 1_000_000
    }
    private val cache = SimpleCache(directory, eviction, database)

    fun factory(upstream: DataSource.Factory): DataSource.Factory {
        val cached = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DataSource.Factory {
            SelectedDataSource { spec -> (if (spec.key?.startsWith(FILE_PREFIX) == true) cached else upstream) to spec }
        }
    }

    fun readComplete(request: DataSpec, scope: String, id: String, quality: AudioQuality, highest: Boolean): Pair<String, OfficialAudio>? {
        val slot = selection(scope, id, quality, highest)
        val key = index.getString(slot, null)?.takeIf { it.startsWith(FILE_PREFIX) } ?: return null
        val metadata = cache.getContentMetadata(key)
        val length = ContentMetadata.getContentLength(metadata)
        if (length <= 0 || !cache.isCached(key, 0, length)) return null
        val tier = AudioQuality.parse(metadata.get("coda.tier", "")) ?: return null
        val spec = metadata.get("coda.mime", "").orEmpty().takeIf(String::isNotBlank)?.let {
            AudioSpecification(it, metadata.get("coda.sample-rate", 0L).toInt(), metadata.get("coda.bits-per-sample", 0L).toInt(),
                metadata.get("coda.channels", 0L).toInt())
        }
        if (tier.isSpecial && spec == null) return null
        return key to OfficialAudio(URI(request.uri.toString()), tier,
            length, metadata.get("coda.bitrate", 0L).toInt().takeIf { it > 0 },
            fileId = metadata.get("coda.file-id", "").orEmpty().takeIf(String::isNotBlank),
            tierCode = metadata.get("coda.variant", "").orEmpty().takeIf(String::isNotBlank),
            estimatedBitrate = metadata.get("coda.bitrate-estimated", 0L) == 1L, specification = spec)
    }

    fun remember(request: DataSpec, scope: String, id: String, quality: AudioQuality, highest: Boolean, audio: OfficialAudio): DataSpec {
        val resolved = request.withUri(Uri.parse(audio.url.toASCIIString()))
        val identity = audio.fileId ?: return resolved
        if (!audio.verified || audio.quality == null) return resolved
        val key = FILE_PREFIX + digest(listOf(scope, id, audio.quality.wire, identity, audio.bytes ?: 0).joinToString("|"))
        runCatching {
            val spec = audio.specification
            cache.applyContentMetadataMutations(key, ContentMetadataMutations()
                .set("coda.tier", audio.quality.wire).set("coda.bitrate", audio.bitrate?.toLong() ?: 0L)
                .set("coda.file-id", identity).set("coda.variant", audio.tierCode.orEmpty())
                .set("coda.mime", spec?.mime.orEmpty()).set("coda.sample-rate", spec?.sampleRate?.toLong() ?: 0L)
                .set("coda.bits-per-sample", spec?.bitsPerSample?.toLong() ?: 0L).set("coda.channels", spec?.channels?.toLong() ?: 0L)
                .set("coda.bitrate-estimated", if (audio.estimatedBitrate) 1L else 0L))
        }
        val slot = selection(scope, id, quality, highest)
        index.edit().putString(slot, key).apply()
        PlaybackAudioFacts.set(scope, id, audio)
        return resolved.buildUpon().setKey(key).build()
    }

    fun discard(key: String) {
        if (key.startsWith(FILE_PREFIX)) cache.removeResource(key)
        val editor = index.edit()
        index.all.filterValues { it == key }.keys.forEach { editor.remove(it) }
        editor.apply()
    }

    fun clear() {
        cache.keys.forEach(cache::removeResource)
        index.edit().clear().apply()
    }

    private fun selection(scope: String, id: String, quality: AudioQuality, highest: Boolean) =
        digest(listOf(scope, id, quality.wire, highest).joinToString("|"))

    companion object {
        private const val FILE_PREFIX = "coda-official|"
        private var instance: StreamingAudioCache? = null

        @Synchronized
        fun obtain(context: Context): StreamingAudioCache = instance ?: StreamingAudioCache(context.applicationContext).also { instance = it }

        internal fun automaticBytes(free: Long, used: Long): Long {
            val recoverable = free.coerceAtLeast(0) + used.coerceAtLeast(0)
            return (recoverable / 10).coerceIn(2_000_000_000, 30_000_000_000)
                .coerceAtMost((recoverable - 1_000_000_000).coerceAtLeast(0)) / 1_000_000 * 1_000_000
        }

        private fun digest(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private class SizedEvictor(private val directory: File, private val manualLimit: () -> Long?) : CacheEvictor {
        private val leastRecent = TreeSet(compareBy<CacheSpan> { it.lastTouchTimestamp }.thenBy { it.key }.thenBy { it.position })
        private var automaticLimit = 0L
        private var nextCheck = 0L
        override fun requiresCacheSpanTouches() = true
        override fun onCacheInitialized() = Unit
        override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) =
            trim(cache, length.coerceAtLeast(0))
        override fun onSpanAdded(cache: Cache, span: CacheSpan) {
            leastRecent.add(span)
            trim(cache, 0)
        }
        override fun onSpanRemoved(cache: Cache, span: CacheSpan) { leastRecent.remove(span) }
        override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
            leastRecent.remove(oldSpan)
            leastRecent.add(newSpan)
        }

        private fun trim(cache: Cache, pending: Long) {
            val target = manualLimit() ?: run {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= nextCheck) {
                    val free = runCatching { android.os.StatFs(directory.path).availableBytes }.getOrDefault(0)
                    automaticLimit = automaticBytes(free, cache.cacheSpace)
                    nextCheck = now + 600_000
                }
                automaticLimit
            }
            while (leastRecent.isNotEmpty() && cache.cacheSpace + pending > target) {
                cache.removeSpan(leastRecent.first())
            }
        }
    }
}

internal object PlaybackAudioFacts {
    private val latest = LinkedHashMap<Pair<String, String>, OfficialAudio>(32, .75f, true)

    @Synchronized
    fun set(scope: String, id: String, audio: OfficialAudio) {
        latest[scope to id] = audio
        while (latest.size > 64) latest.remove(latest.keys.first())
    }

    @Synchronized
    fun get(scope: String, id: String): OfficialAudio? = latest[scope to id]

}

@OptIn(UnstableApi::class)
internal class SelectedDataSource(private val select: (DataSpec) -> Pair<DataSource.Factory, DataSpec>) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) { listeners.add(transferListener) }

    override fun open(dataSpec: DataSpec): Long {
        val (factory, adjusted) = select(dataSpec)
        val source = factory.createDataSource()
        listeners.forEach(source::addTransferListener)
        current = source
        val uri = runCatching { URI(adjusted.uri.toString()) }.getOrNull()
        val netease = uri?.takeIf { NeteaseCdn.alternate(it) != null }
        val first = netease?.let { adjusted.withUri(Uri.parse(NeteaseCdn.preferred(it).toASCIIString())) } ?: adjusted
        return try {
            source.open(first).also { if (netease != null) NeteaseCdn.reachable(URI(first.uri.toString())) }
        } catch (error: IOException) {
            val alternative = if (netease != null) NeteaseCdn.failure(URI(first.uri.toString()), error) else null
            if (alternative == null) throw error
            source.close()
            source.open(adjusted.withUri(Uri.parse(alternative.toASCIIString()))).also { NeteaseCdn.reachable(alternative) }
        }
    }

    override fun getUri(): Uri? = current?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders.orEmpty()
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(current).read(buffer, offset, length)
    override fun close() {
        val previous = current
        current = null
        previous?.close()
    }
}
