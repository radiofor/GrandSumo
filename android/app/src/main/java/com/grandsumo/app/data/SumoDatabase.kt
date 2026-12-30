package com.grandsumo.app.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * Local offline-first SQLite repository backed by filesDir/data/sumo_release.db.
 * Opens read-write so Layer A patches and Layer B live match-day sync can upsert cleanly.
 */
class SumoDatabase(private val context: Context) {

    val dataRootDir: File get() = File(context.filesDir, "data")
    val dbFile: File get() = File(dataRootDir, "sumo_release.db")
    val imagesDir: File get() = File(dataRootDir, "images")

    @Volatile
    private var db: SQLiteDatabase? = null

    @Volatile
    private var indexesEnsuredForDb: SQLiteDatabase? = null

    @PublishedApi
    internal val dbLock = ReentrantReadWriteLock()

    /**
     * Executes a synchronous SQLite read/query block while holding the shared read lock so
     * hot full-DB swaps (`replaceDatabaseFile` / `close`) always wait for all in-flight queries
     * to finish before closing the old SQLite handle or deleting WAL/SHM companion files.
     */
    inline fun <T> withDb(block: (SQLiteDatabase) -> T): T {
        val rl = dbLock.readLock()
        rl.lock()
        try {
            return block(open())
        } finally {
            rl.unlock()
        }
    }

    private val runtimeIndexLock = Any()
    private val heyaNameLock = Any()
    private val kimariteNameLock = Any()
    private val _kimariteCacheVersion = MutableStateFlow(0)
    val kimariteCacheVersion: StateFlow<Int> = _kimariteCacheVersion.asStateFlow()
    private val searchIndexLock = Any()
    private val imageInventoryLock = Any()
    private val lruLock = Any()
    private val warmUpMutex = Mutex()
    private val homeDigestMutex = Mutex()

    private class BoundedLru<K, V>(private val maxEntries: Int) : LinkedHashMap<K, V>(maxEntries + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
    }

    private class CachedRecordList(
        val items: List<IndexedRikishi>,
        val ranks: IntArray,
        val doJunMap: Map<Int, Pair<Int, Int>> = emptyMap()
    )
    private val recordsCache = ConcurrentHashMap<String, CachedRecordList>()
    private val rekidaiCache = ConcurrentHashMap<String, List<RekidaiItem>>()
    private val allTimeYushoCache = ConcurrentHashMap<Int, List<AllTimeYushoRow>>()
    private val hasPlayoffsCache = ConcurrentHashMap<String, Boolean>()
    private val availableDaysCache = ConcurrentHashMap<String, Set<Int>>()
    private val imageFileCache = ConcurrentHashMap<String, File>()
    private val missingImageSentinel = File("")

    // Bounded LRU caches for instant zero-flicker tab switching & back navigation
    private val banzukeCache = BoundedLru<String, List<BanzukeRow>>(24)
    private val bashoEventsCache = BoundedLru<String, BashoEvents>(16)
    private val torikumiPageCache = BoundedLru<String, TorikumiPageData>(24)
    private val yushoRaceCache = BoundedLru<String, List<YushoRaceEntry>>(16)
    private val rikishiProfileCache = BoundedLru<Int, RikishiProfile>(32)
    private val rikishiBanzukeCache = BoundedLru<Int, List<BanzukeRow>>(24)
    private val rikishiH2HSummaryCache = BoundedLru<Int, List<H2HOpponentSummary>>(16)
    private val rikishiKimaritePairCache = BoundedLru<Int, Pair<List<KimariteCountStat>, List<KimariteCountStat>>>(16)
    private val rikishiMeasurementsCache = BoundedLru<Int, List<MeasurementPoint>>(16)
    private val heyaDetailCache = BoundedLru<Int, Triple<HeyaItem?, List<HeyaStaffItem>, List<HeyaRosterItem>>>(16)

    @Volatile
    private var allTimeYushoGroupedCache: List<Map.Entry<String, List<AllTimeYushoRow>>>? = null

    @Volatile
    private var allTimeSanshoGroupedCache: List<Map.Entry<String, List<AllTimeSanshoRow>>>? = null

    private class ImageInventory(val paths: Set<String>, val totalBytes: Long)
    @Volatile
    private var imageInventory: ImageInventory? = null
    private val overviewStatsGeneration = AtomicLong(0L)

    @Volatile
    private var searchFilterCache: SearchFilterOptions? = null

    @Volatile
    private var rikishiSearchIndexCache: RikishiSearchIndex? = null

    @Volatile
    private var lastSearchFilterCache: Triple<RikishiSearchIndex, SearchFilterKey, List<IndexedRikishi>>? = null

    @Volatile
    private var overviewStatsCache: DbOverviewStats? = null

    @Volatile
    private var heyaIdByNameCache: Map<String, Int>? = null

    @Volatile
    private var kimariteIdxByNameCache: Map<String, Int>? = null

    @Volatile
    private var allBashosCache: List<BashoItem>? = null

    @Volatile
    private var latestTorikumiBashoCache: String? = null

    private val cacheGeneration = AtomicLong(0L)
    private val searchIndexGeneration = AtomicLong(0L)

    @Volatile
    private var allBashosByIdCache: Map<String, BashoItem>? = null

    @Volatile
    private var allBashosSince1958Cache: List<BashoItem>? = null

    @Volatile
    private var homeDigestCache: Pair<String, HomeBashoDigest>? = null

    @Volatile
    private var heyaListCache: List<HeyaItem>? = null

    @Volatile
    private var kimariteListCache: List<KimariteItem>? = null

    @Volatile
    private var allTimeSanshoCache: List<AllTimeSanshoRow>? = null

    @Volatile
    private var makuuchiRunnerUpsCache: Pair<Map<String, List<MakuuchiRunnerUp>>, Map<Int, Pair<Int, Int>>>? = null

    fun peekAllBashos(): List<BashoItem> = allBashosCache ?: emptyList()
    fun peekBashosSince1958(): List<BashoItem> = allBashosSince1958Cache ?: emptyList()
    /** O(1) memory check whether [bashoId] exists in the loaded basho table; returns null if not yet cached. */
    fun peekHasBasho(bashoId: String): Boolean? = allBashosByIdCache?.containsKey(bashoId)
    fun peekHomeDigest(bashoId: String? = null): HomeBashoDigest? {
        val pair = homeDigestCache ?: return null
        return if (bashoId == null || pair.first == bashoId) pair.second else null
    }
    fun peekOverviewStats(): DbOverviewStats? = overviewStatsCache
    fun peekSearchFilterOptions(): SearchFilterOptions? = searchFilterCache ?: rikishiSearchIndexCache?.filterOptions
    fun isSearchIndexReady(): Boolean = rikishiSearchIndexCache != null
    fun peekAllHeya(): List<HeyaItem> = heyaListCache ?: emptyList()
    fun peekAllKimarite(): List<KimariteItem> = kimariteListCache ?: emptyList()
    fun peekRekidaiList(roleType: String): List<RekidaiItem>? = rekidaiCache[roleType]
    fun peekAllTimeYusho(divisionCode: Int): List<AllTimeYushoRow>? = allTimeYushoCache[divisionCode]
    fun peekAllTimeYushoAllDivisions(): List<AllTimeYushoRow>? = allTimeYushoCache[0]
    fun peekAllTimeYushoAllDivisionsGrouped(): List<Map.Entry<String, List<AllTimeYushoRow>>>? = allTimeYushoGroupedCache
    fun peekAllTimeSansho(): List<AllTimeSanshoRow>? = allTimeSanshoCache
    fun peekAllTimeSanshoGrouped(): List<Map.Entry<String, List<AllTimeSanshoRow>>>? = allTimeSanshoGroupedCache
    fun peekMakuuchiRunnerUpsByBasho(): Map<String, List<MakuuchiRunnerUp>>? = makuuchiRunnerUpsCache?.first
    fun peekAvailableTorikumiDays(bashoId: String, divisionCode: Int): Set<Int>? =
        availableDaysCache["$bashoId:$divisionCode"]
    fun peekBanzuke(bashoId: String, divisionCode: Int): List<BanzukeRow>? =
        synchronized(lruLock) { banzukeCache["$bashoId:$divisionCode"] }
    fun peekBashoEvents(bashoId: String): BashoEvents? =
        synchronized(lruLock) { bashoEventsCache[bashoId] }
    fun peekTorikumiPage(bashoId: String, day: Int, divisionCode: Int?, playoffsOnly: Boolean): TorikumiPageData? =
        synchronized(lruLock) { torikumiPageCache["$bashoId:$day:${divisionCode ?: -1}:$playoffsOnly"] }
    fun peekYushoRace(bashoId: String, day: Int, divisionCode: Int): List<YushoRaceEntry>? =
        synchronized(lruLock) { yushoRaceCache["$bashoId:$day:$divisionCode"] }
    fun peekRikishiProfile(rikishiId: Int): RikishiProfile? =
        synchronized(lruLock) { rikishiProfileCache[rikishiId] }
    fun peekRikishiBanzukeHistory(rikishiId: Int): List<BanzukeRow>? =
        synchronized(lruLock) { rikishiBanzukeCache[rikishiId] }
    fun peekRikishiH2HSummary(rikishiId: Int): List<H2HOpponentSummary>? =
        synchronized(lruLock) { rikishiH2HSummaryCache[rikishiId] }
    fun peekRikishiKimariteStatsPair(rikishiId: Int): Pair<List<KimariteCountStat>, List<KimariteCountStat>>? =
        synchronized(lruLock) { rikishiKimaritePairCache[rikishiId] }
    fun peekRikishiMeasurements(rikishiId: Int): List<MeasurementPoint>? =
        synchronized(lruLock) { rikishiMeasurementsCache[rikishiId] }
    fun peekHeyaDetail(heyaId: Int): Triple<HeyaItem?, List<HeyaStaffItem>, List<HeyaRosterItem>>? =
        synchronized(lruLock) { heyaDetailCache[heyaId] }

    fun peekRecordsPage(
        mode: String,
        ascending: Boolean = false,
        limit: Int = 80,
        offset: Int = 0
    ): RecordsLeaderboardPage? {
        val cached = recordsCache[mode] ?: return null
        return sliceRecordsPage(cached, ascending, limit, offset)
    }

    /** Scans imagesDir once in background into an O(1) HashSet (~250KB) to eliminate per-row File.exists() syscalls. */
    fun refreshImageInventory(force: Boolean = false): Int {
        if (!force) {
            imageInventory?.let { return it.paths.size }
        }
        synchronized(imageInventoryLock) {
            if (!force) {
                imageInventory?.let { return it.paths.size }
            }
            val root = imagesDir
            if (!root.exists()) {
                imageInventory = ImageInventory(emptySet(), 0L)
                imageFileCache.clear()
                overviewStatsGeneration.incrementAndGet()
                overviewStatsCache = null
                return 0
            }
            val rootPrefix = root.absolutePath.replace('\\', '/').trimEnd('/') + "/"
            val found = HashSet<String>(4096)
            var totalBytes = 0L
            try {
                root.walkTopDown().forEach { f ->
                    if (f.isFile && !f.name.startsWith(".")) {
                        val len = f.length()
                        if (len > 0L) {
                            val abs = f.absolutePath.replace('\\', '/')
                            if (abs.startsWith(rootPrefix)) {
                                found.add(abs.substring(rootPrefix.length))
                                totalBytes += len
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            imageInventory = ImageInventory(found, totalBytes)
            imageFileCache.clear()
            overviewStatsGeneration.incrementAndGet()
            overviewStatsCache = null
            return found.size
        }
    }

    /** Releases secondary LRU caches under memory pressure while keeping lightweight core metadata warm. */
    fun trimMemoryCaches() {
        synchronized(lruLock) {
            banzukeCache.clear()
            bashoEventsCache.clear()
            torikumiPageCache.clear()
            yushoRaceCache.clear()
            rikishiProfileCache.clear()
            rikishiBanzukeCache.clear()
            rikishiH2HSummaryCache.clear()
            rikishiKimaritePairCache.clear()
            rikishiMeasurementsCache.clear()
            heyaDetailCache.clear()
        }
        allTimeYushoCache.clear()
        allTimeSanshoCache = null
        allTimeYushoGroupedCache = null
        allTimeSanshoGroupedCache = null
        makuuchiRunnerUpsCache = null
        lastSearchFilterCache = null
    }

    /**
     * Lightweight invalidation used after match-day live Torikumi updates:
     * preserves heavy static caches (3,759-image inventory, heya/kimarite) while
     * refreshing match-day views and derived rikishi aggregate caches (search index, records & active rekidai).
     */
    fun invalidateLiveTorikumiCaches(alsoInvalidateBashos: Boolean = false) {
        cacheGeneration.incrementAndGet()
        searchIndexGeneration.incrementAndGet()
        if (alsoInvalidateBashos) {
            allBashosCache = null
            allBashosByIdCache = null
            allBashosSince1958Cache = null
        }
        homeDigestCache = null
        overviewStatsGeneration.incrementAndGet()
        overviewStatsCache = null
        latestTorikumiBashoCache = null
        hasPlayoffsCache.clear()
        availableDaysCache.clear()
        allTimeYushoCache.clear()
        allTimeSanshoCache = null
        allTimeYushoGroupedCache = null
        allTimeSanshoGroupedCache = null
        makuuchiRunnerUpsCache = null
        rikishiSearchIndexCache = null
        lastSearchFilterCache = null
        recordsCache.clear()
        rekidaiCache.clear()
        synchronized(lruLock) {
            banzukeCache.clear()
            torikumiPageCache.clear()
            yushoRaceCache.clear()
            rikishiProfileCache.clear()
            rikishiBanzukeCache.clear()
            rikishiH2HSummaryCache.clear()
            rikishiKimaritePairCache.clear()
        }
    }

    fun invalidateCaches(preserveImageInventory: Boolean = false) {
        cacheGeneration.incrementAndGet()
        searchIndexGeneration.incrementAndGet()
        allBashosCache = null
        allBashosByIdCache = null
        allBashosSince1958Cache = null
        homeDigestCache = null
        overviewStatsGeneration.incrementAndGet()
        overviewStatsCache = null
        latestTorikumiBashoCache = null
        heyaListCache = null
        kimariteListCache = null
        allTimeSanshoCache = null
        allTimeSanshoGroupedCache = null
        makuuchiRunnerUpsCache = null
        searchFilterCache = null
        rikishiSearchIndexCache = null
        lastSearchFilterCache = null
        heyaIdByNameCache = null
        kimariteIdxByNameCache = null
        recordsCache.clear()
        rekidaiCache.clear()
        allTimeYushoCache.clear()
        allTimeYushoGroupedCache = null
        hasPlayoffsCache.clear()
        availableDaysCache.clear()
        if (!preserveImageInventory) {
            synchronized(imageInventoryLock) {
                imageFileCache.clear()
                imageInventory = null
            }
        }
        synchronized(lruLock) {
            banzukeCache.clear()
            bashoEventsCache.clear()
            torikumiPageCache.clear()
            yushoRaceCache.clear()
            rikishiProfileCache.clear()
            rikishiBanzukeCache.clear()
            rikishiH2HSummaryCache.clear()
            rikishiKimaritePairCache.clear()
            rikishiMeasurementsCache.clear()
            heyaDetailCache.clear()
        }
    }

    /**
     * Pre-warms core caches in parallel across WAL reader connections (deduplicated via warmUpMutex)
     * so Home, Banzuke, Torikumi, Search, and Encyclopedia screens render on Frame 0 right after startup/sync.
     */
    suspend fun warmUpCoreCaches() = withContext(Dispatchers.IO) {
        warmUpMutex.withLock {
            try {
                // Open DB handle & ensure runtime indexes once upfront before fanning out parallel WAL readers
                withDb { d -> ensureRuntimeIndexes(d) }
                // Phase 1: Frame-0 visible tabs (Home / Banzuke / Torikumi) & lightweight metadata (zero disk walk contention)
                coroutineScope {
                    val coreTabsJob = async(Dispatchers.IO) {
                        runCatching {
                            val bashos = getAllBashos()
                            val latest = bashos.firstOrNull()?.bashoId ?: return@runCatching
                            coroutineScope {
                                val homeSub = async(Dispatchers.IO) { runCatching { getHomeBashoDigest(latest) } }
                                val banzukeSub = async(Dispatchers.IO) {
                                    runCatching {
                                        getBanzuke(latest, 1)
                                        getBashoEvents(latest)
                                    }
                                }
                                val torikumiSub = async(Dispatchers.IO) {
                                    runCatching {
                                        val toriBasho = getLatestTorikumiBashoId() ?: latest
                                        val days = getAvailableTorikumiDays(toriBasho, 1)
                                        val defaultDay = days.filter { it <= 15 }.maxOrNull() ?: getLatestDayWithBouts(toriBasho, 1)
                                        if (defaultDay in 1..15) {
                                            getTorikumiPage(toriBasho, defaultDay, 1, playoffsOnly = false)
                                        }
                                    }
                                }
                                homeSub.await()
                                banzukeSub.await()
                                torikumiSub.await()
                            }
                        }
                    }
                    val metaCoreJob = async(Dispatchers.IO) {
                        runCatching {
                            val heyas = getAllHeya()
                            if (heyas.isNotEmpty() && heyaIdByNameCache == null) {
                                heyaIdByNameCache = buildMap(heyas.size * 2) {
                                    for (h in heyas) {
                                        val s = h.shortName.trim().removeSuffix("部屋")
                                        val f = h.name.trim().removeSuffix("部屋")
                                        if (s.isNotEmpty()) put(s, h.heyaId)
                                        if (f.isNotEmpty()) put(f, h.heyaId)
                                    }
                                }
                            }
                            val kims = getAllKimarite()
                            if (kims.isNotEmpty() && kimariteIdxByNameCache == null) {
                                publishKimariteIdxCache(
                                    buildMap(kims.size) {
                                        for (k in kims) {
                                            val n = k.name.trim()
                                            if (n.isNotEmpty()) put(n, k.sekitorikunIdx)
                                        }
                                    }
                                )
                            }
                        }
                    }
                    coreTabsJob.await()
                    metaCoreJob.await()
                }
                // Phase 2: Background warmup for image inventory, Search index, Records & Home archive cards
                coroutineScope {
                    val imgJob = async(Dispatchers.IO) {
                        runCatching {
                            if (imageInventory == null && imagesCompleteMarker.exists()) {
                                refreshImageInventory(force = false)
                            }
                        }
                    }
                    val searchJob = async(Dispatchers.IO) {
                        runCatching {
                            ensureSearchIndex()
                            getRecordsPage("makuuchi", ascending = false, limit = 80, offset = 0)
                        }
                    }
                    val archivesJob = async(Dispatchers.IO) {
                        runCatching {
                            getRekidaiList("yokozuna")
                            getAllTimeYushoAllDivisions()
                            getAllTimeSansho()
                        }
                    }
                    imgJob.await()
                    searchJob.await()
                    archivesJob.await()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
        }
    }

    /** Lightweight indexed MAX(basho_id) lookup (<0.1ms) without walking image directories. */
    suspend fun getLatestBashoId(): String? = withContext(Dispatchers.IO) {
        allBashosCache?.firstOrNull()?.bashoId?.let { return@withContext it }
        withDb { d ->
            d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
                if (c.moveToFirst()) c.getString(0)?.ifBlank { null } else null
            }
        }
    }

    /** Latest basho that actually has torikumi bout rows (prevents landing on empty future basho before Day 1). */
    suspend fun getLatestTorikumiBashoId(): String? = withContext(Dispatchers.IO) {
        latestTorikumiBashoCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val res = d.rawQuery("SELECT MAX(basho_id) FROM torikumi", null).use { c ->
                if (c.moveToFirst()) c.getString(0)?.ifBlank { null } else null
            }
            if (res != null && cacheGeneration.get() == gen) latestTorikumiBashoCache = res
            res
        }
    }

    fun peekLatestTorikumiBashoId(): String? = latestTorikumiBashoCache

    fun isHeyaNameCacheReady(): Boolean = heyaIdByNameCache != null

    /** Pure memory lookup (never touches SQLite during composition or click handling). */
    fun peekHeyaIdSync(heyaName: String?): Int? {
        val clean = heyaName?.trim()?.removeSuffix("部屋")?.ifBlank { null } ?: return null
        val map = heyaIdByNameCache ?: return null
        return map[clean]
    }

    /** Fast cached lookup from stable name (e.g. "二所ノ関" or "二所ノ関部屋") to official active heya_id. */
    fun resolveHeyaIdSync(heyaName: String?): Int? {
        val clean = heyaName?.trim()?.removeSuffix("部屋")?.ifBlank { null } ?: return null
        val map = heyaIdByNameCache ?: synchronized(heyaNameLock) {
            heyaIdByNameCache ?: run {
                val built = HashMap<String, Int>(96)
                val ok = try {
                    withDb { d ->
                        d.rawQuery("SELECT heya_id, name, short_name FROM heya", null).use { c ->
                            while (c.moveToNext()) {
                                val id = c.getInt(0)
                                val full = c.getString(1)?.trim()
                                val short = c.getString(2)?.trim()
                                if (!short.isNullOrBlank()) built[short.removeSuffix("部屋")] = id
                                if (!full.isNullOrBlank()) built[full.removeSuffix("部屋")] = id
                            }
                        }
                        true
                    }
                } catch (_: Exception) {
                    false
                }
                if (ok && built.isNotEmpty()) heyaIdByNameCache = built
                built
            }
        }
        return map[clean]
    }

    /** Pure memory lookup (never touches SQLite during composition). */
    fun peekKimariteIdxSync(kimariteName: String?): Int? {
        val clean = kimariteName?.trim()?.ifBlank { null } ?: return null
        val map = kimariteIdxByNameCache ?: return null
        val normalized = canonicalKimariteName(clean)
        return map[normalized] ?: map[clean]
    }

    /** Fast cached lookup from kimarite name (e.g. "寄り切り") to kimarite.sekitorikun_idx. */
    fun resolveKimariteIdxSync(kimariteName: String?): Int? {
        val clean = kimariteName?.trim()?.ifBlank { null } ?: return null
        val map = kimariteIdxByNameCache ?: synchronized(kimariteNameLock) {
            kimariteIdxByNameCache ?: run {
                val built = HashMap<String, Int>(128)
                val ok = try {
                    withDb { d ->
                        d.rawQuery("SELECT sekitorikun_idx, name FROM kimarite", null).use { c ->
                            while (c.moveToNext()) {
                                val idx = c.getInt(0)
                                val name = c.getString(1)?.trim()
                                if (!name.isNullOrBlank()) built[name] = idx
                            }
                        }
                        true
                    }
                } catch (_: Exception) {
                    false
                }
                if (ok && built.isNotEmpty()) publishKimariteIdxCache(built)
                built
            }
        }
        val normalized = canonicalKimariteName(clean)
        return map[normalized] ?: map[clean]
    }

    private fun publishKimariteIdxCache(map: Map<String, Int>) {
        kimariteIdxByNameCache = map
        _kimariteCacheVersion.update { it + 1 }
    }

    private fun canonicalKimariteName(name: String): String = when (name.trim()) {
        "浴せ倒し" -> "浴びせ倒し"
        "たすき反り" -> "襷反り"
        "ずぶねり" -> "頭捻り"
        "つかみ投げ" -> "掴み投げ"
        else -> name.trim()
    }

    private fun kimariteMatchCandidates(name: String): List<String> {
        val canonical = canonicalKimariteName(name)
        return when (canonical) {
            "浴びせ倒し" -> listOf("浴びせ倒し", "浴せ倒し")
            "襷反り" -> listOf("襷反り", "たすき反り")
            "頭捻り" -> listOf("頭捻り", "ずぶねり")
            "掴み投げ" -> listOf("掴み投げ", "つかみ投げ")
            else -> listOf(canonical)
        }
    }

    private fun normalizeImageRel(localPath: String): String {
        var rel = localPath.replace('\\', '/').trimStart('/')
        while (rel.startsWith("images/")) {
            rel = rel.removePrefix("images/").trimStart('/')
        }
        return rel
    }

    fun isImageFileCached(localPath: String?): Boolean {
        if (localPath.isNullOrBlank()) return true
        if (imageInventory != null) return true
        return imageFileCache.containsKey(normalizeImageRel(localPath))
    }

    /** Zero-syscall synchronous check whether an image file is known to exist. */
    fun hasImageSync(localPath: String?): Boolean {
        if (localPath.isNullOrBlank()) return false
        val rel = normalizeImageRel(localPath)
        imageInventory?.paths?.let { return rel in it }
        val cached = imageFileCache[rel] ?: return false
        return cached !== missingImageSentinel
    }

    fun peekImageFile(localPath: String?): File? {
        if (localPath.isNullOrBlank()) return null
        val rel = normalizeImageRel(localPath)
        imageInventory?.paths?.let { inv ->
            return if (rel in inv) File(imagesDir, rel) else null
        }
        val cached = imageFileCache[rel] ?: return null
        return if (cached === missingImageSentinel) null else cached
    }

    fun resolveImageFile(localPath: String?): File? {
        if (localPath.isNullOrBlank()) return null
        val rel = normalizeImageRel(localPath)
        imageInventory?.paths?.let { inv ->
            return if (rel in inv) File(imagesDir, rel) else null
        }
        val cached = imageFileCache[rel]
        if (cached != null) return if (cached === missingImageSentinel) null else cached
        val f = File(imagesDir, rel)
        return if (f.exists() && f.length() > 0L) {
            imageFileCache[rel] = f
            f
        } else {
            imageFileCache[rel] = missingImageSentinel
            null
        }
    }

    /** Written only after SHA-256 verification, GZIP extraction, and SQLite integrity check succeed. */
    val dbCompleteMarker: File
        get() = File(dataRootDir, ".db_complete_v1")

    /** Written only after images_pack.zip SHA-256 verification and full unzip succeed. */
    val imagesCompleteMarker: File
        get() = File(imagesDir, ".unpacked_v2")

    private val dbDownloadPartFile: File
        get() = File(dataRootDir, "sumo_release.db.gz.part")

    private val dbExtractTmpFile: File
        get() = File(dataRootDir, "sumo_release.db.tmp")

    /**
     * Reads schema version stored in `.db_complete_v1`.
     * Format: `ok|v<schema>|<sha>|<iso>` (also accepts v1.0.1 legacy format `ok|<sha>|<iso>` as v1).
     */
    fun readMarkerSchemaVersion(): Int? {
        if (!dbCompleteMarker.exists()) return null
        val text = runCatching { dbCompleteMarker.readText().trim() }.getOrNull() ?: return null
        if (!text.startsWith("ok")) return null
        val parts = text.split("|")
        val second = parts.getOrNull(1).orEmpty()
        return if (second.startsWith("v") && second.length > 1) {
            second.substring(1).toIntOrNull()
        } else {
            // Backward compatibility with v1.0.1 marker `ok|<sha>|<iso>`
            1
        }
    }

    fun writeDbCompleteMarker(sha256: String, schemaVersion: Int = REQUIRED_DB_SCHEMA_VERSION) {
        dataRootDir.mkdirs()
        dbCompleteMarker.writeText("ok|v$schemaVersion|$sha256|${java.time.Instant.now()}")
    }

    /**
     * Fast non-SQLite file check safe on main thread for Frame-0 startup routing.
     * Supports zero-redownload upgrades from older app versions that had a valid DB before `.db_complete_v1` existed
     * (when no partial download/extract temp file is present).
     */
    fun hasDbFileQuick(): Boolean {
        if (!dbFile.exists() || dbFile.length() < 10L * 1024 * 1024L) return false
        val markerVer = readMarkerSchemaVersion()
        if (markerVer != null) return markerVer == REQUIRED_DB_SCHEMA_VERSION
        // Legacy pre-marker install: allow quick route ONLY if no interrupted download/temp exists
        return !dbDownloadPartFile.exists() && !dbExtractTmpFile.exists()
    }

    fun hasImagesReadyQuick(): Boolean = imagesCompleteMarker.exists() && imagesDir.exists()

    fun hasAllInitialDataQuick(): Boolean = hasDbFileQuick() && hasImagesReadyQuick()

    fun deleteDbCompanionFiles() {
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            val f = File(dbFile.absolutePath + suffix)
            if (f.exists()) f.delete()
        }
    }

    /**
     * Strict IO readiness & schema compatibility check:
     *  - Synchronized with replaceDatabaseFile() so concurrent full-DB swaps never race with startup checks.
     *  - Rejects incomplete/corrupted/schema-incompatible DBs.
     *  - Transparently verifies and adopts complete DBs from older app versions without re-downloading.
     */
    fun isReady(): Boolean {
        val rl = dbLock.readLock()
        rl.lock()
        try {
            if (!dbFile.exists() || dbFile.length() < 10L * 1024 * 1024L) return false
            val markerVer = readMarkerSchemaVersion()
            if (markerVer != null && markerVer != REQUIRED_DB_SCHEMA_VERSION) {
                return false
            }
            // If no completion marker exists and a partial download/temp exists, do NOT trust partial state
            if (markerVer == null && (dbDownloadPartFile.exists() || dbExtractTmpFile.exists())) {
                return false
            }

            return try {
                val d = open()
                if (markerVer == null) {
                    // One-time strict adoption check for DBs created by older app versions (e.g. v1.0.0)
                    val quickOk = d.rawQuery("PRAGMA quick_check", null).use {
                        it.moveToFirst() && it.getString(0).equals("ok", ignoreCase = true)
                    }
                    if (!quickOk) return false
                    for (tbl in REQUIRED_CORE_TABLES) {
                        val exists = d.rawQuery(
                            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                            arrayOf(tbl)
                        ).use { it.moveToFirst() }
                        if (!exists) return false
                    }
                }
                val hotTables = arrayOf("basho", "rikishi", "banzuke", "torikumi")
                for (tbl in hotTables) {
                    val hasRow = d.rawQuery("SELECT 1 FROM $tbl LIMIT 1", null).use { it.moveToFirst() }
                    if (!hasRow) {
                        dbCompleteMarker.delete()
                        return false
                    }
                }
                if (markerVer == null) {
                    // Adopted cleanly: stamp marker so future launches skip full quick_check & never re-download
                    writeDbCompleteMarker(sha256 = "adopted", schemaVersion = REQUIRED_DB_SCHEMA_VERSION)
                }
                true
            } catch (_: SQLiteDatabaseCorruptException) {
                dbCompleteMarker.delete()
                false
            } catch (_: Exception) {
                // Do NOT delete dbCompleteMarker on transient lock/swap errors (prevents forced 68MB re-download)
                false
            }
        } finally {
            rl.unlock()
        }
    }

    /** Atomically swaps the SQLite file while holding the exclusive DB write lock so all in-flight queries drain before closing oldDb and deleting WAL/SHM. */
    fun replaceDatabaseFile(
        tmpFile: File,
        sha256: String,
        schemaVersion: Int = REQUIRED_DB_SCHEMA_VERSION
    ) {
        val wl = dbLock.writeLock()
        wl.lock()
        try {
            val oldDb = db
            db = null
            indexesEnsuredForDb = null
            try {
                oldDb?.close()
            } catch (_: Exception) {
            }
            try {
                deleteDbCompanionFiles()
                // POSIX/Android rename(2) atomically replaces dbFile in the same directory;
                // only delete dbFile as a fallback if renameTo() rejects overwrite.
                if (!tmpFile.renameTo(dbFile)) {
                    if (dbFile.exists()) dbFile.delete()
                    if (!tmpFile.renameTo(dbFile)) {
                        tmpFile.copyTo(dbFile, overwrite = true)
                        tmpFile.delete()
                    }
                }
                open()
                writeDbCompleteMarker(sha256 = sha256, schemaVersion = schemaVersion)
                invalidateCaches(preserveImageInventory = true)
            } catch (t: Throwable) {
                runCatching { if (dbCompleteMarker.exists()) dbCompleteMarker.delete() }
                throw t
            }
        } finally {
            wl.unlock()
        }
    }

    private fun execPragma(d: SQLiteDatabase, sql: String) {
        try {
            d.rawQuery(sql, null).use { it.moveToFirst() }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun open(): SQLiteDatabase {
        db?.let { if (it.isOpen) return it }
        dataRootDir.mkdirs()
        val opened = SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            opened.enableWriteAheadLogging()
            execPragma(opened, "PRAGMA busy_timeout = 5000")
            execPragma(opened, "PRAGMA synchronous = NORMAL")
            execPragma(opened, "PRAGMA temp_store = MEMORY")
            execPragma(opened, "PRAGMA cache_size = -32768")
            execPragma(opened, "PRAGMA mmap_size = 134217728")
            execPragma(opened, "PRAGMA journal_size_limit = 67108864")
        } catch (_: Exception) {
        }
        repairKnownMismergedRikishiIfNeeded(opened)
        repairKaimeiAndDerivedFieldsV7IfNeeded(opened)
        repairDirtyAwardMarksV8IfNeeded(opened)
        ensureWinRateAndStreakColumnsV9IfNeeded(opened)
        db = opened
        return opened
    }

    /**
     * One-time idempotent schema + metric backfill (v10):
     * Ensures `career_win_rate`, `makuuchi_win_rate`, `max_consecutive_bouts`, and
     * `max_makuuchi_consecutive_bouts` exist on `rikishi` for older local DBs and populates them
     * using the full-kyujo / basho-gap / live-absence-safe streak algorithm.
     */
    private fun ensureWinRateAndStreakColumnsV9IfNeeded(d: SQLiteDatabase) {
        val cols = HashSet<String>(72)
        runCatching {
            d.rawQuery("PRAGMA table_info(rikishi)", null).use { c ->
                while (c.moveToNext()) cols.add(c.getString(1))
            }
        }
        if (cols.isEmpty()) return

        var addedColumn = false
        val requiredCols = listOf(
            "career_win_rate" to "REAL",
            "makuuchi_win_rate" to "REAL",
            "max_consecutive_bouts" to "INTEGER",
            "max_makuuchi_consecutive_bouts" to "INTEGER"
        )
        for ((name, sqlType) in requiredCols) {
            if (name !in cols) {
                runCatching {
                    d.execSQL("ALTER TABLE rikishi ADD COLUMN $name $sqlType")
                    addedColumn = true
                }
            }
        }

        val alreadyStamped = runCatching {
            d.rawQuery("SELECT value FROM scrape_meta WHERE key = 'client_db_metrics_v10'", null).use { c ->
                c.moveToFirst() && c.getString(0) == "done"
            }
        }.getOrDefault(false)
        if (alreadyStamped && !addedColumn) return

        // Recompute whenever upgrading to v10 (or if any wrestler with bouts is missing win_rate/streak)
        d.beginTransaction()
        try {
            d.execSQL(
                """
                UPDATE rikishi
                SET career_win_rate = CASE
                        WHEN COALESCE(career_wins, 0) + COALESCE(career_losses, 0) > 0
                        THEN ROUND(100.0 * COALESCE(career_wins, 0) / (COALESCE(career_wins, 0) + COALESCE(career_losses, 0)), 2)
                        ELSE NULL
                    END,
                    makuuchi_win_rate = CASE
                        WHEN COALESCE(makuuchi_wins, 0) + COALESCE(makuuchi_losses, 0) > 0
                        THEN ROUND(100.0 * COALESCE(makuuchi_wins, 0) / (COALESCE(makuuchi_wins, 0) + COALESCE(makuuchi_losses, 0)), 2)
                        ELSE NULL
                    END
                """.trimIndent()
            )
            recomputeConsecutiveStreaksForRikishiIds(d, null)
            d.execSQL(
                "INSERT OR REPLACE INTO scrape_meta (key, value, updated_at) VALUES ('client_db_metrics_v10', 'done', datetime('now'))"
            )
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    /**
     * One-time idempotent offline repair (~1.2s, SQLite 3.19 / API 26 compatible) stamped via scrape_meta['client_db_repair_v6']:
     *  1) Repairs 4 historical NSK<->SumoDB mis-merges (63rd Yokozuna 旭富士 正也, 若天狼, 双武蔵, 若結城) + backfills career_record_raw & heya_id
     *     and cleans post-retirement measurements moved onto retired orphans (540 荒海, 871 縄田, 648 成剛).
     *  2) Merges 10 duplicate NSK shells (recovering JSA photos, heya_staff & rekidai links) + removes 2 JSA dummy rows.
     *  3) Marks 2,463 ghost-active pre-1958 SumoDB historical wrestlers as is_retired = 1.
     *  4) Clears stale intai_basho/intai_raw on active wrestlers (e.g., 竜電), cleans shifted date-string heya_names (2,256 rows),
     *     corrects id=296 立洸/石橋 highest_rank, restores 竜電 (id=1770) & 藤乃山 (id=298) banzuke, awards, measurements & shikona_history.
     *  5) Cleans 0.0 / sentinel height & weight and 1899-01-01 placeholder birth dates.
     *  6) Backfills missing highest_rank, career_wins/losses/absences/basho_count (excluding Maezumo/Banzukegai W/L per JSA convention),
     *     debut_basho & retired intai_basho from banzuke.
     */
    private fun repairKnownMismergedRikishiIfNeeded(d: SQLiteDatabase) {
        val alreadyRepairedV6 = try {
            d.rawQuery("SELECT value FROM scrape_meta WHERE key = 'client_db_repair_v6' LIMIT 1", null).use { c ->
                c.moveToFirst() && c.getString(0) == "1"
            }
        } catch (_: Exception) {
            false
        }
        if (alreadyRepairedV6) return

        fun moveChildRefs(srcId: Int, dstId: Int) {
            // Update winner_rikishi_id via indexed east/west lookups BEFORE rewriting east/west IDs
            d.execSQL(
                "UPDATE torikumi SET winner_rikishi_id = ? WHERE east_rikishi_id = ? AND winner_rikishi_id = ?",
                arrayOf(dstId, srcId, srcId)
            )
            d.execSQL(
                "UPDATE torikumi SET winner_rikishi_id = ? WHERE west_rikishi_id = ? AND winner_rikishi_id = ?",
                arrayOf(dstId, srcId, srcId)
            )
            d.execSQL("UPDATE torikumi SET east_rikishi_id = ? WHERE east_rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE torikumi SET west_rikishi_id = ? WHERE west_rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE banzuke SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE all_time_yusho SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE all_time_sansho SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE basho_kaimei SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE basho_shindeshi SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE basho_intai SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf(dstId, srcId))
            d.execSQL("UPDATE rikishi_measurements SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf(dstId, srcId))
        }

        fun readRowValues(sql: String, arg: String): Array<Any?>? {
            return d.rawQuery(sql, arrayOf(arg)).use { c ->
                if (!c.moveToFirst()) return@use null
                Array<Any?>(c.columnCount) { i ->
                    when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_STRING -> c.getString(i)
                        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> null
                    }
                }
            }
        }

        try {
            d.beginTransaction()
            try {
                // 1) Swap 151 (第63代横綱 旭富士 正也, nsk=224, wrongly merged with sdb=1530) <-> 9818 (real 旭富士, sdb=1342)
                val row151 = readRowValues(
                    """
                    SELECT sumodb_id, real_name_sumodb, shikona_history_sumodb, highest_rank_sumodb,
                           career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
                           sumodb_career_breakdown_json, sumodb_extra_fields_json
                    FROM rikishi WHERE id = ?
                    """.trimIndent(),
                    "151"
                )
                val row9818 = readRowValues(
                    """
                    SELECT sumodb_id, real_name_sumodb, shikona_history_sumodb, toshiyori_history, university, heya_id,
                           highest_rank_sumodb, highest_rank_basho, sumodb_photo_url, sumodb_photo_local_path,
                           career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
                           makuuchi_record_raw, makuuchi_wins, makuuchi_losses, makuuchi_absences, makuuchi_basho_count,
                           yusho_makuuchi, yusho_juryo, yusho_makushita, yusho_sandanme, yusho_jonidan, yusho_jonokuchi,
                           jun_yusho_makuuchi, shukun_count, kanto_count, gino_count, kinboshi_count,
                           sumodb_career_breakdown_json, sumodb_extra_fields_json
                    FROM rikishi WHERE id = ?
                    """.trimIndent(),
                    "9818"
                )
                if (row151 != null && (row151[0] as? Long) == 1530L && row9818 != null && (row9818[0] as? Long) == 1342L) {
                    moveChildRefs(151, -151)
                    moveChildRefs(9818, 151)
                    moveChildRefs(-151, 9818)
                    d.execSQL(
                        """
                        UPDATE rikishi_shikona_history
                        SET shikona_jp = COALESCE(shikona_jp, (SELECT s.shikona_jp FROM rikishi_shikona_history s WHERE s.rikishi_id = 9818 AND s.basho_id = rikishi_shikona_history.basho_id)),
                            shikona_kana = COALESCE(shikona_kana, (SELECT s.shikona_kana FROM rikishi_shikona_history s WHERE s.rikishi_id = 9818 AND s.basho_id = rikishi_shikona_history.basho_id)),
                            old_shikona_jp = COALESCE(old_shikona_jp, (SELECT s.old_shikona_jp FROM rikishi_shikona_history s WHERE s.rikishi_id = 9818 AND s.basho_id = rikishi_shikona_history.basho_id))
                        WHERE rikishi_id = 151
                        """.trimIndent()
                    )
                    d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id = 9818")
                    d.execSQL("UPDATE rikishi SET sumodb_id = NULL WHERE id IN (151, 9818)")
                    d.execSQL(
                        """
                        UPDATE rikishi SET
                            sumodb_id=?, real_name_sumodb=?, shikona_history_sumodb=?, toshiyori_history=?, university=?, heya_id=?,
                            highest_rank_sumodb=?, highest_rank_basho=?, sumodb_photo_url=?, sumodb_photo_local_path=?,
                            career_record_raw=?, career_wins=?, career_losses=?, career_absences=?, career_basho_count=?,
                            makuuchi_record_raw=?, makuuchi_wins=?, makuuchi_losses=?, makuuchi_absences=?, makuuchi_basho_count=?,
                            yusho_makuuchi=?, yusho_juryo=?, yusho_makushita=?, yusho_sandanme=?, yusho_jonidan=?, yusho_jonokuchi=?,
                            jun_yusho_makuuchi=?, shukun_count=?, kanto_count=?, gino_count=?, kinboshi_count=?,
                            sumodb_career_breakdown_json=?, sumodb_extra_fields_json=?
                        WHERE id = 151
                        """.trimIndent(),
                        row9818
                    )
                    d.execSQL(
                        """
                        UPDATE rikishi SET
                            sumodb_id=?, data_source='sumodb', shikona='宮内 輝和', shikona_search='宮内輝和', shikona_kana=NULL,
                            real_name='宮内 輝和', real_name_sumodb=?, shikona_history='宮内 輝和', shikona_history_sumodb=?,
                            toshiyori_history=NULL, university=NULL, heya_id=NULL,
                            heya_name=(SELECT heya_name_at_basho FROM banzuke WHERE rikishi_id=9818 AND heya_name_at_basho IS NOT NULL ORDER BY basho_id DESC LIMIT 1),
                            birth_date_raw=NULL, birth_date=NULL,
                            shusshin=(SELECT pref_name FROM banzuke WHERE rikishi_id=9818 AND pref_name IS NOT NULL ORDER BY basho_id DESC LIMIT 1),
                            height_cm=NULL, weight_kg=NULL,
                            highest_rank='幕下 30', highest_rank_sumodb=?, highest_rank_basho=NULL,
                            sumodb_photo_url=NULL, sumodb_photo_local_path=NULL,
                            career_record_raw=?, career_wins=?, career_losses=?, career_absences=?, career_basho_count=?,
                            makuuchi_record_raw=NULL, makuuchi_wins=NULL, makuuchi_losses=NULL, makuuchi_absences=NULL, makuuchi_basho_count=NULL,
                            yusho_makuuchi=NULL, yusho_juryo=NULL, yusho_makushita=NULL, yusho_sandanme=NULL, yusho_jonidan=NULL, yusho_jonokuchi=NULL,
                            jun_yusho_makuuchi=NULL, shukun_count=NULL, kanto_count=NULL, gino_count=NULL, kinboshi_count=NULL,
                            sumodb_career_breakdown_json=?, sumodb_extra_fields_json=?
                        WHERE id = 9818
                        """.trimIndent(),
                        row151
                    )
                    d.execSQL("UPDATE rekidai_yokozuna_ozeki SET sumodb_id = 1342 WHERE linked_rikishi_id = 151")
                }

                // 2) 3-way repairs: (badNskId, badSdb, trueSumodbId, trueSdb, orphanNskId)
                val sumodbCols = """
                    sumodb_id, real_name_sumodb, shikona_history_sumodb, toshiyori_history, university,
                    highest_rank_sumodb, highest_rank_basho, sumodb_photo_url, sumodb_photo_local_path,
                    career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
                    makuuchi_record_raw, makuuchi_wins, makuuchi_losses, makuuchi_absences, makuuchi_basho_count,
                    yusho_makuuchi, yusho_juryo, yusho_makushita, yusho_sandanme, yusho_jonidan, yusho_jonokuchi,
                    jun_yusho_makuuchi, shukun_count, kanto_count, gino_count, kinboshi_count,
                    sumodb_career_breakdown_json, sumodb_extra_fields_json
                """.trimIndent()
                val sumodbSet = """
                    sumodb_id=?, real_name_sumodb=?, shikona_history_sumodb=?, toshiyori_history=?, university=?,
                    highest_rank_sumodb=?, highest_rank_basho=?, sumodb_photo_url=?, sumodb_photo_local_path=?,
                    career_record_raw=?, career_wins=?, career_losses=?, career_absences=?, career_basho_count=?,
                    makuuchi_record_raw=?, makuuchi_wins=?, makuuchi_losses=?, makuuchi_absences=?, makuuchi_basho_count=?,
                    yusho_makuuchi=?, yusho_juryo=?, yusho_makushita=?, yusho_sandanme=?, yusho_jonidan=?, yusho_jonokuchi=?,
                    jun_yusho_makuuchi=?, shukun_count=?, kanto_count=?, gino_count=?, kinboshi_count=?,
                    sumodb_career_breakdown_json=?, sumodb_extra_fields_json=?
                """.trimIndent()
                val threeWay = arrayOf(
                    intArrayOf(391, 490, 9766, 226, 540), // 若天狼 啓介 / 荒海
                    intArrayOf(634, 655, 9768, 480, 871), // 双武蔵 / 縄田
                    intArrayOf(715, 482, 9767, 306, 648)  // 若結城 / 成剛
                )
                for (g in threeWay) {
                    val badId = g[0]
                    val badSdb = g[1].toLong()
                    val trueId = g[2]
                    val trueSdb = g[3].toLong()
                    val orphanId = g[4]
                    val rBad = readRowValues("SELECT $sumodbCols FROM rikishi WHERE id = ?", badId.toString())
                    val rTrue = readRowValues("SELECT $sumodbCols FROM rikishi WHERE id = ?", trueId.toString())
                    val trueHeyaId = d.rawQuery("SELECT heya_id FROM rikishi WHERE id = ?", arrayOf(trueId.toString())).use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null
                    }
                    val orphanOk = d.rawQuery(
                        "SELECT 1 FROM rikishi WHERE id = ? AND sumodb_id IS NULL",
                        arrayOf(orphanId.toString())
                    ).use { it.moveToFirst() }
                    if (rBad != null && (rBad[0] as? Long) == badSdb && rTrue != null && (rTrue[0] as? Long) == trueSdb && orphanOk) {
                        moveChildRefs(badId, orphanId)
                        moveChildRefs(trueId, badId)
                        when (badId) {
                            391 -> {
                                d.execSQL("UPDATE rikishi_shikona_history SET rikishi_id=540 WHERE rikishi_id=391 AND basho_id IN ('199305','199307')")
                                d.execSQL("UPDATE rikishi_shikona_history SET shikona_jp='若天狼', shikona_kana='わかてんろう', old_shikona_jp='上河' WHERE rikishi_id=391 AND basho_id='199511'")
                                d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id=9766")
                            }
                            634 -> {
                                d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id=634 AND basho_id='199503'")
                                d.execSQL("UPDATE rikishi_shikona_history SET shikona_jp='双武蔵', shikona_kana='ふたむさし', old_shikona_jp='橋ノ本' WHERE rikishi_id=634 AND basho_id='200011'")
                                d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id=9768")
                                d.execSQL("UPDATE rikishi SET shikona_en='Futamusashi' WHERE id=634 AND shikona_en='Hashimotoyama Katsuhito'")
                            }
                            else -> d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id = ?", arrayOf(trueId))
                        }
                        d.execSQL("UPDATE rikishi SET sumodb_id = NULL WHERE id IN (?, ?)", arrayOf(badId, trueId))
                        d.execSQL("UPDATE rikishi SET $sumodbSet, data_source='merged_all' WHERE id = ?", rBad + orphanId)
                        d.execSQL(
                            """
                            UPDATE rikishi SET
                                debut_basho = COALESCE(debut_basho, (SELECT MIN(basho_id) FROM banzuke WHERE rikishi_id = ?)),
                                real_name = COALESCE(real_name, real_name_sumodb)
                            WHERE id = ?
                            """.trimIndent(),
                            arrayOf(orphanId, orphanId)
                        )
                        d.execSQL("UPDATE rikishi SET $sumodbSet WHERE id = ?", rTrue + badId)
                        if (trueHeyaId != null) {
                            d.execSQL("UPDATE rikishi SET heya_id = COALESCE(heya_id, ?) WHERE id = ?", arrayOf<Any>(trueHeyaId, badId))
                        }
                        d.execSQL("DELETE FROM rikishi WHERE id = ?", arrayOf(trueId))
                    }
                }
                // Ensure id=634 (双武蔵) has official career stats (excluding Maezumo/Banzukegai W/L) and heya_id=43
                d.execSQL(
                    """
                    UPDATE rikishi SET
                        heya_id = COALESCE(heya_id, 43),
                        career_wins = (SELECT SUM(COALESCE(wins,0)) FROM banzuke WHERE rikishi_id = 634 AND division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200)),
                        career_losses = (SELECT SUM(COALESCE(losses,0)) FROM banzuke WHERE rikishi_id = 634 AND division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200)),
                        career_absences = (SELECT SUM(COALESCE(absences,0)) FROM banzuke WHERE rikishi_id = 634 AND division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200)),
                        career_basho_count = (SELECT COUNT(*) FROM banzuke WHERE rikishi_id = 634 AND division_code != 8 AND rank_name != '番付外'),
                        career_record_raw = (
                            SELECT SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(wins,0) ELSE 0 END) || '勝' ||
                                   SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(losses,0) ELSE 0 END) || '敗' ||
                                   CASE WHEN SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(absences,0) ELSE 0 END) > 0
                                        THEN SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(absences,0) ELSE 0 END) || '休'
                                        ELSE '' END ||
                                   '(' || SUM(CASE WHEN division_code != 8 AND rank_name != '番付外' THEN 1 ELSE 0 END) || '場所)'
                            FROM banzuke WHERE rikishi_id = 634
                        )
                    WHERE id = 634 AND sumodb_id = 480
                    """.trimIndent()
                )

                // 3) Merge 10 duplicate NSK shells (copying stranded JSA photos & updating heya_staff/rekidai links) + delete 2 JSA dummies
                val dupPairs = arrayOf(
                    intArrayOf(156, 78),   // 春日富士
                    intArrayOf(173, 33),   // 若翔洋
                    intArrayOf(176, 31),   // 小城乃花
                    intArrayOf(183, 85),   // 鬼雷砲
                    intArrayOf(185, 72),   // 琴ヶ梅
                    intArrayOf(196, 61),   // 三杉里
                    intArrayOf(204, 109),  // 旭里
                    intArrayOf(235, 57),   // 小錦
                    intArrayOf(957, 34),   // 久島海
                    intArrayOf(1283, 1260) // 大翔地
                )
                for (p in dupPairs) {
                    val dupId = p[0]
                    val realId = p[1]
                    val dRow = readRowValues(
                        "SELECT nsk_id, photo_url, photo_local_path, thumb_url, thumb_local_path FROM rikishi WHERE id = ? AND sumodb_id IS NULL",
                        dupId.toString()
                    )
                    val rNsk = d.rawQuery(
                        "SELECT nsk_id FROM rikishi WHERE id = ? AND sumodb_id IS NOT NULL",
                        arrayOf(realId.toString())
                    ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
                    if (dRow != null && rNsk != null) {
                        val photoLocal = dRow[2] as? String
                        if (!photoLocal.isNullOrBlank()) {
                            d.execSQL(
                                """
                                UPDATE rikishi SET
                                    photo_url = COALESCE(photo_url, ?),
                                    photo_local_path = COALESCE(photo_local_path, ?),
                                    thumb_url = COALESCE(thumb_url, ?),
                                    thumb_local_path = COALESCE(thumb_local_path, ?)
                                WHERE id = ?
                                """.trimIndent(),
                                arrayOf(dRow[1], dRow[2], dRow[3], dRow[4], realId)
                            )
                        }
                        val dupNsk = dRow[0] as? Long
                        if (dupNsk != null) {
                            d.execSQL(
                                "UPDATE heya_staff SET linked_rikishi_nsk_id = ? WHERE linked_rikishi_nsk_id = ?",
                                arrayOf(rNsk, dupNsk)
                            )
                            d.execSQL(
                                "UPDATE rekidai_yokozuna_ozeki SET linked_rikishi_nsk_id = ? WHERE linked_rikishi_nsk_id = ?",
                                arrayOf(rNsk, dupNsk)
                            )
                        }
                        d.execSQL("DELETE FROM rikishi WHERE id = ? AND sumodb_id IS NULL", arrayOf(dupId))
                    }
                }
                // Fix 小錦 rekidai_yokozuna_ozeki.linked_rikishi_nsk_id even if dup 235 was deleted in v1
                d.execSQL("UPDATE rekidai_yokozuna_ozeki SET linked_rikishi_nsk_id = 48 WHERE linked_rikishi_id = 57 AND linked_rikishi_nsk_id = 306")
                d.execSQL("DELETE FROM rikishi WHERE id IN (965, 966) AND sumodb_id IS NULL AND shikona IN ('-', '- 力士プロフィール')")

                // 4) Mark 2,463 ghost-active historical SumoDB wrestlers as retired & clean stale intai/sentinel fields
                d.execSQL(
                    """
                    UPDATE rikishi SET is_retired = 1
                    WHERE is_retired = 0 AND nsk_id IS NULL AND (current_rank IS NULL OR current_rank = '')
                    """.trimIndent()
                )
                d.execSQL(
                    """
                    UPDATE rikishi SET intai_basho = NULL, intai_raw = NULL
                    WHERE is_retired = 0 AND current_rank IS NOT NULL AND current_rank != '' AND intai_basho IS NOT NULL
                    """.trimIndent()
                )
                d.execSQL("UPDATE rikishi SET height_cm = NULL WHERE height_cm IS NOT NULL AND (height_cm <= 0 OR (height_cm = 100.0 AND weight_kg = 100.0) OR height_cm < 100.0)")
                d.execSQL("UPDATE rikishi SET weight_kg = NULL WHERE weight_kg IS NOT NULL AND (weight_kg <= 0 OR (height_cm IS NULL AND weight_kg = 100.0) OR weight_kg < 35.0)")
                d.execSQL("UPDATE rikishi SET birth_date = NULL, birth_date_raw = NULL WHERE birth_date = '1899-01-01'")
                // Clean 2,256 pre-1958 SumoDB rows where a basho date (e.g. '1954.05') shifted into heya_name
                d.execSQL("UPDATE rikishi SET heya_name = NULL WHERE heya_name GLOB '[0-9][0-9][0-9][0-9]*'")
                // Fix id=296 (立洸/石橋) whose JSA highest_rank lagged at 幕下十一枚目 despite reaching 前頭6枚目 in 199207
                d.execSQL("UPDATE rikishi SET highest_rank = '前頭六枚目' WHERE id = 296 AND highest_rank = '幕下十一枚目' AND highest_rank_sumodb = '前頭 6'")

                // 5) Restore polluted banzuke rows on id=1770 (竜電, 9 貴ノ岩 rows 201005-201211) and id=298 (藤乃山, 旭光 rows 199203-201211)
                //    so zero duplicate banzuke entries exist and career totals, pref_name, shikona_kana & rank_order match official records.
                data class FixedBz(
                    val bashoId: String,
                    val div: Int,
                    val side: String,
                    val rankName: String,
                    val fullRank: String,
                    val rankVal: Int,
                    val rankOrder: Int,
                    val wins: Int,
                    val losses: Int,
                    val abs: Int,
                    val recRaw: String,
                    val hoshi: String,
                    val award: String? = null,
                    val isDebut: Int = 0
                )
                val ryudenFixes = listOf(
                    FixedBz("201005", 3, "east", "幕下29枚目", "東幕下29枚目", 729, 29, 4, 3, 0, "4勝3敗", "-●-●○--○-●-○○--"),
                    FixedBz("201009", 3, "east", "幕下39枚目", "東幕下39枚目", 739, 39, 3, 4, 0, "3勝4敗", "-●-●○--○-●●--○-"),
                    FixedBz("201011", 3, "east", "幕下46枚目", "東幕下46枚目", 746, 46, 5, 2, 0, "5勝2敗", "-○-●-○●--○-○--○"),
                    FixedBz("201101", 3, "east", "幕下33枚目", "東幕下33枚目", 733, 33, 4, 3, 0, "4勝3敗", "-●-○●-○--○○--●-"),
                    FixedBz("201203", 3, "west", "幕下14枚目", "西幕下14枚目", 714, 14, 6, 1, 0, "6勝1敗", "-○-○-○-○●--○--○"),
                    FixedBz("201205", 3, "east", "幕下5枚目", "東幕下5枚目", 705, 5, 3, 4, 0, "3勝4敗", "-●-○-●○--●●-○--"),
                    FixedBz("201207", 3, "west", "幕下8枚目", "西幕下8枚目", 708, 8, 3, 4, 0, "3勝4敗", "-□-●●-○--○●--●-"),
                    FixedBz("201209", 3, "east", "幕下12枚目", "東幕下12枚目", 712, 12, 7, 0, 0, "7勝0敗 優", "○-○-○--○○-○-○--", award = "優"),
                    FixedBz("201211", 2, "west", "十両12枚目", "西十両12枚目", 612, 12, 4, 5, 6, "4勝5敗6休", "○●○○●○●●■------", isDebut = 1)
                )
                for (fx in ryudenFixes) {
                    d.execSQL(
                        """
                        UPDATE banzuke
                        SET division_code = ?, side = ?, rank_name = ?, full_rank_name = ?, rank_value = ?, rank_order = ?,
                            shikona = '竜電', shikona_kana = 'りゅうでん', pref_name = '山梨県',
                            wins = ?, losses = ?, absences = ?, record_raw = ?,
                            hoshi_str = ?, award_marks = ?, is_division_debut = ?
                        WHERE rikishi_id = 1770 AND basho_id = ?
                          AND (shikona LIKE '%貴ノ岩%' OR pref_name != '山梨県' OR shikona_kana = 'たかのいわ' OR is_division_debut != ?)
                        """.trimIndent(),
                        arrayOf<Any?>(
                            fx.div, fx.side, fx.rankName, fx.fullRank, fx.rankVal, fx.rankOrder,
                            fx.wins, fx.losses, fx.abs, fx.recRaw, fx.hoshi, fx.award, fx.isDebut,
                            fx.bashoId, fx.isDebut
                        )
                    )
                }

                // Clean id=298 (藤乃山): remove 48 post-retirement 旭光 rows (200411-201211) duplicated from id=411
                d.execSQL(
                    "DELETE FROM banzuke WHERE rikishi_id = 298 AND basho_id > '200409' AND shikona IN ('旭光', '本田')"
                )
                // Reconstruct id=298's active-career (199205-200407) banzuke rows from its own torikumi records
                data class ParsedToriRank(val side: String, val div: Int, val num: Int, val rankVal: Int)
                data class ToriBzBuild(
                    var div: Int,
                    var side: String,
                    var rankName: String,
                    var fullRank: String,
                    var rankVal: Int,
                    var rankOrder: Int,
                    var shikona: String,
                    val hoshi: CharArray = CharArray(15) { '-' },
                    var w: Int = 0,
                    var l: Int = 0
                )
                fun parseToriShortRank(rk: String, fallbackDiv: Int): ParsedToriRank? {
                    val clean = rk.trim()
                    if (clean.length < 3) return null
                    val side = when (clean[0]) {
                        '東' -> "east"
                        '西' -> "west"
                        else -> return null
                    }
                    val num = clean.drop(2).toIntOrNull() ?: return null
                    val (div, base) = when (clean[1]) {
                        '下' -> 3 to 700
                        '三' -> 4 to 800
                        '二' -> 5 to 900
                        '口' -> 6 to 1000
                        else -> fallbackDiv to (400 + fallbackDiv * 100)
                    }
                    return ParsedToriRank(side, div, num, base + num)
                }
                fun rankLabelFromDivNum(div: Int, num: Int): String {
                    val prefix = when (div) {
                        3 -> "幕下"
                        4 -> "三段目"
                        5 -> "序二段"
                        6 -> "序ノ口"
                        else -> return ""
                    }
                    return if (num == 1) "${prefix}筆頭" else "${prefix}${num}枚目"
                }
                fun kanaForFujino(sh: String): String = when (sh) {
                    "後藤" -> "ごとう"
                    "藤ノ花" -> "ふじのはな"
                    else -> "ふじのやま"
                }
                val fujinoHasPolluted = d.rawQuery(
                    """
                    SELECT 1 FROM banzuke
                    WHERE rikishi_id = 298
                      AND (shikona IN ('本田', '旭光') OR pref_name != '埼玉県'
                           OR shikona_kana IN ('ほんだ', 'きょくひかり')
                           OR rank_name = '序二段18枚目'
                           OR (basho_id IN ('200011', '200409') AND side = 'east'))
                    LIMIT 1
                    """.trimIndent(),
                    null
                ).use { it.moveToFirst() }
                if (fujinoHasPolluted) {
                    val built298 = HashMap<String, ToriBzBuild>(80)
                    d.rawQuery(
                        """
                        SELECT basho_id, division_code, day, is_playoff,
                               CASE WHEN east_rikishi_id = 298 THEN east_rank ELSE west_rank END,
                               CASE WHEN east_rikishi_id = 298 THEN east_shikona ELSE west_shikona END,
                               winner_rikishi_id, is_fusensho
                        FROM torikumi
                        WHERE (east_rikishi_id = 298 OR west_rikishi_id = 298) AND basho_id <= '200409'
                        ORDER BY basho_id ASC, is_playoff ASC, day ASC
                        """.trimIndent(),
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val bid = c.getString(0) ?: continue
                            val bDiv = c.getInt(1)
                            val bDay = c.getInt(2)
                            val isPo = c.getInt(3)
                            val rkStr = c.getString(4) ?: ""
                            val shStr = c.getString(5)?.trim()?.ifBlank { "藤乃山" } ?: "藤乃山"
                            val winId = if (c.isNull(6)) null else c.getInt(6)
                            val fusen = c.getInt(7) == 1
                            val rec = built298.getOrPut(bid) {
                                val parsed = parseToriShortRank(rkStr, bDiv)
                                val side = parsed?.side ?: "east"
                                val div = parsed?.div ?: bDiv
                                val num = (parsed?.num ?: 1).coerceAtLeast(1)
                                val rv = parsed?.rankVal ?: (400 + div * 100 + num)
                                val rName = rankLabelFromDivNum(div, num)
                                val sideJp = if (side == "east") "東" else "西"
                                ToriBzBuild(div, side, rName, "$sideJp$rName", rv, num, shStr)
                            }
                            if (isPo == 0 && bDay in 1..15) {
                                if (winId == 298) {
                                    rec.hoshi[bDay - 1] = if (fusen) '□' else '○'
                                    rec.w++
                                } else if (winId != null || fusen) {
                                    rec.hoshi[bDay - 1] = if (fusen) '■' else '●'
                                    rec.l++
                                }
                            }
                        }
                    }
                    for ((bid, b) in built298) {
                        val abs = (7 - b.w - b.l).coerceAtLeast(0)
                        val recRaw = formatRecordRaw(b.w, b.l, abs, isFullBasho = true) ?: "${b.w}勝${b.l}敗"
                        d.execSQL(
                            """
                            UPDATE banzuke
                            SET division_code = ?, side = ?, rank_name = ?, full_rank_name = ?, rank_value = ?, rank_order = ?,
                                shikona = ?, shikona_kana = ?, pref_name = '埼玉県',
                                wins = ?, losses = ?, absences = ?, record_raw = ?,
                                hoshi_str = ?, is_division_debut = 0
                            WHERE rikishi_id = 298 AND basho_id = ?
                            """.trimIndent(),
                            arrayOf<Any>(
                                b.div, b.side, b.rankName, b.fullRank, b.rankVal, b.rankOrder,
                                b.shikona, kanaForFujino(b.shikona),
                                b.w, b.l, abs, recRaw, String(b.hoshi), bid
                            )
                        )
                    }
                    // Fix id=298's 4 non-torikumi rows (199203 Maezumo 藤ノ花 + 3 full-kyujo Makushita bashos with verified sides)
                    d.execSQL(
                        "UPDATE banzuke SET shikona = '藤ノ花', shikona_kana = 'ふじのはな', pref_name = '埼玉県' WHERE rikishi_id = 298 AND basho_id = '199203'"
                    )
                    data class FujinoKyujo(val bid: String, val side: String, val rv: Int, val order: Int, val rankName: String)
                    val fujinoKyujo = listOf(
                        FujinoKyujo("200011", "west", 724, 24, "幕下24枚目"),
                        FujinoKyujo("200205", "east", 706, 6, "幕下6枚目"),
                        FujinoKyujo("200409", "west", 708, 8, "幕下8枚目")
                    )
                    for (fk in fujinoKyujo) {
                        val sideJp = if (fk.side == "east") "東" else "西"
                        d.execSQL(
                            """
                            UPDATE banzuke
                            SET division_code = 3, side = ?, rank_name = ?, full_rank_name = ?, rank_value = ?, rank_order = ?,
                                shikona = '藤乃山', shikona_kana = 'ふじのやま', pref_name = '埼玉県',
                                wins = 0, losses = 0, absences = 7, record_raw = '全休',
                                hoshi_str = '---------------', is_division_debut = 0
                            WHERE rikishi_id = 298 AND basho_id = ?
                            """.trimIndent(),
                            arrayOf<Any>(fk.side, fk.rankName, "$sideJp${fk.rankName}", fk.rv, fk.order, fk.bid)
                        )
                    }
                }
                // Ensure 199203 Maezumo shikona for id=298 is 藤ノ花 even if upgrading from v5
                d.execSQL(
                    "UPDATE banzuke SET shikona = '藤ノ花', shikona_kana = 'ふじのはな', pref_name = '埼玉県' WHERE rikishi_id = 298 AND basho_id = '199203' AND shikona != '藤ノ花'"
                )
                // Clean secondary table leaks for id=1770 (竜電), id=298 (藤乃山), and 3-way mis-merged orphans (540/871/648)
                d.execSQL(
                    "UPDATE banzuke SET award_marks = NULL WHERE rikishi_id = 1770 AND basho_id IN ('200905', '200911', '201111') AND award_marks IN ('同', '優')"
                )
                d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id = 1770 AND shikona_en LIKE '%Takanoiwa%'")
                d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id = 298 AND (shikona_jp = '旭光' OR old_shikona_jp = '本田')")
                d.execSQL("DELETE FROM rikishi_measurements WHERE rikishi_id = 298 AND basho_id > '200409'")
                d.execSQL("DELETE FROM rikishi_measurements WHERE rikishi_id = 540 AND basho_id > '200203'")
                d.execSQL("DELETE FROM rikishi_measurements WHERE rikishi_id = 871 AND basho_id > '200207'")
                d.execSQL("DELETE FROM rikishi_measurements WHERE rikishi_id = 648 AND basho_id > '200211'")
                // Restore id=298 藤乃山 official career summary (undoes v3 overwrite from polluted 旭光 rows)
                d.execSQL(
                    """
                    UPDATE rikishi SET
                        career_wins = 277,
                        career_losses = 223,
                        career_absences = 25,
                        career_basho_count = 76,
                        intai_basho = '200409',
                        career_record_raw = '277勝223敗25休(76場所)'
                    WHERE id = 298 AND nsk_id = 1065
                    """.trimIndent()
                )

                // 6) Fast single-pass backfill for ~6,500 historical wrestlers missing highest_rank/career_wins/debut/intai
                //    (also corrects any rows that ran v2 with Maezumo/Banzukegai folded into career stats)
                val hadV2 = try {
                    d.rawQuery("SELECT value FROM scrape_meta WHERE key = 'client_db_repair_v2' LIMIT 1", null).use { c ->
                        c.moveToFirst() && c.getString(0) == "1"
                    }
                } catch (_: Exception) {
                    false
                }
                val missingIds = HashSet<Int>(8192)
                d.rawQuery(
                    if (hadV2) {
                        """
                        SELECT id
                        FROM rikishi
                        WHERE ((highest_rank IS NULL OR highest_rank = '') AND (highest_rank_sumodb IS NULL OR highest_rank_sumodb = ''))
                           OR career_wins IS NULL
                           OR (career_record_raw IS NULL AND nsk_id IS NULL)
                           OR debut_basho IS NULL OR debut_basho = ''
                           OR (is_retired = 1 AND (intai_basho IS NULL OR intai_basho = ''))
                        """.trimIndent()
                    } else {
                        """
                        SELECT id
                        FROM rikishi
                        WHERE ((highest_rank IS NULL OR highest_rank = '') AND (highest_rank_sumodb IS NULL OR highest_rank_sumodb = ''))
                           OR career_wins IS NULL
                           OR debut_basho IS NULL OR debut_basho = ''
                           OR (is_retired = 1 AND (intai_basho IS NULL OR intai_basho = ''))
                        """.trimIndent()
                    },
                    null
                ).use { c ->
                    while (c.moveToNext()) missingIds.add(c.getInt(0))
                }
                if (missingIds.isNotEmpty()) {
                    class Agg(
                        var bestTier: Int = Int.MAX_VALUE,
                        var bestNorm: Int = Int.MAX_VALUE,
                        var bestRankName: String? = null,
                        var wins: Int = 0,
                        var losses: Int = 0,
                        var absences: Int = 0,
                        var bashos: Int = 0,
                        var hasWl: Boolean = false,
                        var minBasho: String? = null,
                        var maxBasho: String? = null
                    )
                    val aggMap = HashMap<Int, Agg>(missingIds.size)
                    d.rawQuery(
                        "SELECT rikishi_id, basho_id, division_code, rank_value, rank_name, wins, losses, absences FROM banzuke",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val rid = c.getInt(0)
                            if (rid !in missingIds) continue
                            val a = aggMap.getOrPut(rid) { Agg() }
                            val bid = c.getString(1) ?: ""
                            val div = c.getInt(2)
                            val rv = if (c.isNull(3)) 9999 else c.getInt(3)
                            val rName = c.getString(4) ?: ""
                            val isBanzukegai = div == 8 || rName == "番付外" || rv >= 1200
                            val isRankedOfficial = div in 1..6 && !isBanzukegai && !rName.contains("前相")
                            val hasRowResult = !c.isNull(5) || !c.isNull(6) || !c.isNull(7)
                            if (!isBanzukegai && (hasRowResult || div == 7)) {
                                a.bashos++
                            }
                            if (bid.isNotEmpty()) {
                                if (a.minBasho == null || bid < a.minBasho!!) a.minBasho = bid
                                if (a.maxBasho == null || bid > a.maxBasho!!) a.maxBasho = bid
                            }
                            if (isRankedOfficial && (!c.isNull(5) || !c.isNull(6))) {
                                a.hasWl = true
                                a.wins += if (c.isNull(5)) 0 else c.getInt(5)
                                a.losses += if (c.isNull(6)) 0 else c.getInt(6)
                                a.absences += if (c.isNull(7)) 0 else c.getInt(7)
                            }
                            val tier = banzukeRankTier(div, rv, rName)
                            val norm = banzukeNormCareerRankValue(div, rv, rName)
                            val cleanBestRank = rName.replace(LEADING_RANK_PREFIX_REGEX, "").trim().ifBlank {
                                when (tier) {
                                    1 -> "横綱"
                                    2 -> "大関"
                                    3 -> "関脇"
                                    4 -> "小結"
                                    5 -> "前頭"
                                    6 -> "十両"
                                    7 -> "幕下"
                                    8 -> "三段目"
                                    9 -> "序二段"
                                    10 -> "序ノ口"
                                    else -> ""
                                }
                            }
                            if (cleanBestRank.isNotBlank() && (tier < a.bestTier || (tier == a.bestTier && norm < a.bestNorm))) {
                                a.bestTier = tier
                                a.bestNorm = norm
                                a.bestRankName = cleanBestRank
                            }
                        }
                    }
                    val stmt = d.compileStatement(
                        if (hadV2) {
                            """
                            UPDATE rikishi SET
                                highest_rank = COALESCE(NULLIF(highest_rank, ''), ?),
                                career_wins = CASE WHEN career_record_raw IS NULL AND nsk_id IS NULL THEN ? ELSE COALESCE(career_wins, ?) END,
                                career_losses = CASE WHEN career_record_raw IS NULL AND nsk_id IS NULL THEN ? ELSE COALESCE(career_losses, ?) END,
                                career_absences = CASE WHEN career_record_raw IS NULL AND nsk_id IS NULL THEN ? ELSE COALESCE(career_absences, ?) END,
                                career_basho_count = CASE WHEN career_record_raw IS NULL AND nsk_id IS NULL THEN ? ELSE COALESCE(career_basho_count, ?) END,
                                debut_basho = COALESCE(NULLIF(debut_basho, ''), ?),
                                intai_basho = CASE WHEN is_retired = 1 THEN COALESCE(NULLIF(intai_basho, ''), ?) ELSE intai_basho END
                            WHERE id = ?
                            """.trimIndent()
                        } else {
                            """
                            UPDATE rikishi SET
                                highest_rank = COALESCE(NULLIF(highest_rank, ''), ?),
                                career_wins = COALESCE(career_wins, ?),
                                career_losses = COALESCE(career_losses, ?),
                                career_absences = COALESCE(career_absences, ?),
                                career_basho_count = COALESCE(career_basho_count, ?),
                                debut_basho = COALESCE(NULLIF(debut_basho, ''), ?),
                                intai_basho = CASE WHEN is_retired = 1 THEN COALESCE(NULLIF(intai_basho, ''), ?) ELSE intai_basho END
                            WHERE id = ?
                            """.trimIndent()
                        }
                    )
                    try {
                        for ((rid, a) in aggMap) {
                            stmt.clearBindings()
                            if (a.bestRankName != null) stmt.bindString(1, a.bestRankName!!) else stmt.bindNull(1)
                            if (hadV2) {
                                if (a.hasWl) {
                                    stmt.bindLong(2, a.wins.toLong()); stmt.bindLong(3, a.wins.toLong())
                                    stmt.bindLong(4, a.losses.toLong()); stmt.bindLong(5, a.losses.toLong())
                                    stmt.bindLong(6, a.absences.toLong()); stmt.bindLong(7, a.absences.toLong())
                                } else {
                                    stmt.bindNull(2); stmt.bindNull(3)
                                    stmt.bindNull(4); stmt.bindNull(5)
                                    stmt.bindNull(6); stmt.bindNull(7)
                                }
                                if (a.bashos > 0) {
                                    stmt.bindLong(8, a.bashos.toLong()); stmt.bindLong(9, a.bashos.toLong())
                                } else {
                                    stmt.bindNull(8); stmt.bindNull(9)
                                }
                                if (a.minBasho != null) stmt.bindString(10, a.minBasho!!) else stmt.bindNull(10)
                                if (a.maxBasho != null) stmt.bindString(11, a.maxBasho!!) else stmt.bindNull(11)
                                stmt.bindLong(12, rid.toLong())
                            } else {
                                if (a.hasWl) {
                                    stmt.bindLong(2, a.wins.toLong())
                                    stmt.bindLong(3, a.losses.toLong())
                                    stmt.bindLong(4, a.absences.toLong())
                                } else {
                                    stmt.bindNull(2)
                                    stmt.bindNull(3)
                                    stmt.bindNull(4)
                                }
                                if (a.bashos > 0) stmt.bindLong(5, a.bashos.toLong()) else stmt.bindNull(5)
                                if (a.minBasho != null) stmt.bindString(6, a.minBasho!!) else stmt.bindNull(6)
                                if (a.maxBasho != null) stmt.bindString(7, a.maxBasho!!) else stmt.bindNull(7)
                                stmt.bindLong(8, rid.toLong())
                            }
                            stmt.executeUpdateDelete()
                        }
                    } finally {
                        stmt.close()
                    }
                }

                d.execSQL(
                    "INSERT OR REPLACE INTO scrape_meta (key, value, updated_at) VALUES ('client_db_repair_v6', '1', ?)",
                    arrayOf<Any>(java.time.Instant.now().toString())
                )
                d.setTransactionSuccessful()
            } finally {
                d.endTransaction()
            }
        } catch (e: Exception) {
            android.util.Log.w("SumoDatabase", "Offline DB repair v6 skipped: ${e.message}", e)
        }
    }

    /**
     * One-time idempotent repair (client_db_repair_v8): strips 2 verified upstream bogus '優' marks
     * on rikishi_id=1770 (竜電) in 201209 div=2 (7勝8敗) and 200911 div=3 (5勝2敗) that contradicted all_time_yusho.
     */
    private fun repairDirtyAwardMarksV8IfNeeded(d: SQLiteDatabase) {
        val alreadyRepairedV8 = try {
            d.rawQuery("SELECT value FROM scrape_meta WHERE key = 'client_db_repair_v8' LIMIT 1", null).use { c ->
                c.moveToFirst() && c.getString(0) == "1"
            }
        } catch (_: Exception) {
            false
        }
        if (alreadyRepairedV8) return
        try {
            d.beginTransaction()
            try {
                d.execSQL(
                    """
                    UPDATE banzuke
                    SET award_marks = NULLIF(REPLACE(award_marks, '優', ''), '')
                    WHERE rikishi_id = 1770
                      AND ((basho_id = '201209' AND division_code = 2) OR (basho_id = '200911' AND division_code = 3))
                      AND award_marks LIKE '%優%'
                    """.trimIndent()
                )
                d.execSQL(
                    "INSERT OR REPLACE INTO scrape_meta (key, value, updated_at) VALUES ('client_db_repair_v8', '1', ?)",
                    arrayOf<Any>(java.time.Instant.now().toString())
                )
                d.setTransactionSuccessful()
            } finally {
                d.endTransaction()
            }
        } catch (e: Exception) {
            android.util.Log.w("SumoDatabase", "Offline DB repair v8 skipped: ${e.message}", e)
        }
    }

    /**
     * One-time idempotent offline repair stamped via scrape_meta['client_db_repair_v7']:
     *  1) Reconciles all post-base incremental bashos (> '202611') so kaimei updates rikishi.shikona_history
     *     & shikona_history_sumodb (including name reversions like 井上 → 肥後ノ海 → 井上), upgrades stale
     *     highest_rank_sumodb / highest_rank, backfills division-debut promo milestones (新十両/新入幕/新三役/大関/横綱),
     *     and keeps heya_rikishi_roster aligned with the latest banzuke.
     *  2) Backfills shikona_history from chronological banzuke names for historical wrestlers whose
     *     shikona_history and shikona_history_sumodb are both NULL and who used >= 2 distinct base shikonas.
     */
    private fun repairKaimeiAndDerivedFieldsV7IfNeeded(d: SQLiteDatabase) {
        val alreadyRepairedV7 = try {
            d.rawQuery("SELECT value FROM scrape_meta WHERE key = 'client_db_repair_v7' LIMIT 1", null).use { c ->
                c.moveToFirst() && c.getString(0) == "1"
            }
        } catch (_: Exception) {
            false
        }
        if (alreadyRepairedV7) return

        try {
            d.beginTransaction()
            try {
                // 0) Clean embedded UTF-8 BOM (\uFEFF), Edo-era date heya_name, shifted-date shusshin,
                //    duplicate NSK shell id=1283 (大翔地 -> id=1260), and retired wrestlers lingering in heya_rikishi_roster
                val bomTables = arrayOf(
                    "rikishi" to "shikona_history_sumodb",
                    "banzuke" to "shikona_kana",
                    "basho_kaimei" to "kana",
                    "basho_intai" to "kana",
                    "basho_shindeshi" to "kana",
                    "rikishi_shikona_history" to "shikona_kana"
                )
                for ((tbl, col) in bomTables) {
                    d.execSQL(
                        "UPDATE $tbl SET $col = REPLACE($col, char(65279), '') WHERE $col LIKE '%' || char(65279) || '%'"
                    )
                }
                d.execSQL(
                    "UPDATE rikishi SET heya_name = NULL WHERE heya_name LIKE '%年%月%日%' OR heya_name LIKE '安政%' OR heya_name LIKE '慶応%'"
                )
                d.execSQL(
                    "UPDATE rikishi SET shusshin = NULL WHERE shusshin GLOB '[0-9][0-9][0-9][0-9].*'"
                )
                d.execSQL(
                    "UPDATE banzuke SET pref_name = NULL WHERE pref_name GLOB '[0-9][0-9][0-9][0-9].*'"
                )
                // Restore 大翔地 in id=1260's shikona_history (even if v6 already deleted duplicate shell id=1283)
                val hasDup1283 = d.rawQuery(
                    "SELECT 1 FROM rikishi WHERE id = 1283 AND nsk_id = 2401 AND sumodb_id IS NULL",
                    null
                ).use { it.moveToFirst() }
                val hasDst1260 = d.rawQuery(
                    "SELECT 1 FROM rikishi WHERE id = 1260 AND nsk_id = 2384",
                    null
                ).use { it.moveToFirst() }
                if (hasDst1260) {
                    d.execSQL(
                        "UPDATE rikishi SET shikona_history = '大翔地 → オランバヤル' WHERE id = 1260 AND (shikona_history IS NULL OR shikona_history = 'オランバヤル')"
                    )
                    if (hasDup1283) {
                        val bz1283 = d.rawQuery("SELECT COUNT(*) FROM banzuke WHERE rikishi_id = 1283", null).use { c ->
                            if (c.moveToFirst()) c.getInt(0) else 1
                        }
                        if (bz1283 == 0) {
                            d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id = 1283")
                            d.execSQL("DELETE FROM rikishi WHERE id = 1283")
                        }
                    }
                }
                // Drop already-retired wrestlers (e.g. 202611 retirees) from active heya roster even offline
                d.execSQL(
                    "DELETE FROM heya_rikishi_roster WHERE nsk_id IN (SELECT nsk_id FROM rikishi WHERE nsk_id IS NOT NULL AND is_retired = 1)"
                )

                // 1) Reconcile every incremental basho after base DB ('202611') in chronological order
                val incBashos = ArrayList<String>(8)
                d.rawQuery(
                    """
                    SELECT DISTINCT basho_id FROM (
                        SELECT basho_id FROM banzuke WHERE basho_id > '202611'
                        UNION
                        SELECT basho_id FROM basho_kaimei WHERE basho_id > '202611'
                    ) ORDER BY basho_id ASC
                    """.trimIndent(),
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val bid = c.getString(0)?.trim().orEmpty()
                        if (bid.isNotEmpty()) incBashos.add(bid)
                    }
                }
                for (bid in incBashos) {
                    reconcileBashoDerivedFields(d, bid)
                }

                // 2) Backfill shikona_history for historical wrestlers missing both shikona_history & shikona_history_sumodb
                val nullHistIds = HashSet<Int>(8192)
                d.rawQuery(
                    """
                    SELECT id FROM rikishi
                    WHERE (shikona_history IS NULL OR TRIM(shikona_history) = '')
                      AND (shikona_history_sumodb IS NULL OR TRIM(shikona_history_sumodb) = '')
                    """.trimIndent(),
                    null
                ).use { c ->
                    while (c.moveToNext()) nullHistIds.add(c.getInt(0))
                }
                if (nullHistIds.isNotEmpty()) {
                    val seqByRid = HashMap<Int, ArrayList<Pair<String, String>>>(4096)
                    d.rawQuery(
                        "SELECT rikishi_id, basho_id, shikona FROM banzuke WHERE shikona IS NOT NULL AND shikona != ''",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val rid = c.getInt(0)
                            if (rid !in nullHistIds) continue
                            val bid = c.getString(1) ?: continue
                            val base = extractBaseShikona(c.getString(2))
                            if (base.isEmpty()) continue
                            seqByRid.getOrPut(rid) { ArrayList(4) }.add(bid to base)
                        }
                    }
                    val stmt = d.compileStatement("UPDATE rikishi SET shikona_history = ? WHERE id = ?")
                    try {
                        for ((rid, entries) in seqByRid) {
                            entries.sortBy { it.first }
                            val distinctSeq = ArrayList<String>(4)
                            var lastNorm = ""
                            for ((_, base) in entries) {
                                val n = normalizeShikonaGlyphs(base)
                                if (n.isNotEmpty() && n != lastNorm) {
                                    distinctSeq.add(base)
                                    lastNorm = n
                                }
                            }
                            if (distinctSeq.size >= 2) {
                                stmt.clearBindings()
                                stmt.bindString(1, distinctSeq.joinToString(" → "))
                                stmt.bindLong(2, rid.toLong())
                                stmt.executeUpdateDelete()
                            }
                        }
                    } finally {
                        stmt.close()
                    }
                }

                d.execSQL(
                    "INSERT OR REPLACE INTO scrape_meta (key, value, updated_at) VALUES ('client_db_repair_v7', '1', ?)",
                    arrayOf<Any>(java.time.Instant.now().toString())
                )
                d.setTransactionSuccessful()
            } finally {
                d.endTransaction()
            }
        } catch (e: Exception) {
            android.util.Log.w("SumoDatabase", "Offline DB repair v7 skipped: ${e.message}", e)
        }
    }

    private fun ensureRuntimeIndexes(d: SQLiteDatabase) {
        if (indexesEnsuredForDb === d) return
        synchronized(runtimeIndexLock) {
            if (indexesEnsuredForDb === d) return
            try {
                // Covers getRecentBoutsByKimarite ORDER BY basho_id DESC, is_playoff DESC, day DESC LIMIT 30
                d.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_torikumi_kimarite_rec ON torikumi(kimarite_name, basho_id DESC, is_playoff DESC, day DESC)"
                )
                d.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_torikumi_basho_playoff_day ON torikumi(basho_id, is_playoff, day, division_code)"
                )
                d.execSQL(
                    "CREATE INDEX IF NOT EXISTS idx_all_time_yusho_div_basho ON all_time_yusho(division_code, basho_id DESC)"
                )
                indexesEnsuredForDb = d
            } catch (_: Exception) {
            }
        }
    }

    fun close() {
        val wl = dbLock.writeLock()
        wl.lock()
        try {
            try {
                db?.close()
            } catch (_: Exception) {
            } finally {
                db = null
                indexesEnsuredForDb = null
                invalidateCaches()
            }
        } finally {
            wl.unlock()
        }
    }

    private fun Cursor.str(name: String): String? {
        val idx = getColumnIndex(name)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else null
    }

    private fun Cursor.intOrNull(name: String): Int? {
        val idx = getColumnIndex(name)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else null
    }

    private fun Cursor.dblOrNull(name: String): Double? {
        val idx = getColumnIndex(name)
        return if (idx >= 0 && !isNull(idx)) getDouble(idx) else null
    }

    suspend fun getHomeBashoDigest(bashoId: String): HomeBashoDigest? = withContext(Dispatchers.IO) {
        homeDigestCache?.let { (cachedId, cachedDigest) ->
            if (cachedId == bashoId) return@withContext cachedDigest
        }
        homeDigestMutex.withLock {
        homeDigestCache?.let { (cachedId, cachedDigest) ->
            if (cachedId == bashoId) return@withLock cachedDigest
        }
        val gen = cacheGeneration.get()
        val basho = getBasho(bashoId) ?: return@withLock null
        withDb { d ->

            var champ: AllTimeYushoRow? = null
            var champThumb: String? = null
            d.rawQuery(
                """
                SELECT y.basho_id, y.basho_label, y.division_code, y.division_name, y.rikishi_id,
                       y.rank_jp, y.shikona, y.yusho_count_note, y.record_raw, y.has_playoff,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
                FROM all_time_yusho y
                LEFT JOIN rikishi r ON r.id = y.rikishi_id
                WHERE y.basho_id = ? AND y.division_code = 1
                ORDER BY y.sort_order ASC LIMIT 1
                """,
                arrayOf(bashoId)
            ).use { c ->
                if (c.moveToFirst()) {
                    champ = AllTimeYushoRow(
                        bashoId = c.str("basho_id") ?: bashoId,
                        bashoLabel = c.str("basho_label") ?: "",
                        divisionCode = 1,
                        divisionName = c.str("division_name") ?: "幕内",
                        rikishiId = c.intOrNull("rikishi_id"),
                        rankJp = cleanSanyakuRankJp(c.str("rank_jp")),
                        shikona = c.str("shikona") ?: "",
                        countNote = c.str("yusho_count_note"),
                        recordRaw = c.str("record_raw"),
                        hasPlayoff = (c.intOrNull("has_playoff") ?: 0) == 1
                    )
                    champThumb = c.str("img")
                }
            }

            val sansho = ArrayList<AllTimeSanshoRow>()
            d.rawQuery(
                """
                SELECT basho_id, basho_label, award_name, rikishi_id, rank_jp, shikona, award_count_note
                FROM all_time_sansho
                WHERE basho_id = ?
                ORDER BY CASE
                    WHEN award_name LIKE '%殊勲%' THEN 0
                    WHEN award_name LIKE '%敢闘%' THEN 1
                    WHEN award_name LIKE '%技能%' THEN 2
                    ELSE 3
                END ASC, sort_order ASC
                """,
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    sansho.add(
                        AllTimeSanshoRow(
                            c.str("basho_id") ?: bashoId, c.str("basho_label") ?: "", c.str("award_name") ?: "",
                            c.intOrNull("rikishi_id"), cleanSanyakuRankJp(c.str("rank_jp")), c.str("shikona") ?: "", c.str("award_count_note")
                        )
                    )
                }
            }

            val sanyaku = ArrayList<HomeSanyakuItem>()
            data class RawSanyaku(
                val rid: Int,
                val side: String,
                val rs: String,
                val rn: String,
                val rv: Int,
                val shikona: String,
                val rec: String?,
                val img: String?
            )
            val rawSanyaku = ArrayList<RawSanyaku>()
            d.rawQuery(
                """
                SELECT b.rikishi_id, b.side, COALESCE(b.rank_short_jp, b.rank_name) AS rs,
                       COALESCE(b.rank_name, '') AS rn, COALESCE(b.rank_value, 9999) AS rv,
                       b.shikona, b.record_raw,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
                FROM banzuke b
                LEFT JOIN rikishi r ON r.id = b.rikishi_id
                WHERE b.basho_id = ? AND b.division_code = 1 AND (b.rank_value < 500 OR b.rank_name LIKE '張出%')
                ORDER BY b.rank_order ASC, CASE b.side WHEN 'east' THEN 0 ELSE 1 END
                """,
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    rawSanyaku.add(
                        RawSanyaku(
                            rid = c.getInt(0),
                            side = c.getString(1) ?: "",
                            rs = c.getString(2) ?: "",
                            rn = c.getString(3) ?: "",
                            rv = c.getInt(4),
                            shikona = c.getString(5) ?: "",
                            rec = c.str("record_raw"),
                            img = c.str("img")
                        )
                    )
                }
            }
            val homeCutoffs = computeHaridashiCutoffsFromValues(rawSanyaku.map { it.rv })
            val homeYokoOzekiIds = resolveYokozunaOzekiIds(
                bashoId = bashoId,
                candidates = rawSanyaku.map { w ->
                    YokoOzekiCandidate(w.rid, w.side, w.rv, w.rn, w.rs)
                },
                cutoffs = homeCutoffs
            )
            rawSanyaku
                .mapNotNull { w ->
                    val tier = resolveEffectiveRankTier(1, w.rv, w.rn, homeCutoffs)
                    if (tier !in 1..4) return@mapNotNull null
                    val sideJp = when (w.side) {
                        "east" -> "東"
                        "west" -> "西"
                        else -> ""
                    }
                    val dispRank = when {
                        w.rid in homeYokoOzekiIds -> "横綱大関"
                        w.rn == "張出" -> formatHaridashiRankName(1, tier)
                        else -> w.rs
                    }
                    val sortSlot = tier * 1000 + sanyakuRelativeSlot(tier, w.rv, if (w.side == "west") 1 else 0, homeCutoffs)
                    sortSlot to HomeSanyakuItem(
                        rikishiId = w.rid,
                        rankShortJp = "$sideJp$dispRank",
                        shikona = w.shikona,
                        recordRaw = w.rec,
                        thumbLocalPath = w.img
                    )
                }
                .sortedBy { it.first }
                .forEach { sanyaku.add(it.second) }

            var latestTorikumiDay = 0
            var prevChampion: AllTimeYushoRow? = null
            if (champ == null) {
                d.rawQuery(
                    "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND is_playoff = 0",
                    arrayOf(bashoId)
                ).use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) latestTorikumiDay = c.getInt(0)
                }
                d.rawQuery(
                    """
                    SELECT basho_id, basho_label, division_code, division_name, rikishi_id,
                           rank_jp, shikona, yusho_count_note, record_raw, has_playoff
                    FROM all_time_yusho
                    WHERE basho_id < ? AND division_code = 1
                    ORDER BY basho_id DESC, sort_order ASC LIMIT 1
                    """,
                    arrayOf(bashoId)
                ).use { c ->
                    if (c.moveToFirst()) {
                        prevChampion = AllTimeYushoRow(
                            bashoId = c.str("basho_id") ?: "",
                            bashoLabel = c.str("basho_label") ?: "",
                            divisionCode = 1,
                            divisionName = c.str("division_name") ?: "幕内",
                            rikishiId = c.intOrNull("rikishi_id"),
                            rankJp = cleanSanyakuRankJp(c.str("rank_jp")),
                            shikona = c.str("shikona") ?: "",
                            countNote = c.str("yusho_count_note"),
                            recordRaw = c.str("record_raw"),
                            hasPlayoff = (c.intOrNull("has_playoff") ?: 0) == 1
                        )
                    }
                }
            }

            HomeBashoDigest(basho, champ, champThumb, sansho, sanyaku, latestTorikumiDay, prevChampion).also {
                if (cacheGeneration.get() == gen) homeDigestCache = bashoId to it
            }
            }
        }
    }

    suspend fun getOverviewStats(): DbOverviewStats = withContext(Dispatchers.IO) {
        overviewStatsCache?.let { return@withContext it }
        if (imageInventory == null) {
            refreshImageInventory(force = false)
        }
        val gen = cacheGeneration.get()
        val ovGen = overviewStatsGeneration.get()
        val inv = imageInventory
        withDb { d ->
            fun countOf(tbl: String): Int =
                runCatching {
                    d.rawQuery("SELECT COUNT(*) FROM $tbl", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                }.getOrDefault(0)
            fun parseIsoEpochMs(raw: String?): Long? {
                val s = raw?.trim().orEmpty()
                if (s.isBlank()) return null
                return runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
            }
            fun parsePatchIdEpochMs(patchId: String): Long? {
                val stamp = patchId.substringAfter('_', "")
                if (stamp.length != 16 || !stamp.endsWith("Z") || stamp[8] != 'T') return null
                val iso = "${stamp.substring(0, 4)}-${stamp.substring(4, 6)}-${stamp.substring(6, 8)}T" +
                    "${stamp.substring(9, 11)}:${stamp.substring(11, 13)}:${stamp.substring(13, 15)}Z"
                return parseIsoEpochMs(iso)
            }

            var earliestBasho: String? = null
            var latestBasho: String? = null
            d.rawQuery("SELECT MIN(basho_id), MAX(basho_id) FROM basho", null).use {
                if (it.moveToFirst()) {
                    earliestBasho = if (it.isNull(0)) null else it.getString(0)
                    latestBasho = if (it.isNull(1)) null else it.getString(1)
                }
            }

            var earliestToriBasho: String? = null
            var latestToriBasho: String? = null
            d.rawQuery("SELECT MIN(basho_id), MAX(basho_id) FROM torikumi", null).use {
                if (it.moveToFirst()) {
                    earliestToriBasho = if (it.isNull(0)) null else it.getString(0)
                    latestToriBasho = if (it.isNull(1)) null else it.getString(1)
                }
            }
            var latestToriDay = 0
            if (!latestToriBasho.isNullOrBlank()) {
                d.rawQuery(
                    "SELECT COALESCE(MAX(CASE WHEN (winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1 THEN day END), MAX(day), 0) " +
                        "FROM torikumi WHERE basho_id = ? AND is_playoff = 0",
                    arrayOf(latestToriBasho)
                ).use {
                    if (it.moveToFirst() && !it.isNull(0)) latestToriDay = it.getInt(0)
                }
            }

            var totalRikishi = 0
            var activeRikishi = 0
            var photoRikishi = 0
            var tegataCount = 0
            d.rawQuery(
                """
                SELECT COUNT(*),
                       COALESCE(SUM(CASE WHEN is_retired = 0 THEN 1 ELSE 0 END), 0),
                       COALESCE(SUM(CASE WHEN COALESCE(NULLIF(photo_local_path, ''), NULLIF(thumb_local_path, ''), NULLIF(sumodb_photo_local_path, '')) IS NOT NULL THEN 1 ELSE 0 END), 0),
                       COALESCE(SUM(CASE WHEN tegata_local_path IS NOT NULL AND tegata_local_path != '' THEN 1 ELSE 0 END), 0)
                FROM rikishi
                """,
                null
            ).use {
                if (it.moveToFirst()) {
                    totalRikishi = it.getInt(0)
                    activeRikishi = it.getInt(1)
                    photoRikishi = it.getInt(2)
                    tegataCount = it.getInt(3)
                }
            }

            var totalYokozuna = 0
            var totalOzeki = 0
            runCatching {
                d.rawQuery("SELECT role_type, COUNT(*) FROM rekidai_yokozuna_ozeki GROUP BY role_type", null).use { c ->
                    while (c.moveToNext()) {
                        when (c.getString(0)?.lowercase()) {
                            "yokozuna" -> totalYokozuna = c.getInt(1)
                            "ozeki" -> totalOzeki = c.getInt(1)
                        }
                    }
                }
            }

            val appliedPatchCount = runCatching {
                d.rawQuery("SELECT COUNT(*) FROM scrape_meta WHERE key LIKE 'patch_applied:%'", null).use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                }
            }.getOrDefault(0)

            var lastPatch: String? = null
            var lastPatchUpdatedAt: String? = null
            val fallbackHistory = ArrayList<SyncHistoryEntry>(12)
            d.rawQuery(
                "SELECT key, value, updated_at FROM scrape_meta WHERE key LIKE 'patch_applied:%' ORDER BY updated_at DESC, key DESC LIMIT 12",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val pid = c.getString(0)?.removePrefix("patch_applied:")?.trim().orEmpty()
                    if (pid.isBlank()) continue
                    val bid = if (c.isNull(1)) null else c.getString(1)?.trim()?.ifBlank { null }
                    val updatedAt = if (c.isNull(2)) null else c.getString(2)?.trim()?.ifBlank { null }
                    if (lastPatch == null) {
                        lastPatch = pid
                        lastPatchUpdatedAt = updatedAt
                    }
                    val ts = parsePatchIdEpochMs(pid) ?: parseIsoEpochMs(updatedAt) ?: 0L
                    val bidLabel = if (bid != null && bid.length == 6) {
                        "${bid.substring(0, 4)}年${bid.substring(4, 6).toIntOrNull() ?: bid.substring(4, 6)}月"
                    } else null
                    fallbackHistory.add(
                        SyncHistoryEntry(
                            id = "patch:$pid",
                            timestampMs = ts,
                            kind = "patch",
                            bashoId = bid,
                            title = if (bidLabel != null) "$bidLabel クラウド更新" else "クラウド更新",
                            details = listOf("増分パッチ適用済（$pid）")
                        )
                    )
                }
            }

            val lastLive = d.rawQuery(
                "SELECT value FROM scrape_meta WHERE key = 'last_live_sync_at'",
                null
            ).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            val dbBuiltAt = d.rawQuery(
                "SELECT value FROM scrape_meta WHERE key = 'release_built_at'",
                null
            ).use {
                if (it.moveToFirst()) it.getString(0) else null
            }

            val imgCount = inv?.paths?.size ?: 0
            val imgBytes = inv?.totalBytes ?: 0L

            DbOverviewStats(
                dbSizeMb = dbFile.length() / (1024.0 * 1024.0),
                imagesSizeMb = imgBytes / (1024.0 * 1024.0),
                imageFileCount = imgCount,
                earliestBashoId = earliestBasho,
                latestBashoId = latestBasho,
                earliestTorikumiBashoId = earliestToriBasho,
                latestTorikumiBashoId = latestToriBasho,
                latestTorikumiDay = latestToriDay,
                totalBasho = countOf("basho"),
                totalRikishi = totalRikishi,
                activeRikishiCount = activeRikishi,
                photoRikishiCount = photoRikishi,
                tegataCount = tegataCount,
                totalBanzuke = countOf("banzuke"),
                totalTorikumi = countOf("torikumi"),
                totalHeya = countOf("heya"),
                totalHeyaStaff = countOf("heya_staff"),
                totalYusho = countOf("all_time_yusho"),
                totalSansho = countOf("all_time_sansho"),
                totalKimarite = countOf("kimarite"),
                totalYokozuna = totalYokozuna,
                totalOzeki = totalOzeki,
                totalMeasurements = countOf("rikishi_measurements"),
                totalShikonaHistory = countOf("rikishi_shikona_history"),
                appliedPatchCount = appliedPatchCount,
                lastPatchId = lastPatch,
                lastPatchUpdatedAt = lastPatchUpdatedAt,
                lastLiveSyncAt = lastLive,
                dbBuiltAt = dbBuiltAt,
                fallbackHistory = fallbackHistory
            ).also { if (cacheGeneration.get() == gen && overviewStatsGeneration.get() == ovGen) overviewStatsCache = it }
        }
    }

    suspend fun getAllBashos(): List<BashoItem> = withContext(Dispatchers.IO) {
        allBashosCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<BashoItem>(840)
            val byId = HashMap<String, BashoItem>(1024)
            val since1958 = ArrayList<BashoItem>(420)
            d.rawQuery(
                """
                SELECT basho_id, year, month, name_jp, sumodb_label, venue_jp, venue_en,
                       date_range_jp, start_date, end_date
                FROM basho
                ORDER BY basho_id DESC
                """,
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val bid = if (c.isNull(0)) continue else c.getString(0) ?: continue
                    val yr = if (c.isNull(1)) 0 else c.getInt(1)
                    val item = BashoItem(
                        bashoId = bid,
                        year = yr,
                        month = if (c.isNull(2)) 0 else c.getInt(2),
                        nameJp = if (c.isNull(3)) "" else c.getString(3) ?: "",
                        sumodbLabel = if (c.isNull(4)) null else c.getString(4),
                        venueJp = if (c.isNull(5)) null else c.getString(5),
                        venueEn = if (c.isNull(6)) null else c.getString(6),
                        dateRangeJp = if (c.isNull(7)) null else c.getString(7),
                        startDate = if (c.isNull(8)) null else c.getString(8),
                        endDate = if (c.isNull(9)) null else c.getString(9)
                    )
                    out.add(item)
                    byId[bid] = item
                    if (yr >= 1958) since1958.add(item)
                }
            }
            if (cacheGeneration.get() == gen) {
                allBashosByIdCache = byId
                allBashosSince1958Cache = since1958
                allBashosCache = out
            }
            out
        }
    }

    suspend fun getBasho(bashoId: String): BashoItem? = withContext(Dispatchers.IO) {
        allBashosByIdCache?.get(bashoId)?.let { return@withContext it }
        withDb { d ->
            d.rawQuery(
                """
                SELECT basho_id, year, month, name_jp, sumodb_label, venue_jp, venue_en,
                       date_range_jp, start_date, end_date
                FROM basho WHERE basho_id = ?
                """,
                arrayOf(bashoId)
            ).use { c ->
                if (!c.moveToFirst()) return@withContext null
                BashoItem(
                    bashoId = if (c.isNull(0)) bashoId else c.getString(0) ?: bashoId,
                    year = if (c.isNull(1)) 0 else c.getInt(1),
                    month = if (c.isNull(2)) 0 else c.getInt(2),
                    nameJp = if (c.isNull(3)) "" else c.getString(3) ?: "",
                    sumodbLabel = if (c.isNull(4)) null else c.getString(4),
                    venueJp = if (c.isNull(5)) null else c.getString(5),
                    venueEn = if (c.isNull(6)) null else c.getString(6),
                    dateRangeJp = if (c.isNull(7)) null else c.getString(7),
                    startDate = if (c.isNull(8)) null else c.getString(8),
                    endDate = if (c.isNull(9)) null else c.getString(9)
                )
            }
        }
    }

    suspend fun getBanzuke(bashoId: String, divisionCode: Int): List<BanzukeRow> = withContext(Dispatchers.IO) {
        val cacheKey = "$bashoId:$divisionCode"
        synchronized(lruLock) { banzukeCache[cacheKey] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<BanzukeRow>()
            d.rawQuery(
                """
                SELECT b.basho_id, b.rikishi_id, b.division_code, b.side, b.rank_name, b.full_rank_name,
                       b.rank_short_jp, b.rank_order, b.rank_value, b.shikona, b.shikona_kana,
                       b.pref_name,
                       CASE
                           WHEN COALESCE(b.pref_name, '') GLOB '[0-9]*' THEN r.shusshin
                           WHEN LENGTH(COALESCE(r.shusshin, '')) >= LENGTH(COALESCE(b.pref_name, ''))
                                AND COALESCE(r.shusshin, '') != '' THEN r.shusshin
                           ELSE COALESCE(NULLIF(b.pref_name, ''), r.shusshin)
                       END AS shusshin,
                       b.heya_name_at_basho, b.height_cm, b.weight_kg,
                       b.record_raw, b.wins, b.losses, b.absences, b.hoshi_str,
                       b.is_new_highest_rank, b.is_division_debut, b.is_retired_at_basho,
                       b.award_marks, b.prev_rank_jp, b.prev_record_raw, b.rank_movement, b.rank_delta,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS thumb_img
                FROM banzuke b
                LEFT JOIN rikishi r ON r.id = b.rikishi_id
                WHERE b.basho_id = ? AND b.division_code = ?
                ORDER BY b.rank_order ASC, CASE b.side WHEN 'east' THEN 0 WHEN 'west' THEN 1 ELSE 2 END
                """,
                arrayOf(bashoId, divisionCode.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val pref = if (c.isNull(11)) null else c.getString(11)
                    val shusshin = (if (c.isNull(12)) null else c.getString(12)) ?: pref
                    val recRaw = if (c.isNull(16)) null else c.getString(16)
                    out.add(
                        BanzukeRow(
                            bashoId = if (c.isNull(0)) "" else c.getString(0) ?: "",
                            rikishiId = if (c.isNull(1)) 0 else c.getInt(1),
                            divisionCode = if (c.isNull(2)) 1 else c.getInt(2),
                            side = if (c.isNull(3)) "none" else c.getString(3) ?: "none",
                            rankName = if (c.isNull(4)) "" else c.getString(4) ?: "",
                            fullRankName = if (c.isNull(5)) "" else c.getString(5) ?: "",
                            rankShortJp = if (c.isNull(6)) null else c.getString(6),
                            rankOrder = if (c.isNull(7)) 0 else c.getInt(7),
                            rankValue = if (c.isNull(8)) 9999 else c.getInt(8),
                            shikona = if (c.isNull(9)) "" else c.getString(9) ?: "",
                            shikonaKana = if (c.isNull(10)) null else c.getString(10),
                            prefName = pref,
                            shusshin = shusshin,
                            heyaNameAtBasho = if (c.isNull(13)) null else c.getString(13),
                            heightCm = if (c.isNull(14)) null else c.getDouble(14),
                            weightKg = if (c.isNull(15)) null else c.getDouble(15),
                            recordRaw = recRaw,
                            wins = if (c.isNull(17)) null else c.getInt(17),
                            losses = if (c.isNull(18)) null else c.getInt(18),
                            absences = if (c.isNull(19)) null else c.getInt(19),
                            hoshiStr = if (c.isNull(20)) null else c.getString(20),
                            isNewHighestRank = !c.isNull(21) && c.getInt(21) == 1,
                            isDivisionDebut = !c.isNull(22) && c.getInt(22) == 1,
                            isRetiredAtBasho = (!c.isNull(23) && c.getInt(23) == 1) || (recRaw?.contains("引退") == true),
                            awardMarks = if (c.isNull(24)) null else c.getString(24),
                            prevRankJp = if (c.isNull(25)) null else cleanSanyakuRankJp(c.getString(25)),
                            prevRecordRaw = if (c.isNull(26)) null else c.getString(26),
                            rankMovement = if (c.isNull(27)) null else c.getString(27),
                            rankDelta = if (c.isNull(28)) null else c.getInt(28),
                            thumbLocalPath = if (c.isNull(29)) null else c.getString(29)
                        )
                    )
                }
            }
            // Self-compute career-high (紅枠), 新昇段 (新), 再昇段 (再), and accurate ↑/↓ movement
            // across all divisions (1..6), including shifted sanyaku/Haridashi and Tsukedashi transitions.
            if (divisionCode in 1..6 && out.isNotEmpty()) {
                val curCutoffs = if (divisionCode == 1) computeHaridashiCutoffsFromRows(out) else null
                class HistSummary(
                    var minNormRv: Int? = null,
                    var minTier: Int? = null,
                    var lastBashoId: String? = null,
                    var lastTier: Int? = null,
                    var lastRv: Int? = null,
                    var lastSideNum: Int? = null,
                    var lastNormRv: Int? = null
                )
                data class RawHaridashiHist(
                    val rid: Int,
                    val bashoId: String,
                    val sideNum: Int,
                    val rankName: String,
                    val rankValue: Int
                )
                val histStats = HashMap<Int, HistSummary>(out.size)
                var haridashiRows: ArrayList<RawHaridashiHist>? = null
                val rids = out.map { it.rikishiId }.distinct()
                fun foldHistRow(rid: Int, bid: String, div: Int, sideNum: Int, rName: String, rv: Int?, cutoffs: HaridashiCutoffs?) {
                    val tier = resolveEffectiveRankTier(div, rv ?: 99999, rName, cutoffs)
                    val normRv = if (div !in 1..6 || rv == null || tier !in 1..10) {
                        99999
                    } else {
                        resolveEffectiveNormCareerRankValue(div, rv, rName, tier, cutoffs)
                    }
                    val h = histStats.getOrPut(rid) { HistSummary() }
                    if (tier <= 10) {
                        val prevMinNorm = h.minNormRv
                        if (prevMinNorm == null || normRv < prevMinNorm) h.minNormRv = normRv
                        val prevMinTier = h.minTier
                        if (prevMinTier == null || tier < prevMinTier) h.minTier = tier
                    }
                    val prevBid = h.lastBashoId
                    if (prevBid == null || bid > prevBid) {
                        h.lastBashoId = bid
                        h.lastTier = tier
                        h.lastRv = rv ?: 99999
                        h.lastSideNum = sideNum
                        h.lastNormRv = normRv
                    }
                }
                for (chunk in rids.chunked(400)) {
                    val ph = chunk.joinToString(",") { "?" }
                    val args = Array(chunk.size + 1) { idx ->
                        if (idx < chunk.size) chunk[idx].toString() else bashoId
                    }
                    d.rawQuery(
                        """
                        SELECT rikishi_id, basho_id, division_code, side, rank_name, rank_value
                        FROM banzuke
                        WHERE rikishi_id IN ($ph) AND basho_id < ?
                        """,
                        args
                    ).use { c ->
                        while (c.moveToNext()) {
                            val rid = c.getInt(0)
                            val bid = c.getString(1) ?: continue
                            val div = c.getInt(2)
                            val sideNum = when (c.getString(3)) {
                                "east" -> 0
                                "west" -> 1
                                else -> 2
                            }
                            val rName = if (c.isNull(4)) "" else c.getString(4).orEmpty()
                            val rv = if (c.isNull(5)) null else c.getInt(5)
                            if (div == 1 && rName == "張出" && rv != null && rv in 501..599) {
                                val list = haridashiRows ?: ArrayList<RawHaridashiHist>(16).also { haridashiRows = it }
                                list.add(RawHaridashiHist(rid, bid, sideNum, rName, rv))
                            } else {
                                foldHistRow(rid, bid, div, sideNum, rName, rv, null)
                            }
                        }
                    }
                }
                haridashiRows?.let { hRows ->
                    val hBashos = hRows.map { it.bashoId }.distinct()
                    val hCutoffs = loadHaridashiCutoffsForBashos(d, hBashos)
                    for (hr in hRows) {
                        foldHistRow(hr.rid, hr.bashoId, 1, hr.sideNum, hr.rankName, hr.rankValue, hCutoffs[hr.bashoId])
                    }
                }
                val prevSanyakuCutoffs = if (divisionCode == 1) {
                    val prevBashos = HashSet<String>(4)
                    for (row in out) {
                        val curTier = resolveEffectiveRankTier(1, row.rankValue, row.rankName, curCutoffs)
                        if (curTier in 1..4) {
                            val h = histStats[row.rikishiId]
                            val lb = h?.lastBashoId
                            if (h != null && h.lastTier == curTier && !lb.isNullOrBlank()) {
                                prevBashos.add(lb)
                            }
                        }
                    }
                    if (prevBashos.isNotEmpty()) loadHaridashiCutoffsForBashos(d, prevBashos.toList()) else emptyMap()
                } else emptyMap()

                for (i in out.indices) {
                    val row = out[i]
                    if (isTsukedashiRank(row.rankName)) continue
                    val curTier = resolveEffectiveRankTier(row.divisionCode, row.rankValue, row.rankName, curCutoffs)
                    if (curTier !in 1..10) continue
                    val curNormRv = resolveEffectiveNormCareerRankValue(row.divisionCode, row.rankValue, row.rankName, curTier, curCutoffs)
                    val h = histStats[row.rikishiId]
                    val minPrevNormRv = h?.minNormRv
                    val minPrevTier = h?.minTier
                    val lastPrevTier = h?.lastTier
                    val calcNewHighest = minPrevNormRv != null && curNormRv < minPrevNormRv
                    val calcDebut = minPrevTier == null || curTier < minPrevTier
                    val finalNewHighest = if (minPrevNormRv != null) {
                        calcNewHighest
                    } else {
                        row.isNewHighestRank && curTier <= 6
                    }
                    val finalDebut = calcDebut
                    // 横綱 (tier 1) can never be demoted, so 再昇段 only applies to tiers 2..10 on genuine upward tier jumps
                    val finalRePromo = !finalDebut && curTier > 1 && lastPrevTier != null && lastPrevTier > curTier
                    val curSideNum = when (row.side) {
                        "east" -> 0
                        "west" -> 1
                        else -> null
                    }
                    val hLastRv = h?.lastRv
                    val hLastSide = h?.lastSideNum
                    val hLastNorm = h?.lastNormRv
                    val finalMovement = when {
                        lastPrevTier == null -> row.rankMovement
                        curTier < lastPrevTier -> "up"
                        curTier > lastPrevTier -> "down"
                        curTier in 1..4 && hLastRv != null && curSideNum != null && hLastSide != null && hLastSide <= 1 -> {
                            val curSlot = sanyakuRelativeSlot(curTier, row.rankValue, curSideNum, curCutoffs)
                            val prevSlot = sanyakuRelativeSlot(lastPrevTier, hLastRv, hLastSide, prevSanyakuCutoffs[h.lastBashoId])
                            when {
                                curSlot < prevSlot -> "up"
                                curSlot > prevSlot -> "down"
                                else -> "same"
                            }
                        }
                        curTier in 5..10 && hLastNorm != null && hLastNorm < 99999 && curNormRv < 99999 &&
                            curSideNum != null && hLastSide != null && hLastSide <= 1 -> {
                            val curSlot = curNormRv * 2 + curSideNum
                            val prevSlot = hLastNorm * 2 + hLastSide
                            when {
                                curSlot < prevSlot -> "up"
                                curSlot > prevSlot -> "down"
                                else -> "same"
                            }
                        }
                        else -> row.rankMovement
                    }
                    val enrichedRankName = if (row.rankName == "張出") formatHaridashiRankName(row.divisionCode, curTier) else row.rankName
                    val enrichedFullRank = if (row.rankName == "張出") {
                        val sidePrefix = when (row.side) {
                            "east" -> "東"
                            "west" -> "西"
                            else -> ""
                        }
                        "$sidePrefix$enrichedRankName"
                    } else row.fullRankName
                    if (
                        finalNewHighest != row.isNewHighestRank ||
                        finalDebut != row.isDivisionDebut ||
                        finalRePromo != row.isRePromotion ||
                        finalMovement != row.rankMovement ||
                        enrichedRankName != row.rankName ||
                        enrichedFullRank != row.fullRankName
                    ) {
                        out[i] = row.copy(
                            rankName = enrichedRankName,
                            fullRankName = enrichedFullRank,
                            rankMovement = finalMovement,
                            isNewHighestRank = finalNewHighest,
                            isDivisionDebut = finalDebut,
                            isRePromotion = finalRePromo
                        )
                    }
                }
            }
            // Synthesize missing hoshi_str / wins / losses / 優・同・準 from torikumi on live/JSA-only bashos
            if (divisionCode in 1..6 && bashoId >= "195801" && out.isNotEmpty()) {
                val fullTarget = if (divisionCode <= 2) 15 else 7
                val maxHoshiLen = out.maxOfOrNull { it.hoshiStr?.length ?: 0 } ?: 0
                val needHoshiOrWl = out.any { row ->
                    val isRet = row.isRetiredAtBasho || (row.recordRaw?.contains("引退") == true)
                    val isHistHoshi = row.hoshiStr?.contains('休') == true
                    val hasRich = row.recordRaw?.any { it in "優同準殊敢技引分" } == true
                    val isHistZeroRec = row.wins == 0 && row.losses == 0 && (row.absences ?: 0) == 0 && row.recordRaw == "0勝0敗"
                    val accounted = (row.wins ?: 0) + (row.losses ?: 0) + (row.absences ?: 0)
                    val hasInterimAllKyujo = !isRet && row.wins == 0 && row.losses == 0 &&
                        (row.absences ?: 0) > 0 && row.recordRaw == "${row.absences}休"
                    val hasShortActiveKyujo = !isRet && !isHistHoshi && !hasRich && !isHistZeroRec &&
                        row.wins != null && accounted < fullTarget &&
                        ((maxHoshiLen > 0 && (row.hoshiStr?.length ?: 0) < maxHoshiLen) ||
                            (divisionCode in 3..6 && maxHoshiLen == 15))
                    row.hoshiStr.isNullOrBlank() || row.wins == null || hasInterimAllKyujo || hasShortActiveKyujo
                }
                val needYushoAward = out.none { it.awardMarks?.contains('優') == true } ||
                    (divisionCode == 1 && out.none { it.awardMarks?.any { c -> c in "同準" } == true })
                if (needHoshiOrWl || needYushoAward) {
                    val synthesized = computeDivisionStatsFromTorikumi(d, bashoId, divisionCode, out)
                    if (synthesized != null) {
                        for (i in out.indices) {
                            val row = out[i]
                            val s = synthesized[row.rikishiId] ?: continue
                            val curDecided = countDecidedHoshiMarks(row.hoshiStr)
                            val rowKnownDecided = maxOf(curDecided, (row.wins ?: 0) + (row.losses ?: 0))
                            val isRet = row.isRetiredAtBasho || (row.recordRaw?.contains("引退") == true)
                            val isHistHoshi = row.hoshiStr?.contains('休') == true
                            val hasRichSuffix = row.recordRaw?.any { it in "優同準殊敢技引分" } == true
                            val isHistZeroRec = row.wins == 0 && row.losses == 0 && (row.absences ?: 0) == 0 && row.recordRaw == "0勝0敗"
                            val accounted = (row.wins ?: 0) + (row.losses ?: 0) + (row.absences ?: 0)
                            val looksComplete = row.wins != null && (
                                row.hoshiStr.isNullOrBlank() || isHistHoshi || hasRichSuffix || isHistZeroRec || accounted >= fullTarget ||
                                    (divisionCode <= 2 && (row.hoshiStr?.length ?: 0) >= s.hoshiStr.length && accounted >= s.hoshiStr.length)
                                )
                            val hoshiGrew = !isRet && !looksComplete &&
                                s.decidedCount >= rowKnownDecided && s.hoshiStr.length > (row.hoshiStr?.length ?: 0)
                            val interimAllKyujoToFinal = !isRet && s.wins == 0 && s.losses == 0 &&
                                (s.absences ?: 0) > 0 && s.recordRaw == "全休" &&
                                row.recordRaw == "${s.absences}休"
                            val absGrew = !isRet && s.decidedCount >= rowKnownDecided && s.absences != null && (
                                (!looksComplete && !hasRichSuffix && s.absences > (row.absences ?: -1)) ||
                                    interimAllKyujoToFinal
                                )
                            val useHoshi = (row.hoshiStr.isNullOrBlank() && (s.decidedCount > 0 || rowKnownDecided == 0)) ||
                                s.decidedCount > curDecided || hoshiGrew
                            val useRec = s.decidedCount > rowKnownDecided || absGrew
                            val newHoshi = if (useHoshi && s.hoshiStr.isNotEmpty()) s.hoshiStr else row.hoshiStr
                            val newWins = if (s.wins != null && (row.wins == null || useRec)) s.wins else row.wins
                            val newLosses = if (s.losses != null && (row.losses == null || useRec)) s.losses else row.losses
                            val newAbs = if (s.absences != null && (row.absences == null || useRec)) s.absences else row.absences
                            val newRec = if (s.recordRaw != null && (row.recordRaw.isNullOrBlank() || useRec)) {
                                s.recordRaw
                            } else row.recordRaw
                            val newAward = if (s.awardPrefix != null && row.awardMarks?.any { it in "優同準" } != true) {
                                mergeAwardPrefix(row.awardMarks, s.awardPrefix)
                            } else row.awardMarks
                            if (newHoshi != row.hoshiStr || newWins != row.wins || newLosses != row.losses ||
                                newAbs != row.absences || newRec != row.recordRaw || newAward != row.awardMarks
                            ) {
                                out[i] = row.copy(
                                    hoshiStr = newHoshi,
                                    wins = newWins,
                                    losses = newLosses,
                                    absences = newAbs,
                                    recordRaw = newRec,
                                    awardMarks = newAward
                                )
                            }
                        }
                    }
                }
            }
            // Highlight Kinboshi days (Maegashira defeating Yokozuna in Makuuchi regulation bout) with '★' in hoshi_str
            if (divisionCode == 1 && out.isNotEmpty()) {
                val yokozunaIds = out.filter { banzukeRankTier(it.divisionCode, it.rankValue, it.rankName) == 1 }
                    .map { it.rikishiId }.toHashSet()
                val maegashiraIds = out.filter { banzukeRankTier(it.divisionCode, it.rankValue, it.rankName) == 5 }
                    .map { it.rikishiId }.toHashSet()
                if (yokozunaIds.isNotEmpty() && maegashiraIds.isNotEmpty()) {
                    val kinDaysByRid = HashMap<Int, MutableSet<Int>>()
                    d.rawQuery(
                        """
                        SELECT day, east_rikishi_id, west_rikishi_id, winner_rikishi_id
                        FROM torikumi
                        WHERE basho_id = ? AND division_code = 1 AND is_playoff = 0 AND is_fusensho = 0
                          AND COALESCE(kimarite_name, '') != '反則'
                          AND winner_rikishi_id IS NOT NULL
                        """,
                        arrayOf(bashoId)
                    ).use { c ->
                        while (c.moveToNext()) {
                            val day = c.getInt(0)
                            val eId = c.getInt(1)
                            val wId = c.getInt(2)
                            val winId = c.getInt(3)
                            val loseId = if (winId == eId) wId else if (winId == wId) eId else 0
                            if (winId in maegashiraIds && loseId in yokozunaIds && day in 1..15) {
                                kinDaysByRid.getOrPut(winId) { HashSet() }.add(day)
                            }
                        }
                    }
                    if (kinDaysByRid.isNotEmpty()) {
                        for (i in out.indices) {
                            val row = out[i]
                            val days = kinDaysByRid[row.rikishiId] ?: continue
                            val h = row.hoshiStr ?: continue
                            val patched = applyKinboshiToHoshiStr(h, days)
                            if (patched != h) out[i] = row.copy(hoshiStr = patched)
                        }
                    }
                }
            }
            if (cacheGeneration.get() == gen) {
                synchronized(lruLock) { banzukeCache[cacheKey] = out }
            }
            out
        }
    }

    suspend fun getBashoEvents(bashoId: String): BashoEvents = withContext(Dispatchers.IO) {
        synchronized(lruLock) { bashoEventsCache[bashoId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val kaimei = ArrayList<BashoKaimeiItem>()
            d.rawQuery(
                """
                SELECT k.rank_jp, k.rikishi_id, k.new_shikona, k.kana, k.old_shikona,
                       COALESCE(NULLIF(b.heya_name_at_basho, ''), r.heya_name) AS heya_name,
                       CASE
                           WHEN COALESCE(b.pref_name, '') GLOB '[0-9]*' THEN r.shusshin
                           WHEN LENGTH(COALESCE(r.shusshin, '')) >= LENGTH(COALESCE(b.pref_name, ''))
                                AND COALESCE(r.shusshin, '') != '' THEN r.shusshin
                           ELSE COALESCE(NULLIF(b.pref_name, ''), r.shusshin)
                       END AS shusshin,
                       COALESCE(r.highest_rank_sumodb, r.highest_rank) AS hr,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
                FROM basho_kaimei k
                LEFT JOIN rikishi r ON r.id = k.rikishi_id
                LEFT JOIN banzuke b ON b.basho_id = k.basho_id AND b.rikishi_id = k.rikishi_id
                WHERE k.basho_id = ?
                ORDER BY k.sort_order
                """,
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    kaimei.add(
                        BashoKaimeiItem(
                            rankJp = if (c.isNull(0)) null else cleanSanyakuRankJp(c.getString(0)),
                            rikishiId = if (c.isNull(1)) null else c.getInt(1),
                            newShikona = if (c.isNull(2)) "" else c.getString(2) ?: "",
                            kana = if (c.isNull(3)) null else c.getString(3),
                            oldShikona = if (c.isNull(4)) null else c.getString(4),
                            heyaName = if (c.isNull(5)) null else c.getString(5),
                            shusshin = if (c.isNull(6)) null else c.getString(6),
                            highestRank = if (c.isNull(7)) null else c.getString(7),
                            thumbLocalPath = if (c.isNull(8)) null else c.getString(8)
                        )
                    )
                }
            }
            val shindeshi = ArrayList<BashoShindeshiItem>()
            d.rawQuery(
                """
                SELECT s.rikishi_id, s.shikona, s.kana,
                       COALESCE(NULLIF(s.heya_name, ''), r.heya_name) AS heya_name,
                       CASE
                           WHEN LENGTH(COALESCE(r.shusshin, '')) >= LENGTH(COALESCE(s.shusshin, ''))
                                AND COALESCE(r.shusshin, '') != '' THEN r.shusshin
                           ELSE COALESCE(NULLIF(s.shusshin, ''), r.shusshin)
                       END AS shusshin,
                       s.birth_date_raw,
                       COALESCE(r.highest_rank_sumodb, r.highest_rank) AS hr,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
                FROM basho_shindeshi s
                LEFT JOIN rikishi r ON r.id = s.rikishi_id
                WHERE s.basho_id = ?
                ORDER BY s.sort_order
                """,
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    shindeshi.add(
                        BashoShindeshiItem(
                            rikishiId = if (c.isNull(0)) null else c.getInt(0),
                            shikona = if (c.isNull(1)) "" else c.getString(1) ?: "",
                            kana = if (c.isNull(2)) null else c.getString(2),
                            heyaName = if (c.isNull(3)) null else c.getString(3),
                            shusshin = if (c.isNull(4)) null else c.getString(4),
                            birthDateRaw = if (c.isNull(5)) null else c.getString(5),
                            highestRank = if (c.isNull(6)) null else c.getString(6),
                            thumbLocalPath = if (c.isNull(7)) null else c.getString(7)
                        )
                    )
                }
            }
            val intai = ArrayList<BashoIntaiItem>()
            d.rawQuery(
                """
                SELECT i.rank_jp, i.rikishi_id, i.shikona, i.kana,
                       COALESCE(NULLIF(i.heya_name, ''), r.heya_name) AS heya_name,
                       CASE
                           WHEN LENGTH(COALESCE(r.shusshin, '')) >= LENGTH(COALESCE(i.shusshin, ''))
                                AND COALESCE(r.shusshin, '') != '' THEN r.shusshin
                           ELSE COALESCE(NULLIF(i.shusshin, ''), r.shusshin)
                       END AS shusshin,
                       COALESCE(i.highest_rank, r.highest_rank_sumodb, r.highest_rank) AS hr,
                       r.debut_raw, r.career_wins, r.career_losses,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
                FROM basho_intai i
                LEFT JOIN rikishi r ON r.id = i.rikishi_id
                WHERE i.basho_id = ?
                ORDER BY i.sort_order
                """,
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    intai.add(
                        BashoIntaiItem(
                            rankJp = if (c.isNull(0)) null else cleanSanyakuRankJp(c.getString(0)),
                            rikishiId = if (c.isNull(1)) null else c.getInt(1),
                            shikona = if (c.isNull(2)) "" else c.getString(2) ?: "",
                            kana = if (c.isNull(3)) null else c.getString(3),
                            heyaName = if (c.isNull(4)) null else c.getString(4),
                            shusshin = if (c.isNull(5)) null else c.getString(5),
                            highestRank = if (c.isNull(6)) null else c.getString(6),
                            debutRaw = if (c.isNull(7)) null else c.getString(7),
                            careerWins = if (c.isNull(8)) null else c.getInt(8),
                            careerLosses = if (c.isNull(9)) null else c.getInt(9),
                            thumbLocalPath = if (c.isNull(10)) null else c.getString(10)
                        )
                    )
                }
            }
            BashoEvents(kaimei, shindeshi, intai).also {
                if (cacheGeneration.get() == gen) synchronized(lruLock) { bashoEventsCache[bashoId] = it }
            }
        }
    }

    suspend fun getTorikumi(bashoId: String, day: Int, divisionCode: Int?, playoffsOnly: Boolean = false): List<TorikumiBout> =
        withContext(Dispatchers.IO) {
            withDb { d ->
                val args = ArrayList<String>()
                val sb = StringBuilder(
                    """
                    SELECT t.id, t.basho_id, t.division_code, t.day,
                           COALESCE(
                               NULLIF(t.bout_date, ''),
                               CASE
                                   WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                                   WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                                   ELSE NULL
                               END
                           ) AS bout_date,
                           t.is_playoff, t.bout_order,
                           t.east_rikishi_id, t.east_rank, t.east_shikona, t.east_record_raw,
                           t.west_rikishi_id, t.west_rank, t.west_shikona, t.west_record_raw,
                           t.winner_side, t.winner_rikishi_id, t.is_fusensho, t.kimarite_id, t.kimarite_name, t.youtube_url,
                           COALESCE(re.thumb_local_path, re.photo_local_path, re.sumodb_photo_local_path) AS east_thumb,
                           COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS west_thumb
                    FROM torikumi t
                    LEFT JOIN basho bs ON bs.basho_id = t.basho_id
                    LEFT JOIN rikishi re ON re.id = t.east_rikishi_id
                    LEFT JOIN rikishi rw ON rw.id = t.west_rikishi_id
                    LEFT JOIN banzuke be ON be.basho_id = t.basho_id AND be.rikishi_id = t.east_rikishi_id
                    LEFT JOIN banzuke bw ON bw.basho_id = t.basho_id AND bw.rikishi_id = t.west_rikishi_id
                    WHERE t.basho_id = ?
                    """
                )
                args.add(bashoId)
                if (playoffsOnly) {
                    sb.append(" AND t.is_playoff = 1")
                } else {
                    sb.append(" AND t.day = ? AND t.is_playoff = 0")
                    args.add(day.toString())
                }
                if (divisionCode != null) {
                    sb.append(" AND t.division_code = ?")
                    args.add(divisionCode.toString())
                }
                if (playoffsOnly) {
                    // Playoffs (巴戦 / トーナメント) must stay in strict chronological bout_order ASC, never scrambled by rank
                    sb.append(" ORDER BY t.division_code ASC, t.bout_order ASC")
                } else {
                    sb.append(
                        """
                         ORDER BY t.division_code ASC,
                                  t.is_playoff DESC,
                                  MIN(COALESCE(be.rank_value, 99999), COALESCE(bw.rank_value, 99999)) ASC,
                                  MAX(COALESCE(be.rank_value, 99999), COALESCE(bw.rank_value, 99999)) ASC,
                                  t.bout_order DESC
                        """
                    )
                }
                val out = ArrayList<TorikumiBout>()
                val rawRows = ArrayList<Triple<TorikumiBout, Pair<Int, String>, Pair<Int, String>>>()
                val extSql = sb.toString().replace(
                    "COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS west_thumb",
                    "COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS west_thumb,\n" +
                        "       COALESCE(be.rank_value, 99999) AS be_rv, COALESCE(be.rank_name, '') AS be_rn,\n" +
                        "       COALESCE(bw.rank_value, 99999) AS bw_rv, COALESCE(bw.rank_name, '') AS bw_rn"
                )
                d.rawQuery(extSql, args.toTypedArray()).use { c ->
                    while (c.moveToNext()) {
                        val bout = readTorikumi(c)
                        val beRv = c.getInt(23)
                        val beRn = c.getString(24) ?: ""
                        val bwRv = c.getInt(25)
                        val bwRn = c.getString(26) ?: ""
                        rawRows.add(Triple(bout, beRv to beRn, bwRv to bwRn))
                    }
                }
                val hasHaridashi = rawRows.any { (b, e, w) ->
                    b.divisionCode == 1 && (e.second == "張出" || w.second == "張出")
                }
                val needsLowerNormSort = rawRows.any { (b, e, w) ->
                    b.divisionCode in 2..6 && (
                        isTsukedashiRank(e.second) || isTsukedashiRank(w.second) ||
                            (b.divisionCode == 5 && (e.first >= 1000 || w.first >= 1000))
                    )
                }
                if (!playoffsOnly && (hasHaridashi || needsLowerNormSort)) {
                    val cutoffs = if (hasHaridashi) loadHaridashiCutoffsForBashos(d, listOf(bashoId))[bashoId] else null
                    fun sortKey(div: Int, rv: Int, rn: String): Int =
                        if (div == 1) effectiveTorikumiRankSortKey(1, rv, rn, cutoffs)
                        else banzukeNormCareerRankValue(div, rv, rn)
                    rawRows.sortWith(
                        compareBy<Triple<TorikumiBout, Pair<Int, String>, Pair<Int, String>>> { it.first.divisionCode }
                            .thenByDescending { if (it.first.isPlayoff) 1 else 0 }
                            .thenBy { (b, e, w) ->
                                minOf(sortKey(b.divisionCode, e.first, e.second), sortKey(b.divisionCode, w.first, w.second))
                            }
                            .thenBy { (b, e, w) ->
                                maxOf(sortKey(b.divisionCode, e.first, e.second), sortKey(b.divisionCode, w.first, w.second))
                            }
                            .thenByDescending { it.first.boutOrder }
                    )
                }
                for (row in rawRows) out.add(row.first)
                out
            }
        }

    private fun readTorikumi(c: Cursor): TorikumiBout {
        val hasThumbs = c.columnCount >= 23
        return TorikumiBout(
            id = c.getLong(0),
            bashoId = if (c.isNull(1)) "" else c.getString(1) ?: "",
            divisionCode = if (c.isNull(2)) 1 else c.getInt(2),
            day = if (c.isNull(3)) 1 else c.getInt(3),
            boutDate = if (c.isNull(4)) null else c.getString(4),
            isPlayoff = !c.isNull(5) && c.getInt(5) == 1,
            boutOrder = if (c.isNull(6)) 0 else c.getInt(6),
            eastRikishiId = if (c.isNull(7)) 0 else c.getInt(7),
            eastRank = if (c.isNull(8)) null else cleanSanyakuRankJp(c.getString(8)),
            eastShikona = if (c.isNull(9)) "" else c.getString(9) ?: "",
            eastRecordRaw = if (c.isNull(10)) null else c.getString(10),
            westRikishiId = if (c.isNull(11)) 0 else c.getInt(11),
            westRank = if (c.isNull(12)) null else cleanSanyakuRankJp(c.getString(12)),
            westShikona = if (c.isNull(13)) "" else c.getString(13) ?: "",
            westRecordRaw = if (c.isNull(14)) null else c.getString(14),
            winnerSide = if (c.isNull(15)) null else c.getString(15),
            winnerRikishiId = if (c.isNull(16)) null else c.getInt(16),
            isFusensho = !c.isNull(17) && c.getInt(17) == 1,
            kimariteId = if (c.isNull(18)) null else c.getInt(18),
            kimariteName = if (c.isNull(19)) null else c.getString(19),
            youtubeUrl = if (c.isNull(20)) null else c.getString(20),
            eastThumbPath = if (hasThumbs && !c.isNull(21)) c.getString(21) else null,
            westThumbPath = if (hasThumbs && !c.isNull(22)) c.getString(22) else null
        )
    }

    /** Atomic cached fetch of bouts + exact-pair H2H + playoff flag to prevent 2-stage layout shifts. */
    suspend fun getTorikumiPage(
        bashoId: String,
        day: Int,
        divisionCode: Int?,
        playoffsOnly: Boolean = false
    ): TorikumiPageData = withContext(Dispatchers.IO) {
        val key = "$bashoId:$day:${divisionCode ?: -1}:$playoffsOnly"
        synchronized(lruLock) { torikumiPageCache[key] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val bouts = getTorikumi(bashoId, day, divisionCode, playoffsOnly)
        val h2h = if (bouts.isNotEmpty()) {
            getBatchH2H(bouts.map { it.eastRikishiId to it.westRikishiId })
        } else {
            emptyMap()
        }
        val playoffs = hasPlayoffs(bashoId)
        TorikumiPageData(bouts, h2h, playoffs).also {
            if (cacheGeneration.get() == gen) synchronized(lruLock) { torikumiPageCache[key] = it }
        }
    }

    suspend fun hasPlayoffs(bashoId: String): Boolean = withContext(Dispatchers.IO) {
        hasPlayoffsCache[bashoId]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val has = d.rawQuery("SELECT 1 FROM torikumi WHERE basho_id = ? AND is_playoff = 1 LIMIT 1", arrayOf(bashoId)).use {
                it.moveToFirst()
            }
            if (cacheGeneration.get() == gen) hasPlayoffsCache[bashoId] = has
            has
        }
    }

    /**
     * Returns the set of day numbers (1..15, plus 16 if playoff exists) that actually have
     * torikumi bouts for the given (bashoId, divisionCode). Uses covering index idx_torikumi_basho_div_day.
     */
    suspend fun getAvailableTorikumiDays(bashoId: String, divisionCode: Int): Set<Int> = withContext(Dispatchers.IO) {
        val key = "$bashoId:$divisionCode"
        availableDaysCache[key]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val days = HashSet<Int>(16)
            d.rawQuery(
                "SELECT DISTINCT CASE WHEN is_playoff = 1 THEN 16 ELSE day END FROM torikumi WHERE basho_id = ? AND division_code = ?",
                arrayOf(bashoId, divisionCode.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val v = c.getInt(0)
                    if (v in 1..16) days.add(v)
                }
            }
            if (cacheGeneration.get() == gen) availableDaysCache[key] = days
            days
        }
    }

    /** Returns true if the specified day slice still has any undecided bouts (winner_side = 'none' / empty) or 0 bouts. */
    suspend fun hasUndecidedTorikumiBouts(
        bashoId: String,
        divisionCode: Int,
        day: Int,
        playoffsOnly: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        withDb { d ->
            val po = if (playoffsOnly) "1" else "0"
            d.rawQuery(
                "SELECT COUNT(*), SUM(CASE WHEN (winner_side IS NULL OR winner_side = '' OR winner_side = 'none') AND COALESCE(is_fusensho, 0) = 0 THEN 1 ELSE 0 END) " +
                    "FROM torikumi WHERE basho_id = ? AND division_code = ? AND day = ? AND is_playoff = ?",
                arrayOf(bashoId, divisionCode.toString(), day.toString(), po)
            ).use { c ->
                if (!c.moveToFirst()) true
                else {
                    val total = c.getInt(0)
                    val undecided = if (c.isNull(1)) 0 else c.getInt(1)
                    total == 0 || undecided > 0
                }
            }
        }
    }

    suspend fun getLatestDayWithBouts(bashoId: String, divisionCode: Int = 1): Int = withContext(Dispatchers.IO) {
        withDb { d ->
            d.rawQuery(
                "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND division_code = ? AND is_playoff = 0",
                arrayOf(bashoId, divisionCode.toString())
            ).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getInt(0).coerceIn(1, 15) else 15
            }
        }
    }

    /** Ultra-fast exact-pair H2H lookup using idx_torikumi_h2h_rid (avoids N*N Cartesian blowup: <1ms vs 6,000ms). */
    suspend fun getBatchH2H(pairs: List<Pair<Int, Int>>): Map<Pair<Int, Int>, H2HRecord> = withContext(Dispatchers.IO) {
        if (pairs.isEmpty()) return@withContext emptyMap()
        val validPairs = LinkedHashSet<Pair<Int, Int>>(pairs.size)
        val canonicalSet = LinkedHashSet<Pair<Int, Int>>(pairs.size)
        for ((a, b) in pairs) {
            if (a <= 0 || b <= 0 || a == b) continue
            validPairs.add(a to b)
            canonicalSet.add(if (a < b) a to b else b to a)
        }
        if (canonicalSet.isEmpty()) return@withContext emptyMap()

        withDb { d ->
            val counts = HashMap<Pair<Int, Int>, IntArray>(canonicalSet.size)
            val canonList = canonicalSet.toList()
            // Exact pair OR chunks of 200 pairs (800 params < SQLite 999 limit) — hits idx_torikumi_h2h_rid directly!
            for (start in canonList.indices step 200) {
                val sub = canonList.subList(start, (start + 200).coerceAtMost(canonList.size))
                val conds = sub.joinToString(" OR ") {
                    "((east_rikishi_id = ? AND west_rikishi_id = ?) OR (east_rikishi_id = ? AND west_rikishi_id = ?))"
                }
                val args = ArrayList<String>(sub.size * 4)
                for ((x, y) in sub) {
                    val xs = x.toString()
                    val ys = y.toString()
                    args.add(xs); args.add(ys); args.add(ys); args.add(xs)
                }
                d.rawQuery(
                    "SELECT east_rikishi_id, west_rikishi_id, winner_rikishi_id FROM torikumi WHERE winner_rikishi_id IS NOT NULL AND ($conds)",
                    args.toTypedArray()
                ).use { c ->
                    while (c.moveToNext()) {
                        val e = c.getInt(0)
                        val w = c.getInt(1)
                        val win = c.getInt(2)
                        val canon = if (e < w) e to w else w to e
                        val arr = counts.getOrPut(canon) { IntArray(2) }
                        if (win == canon.first) arr[0]++ else if (win == canon.second) arr[1]++
                    }
                }
            }

            val result = HashMap<Pair<Int, Int>, H2HRecord>(validPairs.size)
            for ((a, b) in validPairs) {
                val canon = if (a < b) a to b else b to a
                val arr = counts[canon]
                result[a to b] = if (arr == null) {
                    H2HRecord(0, 0)
                } else if (a < b) {
                    H2HRecord(arr[0], arr[1])
                } else {
                    H2HRecord(arr[1], arr[0])
                }
            }
            result
        }
    }

    /** Day-by-day bouts for a single rikishi in a specific basho (SumoDB Rikishi_basho equivalent). */
    suspend fun getRikishiBashoBouts(rikishiId: Int, bashoId: String): List<RikishiBashoBoutRow> = withContext(Dispatchers.IO) {
        val ridStr = rikishiId.toString()
        val rawBouts = ArrayList<TorikumiBout>()
        val oppBashoRec = HashMap<Int, String>()
        val oppIds = withDb { d ->
            d.rawQuery(
                """
                SELECT t.id, t.basho_id AS basho_id, t.division_code AS division_code, t.day AS day,
                       COALESCE(
                           NULLIF(t.bout_date, ''),
                           CASE
                               WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                               WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                               ELSE NULL
                           END
                       ) AS bout_date,
                       t.is_playoff AS is_playoff, t.bout_order AS bout_order,
                       t.east_rikishi_id, t.east_rank, t.east_shikona, t.east_record_raw,
                       t.west_rikishi_id, t.west_rank, t.west_shikona, t.west_record_raw,
                       t.winner_side, t.winner_rikishi_id, t.is_fusensho, t.kimarite_id, t.kimarite_name, t.youtube_url,
                       COALESCE(re.thumb_local_path, re.photo_local_path, re.sumodb_photo_local_path) AS east_thumb,
                       COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS west_thumb
                FROM torikumi t
                LEFT JOIN basho bs ON bs.basho_id = t.basho_id
                LEFT JOIN rikishi re ON re.id = t.east_rikishi_id
                LEFT JOIN rikishi rw ON rw.id = t.west_rikishi_id
                WHERE t.east_rikishi_id = ? AND t.basho_id = ?
                UNION ALL
                SELECT t.id, t.basho_id AS basho_id, t.division_code AS division_code, t.day AS day,
                       COALESCE(
                           NULLIF(t.bout_date, ''),
                           CASE
                               WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                               WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                               ELSE NULL
                           END
                       ) AS bout_date,
                       t.is_playoff AS is_playoff, t.bout_order AS bout_order,
                       t.east_rikishi_id, t.east_rank, t.east_shikona, t.east_record_raw,
                       t.west_rikishi_id, t.west_rank, t.west_shikona, t.west_record_raw,
                       t.winner_side, t.winner_rikishi_id, t.is_fusensho, t.kimarite_id, t.kimarite_name, t.youtube_url,
                       COALESCE(re.thumb_local_path, re.photo_local_path, re.sumodb_photo_local_path) AS east_thumb,
                       COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS west_thumb
                FROM torikumi t
                LEFT JOIN basho bs ON bs.basho_id = t.basho_id
                LEFT JOIN rikishi re ON re.id = t.east_rikishi_id
                LEFT JOIN rikishi rw ON rw.id = t.west_rikishi_id
                WHERE t.west_rikishi_id = ? AND t.basho_id = ?
                ORDER BY is_playoff ASC, day ASC, bout_order ASC
                """,
                arrayOf(ridStr, bashoId, ridStr, bashoId)
            ).use { c ->
                while (c.moveToNext()) rawBouts.add(readTorikumi(c))
            }
            if (rawBouts.isEmpty()) return@withDb emptyList<Int>()
            val oIds = rawBouts.map { if (it.eastRikishiId == rikishiId) it.westRikishiId else it.eastRikishiId }
            val uniqueOpps = oIds.distinct().filter { it > 0 }
            if (uniqueOpps.isNotEmpty()) {
                val placeholders = uniqueOpps.joinToString(",") { "?" }
                val args = Array(uniqueOpps.size + 1) { idx ->
                    if (idx == 0) bashoId else uniqueOpps[idx - 1].toString()
                }
                d.rawQuery(
                    "SELECT rikishi_id, record_raw, wins, losses, absences FROM banzuke WHERE basho_id = ? AND rikishi_id IN ($placeholders)",
                    args
                ).use { c ->
                    while (c.moveToNext()) {
                        val rawRec = if (c.isNull(1)) null else normalizeOpponentBashoRecord(c.getString(1))
                        val resolved = rawRec ?: if (!c.isNull(2) && !c.isNull(3)) {
                            val w = c.getInt(2)
                            val l = c.getInt(3)
                            val abs = if (c.isNull(4)) 0 else c.getInt(4)
                            when {
                                w == 0 && l == 0 && abs == 0 -> null
                                w == 0 && l == 0 && abs > 0 -> if (abs >= 15) "全休" else "${abs}休"
                                abs > 0 -> "${w}勝${l}敗${abs}休"
                                else -> "${w}勝${l}敗"
                            }
                        } else null
                        if (!resolved.isNullOrBlank()) oppBashoRec[c.getInt(0)] = resolved
                    }
                }
            }
            oIds
        }
        if (rawBouts.isEmpty()) return@withContext emptyList()

        val h2hMap = getBatchH2H(oppIds.map { rikishiId to it })

        rawBouts.map { b ->
            val iAmEast = b.eastRikishiId == rikishiId
            val oppId = if (iAmEast) b.westRikishiId else b.eastRikishiId
            val didWin: Boolean? = when {
                b.winnerRikishiId == rikishiId -> true
                b.winnerRikishiId != null && b.winnerRikishiId != rikishiId -> false
                b.winnerSide == "east" -> iAmEast
                b.winnerSide == "west" -> !iAmEast
                else -> null
            }
            val isFusen = b.isFusensho || b.kimariteName?.trim() == "不戦"
            val mark = when {
                didWin == true -> if (isFusen) '□' else '○'
                didWin == false -> if (isFusen) '■' else '●'
                isFusen -> '■'
                b.winnerSide == "draw" -> '△'
                else -> '-'
            }
            val h2h = h2hMap[rikishiId to oppId] ?: H2HRecord(0, 0)
            RikishiBashoBoutRow(
                id = b.id,
                bashoId = b.bashoId,
                divisionCode = b.divisionCode,
                day = b.day,
                boutDate = b.boutDate,
                isPlayoff = b.isPlayoff,
                mySide = if (iAmEast) "east" else "west",
                myRank = if (iAmEast) b.eastRank else b.westRank,
                myResultMark = mark,
                didWin = didWin,
                isFusensho = isFusen,
                kimariteName = b.kimariteName,
                opponentId = oppId,
                opponentRank = if (iAmEast) b.westRank else b.eastRank,
                opponentShikona = if (iAmEast) b.westShikona else b.eastShikona,
                opponentRecordRaw = oppBashoRec[oppId]
                    ?: normalizeOpponentBashoRecord(if (iAmEast) b.westRecordRaw else b.eastRecordRaw),
                youtubeUrl = b.youtubeUrl,
                h2hWins = h2h.winsFirst,
                h2hLosses = h2h.winsSecond,
                opponentThumbPath = if (iAmEast) b.westThumbPath else b.eastThumbPath
            )
        }
    }

    /** All bouts won or lost by a specific kimarite for a wrestler (SumoDB Rikishi_kim equivalent). */
    suspend fun getRikishiBoutsByKimarite(
        rikishiId: Int,
        kimariteName: String,
        asWinner: Boolean
    ): List<RikishiKimariteBoutRow> = withContext(Dispatchers.IO) {
        withDb { d ->
            val ridStr = rikishiId.toString()
            val candidates = kimariteMatchCandidates(kimariteName)
            val kimPlaceholders = candidates.joinToString(",") { "?" }
            val winCond = if (asWinner) "t.winner_rikishi_id = ?" else "t.winner_rikishi_id IS NOT NULL AND t.winner_rikishi_id != ?"
            val args = ArrayList<String>().apply {
                add(ridStr); addAll(candidates); add(ridStr)
                add(ridStr); addAll(candidates); add(ridStr)
            }
            val out = ArrayList<RikishiKimariteBoutRow>()
            d.rawQuery(
                """
                SELECT t.id, t.basho_id AS basho_id, t.division_code AS division_code, t.day AS day,
                       COALESCE(
                           NULLIF(t.bout_date, ''),
                           CASE
                               WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                               WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                               ELSE NULL
                           END
                       ) AS bout_date,
                       t.is_playoff AS is_playoff,
                       t.east_rikishi_id, t.east_rank, t.east_shikona,
                       t.west_rikishi_id, t.west_rank, t.west_shikona,
                       t.winner_rikishi_id, t.is_fusensho, t.kimarite_name, t.youtube_url,
                       COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS opp_thumb
                FROM torikumi t
                LEFT JOIN basho bs ON bs.basho_id = t.basho_id
                LEFT JOIN rikishi rw ON rw.id = t.west_rikishi_id
                WHERE t.east_rikishi_id = ? AND t.kimarite_name IN ($kimPlaceholders) AND $winCond
                UNION ALL
                SELECT t.id, t.basho_id AS basho_id, t.division_code AS division_code, t.day AS day,
                       COALESCE(
                           NULLIF(t.bout_date, ''),
                           CASE
                               WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                               WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                               ELSE NULL
                           END
                       ) AS bout_date,
                       t.is_playoff AS is_playoff,
                       t.east_rikishi_id, t.east_rank, t.east_shikona,
                       t.west_rikishi_id, t.west_rank, t.west_shikona,
                       t.winner_rikishi_id, t.is_fusensho, t.kimarite_name, t.youtube_url,
                       COALESCE(re.thumb_local_path, re.photo_local_path, re.sumodb_photo_local_path) AS opp_thumb
                FROM torikumi t
                LEFT JOIN basho bs ON bs.basho_id = t.basho_id
                LEFT JOIN rikishi re ON re.id = t.east_rikishi_id
                WHERE t.west_rikishi_id = ? AND t.kimarite_name IN ($kimPlaceholders) AND $winCond
                ORDER BY basho_id DESC, is_playoff DESC, day DESC
                """,
                args.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val eId = c.getInt(6)
                    val iAmEast = eId == rikishiId
                    val fusen = c.getInt(13) == 1
                    val mark = if (asWinner) (if (fusen) '□' else '○') else (if (fusen) '■' else '●')
                    out.add(
                        RikishiKimariteBoutRow(
                            id = c.getLong(0),
                            bashoId = c.getString(1) ?: "",
                            divisionCode = c.getInt(2),
                            day = c.getInt(3),
                            boutDate = c.getString(4),
                            isPlayoff = c.getInt(5) == 1,
                            myRank = cleanSanyakuRankJp(if (iAmEast) c.getString(7) else c.getString(10)),
                            myShikona = (if (iAmEast) c.getString(8) else c.getString(11)) ?: "",
                            myResultMark = mark,
                            opponentId = if (iAmEast) c.getInt(9) else eId,
                            opponentRank = cleanSanyakuRankJp(if (iAmEast) c.getString(10) else c.getString(7)),
                            opponentShikona = (if (iAmEast) c.getString(11) else c.getString(8)) ?: "",
                            kimariteName = c.getString(14) ?: kimariteName,
                            youtubeUrl = c.getString(15),
                            opponentThumbPath = c.getString(16)
                        )
                    )
                }
            }
            out
        }
    }

    /** Instant offline Yusho Race (優勝争い) computed directly from banzuke + torikumi up to `day`! */
    suspend fun getYushoRace(bashoId: String, day: Int, divisionCode: Int): List<YushoRaceEntry> =
        withContext(Dispatchers.IO) {
            val safeDay = day.coerceIn(1, 15)
            val cacheKey = "$bashoId:$safeDay:$divisionCode"
            synchronized(lruLock) { yushoRaceCache[cacheKey] }?.let { return@withContext it }
            val gen = cacheGeneration.get()
            withDb { d ->
                // 1. Load division wrestlers
                data class WInfo(
                    val rid: Int,
                    val side: String,
                    val rankShort: String,
                    val rankName: String,
                    val shikona: String,
                    val rankVal: Int,
                    val effSortKey: Int = rankVal
                )
                val rawWrestlers = ArrayList<WInfo>()
                d.rawQuery(
                    """
                    SELECT rikishi_id, side, COALESCE(rank_short_jp, rank_name) AS rs, COALESCE(rank_name, '') AS rn, shikona, COALESCE(rank_value, 9999) AS rv
                    FROM banzuke
                    WHERE basho_id = ? AND division_code = ?
                    ORDER BY rank_value ASC, CASE side WHEN 'east' THEN 0 ELSE 1 END
                    """,
                    arrayOf(bashoId, divisionCode.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        rawWrestlers.add(
                            WInfo(
                                rid = c.getInt(0),
                                side = c.getString(1) ?: "",
                                rankShort = c.getString(2) ?: "",
                                rankName = c.getString(3) ?: "",
                                shikona = c.getString(4) ?: "",
                                rankVal = c.getInt(5)
                            )
                        )
                    }
                }
                if (rawWrestlers.isEmpty()) return@withContext emptyList()

                val hCutoffs = if (divisionCode == 1 && rawWrestlers.any { it.rankName == "張出" }) {
                    computeHaridashiCutoffsFromValues(rawWrestlers.map { it.rankVal })
                } else null
                val raceYokoOzekiIds = if (divisionCode == 1) {
                    resolveYokozunaOzekiIds(
                        bashoId = bashoId,
                        candidates = rawWrestlers.map { w ->
                            YokoOzekiCandidate(w.rid, w.side, w.rankVal, w.rankName, w.rankShort)
                        },
                        cutoffs = hCutoffs
                    )
                } else emptySet()

                val wrestlers = LinkedHashMap<Int, WInfo>(rawWrestlers.size)
                val yokozunaIds = HashSet<Int>()
                val maegashiraIds = HashSet<Int>()
                for (w in rawWrestlers) {
                    val effTier = resolveEffectiveRankTier(divisionCode, w.rankVal, w.rankName, hCutoffs)
                    val dispShort = when {
                        divisionCode == 1 && w.rid in raceYokoOzekiIds -> "横綱大関"
                        w.rankName == "張出" -> formatHaridashiRankName(divisionCode, effTier)
                        else -> w.rankShort
                    }
                    val sortKey = effectiveTorikumiRankSortKey(divisionCode, w.rankVal, w.rankName, hCutoffs) * 2 +
                        if (w.side == "west") 1 else 0
                    wrestlers[w.rid] = w.copy(rankShort = dispShort, effSortKey = sortKey)
                    if (divisionCode == 1) {
                        if (effTier == 1) yokozunaIds.add(w.rid)
                        else if (effTier == 5) maegashiraIds.add(w.rid)
                    }
                }

                // 2. Scan bouts for this basho up to `safeDay` (including cross-division bouts where one wrestler is in this division!)
                val marks = HashMap<Int, CharArray>()
                val winsMap = HashMap<Int, Int>()
                val lossesMap = HashMap<Int, Int>()
                for (rid in wrestlers.keys) {
                    marks[rid] = CharArray(safeDay) { '-' }
                }
                var anyBoutRecorded = false
                d.rawQuery(
                    """
                    SELECT day, east_rikishi_id, west_rikishi_id, winner_rikishi_id, is_fusensho, winner_side, kimarite_name
                    FROM torikumi
                    WHERE basho_id = ? AND is_playoff = 0 AND day <= ?
                    """,
                    arrayOf(bashoId, safeDay.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        val bDay = c.getInt(0)
                        if (bDay !in 1..safeDay) continue
                        val eId = c.getInt(1)
                        val wId = c.getInt(2)
                        val winId = if (c.isNull(3)) null else c.getInt(3)
                        val wSide = c.getString(5)
                        val kim = if (c.isNull(6)) null else c.getString(6)?.trim()
                        val fusen = c.getInt(4) == 1 || kim == "不戦"

                        fun record(rid: Int, oppId: Int) {
                            val arr = marks[rid] ?: return
                            if (winId == rid) {
                                anyBoutRecorded = true
                                val isKinboshi = divisionCode == 1 && !fusen && kim != "反則" &&
                                    rid in maegashiraIds && oppId in yokozunaIds
                                arr[bDay - 1] = when {
                                    isKinboshi -> '★'
                                    fusen -> '□'
                                    else -> '○'
                                }
                                winsMap[rid] = (winsMap[rid] ?: 0) + 1
                            } else if (winId != null) {
                                anyBoutRecorded = true
                                arr[bDay - 1] = if (fusen) '■' else '●'
                                lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                            } else if (fusen) {
                                anyBoutRecorded = true
                                arr[bDay - 1] = '■'
                                lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                            } else if (wSide == "draw") {
                                anyBoutRecorded = true
                                arr[bDay - 1] = '△'
                            }
                        }
                        record(eId, wId)
                        record(wId, eId)
                    }
                }
                if (!anyBoutRecorded) {
                    return@withContext emptyList<YushoRaceEntry>().also {
                        if (cacheGeneration.get() == gen) synchronized(lruLock) { yushoRaceCache[cacheKey] = it }
                    }
                }

                wrestlers.values.map { w ->
                    val sideJp = if (w.side == "east") "東" else if (w.side == "west") "西" else ""
                    YushoRaceEntry(
                        rikishiId = w.rid,
                        side = w.side,
                        rankShortJp = "$sideJp${w.rankShort}",
                        shikona = w.shikona,
                        wins = winsMap[w.rid] ?: 0,
                        losses = lossesMap[w.rid] ?: 0,
                        hoshiUntilDay = String(marks[w.rid] ?: CharArray(0))
                    )
                }.sortedWith(
                    compareByDescending<YushoRaceEntry> { it.wins }
                        .thenBy { it.losses }
                        .thenBy { wrestlers[it.rikishiId]?.effSortKey ?: 999999 }
                ).also {
                    if (cacheGeneration.get() == gen) synchronized(lruLock) { yushoRaceCache[cacheKey] = it }
                }
            }
        }

    suspend fun getRikishiProfile(rikishiId: Int): RikishiProfile? = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiProfileCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        if (rikishiId < 0) {
            return@withContext withDb { d ->
                d.rawQuery(
                    """
                    SELECT profile_id, role_type, shikona, shikona_kana, real_name,
                           shikona_history, linked_heya_id, heya_name,
                           birth_date_raw, birth_date, shusshin,
                           height_cm, weight_kg, tokuiwaza,
                           debut_raw, debut_basho, shin_juryo_raw, shin_nyumaku_raw,
                           shin_sanyaku_raw, ozeki_promo_raw, yokozuna_promo_raw,
                           intai_raw, intai_basho, photo_local_path, thumb_local_path,
                           career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
                           makuuchi_record_raw, makuuchi_wins, makuuchi_losses, makuuchi_absences, makuuchi_basho_count,
                           osaka_makuuchi_record_raw,
                           yusho_makuuchi, yusho_juryo, yusho_makushita, yusho_sandanme, yusho_jonidan, yusho_jonokuchi,
                           shukun_count, kanto_count, gino_count, kinboshi_count
                    FROM rekidai_yokozuna_ozeki WHERE profile_id = ?
                    """,
                    arrayOf((-rikishiId).toString())
                ).use { c ->
                    if (!c.moveToFirst()) return@withContext null
                    fun s(i: Int) = if (c.isNull(i)) null else c.getString(i)
                    fun iv(i: Int) = if (c.isNull(i)) null else c.getInt(i)
                    fun dv(i: Int) = if (c.isNull(i)) null else c.getDouble(i)
                    val makuRaw = s(30)?.ifBlank { null }
                        ?: s(35)?.ifBlank { null }?.let { "（大阪）$it" }
                    RikishiProfile(
                        id = rikishiId,
                        nskId = null,
                        sumodbId = null,
                        sumoApiId = null,
                        isRetired = true,
                        shikona = s(2) ?: "",
                        shikonaKana = s(3),
                        shikonaEn = null,
                        currentRank = null,
                        currentRankEn = null,
                        realName = s(4),
                        realNameSumodb = null,
                        shikonaHistory = s(5),
                        shikonaHistorySumodb = null,
                        toshiyoriHistory = null,
                        university = null,
                        heyaId = iv(6),
                        heyaName = s(7),
                        heyaEn = null,
                        birthDateRaw = s(8),
                        birthDate = s(9),
                        shusshin = s(10),
                        shusshinEn = null,
                        heightCm = dv(11),
                        weightKg = dv(12),
                        tokuiwaza = s(13),
                        debutRaw = s(14),
                        debutBasho = s(15),
                        shinJuryoRaw = s(16),
                        shinNyumakuRaw = s(17),
                        shinSanyakuRaw = s(18),
                        ozekiPromoRaw = s(19),
                        yokozunaPromoRaw = s(20),
                        highestRank = if (s(1) == "ozeki") "大関" else "横綱",
                        highestRankSumodb = null,
                        intaiRaw = s(21),
                        intaiBasho = s(22),
                        photoLocalPath = s(23),
                        thumbLocalPath = s(24),
                        sumodbPhotoLocalPath = null,
                        tegataLocalPath = null,
                        careerRecordRaw = s(25),
                        careerWins = iv(26),
                        careerLosses = iv(27),
                        careerAbsences = iv(28),
                        careerBashoCount = iv(29),
                        makuuchiRecordRaw = makuRaw,
                        makuuchiWins = iv(31),
                        makuuchiLosses = iv(32),
                        makuuchiAbsences = iv(33),
                        makuuchiBashoCount = iv(34),
                        yushoMakuuchi = iv(36),
                        yushoJuryo = iv(37),
                        yushoMakushita = iv(38),
                        yushoSandanme = iv(39),
                        yushoJonidan = iv(40),
                        yushoJonokuchi = iv(41),
                        junYushoMakuuchi = null,
                        shukunCount = iv(42),
                        kantoCount = iv(43),
                        ginoCount = iv(44),
                        kinboshiCount = iv(45),
                        sumodbCareerBreakdownJson = null,
                        sumodbExtraFieldsJson = null,
                        careerWinRate = computeWinRatePct(iv(26), iv(27)),
                        makuuchiWinRate = computeWinRatePct(iv(31), iv(32)),
                        maxConsecutiveBouts = null,
                        maxMakuuchiConsecutiveBouts = null
                    ).also {
                        if (cacheGeneration.get() == gen) synchronized(lruLock) { rikishiProfileCache[rikishiId] = it }
                    }
                }
            }
        }
        withDb { d ->
            d.rawQuery(
                """
                SELECT id, nsk_id, sumodb_id, sumo_api_id, is_retired,
                       shikona, shikona_kana, shikona_en, current_rank, current_rank_en,
                       real_name, real_name_sumodb, shikona_history, shikona_history_sumodb,
                       toshiyori_history, university, heya_id, heya_name, heya_en,
                       birth_date_raw, birth_date, shusshin, shusshin_en,
                       height_cm, weight_kg, tokuiwaza, debut_raw, debut_basho,
                       shin_juryo_raw, shin_nyumaku_raw, shin_sanyaku_raw,
                       ozeki_promo_raw, yokozuna_promo_raw, highest_rank, highest_rank_sumodb,
                       intai_raw, intai_basho, photo_local_path, thumb_local_path,
                       sumodb_photo_local_path, tegata_local_path,
                       career_record_raw, career_wins, career_losses, career_absences, career_basho_count,
                       makuuchi_record_raw, makuuchi_wins, makuuchi_losses, makuuchi_absences, makuuchi_basho_count,
                       yusho_makuuchi, yusho_juryo, yusho_makushita, yusho_sandanme, yusho_jonidan, yusho_jonokuchi,
                       jun_yusho_makuuchi, shukun_count, kanto_count, gino_count, kinboshi_count,
                       sumodb_career_breakdown_json, sumodb_extra_fields_json,
                       career_win_rate, makuuchi_win_rate, max_consecutive_bouts, max_makuuchi_consecutive_bouts
                FROM rikishi WHERE id = ?
                """,
                arrayOf(rikishiId.toString())
            ).use { c ->
                if (!c.moveToFirst()) return@withContext null
                fun s(i: Int) = if (c.isNull(i)) null else c.getString(i)
                fun iv(i: Int) = if (c.isNull(i)) null else c.getInt(i)
                fun dv(i: Int) = if (c.isNull(i)) null else c.getDouble(i)
                val curRank = s(8)
                RikishiProfile(
                    id = iv(0) ?: rikishiId,
                    nskId = iv(1),
                    sumodbId = iv(2),
                    sumoApiId = iv(3),
                    isRetired = (iv(4) ?: 0) == 1 || curRank.isNullOrBlank(),
                    shikona = s(5) ?: "",
                    shikonaKana = s(6),
                    shikonaEn = s(7),
                    currentRank = curRank,
                    currentRankEn = s(9),
                    realName = s(10),
                    realNameSumodb = s(11),
                    shikonaHistory = s(12),
                    shikonaHistorySumodb = s(13),
                    toshiyoriHistory = s(14),
                    university = s(15),
                    heyaId = iv(16),
                    heyaName = s(17),
                    heyaEn = s(18),
                    birthDateRaw = s(19),
                    birthDate = s(20),
                    shusshin = s(21),
                    shusshinEn = s(22),
                    heightCm = dv(23),
                    weightKg = dv(24),
                    tokuiwaza = s(25),
                    debutRaw = s(26),
                    debutBasho = s(27),
                    shinJuryoRaw = s(28),
                    shinNyumakuRaw = s(29),
                    shinSanyakuRaw = s(30),
                    ozekiPromoRaw = s(31),
                    yokozunaPromoRaw = s(32),
                    highestRank = s(33),
                    highestRankSumodb = s(34),
                    intaiRaw = s(35),
                    intaiBasho = s(36),
                    photoLocalPath = s(37),
                    thumbLocalPath = s(38),
                    sumodbPhotoLocalPath = s(39),
                    tegataLocalPath = s(40),
                    careerRecordRaw = s(41),
                    careerWins = iv(42),
                    careerLosses = iv(43),
                    careerAbsences = iv(44),
                    careerBashoCount = iv(45),
                    makuuchiRecordRaw = s(46),
                    makuuchiWins = iv(47),
                    makuuchiLosses = iv(48),
                    makuuchiAbsences = iv(49),
                    makuuchiBashoCount = iv(50),
                    yushoMakuuchi = iv(51),
                    yushoJuryo = iv(52),
                    yushoMakushita = iv(53),
                    yushoSandanme = iv(54),
                    yushoJonidan = iv(55),
                    yushoJonokuchi = iv(56),
                    junYushoMakuuchi = iv(57),
                    shukunCount = iv(58),
                    kantoCount = iv(59),
                    ginoCount = iv(60),
                    kinboshiCount = iv(61),
                    sumodbCareerBreakdownJson = s(62),
                    sumodbExtraFieldsJson = s(63),
                    careerWinRate = dv(64) ?: computeWinRatePct(iv(42), iv(43)),
                    makuuchiWinRate = dv(65) ?: computeWinRatePct(iv(47), iv(48)),
                    maxConsecutiveBouts = iv(66),
                    maxMakuuchiConsecutiveBouts = iv(67)
                ).also {
                    if (cacheGeneration.get() == gen) synchronized(lruLock) { rikishiProfileCache[rikishiId] = it }
                }
            }
        }
    }

    suspend fun getRikishiBanzukeHistory(rikishiId: Int): List<BanzukeRow> = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiBanzukeCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<BanzukeRow>()
            d.rawQuery(
                """
                SELECT basho_id, rikishi_id, division_code, side, rank_name, full_rank_name,
                       rank_short_jp, rank_order, rank_value, shikona, shikona_kana,
                       pref_name, heya_name_at_basho, height_cm, weight_kg,
                       record_raw, wins, losses, absences, hoshi_str,
                       is_new_highest_rank, is_division_debut, is_retired_at_basho,
                       award_marks, prev_rank_jp, prev_record_raw, rank_movement, rank_delta
                FROM banzuke WHERE rikishi_id = ? ORDER BY basho_id DESC
                """,
                arrayOf(rikishiId.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val pref = if (c.isNull(11)) null else c.getString(11)
                    val recRaw = if (c.isNull(15)) null else c.getString(15)
                    out.add(
                        BanzukeRow(
                            bashoId = if (c.isNull(0)) "" else c.getString(0) ?: "",
                            rikishiId = if (c.isNull(1)) 0 else c.getInt(1),
                            divisionCode = if (c.isNull(2)) 1 else c.getInt(2),
                            side = if (c.isNull(3)) "none" else c.getString(3) ?: "none",
                            rankName = if (c.isNull(4)) "" else c.getString(4) ?: "",
                            fullRankName = if (c.isNull(5)) "" else c.getString(5) ?: "",
                            rankShortJp = if (c.isNull(6)) null else c.getString(6),
                            rankOrder = if (c.isNull(7)) 0 else c.getInt(7),
                            rankValue = if (c.isNull(8)) 9999 else c.getInt(8),
                            shikona = if (c.isNull(9)) "" else c.getString(9) ?: "",
                            shikonaKana = if (c.isNull(10)) null else c.getString(10),
                            prefName = pref,
                            shusshin = pref,
                            heyaNameAtBasho = if (c.isNull(12)) null else c.getString(12),
                            heightCm = if (c.isNull(13)) null else c.getDouble(13),
                            weightKg = if (c.isNull(14)) null else c.getDouble(14),
                            recordRaw = recRaw,
                            wins = if (c.isNull(16)) null else c.getInt(16),
                            losses = if (c.isNull(17)) null else c.getInt(17),
                            absences = if (c.isNull(18)) null else c.getInt(18),
                            hoshiStr = if (c.isNull(19)) null else c.getString(19),
                            isNewHighestRank = !c.isNull(20) && c.getInt(20) == 1,
                            isDivisionDebut = !c.isNull(21) && c.getInt(21) == 1,
                            isRetiredAtBasho = (!c.isNull(22) && c.getInt(22) == 1) || (recRaw?.contains("引退") == true),
                            awardMarks = if (c.isNull(23)) null else c.getString(23),
                            prevRankJp = if (c.isNull(24)) null else cleanSanyakuRankJp(c.getString(24)),
                            prevRecordRaw = if (c.isNull(25)) null else c.getString(25),
                            rankMovement = if (c.isNull(26)) null else c.getString(26),
                            rankDelta = if (c.isNull(27)) null else c.getInt(27),
                            thumbLocalPath = null
                        )
                    )
                }
            }
            // Enrich career-high, 新昇段, 再昇段, and accurate ↑/↓ movement in a single O(N) chronological pass (out is DESC)
            if (out.isNotEmpty()) {
                val sanyakuOrHaridashiBashos = out.mapNotNull { r ->
                    if (r.divisionCode == 1 && (r.rankValue < 500 || r.rankName == "張出")) r.bashoId else null
                }.distinct()
                val cutoffsByBasho = if (sanyakuOrHaridashiBashos.isNotEmpty()) {
                    loadHaridashiCutoffsForBashos(d, sanyakuOrHaridashiBashos)
                } else emptyMap()
                val yokoCheckBashos = out.mapNotNull { r ->
                    if (r.divisionCode == 1 && !r.rankName.startsWith("張出") &&
                        (r.rankValue < 200 || r.rankName.contains("横")) &&
                        (r.bashoId >= "195905" || r.bashoId == "194305" || r.bashoId == "194405")
                    ) r.bashoId else null
                }.distinct()
                val yokoOzekiBashos = HashSet<String>()
                if (yokoCheckBashos.isNotEmpty()) {
                    val byBid = HashMap<String, ArrayList<YokoOzekiCandidate>>(yokoCheckBashos.size)
                    val placeholders = yokoCheckBashos.joinToString(",") { "?" }
                    d.rawQuery(
                        """
                        SELECT basho_id, rikishi_id, side, COALESCE(rank_value, 9999),
                               COALESCE(rank_name, ''), rank_short_jp, full_rank_name
                        FROM banzuke
                        WHERE division_code = 1 AND basho_id IN ($placeholders)
                          AND (rank_value < 300 OR rank_name LIKE '張出%' OR rank_name LIKE '%横綱%' OR rank_name LIKE '%大関%')
                        """.trimIndent(),
                        yokoCheckBashos.toTypedArray()
                    ).use { c ->
                        while (c.moveToNext()) {
                            val bid = c.getString(0) ?: continue
                            byBid.getOrPut(bid) { ArrayList(6) }.add(
                                YokoOzekiCandidate(
                                    rikishiId = c.getInt(1),
                                    side = c.getString(2) ?: "",
                                    rankValue = c.getInt(3),
                                    rankName = c.getString(4) ?: "",
                                    rankShortJp = if (c.isNull(5)) null else c.getString(5),
                                    fullRankName = if (c.isNull(6)) null else c.getString(6)
                                )
                            )
                        }
                    }
                    for ((bid, cands) in byBid) {
                        if (rikishiId in resolveYokozunaOzekiIds(bid, cands, cutoffsByBasho[bid])) {
                            yokoOzekiBashos.add(bid)
                        }
                    }
                }
                var minPrevNormRv: Int? = null
                var minPrevTier: Int? = null
                var lastPrevTier: Int? = null
                var lastPrevSanyakuSlot: Int? = null
                var lastPrevNormRv: Int? = null
                var lastPrevSideNum: Int? = null
                for (i in out.indices.reversed()) {
                    val row = out[i]
                    val rowCutoffs = cutoffsByBasho[row.bashoId]
                    val curTier = resolveEffectiveRankTier(
                        row.divisionCode,
                        row.rankValue,
                        row.rankName,
                        rowCutoffs
                    )
                    val curNormRv = resolveEffectiveNormCareerRankValue(row.divisionCode, row.rankValue, row.rankName, curTier, rowCutoffs)
                    val curSideNum = when (row.side) {
                        "east" -> 0
                        "west" -> 1
                        else -> null
                    }
                    val curSanyakuSlot = if (curTier in 1..4 && curSideNum != null) {
                        sanyakuRelativeSlot(curTier, row.rankValue, curSideNum, rowCutoffs)
                    } else null
                    if (row.divisionCode in 1..6 && curTier in 1..10 && !isTsukedashiRank(row.rankName)) {
                        val calcNewHighest = minPrevNormRv != null && curNormRv < minPrevNormRv
                        val calcDebut = minPrevTier == null || curTier < minPrevTier
                        val finalNewHighest = if (minPrevNormRv != null) {
                            calcNewHighest
                        } else {
                            row.isNewHighestRank && curTier <= 6
                        }
                        val finalDebut = calcDebut
                        val finalRePromo = !finalDebut && curTier > 1 && lastPrevTier != null && lastPrevTier > curTier
                        val finalMovement = when {
                            lastPrevTier == null -> row.rankMovement
                            curTier < lastPrevTier -> "up"
                            curTier > lastPrevTier -> "down"
                            curTier in 1..4 && curSanyakuSlot != null && lastPrevSanyakuSlot != null -> {
                                when {
                                    curSanyakuSlot < lastPrevSanyakuSlot -> "up"
                                    curSanyakuSlot > lastPrevSanyakuSlot -> "down"
                                    else -> "same"
                                }
                            }
                            curTier in 5..10 && lastPrevNormRv != null && lastPrevNormRv < 99999 && curNormRv < 99999 &&
                                curSideNum != null && lastPrevSideNum != null -> {
                                val curSlot = curNormRv * 2 + curSideNum
                                val prevSlot = lastPrevNormRv * 2 + lastPrevSideNum
                                when {
                                    curSlot < prevSlot -> "up"
                                    curSlot > prevSlot -> "down"
                                    else -> "same"
                                }
                            }
                            else -> row.rankMovement
                        }
                        val sidePrefix = when (row.side) {
                            "east" -> "東"
                            "west" -> "西"
                            else -> ""
                        }
                        val isYokoOzeki = row.divisionCode == 1 && (
                            row.bashoId in yokoOzekiBashos ||
                                row.rankName == "横綱大関" ||
                                row.rankShortJp == "横綱大関" ||
                                row.fullRankName.contains("横綱大関")
                            )
                        val enrichedRankName = when {
                            isYokoOzeki -> "横綱大関"
                            row.rankName == "張出" -> formatHaridashiRankName(row.divisionCode, curTier)
                            else -> row.rankName
                        }
                        val enrichedFullRank = when {
                            isYokoOzeki -> "${sidePrefix}横綱大関"
                            row.rankName == "張出" -> "$sidePrefix$enrichedRankName"
                            else -> row.fullRankName
                        }
                        val enrichedShortJp = if (isYokoOzeki) "横綱大関" else row.rankShortJp
                        if (
                            finalNewHighest != row.isNewHighestRank ||
                            finalDebut != row.isDivisionDebut ||
                            finalRePromo != row.isRePromotion ||
                            finalMovement != row.rankMovement ||
                            enrichedRankName != row.rankName ||
                            enrichedFullRank != row.fullRankName ||
                            enrichedShortJp != row.rankShortJp
                        ) {
                            out[i] = row.copy(
                                rankName = enrichedRankName,
                                fullRankName = enrichedFullRank,
                                rankShortJp = enrichedShortJp,
                                rankMovement = finalMovement,
                                isNewHighestRank = finalNewHighest,
                                isDivisionDebut = finalDebut,
                                isRePromotion = finalRePromo
                            )
                        }
                    }
                    if (row.divisionCode in 1..6 && curTier in 1..10 && curNormRv < 99999) {
                        if (minPrevNormRv == null || curNormRv < minPrevNormRv) minPrevNormRv = curNormRv
                        if (minPrevTier == null || curTier < minPrevTier) minPrevTier = curTier
                    }
                    lastPrevTier = curTier
                    lastPrevSanyakuSlot = curSanyakuSlot
                    lastPrevNormRv = curNormRv
                    lastPrevSideNum = curSideNum
                }
            }
            // Synthesize missing or fresher live hoshi_str / wins / losses from torikumi.
            // Skip already-retired or completed latest bashos so opening historical sekitori skips 55-70ms of cold torikumi scans.
            val latestTori = latestTorikumiBashoCache
            val liveCheckIndices = out.indices.filter { idx ->
                val r = out[idx]
                if (r.divisionCode !in 1..6 || r.bashoId < "195801") return@filter false
                if (r.wins == null) return@filter true
                if (idx != 0) return@filter false
                if (r.hoshiStr.isNullOrBlank()) return@filter true
                if (r.isRetiredAtBasho || r.recordRaw?.contains("引退") == true) return@filter false
                if (r.hoshiStr.contains('休') || r.recordRaw?.any { it in "優同準殊敢技引分" } == true) return@filter false
                if (r.wins == 0 && r.losses == 0 && (r.absences ?: 0) == 0 && r.recordRaw == "0勝0敗") return@filter false
                if (r.wins == 0 && r.losses == 0 && (r.absences ?: 0) > 0 && r.recordRaw == "${r.absences}休") return@filter true
                if (latestTori != null && r.bashoId < latestTori) return@filter false
                val fullTarget = if (r.divisionCode <= 2) 15 else 7
                val accounted = r.wins + (r.losses ?: 0) + (r.absences ?: 0)
                !(accounted >= fullTarget && (r.divisionCode <= 2 || r.hoshiStr.length >= 15))
            }
            if (liveCheckIndices.isNotEmpty()) {
                val ridStr = rikishiId.toString()
                for (idx in liveCheckIndices) {
                    val r = out[idx]
                    var maxDay = 0
                    var divMaxDay = 0
                    var distinctDays = 0
                    val checkDiv = if (r.divisionCode <= 2) r.divisionCode else 1
                    d.rawQuery(
                        "SELECT MAX(day), MAX(CASE WHEN division_code = ? THEN day END), " +
                            "COUNT(DISTINCT CASE WHEN division_code = ? THEN day END) " +
                            "FROM torikumi WHERE basho_id = ? AND is_playoff = 0 " +
                            "AND ((winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1)",
                        arrayOf(r.divisionCode.toString(), checkDiv.toString(), r.bashoId)
                    ).use { c ->
                        if (c.moveToFirst()) {
                            if (!c.isNull(0)) maxDay = c.getInt(0).coerceIn(0, 15)
                            if (!c.isNull(1)) divMaxDay = c.getInt(1).coerceIn(0, 15)
                            if (!c.isNull(2)) distinctDays = c.getInt(2)
                        }
                    }
                    val effMaxDay = if (r.divisionCode <= 2) divMaxDay else maxDay
                    // Never synthesize all-dash hoshi when this division has zero torikumi rows in the basho
                    if (effMaxDay <= 0 || divMaxDay <= 0) continue
                    val hasContiguous = distinctDays >= effMaxDay
                    val arr = CharArray(effMaxDay) { '-' }
                    var w = 0
                    var l = 0
                    var dr = 0
                    var decided = 0
                    var undecidedOnMax = false
                    d.rawQuery(
                        """
                        SELECT day, winner_rikishi_id, is_fusensho, winner_side
                        FROM torikumi
                        WHERE basho_id = ? AND is_playoff = 0 AND day <= ?
                          AND (east_rikishi_id = ? OR west_rikishi_id = ?)
                        """,
                        arrayOf(r.bashoId, effMaxDay.toString(), ridStr, ridStr)
                    ).use { c ->
                        while (c.moveToNext()) {
                            val bDay = c.getInt(0)
                            if (bDay !in 1..effMaxDay) continue
                            val winId = if (c.isNull(1)) null else c.getInt(1)
                            val fusen = c.getInt(2) == 1
                            val wSide = c.getString(3)
                            if (winId == rikishiId) {
                                arr[bDay - 1] = if (fusen) '□' else '○'
                                w++
                                decided++
                            } else if (winId != null) {
                                arr[bDay - 1] = if (fusen) '■' else '●'
                                l++
                                decided++
                            } else if (fusen) {
                                arr[bDay - 1] = '■'
                                l++
                                decided++
                            } else if (wSide == "draw") {
                                arr[bDay - 1] = '△'
                                dr++
                                decided++
                            } else if (bDay == effMaxDay) {
                                undecidedOnMax = true
                            }
                        }
                    }
                    val curDecided = countDecidedHoshiMarks(r.hoshiStr)
                    val knownDecided = maxOf(curDecided, (r.wins ?: 0) + (r.losses ?: 0))
                    if (decided == 0 && knownDecided > 0) continue
                    val effDays = if (undecidedOnMax) (effMaxDay - 1).coerceAtLeast(0) else effMaxDay
                    val isFullBasho = hasContiguous && effMaxDay == 15 && !undecidedOnMax
                    val abs = if (!hasContiguous) null else when {
                        r.divisionCode <= 2 -> (effDays - w - l - dr).coerceAtLeast(0)
                        isFullBasho -> (7 - w - l - dr).coerceAtLeast(0)
                        else -> 0
                    }
                    val rec = if (hasContiguous) formatRecordRaw(w, l, abs ?: 0, isFullBasho = isFullBasho) else null
                    val isRet = r.isRetiredAtBasho || (r.recordRaw?.contains("引退") == true)
                    val isHistHoshi = r.hoshiStr?.contains('休') == true
                    val hasRichSuffix = r.recordRaw?.any { it in "優同準殊敢技引分" } == true
                    val isHistZeroRec = r.wins == 0 && r.losses == 0 && (r.absences ?: 0) == 0 && r.recordRaw == "0勝0敗"
                    val fullTarget = if (r.divisionCode <= 2) 15 else 7
                    val accounted = (r.wins ?: 0) + (r.losses ?: 0) + (r.absences ?: 0)
                    val looksComplete = r.wins != null && (
                        r.hoshiStr.isNullOrBlank() || isHistHoshi || hasRichSuffix || isHistZeroRec || accounted >= fullTarget ||
                            (r.divisionCode <= 2 && (r.hoshiStr?.length ?: 0) >= arr.size && accounted >= arr.size)
                        )
                    val hoshiGrew = !isRet && !looksComplete && hasContiguous &&
                        decided >= knownDecided && arr.size > (r.hoshiStr?.length ?: 0)
                    val interimAllKyujoToFinal = !isRet && isFullBasho && w == 0 && l == 0 &&
                        (abs ?: 0) > 0 && rec == "全休" && r.recordRaw == "${abs}休"
                    val absGrew = !isRet && hasContiguous && decided >= knownDecided && abs != null && (
                        (!looksComplete && !hasRichSuffix && abs > (r.absences ?: -1)) ||
                            interimAllKyujoToFinal
                        )
                    val fresher = decided > knownDecided || hoshiGrew || absGrew
                    if (!r.hoshiStr.isNullOrBlank() && r.wins != null && !fresher) continue
                    out[idx] = r.copy(
                        hoshiStr = if (r.hoshiStr.isNullOrBlank() || decided > knownDecided || hoshiGrew) String(arr) else r.hoshiStr,
                        wins = if (hasContiguous && (r.wins == null || fresher)) w else r.wins,
                        losses = if (hasContiguous && (r.losses == null || fresher)) l else r.losses,
                        absences = if (hasContiguous && (r.absences == null || fresher)) abs else r.absences,
                        recordRaw = if (rec != null && (r.recordRaw.isNullOrBlank() || fresher)) rec else r.recordRaw
                    )
                }
            }
            // Patch Kinboshi ('★') onto Makuuchi Maegashira bashos via composite (east/west_rikishi_id, basho_id) index (<1ms cold!)
            val maegashiraBashos = out.filter {
                !it.hoshiStr.isNullOrBlank() && banzukeRankTier(it.divisionCode, it.rankValue, it.rankName) == 5
            }.map { it.bashoId }.distinct()
            if (maegashiraBashos.isNotEmpty()) {
                val ridStr = rikishiId.toString()
                val kinDaysByBasho = HashMap<String, MutableSet<Int>>()
                for (chunk in maegashiraBashos.chunked(400)) {
                    val ph = chunk.joinToString(",") { "?" }
                    val args = Array(4 + chunk.size * 2) { idx ->
                        when {
                            idx == 0 || idx == 1 -> ridStr
                            idx < 2 + chunk.size -> chunk[idx - 2]
                            idx == 2 + chunk.size || idx == 3 + chunk.size -> ridStr
                            else -> chunk[idx - 4 - chunk.size]
                        }
                    }
                    d.rawQuery(
                        """
                        SELECT basho_id, day, west_rank
                        FROM torikumi
                        WHERE east_rikishi_id = ? AND winner_rikishi_id = ? AND basho_id IN ($ph)
                          AND division_code = 1 AND is_playoff = 0 AND is_fusensho = 0
                          AND COALESCE(kimarite_name, '') != '反則'
                        UNION ALL
                        SELECT basho_id, day, east_rank
                        FROM torikumi
                        WHERE west_rikishi_id = ? AND winner_rikishi_id = ? AND basho_id IN ($ph)
                          AND division_code = 1 AND is_playoff = 0 AND is_fusensho = 0
                          AND COALESCE(kimarite_name, '') != '反則'
                        """,
                        args
                    ).use { c ->
                        while (c.moveToNext()) {
                            val bid = c.getString(0) ?: continue
                            val bDay = c.getInt(1)
                            if (bDay !in 1..15) continue
                            val oppRank = if (c.isNull(2)) null else c.getString(2)
                            if (oppRank != null && oppRank.contains("横")) {
                                kinDaysByBasho.getOrPut(bid) { HashSet() }.add(bDay)
                            }
                        }
                    }
                }
                if (kinDaysByBasho.isNotEmpty()) {
                    for (i in out.indices) {
                        val row = out[i]
                        val days = kinDaysByBasho[row.bashoId] ?: continue
                        val h = row.hoshiStr ?: continue
                        val patched = applyKinboshiToHoshiStr(h, days)
                        if (patched != h) out[i] = row.copy(hoshiStr = patched)
                    }
                }
            }
            if (cacheGeneration.get() == gen) {
                synchronized(lruLock) { rikishiBanzukeCache[rikishiId] = out }
            }
            out
        }
    }

    suspend fun getRikishiMeasurements(rikishiId: Int): List<MeasurementPoint> = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiMeasurementsCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<MeasurementPoint>()
            d.rawQuery(
                "SELECT basho_id, height_cm, weight_kg FROM rikishi_measurements WHERE rikishi_id = ? ORDER BY basho_id ASC",
                arrayOf(rikishiId.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val bid = if (c.isNull(0)) continue else c.getString(0) ?: continue
                    out.add(
                        MeasurementPoint(
                            bid,
                            if (c.isNull(1)) null else c.getDouble(1),
                            if (c.isNull(2)) null else c.getDouble(2)
                        )
                    )
                }
            }
            if (cacheGeneration.get() == gen) {
                synchronized(lruLock) { rikishiMeasurementsCache[rikishiId] = out }
            }
            out
        }
    }

    suspend fun getRikishiQuestionnaire(nskId: Int): List<QuestionnaireItem> = withContext(Dispatchers.IO) {
        withDb { d ->
            val out = ArrayList<QuestionnaireItem>()
            d.rawQuery(
                "SELECT sort_order, question, answer FROM rikishi_questionnaire WHERE nsk_id = ? ORDER BY sort_order",
                arrayOf(nskId.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(QuestionnaireItem(c.getInt(0), c.getString(1) ?: "", c.getString(2) ?: ""))
                }
            }
            out
        }
    }

    suspend fun getRikishiRelated(nskId: Int): List<RelatedRikishiItem> = withContext(Dispatchers.IO) {
        withDb { d ->
            val out = ArrayList<RelatedRikishiItem>()
            d.rawQuery(
                """
                SELECT rr.relation_type, rr.section_title, rr.target_nsk_id, r.id AS target_rid,
                       COALESCE(NULLIF(r.current_rank, ''), rr.target_rank) AS target_rank,
                       rr.target_shikona, rr.target_info,
                       r.thumb_local_path AS target_thumb,
                       r.shusshin AS target_shusshin
                FROM rikishi_related rr
                LEFT JOIN rikishi r ON r.nsk_id = rr.target_nsk_id
                WHERE rr.source_nsk_id = ?
                ORDER BY rr.relation_type, rr.sort_order
                """,
                arrayOf(nskId.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        RelatedRikishiItem(
                            relationType = c.str("relation_type") ?: "",
                            sectionTitle = c.str("section_title") ?: "",
                            targetNskId = c.intOrNull("target_nsk_id") ?: 0,
                            targetRikishiId = c.intOrNull("target_rid"),
                            targetRank = c.str("target_rank"),
                            targetShikona = c.str("target_shikona") ?: "",
                            targetInfo = c.str("target_info"),
                            targetThumbPath = c.str("target_thumb"),
                            targetBirthplace = c.str("target_shusshin")
                        )
                    )
                }
            }
            out
        }
    }

    suspend fun getRikishiH2HSummary(rikishiId: Int): List<H2HOpponentSummary> = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiH2HSummaryCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val ridStr = rikishiId.toString()
            val out = ArrayList<H2HOpponentSummary>()
            d.rawQuery(
                """
                SELECT opp_id,
                       COALESCE(r.shikona, '不明') AS opp_name,
                       r.shikona_kana AS opp_kana,
                       COALESCE(r.highest_rank_sumodb, r.highest_rank) AS hr,
                       r.heya_name,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img,
                       SUM(is_win) AS w,
                       SUM(is_loss) AS l,
                       COUNT(*) AS tot,
                       MAX(basho_id) AS last_b
                FROM (
                    SELECT west_rikishi_id AS opp_id, basho_id,
                           CASE WHEN winner_rikishi_id = ? THEN 1 ELSE 0 END AS is_win,
                           CASE WHEN winner_rikishi_id = west_rikishi_id THEN 1 ELSE 0 END AS is_loss
                    FROM torikumi
                    WHERE east_rikishi_id = ? AND (winner_rikishi_id IS NOT NULL OR winner_side = 'draw' OR is_fusensho = 1 OR TRIM(COALESCE(kimarite_name, '')) = '不戦')
                    UNION ALL
                    SELECT east_rikishi_id AS opp_id, basho_id,
                           CASE WHEN winner_rikishi_id = ? THEN 1 ELSE 0 END AS is_win,
                           CASE WHEN winner_rikishi_id = east_rikishi_id THEN 1 ELSE 0 END AS is_loss
                    FROM torikumi
                    WHERE west_rikishi_id = ? AND (winner_rikishi_id IS NOT NULL OR winner_side = 'draw' OR is_fusensho = 1 OR TRIM(COALESCE(kimarite_name, '')) = '不戦')
                ) sub
                LEFT JOIN rikishi r ON r.id = sub.opp_id
                GROUP BY opp_id
                ORDER BY tot DESC, last_b DESC
                """,
                arrayOf(ridStr, ridStr, ridStr, ridStr)
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        H2HOpponentSummary(
                            opponentId = c.getInt(0),
                            opponentShikona = c.getString(1) ?: "",
                            opponentKana = if (c.isNull(2)) null else c.getString(2),
                            opponentHighestRank = if (c.isNull(3)) null else c.getString(3),
                            opponentHeyaName = if (c.isNull(4)) null else c.getString(4),
                            opponentThumbPath = if (c.isNull(5)) null else c.getString(5),
                            wins = c.getInt(6),
                            losses = c.getInt(7),
                            totalBouts = c.getInt(8),
                            lastBashoId = c.getString(9) ?: ""
                        )
                    )
                }
            }
            if (cacheGeneration.get() == gen) {
                synchronized(lruLock) { rikishiH2HSummaryCache[rikishiId] = out }
            }
            out
        }
    }

    suspend fun getRikishiH2HBouts(ridA: Int, ridB: Int): List<TorikumiBout> = withContext(Dispatchers.IO) {
        withDb { d ->
            val a = ridA.toString()
            val b = ridB.toString()
            val out = ArrayList<TorikumiBout>()
            d.rawQuery(
                """
                SELECT t.id, t.basho_id, t.division_code, t.day,
                       COALESCE(
                           NULLIF(t.bout_date, ''),
                           CASE
                               WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                               WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                               ELSE NULL
                           END
                       ) AS bout_date,
                       t.is_playoff, t.bout_order,
                       t.east_rikishi_id, t.east_rank, t.east_shikona, t.east_record_raw,
                       t.west_rikishi_id, t.west_rank, t.west_shikona, t.west_record_raw,
                       t.winner_side, t.winner_rikishi_id, t.is_fusensho, t.kimarite_id, t.kimarite_name, t.youtube_url,
                       COALESCE(re.thumb_local_path, re.photo_local_path, re.sumodb_photo_local_path) AS east_thumb,
                       COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS west_thumb
                FROM torikumi t
                LEFT JOIN basho bs ON bs.basho_id = t.basho_id
                LEFT JOIN rikishi re ON re.id = t.east_rikishi_id
                LEFT JOIN rikishi rw ON rw.id = t.west_rikishi_id
                WHERE (t.east_rikishi_id = ? AND t.west_rikishi_id = ?)
                   OR (t.east_rikishi_id = ? AND t.west_rikishi_id = ?)
                ORDER BY t.basho_id DESC, t.is_playoff DESC, t.day DESC
                """,
                arrayOf(a, b, b, a)
            ).use { c ->
                while (c.moveToNext()) out.add(readTorikumi(c))
            }
            out
        }
    }

    /** Single-pass indexed UNION ALL aggregating both winning & losing kimarite stats at once. */
    suspend fun getRikishiKimariteStatsPair(rikishiId: Int): Pair<List<KimariteCountStat>, List<KimariteCountStat>> =
        withContext(Dispatchers.IO) {
            synchronized(lruLock) { rikishiKimaritePairCache[rikishiId] }?.let { return@withContext it }
            val gen = cacheGeneration.get()
            withDb { d ->
                val rid = rikishiId.toString()
                val winAgg = HashMap<String, Pair<Int?, Int>>()
                val lossAgg = HashMap<String, Pair<Int?, Int>>()
                d.rawQuery(
                    """
                    SELECT k,
                           MAX(kid) AS kid,
                           SUM(CASE WHEN is_win = 1 THEN 1 ELSE 0 END) AS win_cnt,
                           SUM(CASE WHEN is_win = 0 THEN 1 ELSE 0 END) AS lose_cnt
                    FROM (
                        SELECT kimarite_name AS k, kimarite_id AS kid,
                               CASE WHEN winner_rikishi_id = ? THEN 1 ELSE 0 END AS is_win
                        FROM torikumi
                        WHERE east_rikishi_id = ? AND winner_rikishi_id IS NOT NULL AND kimarite_name IS NOT NULL
                        UNION ALL
                        SELECT kimarite_name AS k, kimarite_id AS kid,
                               CASE WHEN winner_rikishi_id = ? THEN 1 ELSE 0 END AS is_win
                        FROM torikumi
                        WHERE west_rikishi_id = ? AND winner_rikishi_id IS NOT NULL AND kimarite_name IS NOT NULL
                    )
                    GROUP BY k
                    """,
                    arrayOf(rid, rid, rid, rid)
                ).use { c ->
                    while (c.moveToNext()) {
                        val rawName = c.getString(0) ?: continue
                        val canon = canonicalKimariteName(rawName)
                        if (canon.isBlank()) continue
                        val kid = if (c.isNull(1)) null else c.getInt(1)
                        val wc = c.getInt(2)
                        val lc = c.getInt(3)
                        if (wc > 0) {
                            val prev = winAgg[canon]
                            winAgg[canon] = (prev?.first ?: kid) to ((prev?.second ?: 0) + wc)
                        }
                        if (lc > 0) {
                            val prev = lossAgg[canon]
                            lossAgg[canon] = (prev?.first ?: kid) to ((prev?.second ?: 0) + lc)
                        }
                    }
                }
                val wins = winAgg.entries
                    .map { KimariteCountStat(it.key, it.value.first, it.value.second) }
                    .sortedWith(compareByDescending<KimariteCountStat> { it.count }.thenBy { it.kimariteName })
                val losses = lossAgg.entries
                    .map { KimariteCountStat(it.key, it.value.first, it.value.second) }
                    .sortedWith(compareByDescending<KimariteCountStat> { it.count }.thenBy { it.kimariteName })
                Pair(wins, losses).also {
                    if (cacheGeneration.get() == gen) synchronized(lruLock) { rikishiKimaritePairCache[rikishiId] = it }
                }
            }
        }

    private data class SearchFilterKey(
        val query: String,
        val retiredFilter: Int,
        val heya: String?,
        val birthplace: String?,
        val highestRankTier: String?,
        val university: String?,
        val sortMode: String
    )

    private class IndexedRikishi(
        val summary: RikishiSummary,
        val isActive: Boolean,
        val heyaParts: List<String>,
        val birthplaceTrim: String,
        val bpLatest: String,
        val universityTrim: String,
        val rankTierMask: Int,
        val highestRankTier: Int,
        val searchBlob: String,
        val debutBasho: String?,
        val intaiBasho: String?,
        val careerBashoCount: Int?,
        val makuuchiBashoCount: Int?,
        val sanshoTotal: Int,
        val shukunCount: Int,
        val kantoCount: Int,
        val ginoCount: Int,
        val kinboshiCount: Int?,
        val junYushoMakuuchi: Int?,
        val careerLosses: Int?,
        val makuuchiLosses: Int?,
        val careerWinRate: Double?,
        val makuuchiWinRate: Double?,
        val maxConsecutiveBouts: Int?,
        val maxMakuuchiConsecutiveBouts: Int?
    ) {
        fun toRankTierEntry(): RikishiRankTierEntry = RikishiRankTierEntry(
            summary = summary,
            bestRankLabel = summary.highestRank,
            debutBasho = debutBasho,
            intaiBasho = intaiBasho,
            careerBashoCount = careerBashoCount,
            makuuchiBashoCount = makuuchiBashoCount,
            sanshoTotal = sanshoTotal,
            shukunCount = shukunCount,
            kantoCount = kantoCount,
            ginoCount = ginoCount,
            kinboshiCount = kinboshiCount,
            junYushoMakuuchi = junYushoMakuuchi,
            careerLosses = careerLosses,
            makuuchiLosses = makuuchiLosses,
            careerWinRate = careerWinRate,
            makuuchiWinRate = makuuchiWinRate,
            maxConsecutiveBouts = maxConsecutiveBouts,
            maxMakuuchiConsecutiveBouts = maxMakuuchiConsecutiveBouts
        )
    }

    private class RikishiSearchIndex(
        val defaultSorted: List<IndexedRikishi>,
        val filterOptions: SearchFilterOptions
    ) {
        @Volatile private var _makuuchiSorted: List<IndexedRikishi>? = null
        @Volatile private var _careerSorted: List<IndexedRikishi>? = null
        @Volatile private var _yushoSorted: List<IndexedRikishi>? = null

        /** Pure O(1) peek — never runs a 12,794-item sort on the Main thread. */
        fun peekSortList(sortMode: String): List<IndexedRikishi>? = when (sortMode) {
            "makuuchi_wins" -> _makuuchiSorted
            "career_wins" -> _careerSorted
            "yusho" -> _yushoSorted
            else -> defaultSorted
        }

        // Secondary sort orders are computed lazily off-main on first IO use (cuts initial index build sorting work by 75%)
        val makuuchiSorted: List<IndexedRikishi>
            get() = _makuuchiSorted ?: synchronized(this) {
                _makuuchiSorted ?: defaultSorted.sortedWith(
                    Comparator { a, b ->
                        val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                        if (m != 0) return@Comparator m
                        val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                        if (cw != 0) return@Comparator cw
                        a.summary.id - b.summary.id
                    }
                ).also { _makuuchiSorted = it }
            }
        val careerSorted: List<IndexedRikishi>
            get() = _careerSorted ?: synchronized(this) {
                _careerSorted ?: defaultSorted.sortedWith(
                    Comparator { a, b ->
                        val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                        if (cw != 0) return@Comparator cw
                        val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                        if (m != 0) return@Comparator m
                        a.summary.id - b.summary.id
                    }
                ).also { _careerSorted = it }
            }
        val yushoSorted: List<IndexedRikishi>
            get() = _yushoSorted ?: synchronized(this) {
                _yushoSorted ?: defaultSorted.sortedWith(
                    Comparator { a, b ->
                        val y = (b.summary.yushoMakuuchi ?: -1) - (a.summary.yushoMakuuchi ?: -1)
                        if (y != 0) return@Comparator y
                        val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                        if (m != 0) return@Comparator m
                        a.summary.id - b.summary.id
                    }
                ).also { _yushoSorted = it }
            }
    }

    companion object {
        const val REQUIRED_DB_SCHEMA_VERSION = 1
        private val SANSHO_EMBEDDED_AWARD_REGEX = Regex("\\s*[優同準技殊敢]+\\s*")
        private val OPP_RETIRED_PREFIX_REGEX = Regex("\\s*(?:【引退】|\\[引退])\\s*")
        private val OPP_COMPOSITE_FINAL_REGEX = Regex("[\\(（]([^()（）]*[勝敗休分預][^()（）]*)[\\)）]\\s*$")

        private fun normalizeOpponentBashoRecord(raw: String?): String? {
            var s = raw?.trim()?.ifBlank { null } ?: return null
            val hadRetired = s.contains("引退")
            // Strip 【引退】 / [引退] prefix before extracting clean record
            s = s.replace(OPP_RETIRED_PREFIX_REGEX, " ").trim()
            // For torikumi fallback strings like "0勝2敗 (0勝3敗4休)", prefer the basho-final parenthesized record
            val compMatch = OPP_COMPOSITE_FINAL_REGEX.find(s)
            if (compMatch != null && compMatch.range.first > 0) {
                s = compMatch.groupValues[1].trim()
            }
            s = s.replace(SANSHO_EMBEDDED_AWARD_REGEX, " ").trim()
            while (s.length >= 2 && ((s.first() == '(' && s.last() == ')') || (s.first() == '（' && s.last() == '）'))) {
                s = s.substring(1, s.length - 1).trim()
            }
            return s.ifBlank { if (hadRetired) "引退" else null }
        }

        private val COVID_CONTINUING_ABSENCES: Set<Pair<Int, String>> = setOf(
            6 to "202207",     // 玉鷲 一朗 (JSA COVID quarantine non-breaking ruling)
            1782 to "202207",  // 錦木 徹也
            2256 to "202207",  // 大栄翔 勇人
            2497 to "202207",  // 御嶽海 久司
            2098 to "202101",  // 千代翔馬 富士雄
            381 to "202009",   // 芳東 洋
            381 to "202207",
            405 to "202103",   // 天一 俊哉
            405 to "202205",
            575 to "202107",   // 剛力山 太郎
            1335 to "202103",  // 北はり磨 聖也
            1365 to "202103",  // 鳰の湖 真二
            1665 to "202103",  // 勢 翔太
            1665 to "202105"
        )

        internal fun computeWinRatePct(wins: Int?, losses: Int?): Double? {
            val w = wins ?: return null
            val l = losses ?: return null
            val total = w + l
            if (total <= 0) return null
            return kotlin.math.round((100.0 * w / total) * 100.0) / 100.0
        }

        /**
         * Computes official JSA consecutive bout appearances (all ranked divisions 1..6 and Makuuchi-only)
         * from `banzuke` and persists them on `rikishi`. Pass `rikishiIds = null` to backfill all wrestlers.
         * Handles:
         *  - Skipped held honbashos (missing `banzuke` rows between held bashos reset streaks)
         *  - Cancelled & unstarted future bashos (excluded from `heldBashoIndex`)
         *  - Full-basho kyujo rows (`wins=0, losses=0, absences=0` on completed held bashos or with `'休'`)
         *  - Live synthesized `'-'` absence marks (`ab > 0` within decided days)
         *  - Official JSA COVID quarantine non-breaking rulings
         */
        internal fun recomputeConsecutiveStreaksForRikishiIds(
            d: SQLiteDatabase,
            rikishiIds: List<Int>?
        ) {
            val heldBashoIndex = HashMap<String, Int>(900)
            var latestHeldBashoId: String? = null
            d.rawQuery(
                "SELECT basho_id FROM banzuke GROUP BY basho_id HAVING SUM(COALESCE(wins, 0)) > 0 ORDER BY basho_id",
                null
            ).use { c ->
                var idx = 0
                while (c.moveToNext()) {
                    val bid = c.getString(0) ?: continue
                    heldBashoIndex[bid] = idx++
                    latestHeldBashoId = bid
                }
            }
            // Detect whether the latest held basho is still in progress (Day < 15) so Day-1 lower-div
            // wrestlers who haven't had their first bout yet don't get falsely reset.
            val latestHeldInProgress = latestHeldBashoId?.let { bid ->
                d.rawQuery(
                    "SELECT COUNT(*) FROM banzuke WHERE basho_id = ? AND division_code = 1 AND (COALESCE(wins, 0) + COALESCE(losses, 0) + COALESCE(absences, 0)) >= 15",
                    arrayOf(bid)
                ).use { c -> !c.moveToFirst() || c.getInt(0) == 0 }
            } ?: false

            val updStmt = d.compileStatement(
                "UPDATE rikishi SET max_consecutive_bouts = ?, max_makuuchi_consecutive_bouts = ? WHERE id = ?"
            )
            try {
                fun processCursor(c: Cursor) {
                    var curRid = -1
                    var curAll = 0
                    var bestAll = 0
                    var curMaku = 0
                    var bestMaku = 0
                    var prevHeldIdx = -1
                    fun flush() {
                        if (curRid <= 0) return
                        updStmt.clearBindings()
                        if (bestAll > 0) updStmt.bindLong(1, bestAll.toLong()) else updStmt.bindNull(1)
                        if (bestMaku > 0) updStmt.bindLong(2, bestMaku.toLong()) else updStmt.bindNull(2)
                        updStmt.bindLong(3, curRid.toLong())
                        updStmt.executeUpdateDelete()
                    }
                    while (c.moveToNext()) {
                        val rid = c.getInt(0)
                        if (rid != curRid) {
                            flush()
                            curRid = rid
                            curAll = 0
                            bestAll = 0
                            curMaku = 0
                            bestMaku = 0
                            prevHeldIdx = -1
                        }
                        val bid = c.getString(1) ?: ""
                        val heldIdx = heldBashoIndex[bid] ?: continue
                        if (prevHeldIdx >= 0 && heldIdx - prevHeldIdx > 1) {
                            curAll = 0
                            curMaku = 0
                        }
                        prevHeldIdx = heldIdx

                        val div = c.getInt(2)
                        if (div == 8) {
                            curAll = 0
                            curMaku = 0
                            continue
                        }
                        val w = c.getInt(3)
                        val l = c.getInt(4)
                        val ab = c.getInt(5)
                        val hoshi = if (c.isNull(6)) null else c.getString(6)
                        val isCovid = (rid to bid) in COVID_CONTINUING_ABSENCES
                        if (w == 0 && l == 0 && ab == 0) {
                            val isOngoingUnstartedRow = latestHeldInProgress && bid == latestHeldBashoId &&
                                (hoshi == null || ('休' !in hoshi && '■' !in hoshi))
                            if (!isCovid && !isOngoingUnstartedRow) {
                                curAll = 0
                                curMaku = 0
                            }
                            continue
                        }
                        var fpCnt = 0
                        if (hoshi != null) {
                            for (ch in hoshi) if (ch == '■') fpCnt++
                        }
                        val hasFp = fpCnt > 0
                        val fought = (w + l - fpCnt).coerceAtLeast(0)
                        val decidedLimit = w + l + ab

                        if (isCovid || (ab == 0 && !hasFp)) {
                            curAll += fought
                            if (curAll > bestAll) bestAll = curAll
                        } else if (!hoshi.isNullOrEmpty()) {
                            if (div <= 2) {
                                var dayPos = 0
                                for (ch in hoshi) {
                                    when (ch) {
                                        '○', '●', '□', '★', '☆', '△', '◇' -> {
                                            dayPos++
                                            curAll++
                                            if (curAll > bestAll) bestAll = curAll
                                        }
                                        '■', '休' -> {
                                            dayPos++
                                            curAll = 0
                                        }
                                        '-' -> {
                                            if (ab > 0 && dayPos < decidedLimit) curAll = 0
                                            dayPos++
                                        }
                                    }
                                }
                            } else if (hasFp) {
                                for (ch in hoshi) {
                                    if (ch == '■') break
                                    if (ch == '○' || ch == '●' || ch == '□' || ch == '★' || ch == '☆' || ch == '△' || ch == '◇') {
                                        curAll++
                                        if (curAll > bestAll) bestAll = curAll
                                    }
                                }
                                curAll = 0
                            } else {
                                curAll = 0
                            }
                        } else {
                            curAll = 0
                        }

                        if (div == 1) {
                            if (isCovid || (ab == 0 && !hasFp)) {
                                curMaku += fought
                                if (curMaku > bestMaku) bestMaku = curMaku
                            } else if (!hoshi.isNullOrEmpty()) {
                                var dayPos = 0
                                for (ch in hoshi) {
                                    when (ch) {
                                        '○', '●', '□', '★', '☆', '△', '◇' -> {
                                            dayPos++
                                            curMaku++
                                            if (curMaku > bestMaku) bestMaku = curMaku
                                        }
                                        '■', '休' -> {
                                            dayPos++
                                            curMaku = 0
                                        }
                                        '-' -> {
                                            if (ab > 0 && dayPos < decidedLimit) curMaku = 0
                                            dayPos++
                                        }
                                    }
                                }
                            } else {
                                curMaku = 0
                            }
                        } else {
                            curMaku = 0
                        }
                    }
                    flush()
                }

                if (rikishiIds == null) {
                    d.rawQuery(
                        """
                        SELECT rikishi_id, basho_id, division_code,
                               COALESCE(wins, 0), COALESCE(losses, 0), COALESCE(absences, 0), hoshi_str
                        FROM banzuke
                        WHERE division_code IN (1, 2, 3, 4, 5, 6, 8)
                        ORDER BY rikishi_id, basho_id
                        """.trimIndent(),
                        null
                    ).use { processCursor(it) }
                } else {
                    for (start in rikishiIds.indices step 400) {
                        val sub = rikishiIds.subList(start, (start + 400).coerceAtMost(rikishiIds.size))
                        val ph = sub.joinToString(",") { "?" }
                        val args = sub.map { it.toString() }.toTypedArray()
                        d.rawQuery(
                            """
                            SELECT rikishi_id, basho_id, division_code,
                                   COALESCE(wins, 0), COALESCE(losses, 0), COALESCE(absences, 0), hoshi_str
                            FROM banzuke
                            WHERE rikishi_id IN ($ph) AND division_code IN (1, 2, 3, 4, 5, 6, 8)
                            ORDER BY rikishi_id, basho_id
                            """.trimIndent(),
                            args
                        ).use { processCursor(it) }
                    }
                }
            } finally {
                updStmt.close()
            }
        }

        /**
         * Accurately overlays Kinboshi '★' onto the matching 1-based day index in a hoshi string,
         * counting absence/draw tokens ('休', '預', '無', '痛') as 1 day while skipping the prefix
         * char of 2-character foul markers ('反○', '反●').
         */
        internal fun applyKinboshiToHoshiStr(hoshi: String, kinDays: Set<Int>): String {
            if (kinDays.isEmpty() || hoshi.isEmpty()) return hoshi
            var dayCounter = 0
            val sb = StringBuilder(hoshi.length)
            for (ch in hoshi) {
                if (ch == '反') {
                    sb.append(ch)
                } else if (ch in "○●□■★☆△-–?休預無痛") {
                    dayCounter++
                    sb.append(if (dayCounter in kinDays && ch == '○') '★' else ch)
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun countDecidedHoshiMarks(hoshi: String?): Int {
            if (hoshi.isNullOrBlank()) return 0
            var n = 0
            for (ch in hoshi) {
                if (ch in "○●□■★☆△") n++
            }
            return n
        }

        private fun formatRecordRaw(wins: Int, losses: Int, absences: Int, isFullBasho: Boolean): String? = when {
            wins == 0 && losses == 0 && absences > 0 -> if (isFullBasho) "全休" else "${absences}休"
            absences > 0 -> "${wins}勝${losses}敗${absences}休"
            wins > 0 || losses > 0 -> "${wins}勝${losses}敗"
            else -> null
        }

        private fun mergeAwardPrefix(existing: String?, prefix: String): String {
            val sanshoOnly = existing?.filter { it !in "優同準" }?.trim().orEmpty()
            return "$prefix$sanshoOnly"
        }

        private data class SynthesizedRowStats(
            val hoshiStr: String,
            val decidedCount: Int,
            val wins: Int?,
            val losses: Int?,
            val absences: Int?,
            val recordRaw: String?,
            val awardPrefix: String?
        )

        private fun computeDivisionStatsFromTorikumi(
            d: SQLiteDatabase,
            bashoId: String,
            divisionCode: Int,
            rows: List<BanzukeRow>
        ): Map<Int, SynthesizedRowStats>? {
            var overallMaxDay = 0
            var divMaxDay = 0
            var distinctCheckDays = 0
            val checkDiv = if (divisionCode <= 2) divisionCode else 1
            d.rawQuery(
                """
                SELECT MAX(day),
                       MAX(CASE WHEN division_code = ? THEN day END),
                       COUNT(DISTINCT CASE WHEN division_code = ? THEN day END)
                FROM torikumi
                WHERE basho_id = ? AND is_playoff = 0
                  AND ((winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1)
                """,
                arrayOf(divisionCode.toString(), checkDiv.toString(), bashoId)
            ).use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) overallMaxDay = c.getInt(0).coerceIn(0, 15)
                    if (!c.isNull(1)) divMaxDay = c.getInt(1).coerceIn(0, 15)
                    if (!c.isNull(2)) distinctCheckDays = c.getInt(2)
                }
            }
            val maxDecidedDay = if (divisionCode <= 2) divMaxDay else overallMaxDay
            if (maxDecidedDay <= 0 || divMaxDay <= 0) return null
            val hasContiguousDays = distinctCheckDays >= maxDecidedDay

            val rids = rows.map { it.rikishiId }.toHashSet()
            val marks = HashMap<Int, CharArray>(rids.size)
            val winsMap = HashMap<Int, Int>(rids.size)
            val lossesMap = HashMap<Int, Int>(rids.size)
            val drawsMap = HashMap<Int, Int>(rids.size)
            val decidedMap = HashMap<Int, Int>(rids.size)
            val undecidedOnMax = HashSet<Int>()
            for (rid in rids) marks[rid] = CharArray(maxDecidedDay) { '-' }

            var makuuchiDay15Decided = 0
            var makuuchiDay15Undecided = 0
            var divUndecidedReg = 0
            var divPoDecided = 0
            var divPoUndecided = 0
            var divPoPrevWinner: Int? = null
            var divPoFinalWinner: Int? = null

            d.rawQuery(
                """
                SELECT division_code, day, is_playoff, east_rikishi_id, west_rikishi_id,
                       winner_rikishi_id, is_fusensho, winner_side
                FROM torikumi
                WHERE basho_id = ? AND (is_playoff = 1 OR day <= ?)
                ORDER BY is_playoff ASC, day ASC, bout_order ASC
                """,
                arrayOf(bashoId, maxDecidedDay.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val bDiv = c.getInt(0)
                    val bDay = c.getInt(1)
                    val isPo = c.getInt(2) == 1
                    val eId = c.getInt(3)
                    val wId = c.getInt(4)
                    val winId = if (c.isNull(5)) null else c.getInt(5)
                    val fusen = c.getInt(6) == 1
                    val wSide = c.getString(7)?.trim().orEmpty()
                    val isDecided = winId != null || wSide == "draw" || fusen

                    if (isPo) {
                        if (bDiv == divisionCode) {
                            if (isDecided) {
                                divPoDecided++
                                if (winId != null) {
                                    divPoPrevWinner = divPoFinalWinner
                                    divPoFinalWinner = winId
                                }
                            } else {
                                divPoUndecided++
                            }
                        }
                        continue
                    }

                    if (bDiv == 1 && bDay == 15) {
                        if (isDecided) makuuchiDay15Decided++ else makuuchiDay15Undecided++
                    }
                    if (bDiv == divisionCode && !isDecided) {
                        divUndecidedReg++
                    }
                    if (bDay !in 1..maxDecidedDay) continue

                    fun applySide(rid: Int) {
                        val arr = marks[rid] ?: return
                        if (winId == rid) {
                            arr[bDay - 1] = if (fusen) '□' else '○'
                            winsMap[rid] = (winsMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                        } else if (winId != null) {
                            arr[bDay - 1] = if (fusen) '■' else '●'
                            lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                        } else if (fusen) {
                            arr[bDay - 1] = '■'
                            lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                        } else if (wSide == "draw") {
                            arr[bDay - 1] = '△'
                            drawsMap[rid] = (drawsMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                        } else if (bDay == maxDecidedDay) {
                            undecidedOnMax.add(rid)
                        }
                    }
                    if (eId in rids) applySide(eId)
                    if (wId in rids) applySide(wId)
                }
            }

            val bashoFinished = hasContiguousDays && maxDecidedDay == 15 && makuuchiDay15Decided > 0 && makuuchiDay15Undecided == 0 && divUndecidedReg == 0
            val awardPrefixByRid = HashMap<Int, String>()
            if (bashoFinished) {
                var authChamp: Int? = null
                d.rawQuery(
                    "SELECT rikishi_id FROM all_time_yusho WHERE basho_id = ? AND division_code = ? AND rikishi_id IS NOT NULL LIMIT 1",
                    arrayOf(bashoId, divisionCode.toString())
                ).use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) authChamp = c.getInt(0)
                }
                val maxW = rids.maxOfOrNull { winsMap[it] ?: 0 } ?: 0
                if (maxW > 0) {
                    val leaders = rids.filter { (winsMap[it] ?: 0) == maxW }
                    if (leaders.size == 1) {
                        awardPrefixByRid[leaders[0]] = "優"
                        if (divisionCode == 1) {
                            val secW = rids.map { winsMap[it] ?: 0 }.filter { it < maxW }.maxOrNull() ?: 0
                            if (secW > 0) {
                                for (rid in rids) {
                                    if ((winsMap[rid] ?: 0) == secW) awardPrefixByRid[rid] = "準"
                                }
                            }
                        }
                    } else if (leaders.size > 1) {
                        val needsConsecutive = leaders.size == 3 || leaders.size == 5 || leaders.size == 6
                        val verifiedPoWinner = if (
                            divPoUndecided == 0 &&
                            divPoFinalWinner != null &&
                            divPoFinalWinner in leaders &&
                            divPoDecided >= leaders.size - 1 &&
                            (!needsConsecutive || divPoFinalWinner == divPoPrevWinner)
                        ) divPoFinalWinner else null
                        val champ = authChamp?.takeIf { it in leaders } ?: verifiedPoWinner
                        if (champ != null) {
                            for (rid in leaders) {
                                awardPrefixByRid[rid] = if (rid == champ) "優" else "同"
                            }
                        }
                    }
                }
            }

            val outMap = HashMap<Int, SynthesizedRowStats>(rids.size)
            for (rid in rids) {
                val w = winsMap[rid] ?: 0
                val l = lossesMap[rid] ?: 0
                val dr = drawsMap[rid] ?: 0
                val dec = decidedMap[rid] ?: 0
                val effDays = if (rid in undecidedOnMax) (maxDecidedDay - 1).coerceAtLeast(0) else maxDecidedDay
                val abs = if (!hasContiguousDays) null else when {
                    divisionCode <= 2 -> (effDays - w - l - dr).coerceAtLeast(0)
                    bashoFinished -> (7 - w - l - dr).coerceAtLeast(0)
                    else -> 0
                }
                val rec = if (hasContiguousDays) formatRecordRaw(w, l, abs ?: 0, isFullBasho = bashoFinished) else null
                outMap[rid] = SynthesizedRowStats(
                    hoshiStr = String(marks[rid] ?: CharArray(0)),
                    decidedCount = dec,
                    wins = if (hasContiguousDays) w else null,
                    losses = if (hasContiguousDays) l else null,
                    absences = abs,
                    recordRaw = rec,
                    awardPrefix = awardPrefixByRid[rid]
                )
            }
            return outMap
        }

        /**
         * Persists self-computed hoshi_str, wins/losses/absences, record_raw, and post-Senshuraku
         * 優/同/準 award_marks onto banzuke rows directly from torikumi (zero SumoDB dependency).
         * Caller must already be inside an active writable SQLite transaction.
         */
        internal fun recomputeBanzukeFromTorikumi(d: SQLiteDatabase, bashoId: String): Boolean {
            var maxDecidedDay = 0
            val divMaxDecidedDay = IntArray(7)
            val divDistinctDays = IntArray(7)
            d.rawQuery(
                """
                SELECT division_code, MAX(day), COUNT(DISTINCT day) FROM torikumi
                WHERE basho_id = ? AND is_playoff = 0
                  AND ((winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1)
                GROUP BY division_code
                """,
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    val div = c.getInt(0)
                    val mx = if (c.isNull(1)) 0 else c.getInt(1).coerceIn(0, 15)
                    val cnt = if (c.isNull(2)) 0 else c.getInt(2)
                    if (mx > maxDecidedDay) maxDecidedDay = mx
                    if (div in 1..6) {
                        divMaxDecidedDay[div] = mx
                        divDistinctDays[div] = cnt
                    }
                }
            }
            if (maxDecidedDay <= 0) return false

            data class BzMeta(
                val rid: Int,
                val div: Int,
                val existingHoshi: String?,
                val existingWins: Int?,
                val existingLosses: Int?,
                val existingAbsences: Int?,
                val existingRecordRaw: String?,
                val existingAward: String?,
                val isRetiredAtBasho: Boolean
            )
            val byRid = HashMap<Int, BzMeta>(700)
            val ridsByDiv = Array(7) { ArrayList<Int>() }
            d.rawQuery(
                "SELECT rikishi_id, division_code, hoshi_str, wins, losses, absences, record_raw, award_marks, is_retired_at_basho FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6",
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    val rid = c.getInt(0)
                    val div = c.getInt(1)
                    if (div !in 1..6) continue
                    val meta = BzMeta(
                        rid = rid,
                        div = div,
                        existingHoshi = if (c.isNull(2)) null else c.getString(2),
                        existingWins = if (c.isNull(3)) null else c.getInt(3),
                        existingLosses = if (c.isNull(4)) null else c.getInt(4),
                        existingAbsences = if (c.isNull(5)) null else c.getInt(5),
                        existingRecordRaw = if (c.isNull(6)) null else c.getString(6),
                        existingAward = if (c.isNull(7)) null else c.getString(7),
                        isRetiredAtBasho = !c.isNull(8) && c.getInt(8) == 1
                    )
                    byRid[rid] = meta
                    ridsByDiv[div].add(rid)
                }
            }
            if (byRid.isEmpty()) return false

            val marks = HashMap<Int, CharArray>(byRid.size)
            val winsMap = HashMap<Int, Int>(byRid.size)
            val lossesMap = HashMap<Int, Int>(byRid.size)
            val drawsMap = HashMap<Int, Int>(byRid.size)
            val decidedMap = HashMap<Int, Int>(byRid.size)
            val undecidedOnDivMax = HashSet<Int>()
            for ((rid, meta) in byRid) {
                val targetDay = if (meta.div <= 2) maxOf(divMaxDecidedDay[meta.div], maxDecidedDay) else maxDecidedDay
                marks[rid] = CharArray(targetDay.coerceAtLeast(0)) { '-' }
            }
            val maxBoutDayForRid = HashMap<Int, Int>(byRid.size)

            var makuuchiDay15Decided = 0
            var makuuchiDay15Undecided = 0
            val divUndecidedReg = IntArray(7)
            val divPoDecided = IntArray(7)
            val divPoUndecided = IntArray(7)
            val divPoPrevWinner = arrayOfNulls<Int>(7)
            val divPoFinalWinner = arrayOfNulls<Int>(7)

            d.rawQuery(
                """
                SELECT division_code, day, is_playoff, east_rikishi_id, west_rikishi_id,
                       winner_rikishi_id, is_fusensho, winner_side
                FROM torikumi
                WHERE basho_id = ? AND (is_playoff = 1 OR day <= ?)
                ORDER BY is_playoff ASC, day ASC, bout_order ASC
                """,
                arrayOf(bashoId, maxDecidedDay.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val bDiv = c.getInt(0)
                    val bDay = c.getInt(1)
                    val isPo = c.getInt(2) == 1
                    val eId = c.getInt(3)
                    val wId = c.getInt(4)
                    val winId = if (c.isNull(5)) null else c.getInt(5)
                    val fusen = c.getInt(6) == 1
                    val wSide = c.getString(7)?.trim().orEmpty()
                    val isDecided = winId != null || wSide == "draw" || fusen

                    if (isPo) {
                        if (bDiv in 1..6) {
                            if (isDecided) {
                                divPoDecided[bDiv]++
                                if (winId != null) {
                                    divPoPrevWinner[bDiv] = divPoFinalWinner[bDiv]
                                    divPoFinalWinner[bDiv] = winId
                                }
                            } else {
                                divPoUndecided[bDiv]++
                            }
                        }
                        continue
                    }

                    if (bDiv == 1 && bDay == 15) {
                        if (isDecided) makuuchiDay15Decided++ else makuuchiDay15Undecided++
                    }
                    if (bDiv in 1..6 && !isDecided) {
                        divUndecidedReg[bDiv]++
                    }
                    if (bDay !in 1..maxDecidedDay) continue

                    fun applySide(rid: Int) {
                        val arr = marks[rid] ?: return
                        if (bDay !in 1..arr.size) return
                        if (winId == rid) {
                            arr[bDay - 1] = if (fusen) '□' else '○'
                            winsMap[rid] = (winsMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                            maxBoutDayForRid[rid] = maxOf(maxBoutDayForRid[rid] ?: 0, bDay)
                        } else if (winId != null) {
                            arr[bDay - 1] = if (fusen) '■' else '●'
                            lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                            maxBoutDayForRid[rid] = maxOf(maxBoutDayForRid[rid] ?: 0, bDay)
                        } else if (fusen) {
                            arr[bDay - 1] = '■'
                            lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                            maxBoutDayForRid[rid] = maxOf(maxBoutDayForRid[rid] ?: 0, bDay)
                        } else if (wSide == "draw") {
                            arr[bDay - 1] = '△'
                            drawsMap[rid] = (drawsMap[rid] ?: 0) + 1
                            decidedMap[rid] = (decidedMap[rid] ?: 0) + 1
                            maxBoutDayForRid[rid] = maxOf(maxBoutDayForRid[rid] ?: 0, bDay)
                        } else {
                            val ownTarget = if (byRid[rid]?.div in 1..2) divMaxDecidedDay[byRid[rid]!!.div] else maxDecidedDay
                            if (bDay == ownTarget) undecidedOnDivMax.add(rid)
                        }
                    }
                    if (eId in byRid) applySide(eId)
                    if (wId in byRid) applySide(wId)
                }
            }

            val makuuchiContiguous = divMaxDecidedDay[1] > 0 && divDistinctDays[1] >= divMaxDecidedDay[1]
            val makuuchiFinished = makuuchiContiguous && divMaxDecidedDay[1] == 15 && makuuchiDay15Decided > 0 && makuuchiDay15Undecided == 0
            val awardPrefixByRid = HashMap<Int, String>()
            if (makuuchiFinished) {
                val authChampByDiv = HashMap<Int, Int>(6)
                d.rawQuery(
                    "SELECT division_code, rikishi_id FROM all_time_yusho WHERE basho_id = ? AND rikishi_id IS NOT NULL",
                    arrayOf(bashoId)
                ).use { c ->
                    while (c.moveToNext()) {
                        val dv = c.getInt(0)
                        if (dv in 1..6 && !authChampByDiv.containsKey(dv)) {
                            authChampByDiv[dv] = c.getInt(1)
                        }
                    }
                }
                for (div in 1..6) {
                    if (divUndecidedReg[div] > 0) continue
                    val divRids = ridsByDiv[div]
                    if (divRids.isEmpty()) continue
                    val maxW = divRids.maxOfOrNull { winsMap[it] ?: 0 } ?: 0
                    if (maxW <= 0) continue
                    val leaders = divRids.filter { (winsMap[it] ?: 0) == maxW }
                    if (leaders.size == 1) {
                        awardPrefixByRid[leaders[0]] = "優"
                        if (div == 1) {
                            val secW = divRids.map { winsMap[it] ?: 0 }.filter { it < maxW }.maxOrNull() ?: 0
                            if (secW > 0) {
                                for (rid in divRids) {
                                    if ((winsMap[rid] ?: 0) == secW) awardPrefixByRid[rid] = "準"
                                }
                            }
                        }
                    } else if (leaders.size > 1) {
                        val fw = divPoFinalWinner[div]
                        val needsConsecutive = leaders.size == 3 || leaders.size == 5 || leaders.size == 6
                        val verifiedPoWinner = if (
                            divPoUndecided[div] == 0 &&
                            fw != null &&
                            fw in leaders &&
                            divPoDecided[div] >= leaders.size - 1 &&
                            (!needsConsecutive || fw == divPoPrevWinner[div])
                        ) fw else null
                        val champ = authChampByDiv[div]?.takeIf { it in leaders } ?: verifiedPoWinner
                        if (champ != null) {
                            for (rid in leaders) {
                                awardPrefixByRid[rid] = if (rid == champ) "優" else "同"
                            }
                        }
                    }
                }
            }

            var anyRecordAdvanced = false
            for ((rid, meta) in byRid) {
                val baseTarget = if (meta.div <= 2) divMaxDecidedDay[meta.div] else maxDecidedDay
                val targetDay = maxOf(baseTarget, maxBoutDayForRid[rid] ?: 0)
                if (targetDay <= 0 || divMaxDecidedDay[meta.div] <= 0) continue
                val hasContiguousDays = if (meta.div <= 2) {
                    divDistinctDays[meta.div] >= baseTarget && (
                        baseTarget >= targetDay ||
                            (targetDay == baseTarget + 1 && makuuchiContiguous && divMaxDecidedDay[1] >= targetDay)
                        )
                } else {
                    (divDistinctDays[meta.div] >= divMaxDecidedDay[meta.div] && divMaxDecidedDay[meta.div] >= targetDay) ||
                        (makuuchiContiguous && divMaxDecidedDay[1] >= (targetDay - 1).coerceAtLeast(1))
                }
                val w = winsMap[rid] ?: 0
                val l = lossesMap[rid] ?: 0
                val dr = drawsMap[rid] ?: 0
                val dec = decidedMap[rid] ?: 0
                val effDays = if (rid in undecidedOnDivMax) (targetDay - 1).coerceAtLeast(0) else targetDay
                val divFinished = makuuchiFinished && divMaxDecidedDay[meta.div] > 0 && divUndecidedReg[meta.div] == 0
                val abs = when {
                    meta.div <= 2 -> (effDays - w - l - dr).coerceAtLeast(0)
                    divFinished -> (7 - w - l - dr).coerceAtLeast(0)
                    else -> 0
                }
                val rawMarks = marks[rid] ?: CharArray(0)
                val hoshiLen = targetDay.coerceAtMost(rawMarks.size)
                if (meta.div <= 2 && hasContiguousDays && effDays > 0) {
                    val lim = effDays.coerceAtMost(hoshiLen)
                    for (idx in 0 until lim) {
                        if (rawMarks[idx] == '-') rawMarks[idx] = '休'
                    }
                }
                val newHoshi = String(rawMarks, 0, hoshiLen)
                val existingDec = countDecidedHoshiMarks(meta.existingHoshi)
                val wlDec = (meta.existingWins ?: 0) + (meta.existingLosses ?: 0)
                val knownDecided = maxOf(existingDec, wlDec)
                val rec = formatRecordRaw(w, l, abs, isFullBasho = divFinished)
                val fullTarget = if (meta.div <= 2) 15 else 7
                val isRet = meta.isRetiredAtBasho || (meta.existingRecordRaw?.contains("引退") == true)
                val isHistHoshi = (meta.existingHoshi?.contains('休') == true) && (meta.existingHoshi.length >= fullTarget)
                val hasRichSuffix = meta.existingRecordRaw?.any { it in "優同準殊敢技引分" } == true
                val isHistZeroRec = meta.existingWins == 0 && meta.existingLosses == 0 &&
                    (meta.existingAbsences ?: 0) == 0 && meta.existingRecordRaw == "0勝0敗"
                val existingAccounted = (meta.existingWins ?: 0) + (meta.existingLosses ?: 0) + (meta.existingAbsences ?: 0)
                val existingLooksComplete = meta.existingWins != null && (
                    meta.existingHoshi.isNullOrBlank() || isHistHoshi || hasRichSuffix || isHistZeroRec || existingAccounted >= fullTarget ||
                        (meta.div <= 2 && (meta.existingHoshi?.length ?: 0) >= targetDay && existingAccounted >= targetDay)
                    )
                val hoshiExtended = !isRet && !existingLooksComplete && hasContiguousDays &&
                    dec >= knownDecided && newHoshi.length > (meta.existingHoshi?.length ?: 0)
                val interimAllKyujoToFinal = !isRet && divFinished && w == 0 && l == 0 && abs > 0 &&
                    rec == "全休" && meta.existingRecordRaw == "${abs}休"
                val kyujoAdvanced = !isRet && hasContiguousDays && dec >= knownDecided && (
                    (!existingLooksComplete && !hasRichSuffix && (
                        (meta.existingAbsences == null && abs > 0) ||
                            (meta.existingAbsences != null && abs > meta.existingAbsences)
                        )) || interimAllKyujoToFinal
                    )
                // Advance hoshi when torikumi has strictly more decided bouts, fills blank hoshi without regressing,
                // or extends an active/kyujo hoshi string as days progress (never overwriting richer SumoDB hoshi).
                val shouldUpdateHoshi = dec > knownDecided ||
                    (meta.existingHoshi.isNullOrBlank() && dec >= knownDecided && (dec > 0 || (meta.existingWins == null && hasContiguousDays))) ||
                    hoshiExtended
                val shouldUpdateRecord = hasContiguousDays && (
                    dec > knownDecided ||
                        (meta.existingWins == null && (dec > 0 || knownDecided == 0)) ||
                        kyujoAdvanced
                    )
                val prefix = awardPrefixByRid[rid]
                val mergedAward = if (prefix != null) mergeAwardPrefix(meta.existingAward, prefix) else null

                if (!shouldUpdateRecord) {
                    if (shouldUpdateHoshi && newHoshi.isNotEmpty() && mergedAward != null && mergedAward != meta.existingAward) {
                        d.execSQL(
                            "UPDATE banzuke SET hoshi_str = ?, award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(newHoshi, mergedAward, bashoId, rid)
                        )
                    } else if (shouldUpdateHoshi && newHoshi.isNotEmpty()) {
                        d.execSQL(
                            "UPDATE banzuke SET hoshi_str = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(newHoshi, bashoId, rid)
                        )
                    } else if (mergedAward != null && mergedAward != meta.existingAward) {
                        d.execSQL(
                            "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(mergedAward, bashoId, rid)
                        )
                    }
                    continue
                }

                if (shouldUpdateHoshi && newHoshi.isNotEmpty() && mergedAward != null) {
                    d.execSQL(
                        """
                        UPDATE banzuke
                        SET wins = ?, losses = ?, absences = ?, hoshi_str = ?,
                            record_raw = COALESCE(?, record_raw),
                            award_marks = ?
                        WHERE basho_id = ? AND rikishi_id = ?
                        """.trimIndent(),
                        arrayOf<Any?>(w, l, abs, newHoshi, rec, mergedAward, bashoId, rid)
                    )
                    anyRecordAdvanced = true
                } else if (shouldUpdateHoshi && newHoshi.isNotEmpty()) {
                    d.execSQL(
                        """
                        UPDATE banzuke
                        SET wins = ?, losses = ?, absences = ?, hoshi_str = ?,
                            record_raw = COALESCE(?, record_raw)
                        WHERE basho_id = ? AND rikishi_id = ?
                        """.trimIndent(),
                        arrayOf<Any?>(w, l, abs, newHoshi, rec, bashoId, rid)
                    )
                    anyRecordAdvanced = true
                } else if (mergedAward != null) {
                    d.execSQL(
                        """
                        UPDATE banzuke
                        SET wins = ?, losses = ?, absences = ?,
                            record_raw = COALESCE(?, record_raw),
                            award_marks = ?
                        WHERE basho_id = ? AND rikishi_id = ?
                        """.trimIndent(),
                        arrayOf<Any?>(w, l, abs, rec, mergedAward, bashoId, rid)
                    )
                    anyRecordAdvanced = true
                } else {
                    d.execSQL(
                        """
                        UPDATE banzuke
                        SET wins = ?, losses = ?, absences = ?,
                            record_raw = COALESCE(?, record_raw)
                        WHERE basho_id = ? AND rikishi_id = ?
                        """.trimIndent(),
                        arrayOf<Any?>(w, l, abs, rec, bashoId, rid)
                    )
                    anyRecordAdvanced = true
                }
            }
            return anyRecordAdvanced
        }

        /**
         * Recomputes career/makuuchi/yusho/sansho/kinboshi aggregate counters on `rikishi` for wrestlers
         * participating in `bashoId` so Search sort modes, Records leaderboards, and RikishiDetailScreen
         * stay in sync after live torikumi updates and cloud incremental patches.
         * Follows JSA/SumoDB official convention: career W/L/A strictly exclude Maezumo (div=7) & Banzukegai (div=8),
         * career_basho_count excludes Banzukegai (div=8) & unstarted Day-0 rows, and pre-1958 totals are never overwritten.
         * Caller must already be inside an active writable SQLite transaction.
         */
        internal fun recomputeRikishiAggregatesForBasho(
            d: SQLiteDatabase,
            bashoId: String,
            skipCareerRikishiIds: Set<Int> = emptySet()
        ) {
            val rids = LinkedHashSet<Int>(700)
            d.rawQuery("SELECT DISTINCT rikishi_id FROM banzuke WHERE basho_id = ?", arrayOf(bashoId)).use { c ->
                while (c.moveToNext()) rids.add(c.getInt(0))
            }
            d.rawQuery("SELECT DISTINCT rikishi_id FROM all_time_yusho WHERE basho_id = ? AND rikishi_id IS NOT NULL", arrayOf(bashoId)).use { c ->
                while (c.moveToNext()) rids.add(c.getInt(0))
            }
            d.rawQuery("SELECT DISTINCT rikishi_id FROM all_time_sansho WHERE basho_id = ? AND rikishi_id IS NOT NULL", arrayOf(bashoId)).use { c ->
                while (c.moveToNext()) rids.add(c.getInt(0))
            }
            if (rids.isEmpty()) return

            val ridList = rids.toList()
            val stmt = d.compileStatement(
                """
                UPDATE rikishi SET
                    career_wins = ?, career_losses = ?, career_absences = ?, career_basho_count = ?,
                    career_record_raw = ?,
                    makuuchi_wins = CASE WHEN ? > 0 THEN ? ELSE makuuchi_wins END,
                    makuuchi_losses = CASE WHEN ? > 0 THEN ? ELSE makuuchi_losses END,
                    makuuchi_absences = CASE WHEN ? > 0 THEN ? ELSE makuuchi_absences END,
                    makuuchi_basho_count = CASE WHEN ? > 0 THEN ? ELSE makuuchi_basho_count END,
                    makuuchi_record_raw = CASE WHEN ? > 0 THEN ? ELSE makuuchi_record_raw END,
                    jun_yusho_makuuchi = ?,
                    career_win_rate = CASE WHEN (? + ?) > 0 THEN ROUND(100.0 * ? / (? + ?), 2) ELSE NULL END,
                    makuuchi_win_rate = CASE WHEN ? > 0 THEN (CASE WHEN (? + ?) > 0 THEN ROUND(100.0 * ? / (? + ?), 2) ELSE NULL END) ELSE makuuchi_win_rate END
                WHERE id = ? AND (debut_basho >= '195801' OR (debut_basho IS NULL AND (SELECT MIN(basho_id) FROM banzuke WHERE rikishi_id = rikishi.id) >= '195801'))
                """.trimIndent()
            )
            try {
                for (start in ridList.indices step 400) {
                    val sub = ridList.subList(start, (start + 400).coerceAtMost(ridList.size))
                    val ph = sub.joinToString(",") { "?" }
                    val args = sub.map { it.toString() }.toTypedArray()
                    val careerSub = if (skipCareerRikishiIds.isEmpty()) sub else sub.filter { it !in skipCareerRikishiIds }
                    if (careerSub.isNotEmpty()) {
                        val cPh = careerSub.joinToString(",") { "?" }
                        val cArgs = careerSub.map { it.toString() }.toTypedArray()
                        d.rawQuery(
                            """
                            SELECT rikishi_id,
                                   SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(wins, 0) ELSE 0 END),
                                   SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(losses, 0) ELSE 0 END),
                                   SUM(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(absences, 0) ELSE 0 END),
                                   SUM(CASE WHEN division_code != 8 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) AND (wins IS NOT NULL OR losses IS NOT NULL OR absences IS NOT NULL OR division_code = 7) THEN 1 ELSE 0 END),
                                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(wins, 0) ELSE 0 END),
                                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(losses, 0) ELSE 0 END),
                                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) THEN COALESCE(absences, 0) ELSE 0 END),
                                   SUM(CASE WHEN division_code = 1 AND rank_name != '番付外' AND (rank_value IS NULL OR rank_value < 1200) AND (wins IS NOT NULL OR losses IS NOT NULL OR absences IS NOT NULL) THEN 1 ELSE 0 END),
                                   SUM(CASE WHEN division_code = 1 AND (award_marks LIKE '%準%' OR award_marks LIKE '%同%') THEN 1 ELSE 0 END),
                                   MAX(CASE WHEN division_code BETWEEN 1 AND 6 AND rank_name != '番付外' AND rank_name NOT LIKE '%前相%' AND (rank_value IS NULL OR rank_value < 1200) AND (wins IS NOT NULL OR losses IS NOT NULL) THEN 1 ELSE 0 END)
                            FROM banzuke
                            WHERE rikishi_id IN ($cPh)
                            GROUP BY rikishi_id
                            """.trimIndent(),
                            cArgs
                        ).use { c ->
                            while (c.moveToNext()) {
                                val hasWl = c.getInt(10) == 1
                                if (!hasWl) continue
                                val rid = c.getInt(0)
                                val cw = c.getInt(1)
                                val cl = c.getInt(2)
                                val ca = c.getInt(3)
                                val cb = c.getInt(4)
                                val mw = c.getInt(5)
                                val ml = c.getInt(6)
                                val ma = c.getInt(7)
                                val mb = c.getInt(8)
                                val junY = c.getInt(9)
                                val cRaw = buildString {
                                    append("${cw}勝${cl}敗")
                                    if (ca > 0) append("${ca}休")
                                    append("(${cb}場所)")
                                }
                                val mRaw = buildString {
                                    append("${mw}勝${ml}敗")
                                    if (ma > 0) append("${ma}休")
                                    append("(${mb}場所)")
                                }
                                stmt.clearBindings()
                                stmt.bindLong(1, cw.toLong())
                                stmt.bindLong(2, cl.toLong())
                                stmt.bindLong(3, ca.toLong())
                                stmt.bindLong(4, cb.toLong())
                                stmt.bindString(5, cRaw)
                                stmt.bindLong(6, mb.toLong())
                                stmt.bindLong(7, mw.toLong())
                                stmt.bindLong(8, mb.toLong())
                                stmt.bindLong(9, ml.toLong())
                                stmt.bindLong(10, mb.toLong())
                                stmt.bindLong(11, ma.toLong())
                                stmt.bindLong(12, mb.toLong())
                                stmt.bindLong(13, mb.toLong())
                                stmt.bindLong(14, mb.toLong())
                                stmt.bindString(15, mRaw)
                                stmt.bindLong(16, junY.toLong())
                                stmt.bindLong(17, cw.toLong())
                                stmt.bindLong(18, cl.toLong())
                                stmt.bindLong(19, cw.toLong())
                                stmt.bindLong(20, cw.toLong())
                                stmt.bindLong(21, cl.toLong())
                                stmt.bindLong(22, mb.toLong())
                                stmt.bindLong(23, mw.toLong())
                                stmt.bindLong(24, ml.toLong())
                                stmt.bindLong(25, mw.toLong())
                                stmt.bindLong(26, mw.toLong())
                                stmt.bindLong(27, ml.toLong())
                                stmt.bindLong(28, rid.toLong())
                                stmt.executeUpdateDelete()
                            }
                        }
                        recomputeConsecutiveStreaksForRikishiIds(d, careerSub)
                    }

                    // Sync yusho_* and sansho counts from all_time_yusho / all_time_sansho
                    d.execSQL(
                        """
                        UPDATE rikishi SET
                            yusho_makuuchi = MAX(COALESCE(yusho_makuuchi, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 1)),
                            yusho_juryo = MAX(COALESCE(yusho_juryo, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 2)),
                            yusho_makushita = MAX(COALESCE(yusho_makushita, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 3)),
                            yusho_sandanme = MAX(COALESCE(yusho_sandanme, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 4)),
                            yusho_jonidan = MAX(COALESCE(yusho_jonidan, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 5)),
                            yusho_jonokuchi = MAX(COALESCE(yusho_jonokuchi, 0), (SELECT COUNT(*) FROM all_time_yusho y WHERE y.rikishi_id = rikishi.id AND y.division_code = 6)),
                            shukun_count = MAX(COALESCE(shukun_count, 0), (SELECT COUNT(*) FROM all_time_sansho s WHERE s.rikishi_id = rikishi.id AND s.award_name LIKE '%殊勲%')),
                            kanto_count = MAX(COALESCE(kanto_count, 0), (SELECT COUNT(*) FROM all_time_sansho s WHERE s.rikishi_id = rikishi.id AND s.award_name LIKE '%敢闘%')),
                            gino_count = MAX(COALESCE(gino_count, 0), (SELECT COUNT(*) FROM all_time_sansho s WHERE s.rikishi_id = rikishi.id AND s.award_name LIKE '%技能%'))
                        WHERE id IN ($ph)
                        """.trimIndent(),
                        args
                    )
                }

                // Recompute kinboshi_count for Makuuchi Maegashira wrestlers who defeated a Yokozuna in this basho
                d.rawQuery(
                    """
                    SELECT DISTINCT t.winner_rikishi_id
                    FROM torikumi t
                    WHERE t.basho_id = ? AND t.division_code = 1 AND t.is_playoff = 0 AND t.is_fusensho = 0
                      AND COALESCE(t.kimarite_name, '') != '反則'
                      AND t.winner_rikishi_id IS NOT NULL
                      AND ((t.winner_rikishi_id = t.east_rikishi_id AND t.west_rank LIKE '%横%' AND t.east_rank NOT LIKE '%横%' AND t.east_rank NOT LIKE '%大関%' AND t.east_rank NOT LIKE '%関脇%' AND t.east_rank NOT LIKE '%小結%')
                        OR (t.winner_rikishi_id = t.west_rikishi_id AND t.east_rank LIKE '%横%' AND t.west_rank NOT LIKE '%横%' AND t.west_rank NOT LIKE '%大関%' AND t.west_rank NOT LIKE '%関脇%' AND t.west_rank NOT LIKE '%小結%'))
                    """.trimIndent(),
                    arrayOf(bashoId)
                ).use { c ->
                    while (c.moveToNext()) {
                        val kRid = c.getInt(0)
                        d.execSQL(
                            """
                            UPDATE rikishi SET kinboshi_count = MAX(COALESCE(kinboshi_count, 0), (
                                SELECT COUNT(*) FROM torikumi t
                                WHERE t.division_code = 1 AND t.is_playoff = 0 AND t.is_fusensho = 0
                                  AND COALESCE(t.kimarite_name, '') != '反則'
                                  AND t.winner_rikishi_id = ?
                                  AND ((t.east_rikishi_id = ? AND t.west_rank LIKE '%横%' AND t.east_rank NOT LIKE '%横%' AND t.east_rank NOT LIKE '%大関%' AND t.east_rank NOT LIKE '%関脇%' AND t.east_rank NOT LIKE '%小結%')
                                    OR (t.west_rikishi_id = ? AND t.east_rank LIKE '%横%' AND t.west_rank NOT LIKE '%横%' AND t.west_rank NOT LIKE '%大関%' AND t.west_rank NOT LIKE '%関脇%' AND t.west_rank NOT LIKE '%小結%'))
                            )) WHERE id = ?
                            """.trimIndent(),
                            arrayOf<Any>(kRid, kRid, kRid, kRid)
                        )
                    }
                }
            } finally {
                stmt.close()
            }
        }

        internal fun isTsukedashiRank(rankName: String): Boolean = rankName.contains("付出")

        private val SHIKONA_PARENS_REGEX = Regex("\\([^)]*\\)|（[^）]*）")
        private val SHIKONA_SPACE_SPLIT_REGEX = Regex("[\\s　]+")
        private val LEADING_RANK_PREFIX_REGEX = Regex("^[東西張出]+")
        private val LEADING_YOKO_GEN_REGEX = Regex("^第\\d+代")
        private val LEADING_DIGITS_REGEX = Regex("^(\\d+)")

        internal fun normalizeShikonaGlyphs(raw: String): String {
            if (raw.isEmpty()) return ""
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val cp = raw.codePointAt(i)
                when {
                    Character.isWhitespace(cp) || cp == 0x3000 || cp == 0xFEFF -> {}
                    else -> sb.appendCodePoint(KANJI_NORM_CODEPOINTS[cp] ?: cp)
                }
                i += Character.charCount(cp)
            }
            return sb.toString()
        }

        internal fun extractBaseShikona(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val cleaned = SHIKONA_PARENS_REGEX.replace(raw, "").replace("\uFEFF", "").trim()
            if (cleaned.isEmpty()) return ""
            return cleaned.split(SHIKONA_SPACE_SPLIT_REGEX).firstOrNull()?.trim().orEmpty()
        }

        /**
         * Appends [newToken] to an arrow-delimited shikona history string only when its base shikona
         * differs from the LAST stage (preserving name reversions like 井上 → 肥後ノ海 → 井上 while staying idempotent).
         */
        internal fun appendShikonaToHistoryString(existing: String?, oldBase: String?, newToken: String): String? {
            val cleanNew = newToken.replace("\uFEFF", "").trim()
            val newBase = extractBaseShikona(cleanNew)
            if (newBase.isEmpty()) return existing
            val cleanOld = oldBase?.let(::extractBaseShikona)?.takeIf { it.isNotEmpty() }
            val cur = existing?.replace("\uFEFF", "")?.trim().orEmpty()
            if (cur.isEmpty()) {
                return if (cleanOld != null && normalizeShikonaGlyphs(cleanOld) != normalizeShikonaGlyphs(newBase)) {
                    "$cleanOld → $cleanNew"
                } else {
                    cleanNew
                }
            }
            val lastToken = cur.split("→").lastOrNull()?.trim().orEmpty()
            val lastBase = extractBaseShikona(lastToken)
            if (normalizeShikonaGlyphs(lastBase) == normalizeShikonaGlyphs(newBase)) {
                return cur
            }
            return "$cur → $cleanNew"
        }

        private fun parseKanjiRankNumber(raw: String): Int {
            val s = raw.trim()
            if (s.isEmpty() || s == "筆頭") return 1
            LEADING_DIGITS_REGEX.find(s)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { if (it > 0) return it }
            val digits = mapOf('一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
            var total = 0
            var rest = s
            if (rest.contains('百')) {
                val parts = rest.split('百', limit = 2)
                total += (if (parts[0].isEmpty()) 1 else (digits[parts[0].first()] ?: 1)) * 100
                rest = parts.getOrElse(1) { "" }
            }
            if (rest.contains('十')) {
                val parts = rest.split('十', limit = 2)
                total += (if (parts[0].isEmpty()) 1 else (digits[parts[0].first()] ?: 1)) * 10
                rest = parts.getOrElse(1) { "" }
            }
            if (rest.isNotEmpty()) {
                total += digits[rest.first()] ?: 0
            }
            return if (total > 0) total else 99
        }

        internal fun formatSumodbHighestRank(divCode: Int, rankName: String, rankValue: Int?): String {
            val clean = LEADING_RANK_PREFIX_REGEX.replace(rankName.trim(), "").trim()
            val rv = rankValue ?: 9999
            val tier = banzukeRankTier(divCode, rv, clean)
            return when (tier) {
                1 -> "横綱"
                2 -> "大関"
                3 -> "関脇"
                4 -> "小結"
                5, 6, 7, 8, 9, 10 -> {
                    val norm = banzukeNormCareerRankValue(divCode, rv, clean)
                    val num = (norm - tier * 1000).coerceAtLeast(1)
                    val prefix = when (tier) {
                        5 -> "前頭"
                        6 -> "十両"
                        7 -> "幕下"
                        8 -> "三段目"
                        9 -> "序二段"
                        else -> "序ノ口"
                    }
                    "$prefix $num"
                }
                else -> clean.ifBlank { rankName.trim() }
            }
        }

        internal fun parseRankStringTierAndNorm(raw: String?): Pair<Int, Int> {
            if (raw.isNullOrBlank()) return 99 to 99999
            var s = LEADING_RANK_PREFIX_REGEX.replace(raw.trim(), "").trim()
            s = LEADING_YOKO_GEN_REGEX.replace(s, "").trim()
            return when {
                s.contains("横綱") -> 1 to 1000
                s.contains("大関") -> 2 to 2000
                s.contains("関脇") -> 3 to 3000
                s.contains("小結") -> 4 to 4000
                s.contains("番付外") || s.contains("前相") -> 12 to 99999
                s.contains("付出") -> 11 to 99999
                else -> {
                    val prefixes = arrayOf(
                        "前頭" to 5, "前" to 5,
                        "十両" to 6, "十" to 6,
                        "幕下" to 7, "下" to 7,
                        "三段目" to 8, "三" to 8,
                        "序二段" to 9, "二" to 9,
                        "序ノ口" to 10, "序の口" to 10, "口" to 10
                    )
                    for ((pref, tier) in prefixes) {
                        if (s.startsWith(pref)) {
                            val rest = s.removePrefix(pref).replace("枚目", "").trim()
                            val num = parseKanjiRankNumber(rest)
                            return tier to (tier * 1000 + num)
                        }
                    }
                    99 to 99999
                }
            }
        }

        private fun formatBashoJpForPromo(d: SQLiteDatabase, bashoId: String): String {
            val fromTable = d.rawQuery("SELECT name_jp FROM basho WHERE basho_id = ? LIMIT 1", arrayOf(bashoId)).use { c ->
                if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
            }
            if (fromTable.isNotEmpty()) return fromTable
            val yr = bashoId.take(4).toIntOrNull() ?: return bashoId
            val mo = bashoId.drop(4).take(2).toIntOrNull() ?: return bashoId
            val era = when {
                yr >= 2019 -> "令和${if (yr == 2019) "元" else (yr - 2018)}年"
                yr >= 1989 -> "平成${if (yr == 1989) "元" else (yr - 1988)}年"
                else -> "${yr}年"
            }
            return "${era}${mo}月場所"
        }

        /**
         * Reconciles derived rikishi & heya fields for [bashoId] inside an active writable transaction:
         *  1) Ensures basho_kaimei & latest-basho renames are reflected in rikishi.shikona_history,
         *     rikishi.shikona_history_sumodb, rikishi_shikona_history, and rikishi.shikona (including name reversions).
         *  2) Upgrades stale rikishi.highest_rank & highest_rank_sumodb whenever a wrestler reaches a strictly higher
         *     career rank in [bashoId], and backfills missing division-debut promo milestones (新十両/新入幕/新三役/大関/横綱).
         *  3) Syncs heya_rikishi_roster (shikona, rank_name, division, division_code, side_code, heya_id) when [bashoId]
         *     is the latest full banzuke (>= 400 ranked entries).
         */
        internal fun reconcileBashoDerivedFields(
            d: SQLiteDatabase,
            bashoId: String,
            skipRoster: Boolean = false
        ) {
            if (bashoId.isBlank()) return
            val maxBashoId = d.rawQuery("SELECT MAX(basho_id) FROM banzuke", null).use { c ->
                if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
            }
            val isLatestBasho = maxBashoId.isEmpty() || bashoId >= maxBashoId
            val promoBashoLabel = formatBashoJpForPromo(d, bashoId)

            // 1) Kaimei -> rikishi.shikona_history, shikona_history_sumodb, rikishi_shikona_history, rikishi.shikona
            data class KmRow(val rid: Int, val oldSh: String?, val newSh: String, val kana: String?)
            val kmRows = ArrayList<KmRow>(16)
            d.rawQuery(
                """
                SELECT rikishi_id, old_shikona, new_shikona, kana
                FROM basho_kaimei
                WHERE basho_id = ? AND rikishi_id IS NOT NULL AND new_shikona IS NOT NULL AND new_shikona != ''
                ORDER BY sort_order ASC
                """.trimIndent(),
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    kmRows.add(
                        KmRow(
                            rid = c.getInt(0),
                            oldSh = if (c.isNull(1)) null else c.getString(1),
                            newSh = c.getString(2) ?: "",
                            kana = if (c.isNull(3)) null else c.getString(3)
                        )
                    )
                }
            }
            for (km in kmRows) {
                val newBase = extractBaseShikona(km.newSh)
                if (newBase.isEmpty()) continue
                val oldBase = km.oldSh?.let(::extractBaseShikona)?.takeIf { it.isNotEmpty() }
                // Upsert structured rikishi_shikona_history
                d.execSQL(
                    """
                    INSERT OR IGNORE INTO rikishi_shikona_history (rikishi_id, basho_id, shikona_jp, shikona_kana, old_shikona_jp)
                    VALUES (?, ?, ?, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any?>(km.rid, bashoId, newBase, km.kana, oldBase)
                )
                d.execSQL(
                    """
                    UPDATE rikishi_shikona_history SET
                        shikona_jp = ?,
                        shikona_kana = COALESCE(?, shikona_kana),
                        old_shikona_jp = COALESCE(?, old_shikona_jp)
                    WHERE rikishi_id = ? AND basho_id = ?
                    """.trimIndent(),
                    arrayOf<Any?>(newBase, km.kana, oldBase, km.rid, bashoId)
                )

                // Guard against re-appending superseded kaimei rows when an older basho is re-patched
                // after a newer rename already occurred (handles A -> B -> A reversions & NULL initial history).
                val rikMaxBid = d.rawQuery(
                    "SELECT MAX(basho_id) FROM banzuke WHERE rikishi_id = ?",
                    arrayOf(km.rid.toString())
                ).use { c -> if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else "" }
                var laterOldBase: String? = null
                var laterNewBase: String? = null
                d.rawQuery(
                    "SELECT old_shikona, new_shikona FROM basho_kaimei WHERE rikishi_id = ? AND basho_id > ? ORDER BY basho_id DESC, sort_order DESC LIMIT 1",
                    arrayOf(km.rid.toString(), bashoId)
                ).use { c ->
                    if (c.moveToFirst()) {
                        laterOldBase = extractBaseShikona(c.getString(0)).ifBlank { null }
                        laterNewBase = extractBaseShikona(c.getString(1)).ifBlank { null }
                    }
                }
                val canConsiderTail = if (laterNewBase == null) {
                    bashoId > "202611" || rikMaxBid.isEmpty() || bashoId >= rikMaxBid
                } else {
                    bashoId > "202611"
                }
                if (canConsiderTail) {
                    var curShikona = ""
                    var curHist: String? = null
                    var curHistSdb: String? = null
                    val found = d.rawQuery(
                        "SELECT shikona, shikona_history, shikona_history_sumodb FROM rikishi WHERE id = ?",
                        arrayOf(km.rid.toString())
                    ).use { c ->
                        if (c.moveToFirst()) {
                            curShikona = c.getString(0) ?: ""
                            curHist = if (c.isNull(1)) null else c.getString(1)
                            curHistSdb = if (c.isNull(2)) null else c.getString(2)
                            true
                        } else false
                    }
                    if (found) {
                        val histTokens = curHist?.split("→")?.map(::extractBaseShikona)?.filter { it.isNotEmpty() }.orEmpty()
                        val lastHistBase = histTokens.lastOrNull().orEmpty()
                        val prevHistBase = if (histTokens.size >= 2) histTokens[histTokens.size - 2] else ""
                        val allowAppend = if (laterNewBase == null) {
                            true
                        } else {
                            // Skip only if the later kaimei's (laterOld -> laterNew) transition is ALREADY at the tail;
                            // allow when curHist is empty (rookie's first rename) OR tail matches this kaimei's oldBase.
                            val laterAlreadyApplied =
                                normalizeShikonaGlyphs(lastHistBase) == normalizeShikonaGlyphs(laterNewBase!!) &&
                                    (laterOldBase == null || normalizeShikonaGlyphs(prevHistBase) == normalizeShikonaGlyphs(laterOldBase!!))
                            !laterAlreadyApplied && (
                                histTokens.isEmpty() ||
                                    (oldBase != null && normalizeShikonaGlyphs(lastHistBase) == normalizeShikonaGlyphs(oldBase))
                                )
                        }
                        if (!allowAppend) continue
                        val curParts = curShikona.trim().split(SHIKONA_SPACE_SPLIT_REGEX, limit = 2)
                        val fullNew = if (normalizeShikonaGlyphs(curParts.firstOrNull().orEmpty()) == normalizeShikonaGlyphs(newBase)) {
                            curShikona.trim()
                        } else if (curParts.size == 2 && curParts[1].isNotBlank()) {
                            "$newBase ${curParts[1]}"
                        } else {
                            newBase
                        }
                        val nextHist = appendShikonaToHistoryString(curHist, oldBase, newBase)
                        val nextHistSdb = if (!curHistSdb.isNullOrBlank()) {
                            appendShikonaToHistoryString(curHistSdb, oldBase, fullNew)
                        } else {
                            null
                        }
                        val needShikonaUpdate = isLatestBasho && normalizeShikonaGlyphs(curParts.firstOrNull().orEmpty()) != normalizeShikonaGlyphs(newBase)
                        if (nextHist != curHist || nextHistSdb != curHistSdb || needShikonaUpdate) {
                            if (needShikonaUpdate) {
                                val searchNorm = normalizeShikonaGlyphs(fullNew)
                                d.execSQL(
                                    """
                                    UPDATE rikishi SET
                                        shikona = ?,
                                        shikona_search = ?,
                                        shikona_kana = COALESCE(?, shikona_kana),
                                        shikona_history = COALESCE(?, shikona_history),
                                        shikona_history_sumodb = COALESCE(?, shikona_history_sumodb)
                                    WHERE id = ?
                                    """.trimIndent(),
                                    arrayOf<Any?>(fullNew, searchNorm, km.kana, nextHist, nextHistSdb, km.rid)
                                )
                            } else {
                                d.execSQL(
                                    """
                                    UPDATE rikishi SET
                                        shikona_history = COALESCE(?, shikona_history),
                                        shikona_history_sumodb = COALESCE(?, shikona_history_sumodb)
                                    WHERE id = ?
                                    """.trimIndent(),
                                    arrayOf<Any?>(nextHist, nextHistSdb, km.rid)
                                )
                            }
                        }
                    }
                }
            }

            // 2) Reconcile highest_rank / highest_rank_sumodb & division-debut promo milestones
            data class BzCheckRow(
                val rid: Int,
                val divCode: Int,
                val rv: Int?,
                val rankName: String,
                val fullRankName: String,
                val side: String,
                val shikona: String,
                val shikonaKana: String?,
                val isDivDeb: Int,
                val curHr: String?,
                val curHrSdb: String?,
                val nskId: Int?,
                val heyaId: Int?,
                val shinJuryo: String?,
                val shinNyumaku: String?,
                val shinSanyaku: String?,
                val ozekiPromo: String?,
                val yokoPromo: String?,
                val curHist: String?,
                val curHistSdb: String?,
                val rikShikona: String
            )
            val bzRows = ArrayList<BzCheckRow>(650)
            d.rawQuery(
                """
                SELECT b.rikishi_id, b.division_code, b.rank_value, COALESCE(b.rank_name, ''),
                       COALESCE(b.full_rank_name, ''), COALESCE(b.side, 'east'),
                       COALESCE(b.shikona, ''), b.shikona_kana, COALESCE(b.is_division_debut, 0),
                       r.highest_rank, r.highest_rank_sumodb, r.nsk_id, r.heya_id,
                       r.shin_juryo_raw, r.shin_nyumaku_raw, r.shin_sanyaku_raw,
                       r.ozeki_promo_raw, r.yokozuna_promo_raw,
                       r.shikona_history, r.shikona_history_sumodb, COALESCE(r.shikona, '')
                FROM banzuke b
                JOIN rikishi r ON r.id = b.rikishi_id
                WHERE b.basho_id = ? AND b.division_code BETWEEN 1 AND 6
                """.trimIndent(),
                arrayOf(bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    bzRows.add(
                        BzCheckRow(
                            rid = c.getInt(0),
                            divCode = c.getInt(1),
                            rv = if (c.isNull(2)) null else c.getInt(2),
                            rankName = c.getString(3) ?: "",
                            fullRankName = c.getString(4) ?: "",
                            side = c.getString(5) ?: "east",
                            shikona = c.getString(6) ?: "",
                            shikonaKana = if (c.isNull(7)) null else c.getString(7),
                            isDivDeb = c.getInt(8),
                            curHr = if (c.isNull(9)) null else c.getString(9),
                            curHrSdb = if (c.isNull(10)) null else c.getString(10),
                            nskId = if (c.isNull(11)) null else c.getInt(11),
                            heyaId = if (c.isNull(12)) null else c.getInt(12),
                            shinJuryo = if (c.isNull(13)) null else c.getString(13),
                            shinNyumaku = if (c.isNull(14)) null else c.getString(14),
                            shinSanyaku = if (c.isNull(15)) null else c.getString(15),
                            ozekiPromo = if (c.isNull(16)) null else c.getString(16),
                            yokoPromo = if (c.isNull(17)) null else c.getString(17),
                            curHist = if (c.isNull(18)) null else c.getString(18),
                            curHistSdb = if (c.isNull(19)) null else c.getString(19),
                            rikShikona = c.getString(20) ?: ""
                        )
                    )
                }
            }

            val kmRidSet = kmRows.mapTo(HashSet(kmRows.size)) { it.rid }
            for (row in bzRows) {
                // Catch any latest-basho rename that appeared in banzuke even if kaimei page was empty/lagging
                if (isLatestBasho && bashoId > "202611" && row.rid !in kmRidSet && row.shikona.isNotBlank()) {
                    val bzBase = extractBaseShikona(row.shikona)
                    val rikBase = extractBaseShikona(row.rikShikona)
                    val lastTok = row.curHist?.split("→")?.lastOrNull()?.trim().orEmpty()
                    val lastBase = extractBaseShikona(lastTok)
                    val oldRef = lastBase.ifEmpty { rikBase }.takeIf { it.isNotEmpty() }
                    val histNeedsAppend = bzBase.isNotEmpty() && oldRef != null &&
                        normalizeShikonaGlyphs(oldRef) != normalizeShikonaGlyphs(bzBase)
                    val shikonaNeedsUpdate = bzBase.isNotEmpty() && rikBase.isNotEmpty() &&
                        normalizeShikonaGlyphs(rikBase) != normalizeShikonaGlyphs(bzBase)
                    if (histNeedsAppend || shikonaNeedsUpdate) {
                        val nextHist = appendShikonaToHistoryString(row.curHist, oldRef, bzBase)
                        val rikParts = row.rikShikona.trim().split(SHIKONA_SPACE_SPLIT_REGEX, limit = 2)
                        val bzTrim = row.shikona.trim()
                        val fullNew = if (!bzTrim.contains(' ') && !bzTrim.contains('\u3000') && rikParts.size == 2 && rikParts[1].isNotBlank()) {
                            "$bzBase ${rikParts[1]}"
                        } else {
                            bzTrim
                        }
                        val nextHistSdb = if (!row.curHistSdb.isNullOrBlank()) {
                            appendShikonaToHistoryString(row.curHistSdb, oldRef, fullNew)
                        } else null
                        if (shikonaNeedsUpdate) {
                            d.execSQL(
                                """
                                UPDATE rikishi SET
                                    shikona = ?,
                                    shikona_search = ?,
                                    shikona_kana = COALESCE(?, shikona_kana),
                                    shikona_history = COALESCE(?, shikona_history),
                                    shikona_history_sumodb = COALESCE(?, shikona_history_sumodb)
                                WHERE id = ?
                                """.trimIndent(),
                                arrayOf<Any?>(fullNew, normalizeShikonaGlyphs(fullNew), row.shikonaKana, nextHist, nextHistSdb, row.rid)
                            )
                        } else {
                            d.execSQL(
                                "UPDATE rikishi SET shikona_history = COALESCE(?, shikona_history), shikona_history_sumodb = COALESCE(?, shikona_history_sumodb) WHERE id = ?",
                                arrayOf<Any?>(nextHist, nextHistSdb, row.rid)
                            )
                        }
                        d.execSQL(
                            """
                            INSERT OR IGNORE INTO rikishi_shikona_history (rikishi_id, basho_id, shikona_jp, shikona_kana, old_shikona_jp)
                            VALUES (?, ?, ?, ?, ?)
                            """.trimIndent(),
                            arrayOf<Any?>(row.rid, bashoId, bzBase, row.shikonaKana, oldRef)
                        )
                    }
                }

                if (row.rankName.isBlank() || isTsukedashiRank(row.rankName)) continue
                val cleanRank = LEADING_RANK_PREFIX_REGEX.replace(row.rankName.trim(), "").trim()
                val rvInt = row.rv ?: 9999
                val curTier = banzukeRankTier(row.divCode, rvInt, cleanRank)
                val curNorm = banzukeNormCareerRankValue(row.divCode, rvInt, cleanRank)
                if (curTier > 10 || curNorm >= 99999) continue

                val (offTier, offNorm) = parseRankStringTierAndNorm(row.curHr)
                val (sdbTier, sdbNorm) = parseRankStringTierAndNorm(row.curHrSdb)
                val upgradeOff = curTier < offTier || (curTier == offTier && curNorm < offNorm)
                val upgradeSdb = !row.curHrSdb.isNullOrBlank() && (curTier < sdbTier || (curTier == sdbTier && curNorm < sdbNorm))
                if (upgradeOff || upgradeSdb) {
                    val newOff = if (upgradeOff) cleanRank else row.curHr
                    val newSdb = if (upgradeSdb) formatSumodbHighestRank(row.divCode, cleanRank, row.rv) else row.curHrSdb
                    d.execSQL(
                        "UPDATE rikishi SET highest_rank = ?, highest_rank_sumodb = ? WHERE id = ?",
                        arrayOf<Any?>(newOff, newSdb, row.rid)
                    )
                }

                // Backfill division-debut promotion milestones when missing
                if (row.isDivDeb == 1 && curTier <= 6) {
                    val col = when (curTier) {
                        6 -> if (row.shinJuryo.isNullOrBlank()) "shin_juryo_raw" else null
                        5 -> if (row.shinNyumaku.isNullOrBlank()) "shin_nyumaku_raw" else null
                        3, 4 -> if (row.shinSanyaku.isNullOrBlank()) "shin_sanyaku_raw" else null
                        2 -> if (row.ozekiPromo.isNullOrBlank()) "ozeki_promo_raw" else null
                        1 -> if (row.yokoPromo.isNullOrBlank()) "yokozuna_promo_raw" else null
                        else -> null
                    }
                    if (col != null) {
                        d.execSQL(
                            "UPDATE rikishi SET $col = ? WHERE id = ? AND ($col IS NULL OR $col = '')",
                            arrayOf<Any>(promoBashoLabel, row.rid)
                        )
                    }
                }
            }

            // 3) Keep heya_rikishi_roster synchronized with the latest full banzuke (>= 400 ranked entries)
            if (!skipRoster && isLatestBasho && bzRows.size >= 400) {
                val nowIso = java.time.Instant.now().toString()
                val divNames = arrayOf("", "幕内", "十両", "幕下", "三段目", "序二段", "序ノ口")
                for (row in bzRows) {
                    val nsk = row.nskId ?: continue
                    val hid = row.heyaId ?: continue
                    val divName = divNames.getOrElse(row.divCode) { "幕内" }
                    val sideCode = if (row.side == "west") 2 else 1
                    val normRv = banzukeNormCareerRankValue(row.divCode, row.rv ?: 9999, row.rankName)
                    val sortOrd = normRv * 2 + (sideCode - 1)
                    val rankDisp = row.fullRankName.ifBlank {
                        "${if (sideCode == 2) "西" else "東"}${row.rankName}"
                    }
                    val baseSh = extractBaseShikona(row.shikona).ifBlank { row.shikona.trim() }
                    val existHeya = d.rawQuery(
                        "SELECT heya_id FROM heya_rikishi_roster WHERE nsk_id = ? LIMIT 1",
                        arrayOf(nsk.toString())
                    ).use { c -> if (c.moveToFirst()) c.getInt(0) else null }
                    if (existHeya != null && existHeya != hid) {
                        d.execSQL("DELETE FROM heya_rikishi_roster WHERE nsk_id = ?", arrayOf<Any>(nsk))
                    }
                    if (existHeya == hid) {
                        d.execSQL(
                            """
                            UPDATE heya_rikishi_roster SET
                                division = ?,
                                division_code = ?,
                                side_code = ?,
                                rank_name = ?,
                                shikona = ?,
                                shikona_kana = COALESCE(?, shikona_kana),
                                sort_order = ?,
                                updated_at = ?
                            WHERE heya_id = ? AND nsk_id = ?
                            """.trimIndent(),
                            arrayOf<Any?>(divName, row.divCode, sideCode, rankDisp, baseSh, row.shikonaKana, sortOrd, nowIso, hid, nsk)
                        )
                    } else {
                        d.execSQL(
                            """
                            INSERT OR REPLACE INTO heya_rikishi_roster (
                                heya_id, nsk_id, division, division_code, side_code,
                                rank_name, shikona, shikona_kana, profile_url, hoshitori_url, sort_order, updated_at
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)
                            """.trimIndent(),
                            arrayOf<Any?>(
                                hid, nsk, divName, row.divCode, sideCode,
                                rankDisp, baseSh, row.shikonaKana, "/ResultRikishiData/profile/$nsk/", sortOrd, nowIso
                            )
                        )
                    }
                }
                // Drop retired wrestlers from active heya roster
                d.execSQL(
                    "DELETE FROM heya_rikishi_roster WHERE nsk_id IN (SELECT nsk_id FROM rikishi WHERE nsk_id IS NOT NULL AND is_retired = 1)"
                )
            }
        }

        internal data class HaridashiCutoffs(
            val yokoMin: Int?,
            val yokoMax: Int?,
            val ozMin: Int?,
            val ozMax: Int?,
            val swMin: Int?,
            val swMax: Int?,
            val kmMin: Int?,
            val kmMax: Int?
        )

        /**
         * Monotonic slot key within a sanyaku/yokozuna tier (smaller = higher rank).
         * Regular slots (0 + pos*2 + side) strictly outrank Haridashi slots (100 + hPos*2 + side) of the same tier.
         */
        internal fun sanyakuRelativeSlot(
            tier: Int,
            rankValue: Int,
            sideNum: Int,
            cutoffs: HaridashiCutoffs?
        ): Int {
            val line = rankValue % 100
            val isHaridashi = rankValue in 501..599
            return if (isHaridashi) {
                val regMax = when (tier) {
                    1 -> cutoffs?.yokoMax
                    2 -> cutoffs?.ozMax
                    3 -> cutoffs?.swMax
                    4 -> cutoffs?.kmMax
                    else -> null
                }
                val hPos = if (regMax != null) (line - regMax).coerceAtLeast(1) else 1
                100 + hPos * 2 + sideNum
            } else {
                val regMin = when (tier) {
                    1 -> cutoffs?.yokoMin
                    2 -> cutoffs?.ozMin
                    3 -> cutoffs?.swMin
                    4 -> cutoffs?.kmMin
                    else -> null
                }
                val pos = if (regMin != null) (line - regMin + 1).coerceAtLeast(1) else 1
                pos * 2 + sideNum
            }
        }

        internal fun effectiveTorikumiRankSortKey(
            divCode: Int,
            rankValue: Int,
            rankName: String,
            cutoffs: HaridashiCutoffs?
        ): Int {
            if (rankValue >= 99999) return 99999
            val tier = resolveEffectiveRankTier(divCode, rankValue, rankName, cutoffs)
            if (divCode == 1 && tier in 1..4) {
                val isHaridashi = rankValue in 501..599
                return tier * 1000 + (if (isHaridashi) 500 else 0) + (rankValue % 100)
            }
            return resolveEffectiveNormCareerRankValue(divCode, rankValue, rankName, tier, cutoffs)
        }

        internal fun computeHaridashiCutoffsFromValues(rankValues: Iterable<Int>): HaridashiCutoffs {
            var yokoMin: Int? = null
            var yokoMax: Int? = null
            var ozMin: Int? = null
            var ozMax: Int? = null
            var swMin: Int? = null
            var swMax: Int? = null
            var kmMin: Int? = null
            var kmMax: Int? = null
            for (rv in rankValues) {
                val line = rv % 100
                when (rv) {
                    in 100..199 -> {
                        if (yokoMin == null || line < yokoMin) yokoMin = line
                        if (yokoMax == null || line > yokoMax) yokoMax = line
                    }
                    in 200..299 -> {
                        if (ozMin == null || line < ozMin) ozMin = line
                        if (ozMax == null || line > ozMax) ozMax = line
                    }
                    in 300..399 -> {
                        if (swMin == null || line < swMin) swMin = line
                        if (swMax == null || line > swMax) swMax = line
                    }
                    in 400..499 -> {
                        if (kmMin == null || line < kmMin) kmMin = line
                        if (kmMax == null || line > kmMax) kmMax = line
                    }
                }
            }
            return HaridashiCutoffs(yokoMin, yokoMax, ozMin, ozMax, swMin, swMax, kmMin, kmMax)
        }

        internal fun computeHaridashiCutoffsFromRows(rows: List<BanzukeRow>): HaridashiCutoffs =
            computeHaridashiCutoffsFromValues(rows.asSequence().filter { it.divisionCode == 1 }.map { it.rankValue }.asIterable())

        private fun loadHaridashiCutoffsForBashos(
            d: SQLiteDatabase,
            bashoIds: List<String>
        ): Map<String, HaridashiCutoffs> {
            if (bashoIds.isEmpty()) return emptyMap()
            val placeholders = bashoIds.joinToString(",") { "?" }
            val out = HashMap<String, HaridashiCutoffs>(bashoIds.size)
            d.rawQuery(
                """
                SELECT
                    basho_id,
                    MIN(CASE WHEN rank_value BETWEEN 100 AND 199 THEN rank_value % 100 END),
                    MAX(CASE WHEN rank_value BETWEEN 100 AND 199 THEN rank_value % 100 END),
                    MIN(CASE WHEN rank_value BETWEEN 200 AND 299 THEN rank_value % 100 END),
                    MAX(CASE WHEN rank_value BETWEEN 200 AND 299 THEN rank_value % 100 END),
                    MIN(CASE WHEN rank_value BETWEEN 300 AND 399 THEN rank_value % 100 END),
                    MAX(CASE WHEN rank_value BETWEEN 300 AND 399 THEN rank_value % 100 END),
                    MIN(CASE WHEN rank_value BETWEEN 400 AND 499 THEN rank_value % 100 END),
                    MAX(CASE WHEN rank_value BETWEEN 400 AND 499 THEN rank_value % 100 END)
                FROM banzuke
                WHERE division_code = 1 AND rank_value < 500 AND basho_id IN ($placeholders)
                GROUP BY basho_id
                """.trimIndent(),
                bashoIds.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    out[c.getString(0)] = HaridashiCutoffs(
                        yokoMin = if (c.isNull(1)) null else c.getInt(1),
                        yokoMax = if (c.isNull(2)) null else c.getInt(2),
                        ozMin = if (c.isNull(3)) null else c.getInt(3),
                        ozMax = if (c.isNull(4)) null else c.getInt(4),
                        swMin = if (c.isNull(5)) null else c.getInt(5),
                        swMax = if (c.isNull(6)) null else c.getInt(6),
                        kmMin = if (c.isNull(7)) null else c.getInt(7),
                        kmMax = if (c.isNull(8)) null else c.getInt(8)
                    )
                }
            }
            return out
        }

        internal data class YokoOzekiCandidate(
            val rikishiId: Int,
            val side: String,
            val rankValue: Int,
            val rankName: String,
            val rankShortJp: String? = null,
            val fullRankName: String? = null
        )

        /**
         * Identifies Yokozuna-Ozeki (横綱大関) rikishi IDs in a Makuuchi basho:
         * 1) Explicit DB markings (横綱大関 in rankName / rankShortJp / fullRankName), plus
         * 2) Official JSA rule (195905+, plus historical 194305/194405): when a side (east/west)
         *    has zero Ozeki, the lowest-ranked non-Haridashi Yokozuna on that side holds 横綱大関.
         */
        internal fun resolveYokozunaOzekiIdsFromRows(
            rows: List<BanzukeRow>,
            cutoffs: HaridashiCutoffs?
        ): Set<Int> {
            if (rows.isEmpty()) return emptySet()
            return resolveYokozunaOzekiIds(
                bashoId = rows.first().bashoId,
                candidates = rows.map { r ->
                    YokoOzekiCandidate(
                        rikishiId = r.rikishiId,
                        side = r.side,
                        rankValue = r.rankValue,
                        rankName = r.rankName,
                        rankShortJp = r.rankShortJp,
                        fullRankName = r.fullRankName
                    )
                },
                cutoffs = cutoffs
            )
        }

        internal fun resolveYokozunaOzekiIds(
            bashoId: String,
            candidates: List<YokoOzekiCandidate>,
            cutoffs: HaridashiCutoffs?
        ): Set<Int> {
            if (candidates.isEmpty()) return emptySet()
            val out = HashSet<Int>(2)
            for (c in candidates) {
                if (c.rankName.contains("横綱大関") ||
                    c.rankShortJp?.contains("横綱大関") == true ||
                    c.fullRankName?.contains("横綱大関") == true
                ) {
                    out.add(c.rikishiId)
                }
            }
            if (bashoId >= "195905" || bashoId == "194305" || bashoId == "194405") {
                for (side in arrayOf("east", "west")) {
                    var hasOzeki = false
                    var maxYokoRv: Int? = null
                    for (c in candidates) {
                        if (c.side != side) continue
                        val tier = resolveEffectiveRankTier(1, c.rankValue, c.rankName, cutoffs)
                        if (tier == 2) {
                            hasOzeki = true
                            break
                        } else if (tier == 1 && !c.rankName.startsWith("張出")) {
                            maxYokoRv = if (maxYokoRv == null) c.rankValue else maxOf(maxYokoRv, c.rankValue)
                        }
                    }
                    if (!hasOzeki && maxYokoRv != null) {
                        for (c in candidates) {
                            if (c.side == side && !c.rankName.startsWith("張出") &&
                                c.rankValue == maxYokoRv &&
                                resolveEffectiveRankTier(1, c.rankValue, c.rankName, cutoffs) == 1
                            ) {
                                out.add(c.rikishiId)
                            }
                        }
                    }
                }
            }
            return out
        }

        internal fun resolveEffectiveRankTier(
            divCode: Int,
            rankValue: Int,
            rankName: String,
            cutoffs: HaridashiCutoffs?
        ): Int {
            if (rankName == "番付外" || rankValue >= 1200) return 12
            if (divCode == 1 && rankName == "張出" && rankValue in 501..599 && cutoffs != null) {
                val line = rankValue - 500
                val yokoCeil = cutoffs.ozMin ?: cutoffs.swMin
                return when {
                    yokoCeil != null && line < yokoCeil -> 1
                    cutoffs.swMin != null && line < cutoffs.swMin -> 2
                    cutoffs.kmMin != null && line < cutoffs.kmMin -> 3
                    cutoffs.kmMax != null && line <= cutoffs.kmMax + 1 -> 4
                    else -> 5
                }
            }
            return banzukeRankTier(divCode, rankValue, rankName)
        }

        internal fun banzukeRankTier(divCode: Int, rankValue: Int, rankName: String): Int = when {
            rankName == "番付外" || rankValue >= 1200 -> 12
            divCode == 1 && (rankValue < 200 || rankName.contains("横")) -> 1
            divCode == 1 && (rankValue < 300 || rankName.contains("大関")) -> 2
            divCode == 1 && (rankValue < 400 || rankName.contains("関脇")) -> 3
            divCode == 1 && (rankValue < 500 || rankName.contains("小結")) -> 4
            divCode == 1 -> 5
            divCode in 2..6 -> divCode + 4
            divCode == 7 -> 11
            else -> 12
        }

        internal fun formatHaridashiRankName(divCode: Int, effectiveTier: Int): String = when {
            divCode == 1 && effectiveTier == 1 -> "張出横綱"
            divCode == 1 && effectiveTier == 2 -> "張出大関"
            divCode == 1 && effectiveTier == 3 -> "張出関脇"
            divCode == 1 && effectiveTier == 4 -> "張出小結"
            divCode == 1 -> "張出前頭"
            divCode == 2 -> "張出十両"
            divCode == 3 -> "張出幕下"
            divCode == 4 -> "張出三段目"
            divCode == 5 -> "張出序二段"
            divCode == 6 -> "張出序ノ口"
            else -> "張出"
        }

        private fun extractRankNumberOrNull(rankName: String): Int? {
            if (rankName.contains("筆頭")) return 1
            var num = 0
            var found = false
            for (ch in rankName) {
                if (ch in '0'..'9') {
                    num = num * 10 + (ch - '0')
                    found = true
                } else if (found) {
                    break
                }
            }
            return if (found && num > 0) num else null
        }

        /**
         * Monotonic cross-division rank value (`tier * 1000 + withinTierNum`) across all divisions 1..6:
         *  - Tiers 1..4 (横綱..小結, regular or Haridashi): 1000..4000
         *  - Tier 5 (前頭): 5001..5030 (Haridashi Maegashira uses `line - kmMax`)
         *  - Tier 6..10 (十両..序ノ口): `tier * 1000 + maime` (zero overlap even for 序二段106 / 三段目100+ / 付出)
         */
        internal fun resolveEffectiveNormCareerRankValue(
            divCode: Int,
            rankValue: Int,
            rankName: String,
            effectiveTier: Int,
            cutoffs: HaridashiCutoffs? = null
        ): Int {
            if (divCode !in 1..6 || rankName == "番付外" || rankValue >= 1200 || effectiveTier !in 1..10) {
                return 99999
            }
            if (effectiveTier in 1..4) return effectiveTier * 1000
            if (effectiveTier == 5) {
                val maime = if (rankName.startsWith("張出") && rankValue in 501..599) {
                    val line = rankValue - 500
                    val kmMax = cutoffs?.kmMax
                    if (kmMax != null && line > kmMax) line - kmMax else line
                } else {
                    (rankValue - 500).coerceAtLeast(1)
                }
                return 5000 + maime
            }
            return banzukeNormCareerRankValue(divCode, rankValue, rankName)
        }

        internal fun banzukeNormCareerRankValue(divCode: Int, rankValue: Int, rankName: String): Int {
            if (divCode !in 1..6 || rankName == "番付外" || rankValue >= 1200) return 99999
            if (divCode == 1) {
                val t = banzukeRankTier(1, rankValue, rankName)
                return when {
                    t in 1..4 -> t * 1000
                    t == 5 -> 5000 + (rankValue - 500).coerceAtLeast(1)
                    else -> 99999
                }
            }
            val tier = divCode + 4
            if (rankName.contains("最下位格付出")) {
                return when (divCode) {
                    3 -> 7061
                    4 -> 8091
                    else -> tier * 1000 + 99
                }
            }
            if (rankName.contains("付出")) {
                if (divCode == 4 && rankName.contains("百")) return 8100
                val baseV = tier * 100
                val n = when {
                    rankName.contains("十五") -> 15
                    rankName.contains("九十") -> 90
                    rankName.contains("十") -> 10
                    rankValue < baseV -> rankValue % 100
                    else -> (rankValue - baseV).coerceAtLeast(1)
                }
                return tier * 1000 + n.coerceAtLeast(1)
            }
            val baseV = tier * 100
            if (divCode == 2 && rankValue >= 700) {
                val parsed = extractRankNumberOrNull(rankName) ?: 14
                return 6000 + parsed
            }
            if (rankValue > baseV) {
                return tier * 1000 + (rankValue - baseV)
            }
            val parsed = extractRankNumberOrNull(rankName) ?: 99
            return tier * 1000 + parsed
        }

        private val REQUIRED_CORE_TABLES = arrayOf(
            "basho", "rikishi", "banzuke", "torikumi",
            "heya", "kimarite", "all_time_yusho", "all_time_sansho",
            "rekidai_yokozuna_ozeki", "scrape_meta"
        )

        private val RANK_TIER_BITS: Map<String, Int> = mapOf(
            "横綱" to (1 shl 0),
            "大関" to (1 shl 1),
            "関脇" to (1 shl 2),
            "小結" to (1 shl 3),
            "前頭" to (1 shl 4),
            "十両" to (1 shl 5),
            "幕下" to (1 shl 6),
            "三段目" to (1 shl 7),
            "序二段" to (1 shl 8),
            "序ノ口" to (1 shl 9)
        )

        private val SEARCH_SPLIT_REGEX = Regex("[\\s　]+")

        private val KANJI_NORM_CODEPOINTS: Map<Int, Int> = mapOf(
            '髙'.code to '高'.code, '﨑'.code to '崎'.code, '澤'.code to '沢'.code,
            '櫻'.code to '桜'.code, '龍'.code to '竜'.code, '濱'.code to '浜'.code,
            '濵'.code to '浜'.code, '國'.code to '国'.code, '廣'.code to '広'.code,
            '邊'.code to '辺'.code, '邉'.code to '辺'.code, '齋'.code to '斎'.code,
            '齊'.code to '斉'.code, '冨'.code to '富'.code, '嶋'.code to '島'.code,
            '嶌'.code to '島'.code, '峰'.code to '峯'.code, '關'.code to '関'.code,
            '鐵'.code to '鉄'.code, '劍'.code to '剣'.code, '萬'.code to '万'.code,
            '壽'.code to '寿'.code, '榮'.code to '栄'.code, '德'.code to '徳'.code,
            '惠'.code to '恵'.code, '眞'.code to '真'.code, '實'.code to '実'.code,
            '寶'.code to '宝'.code, '巖'.code to '岩'.code, '嶽'.code to '岳'.code,
            '條'.code to '条'.code, '彌'.code to '弥'.code, '槇'.code to '槙'.code,
            0x20BB7 to '吉'.code, '鷗'.code to '鴎'.code, '鹽'.code to '塩'.code,
            '黑'.code to '黒'.code, '靑'.code to '青'.code
        )

        private val JP_PREF_ORDER = listOf(
            "北海道", "青森県", "岩手県", "宮城県", "秋田県", "山形県", "福島県",
            "茨城県", "栃木県", "群馬県", "埼玉県", "千葉県", "東京都", "神奈川県",
            "新潟県", "富山県", "石川県", "福井県", "山梨県", "長野県",
            "岐阜県", "静岡県", "愛知県", "三重県",
            "滋賀県", "京都府", "大阪府", "兵庫県", "奈良県", "和歌山県",
            "鳥取県", "島根県", "岡山県", "広島県", "山口県",
            "徳島県", "香川県", "愛媛県", "高知県",
            "福岡県", "佐賀県", "長崎県", "熊本県", "大分県", "宮崎県", "鹿児島県", "沖縄県"
        )

        private val JP_PREF_SET = JP_PREF_ORDER.toHashSet()

        private val FOREIGN_IGNORE = hashSetOf(
            "九州", "奥州", "江戸", "南部", "羽州", "大坂", "武蔵", "肥前", "肥後", "上州", "信州",
            "越後", "薩摩", "土佐", "讃岐", "阿波", "伊予", "長州", "尾張", "紀州", "摂津", "播磨",
            "備前", "安芸", "筑前", "筑後", "豊前", "豊後", "日向", "大隅", "出羽", "陸奥", "常陸",
            "下総", "上総", "相模", "甲斐", "信濃", "越中", "加賀", "能登", "越前", "美濃", "三河",
            "遠江", "駿河", "伊豆", "伊勢", "近江", "山城", "大和", "河内", "和泉", "丹波", "但馬",
            "因幡", "伯耆", "出雲", "石見", "備中", "備後", "周防", "長門"
        )

        fun appendNormalizedToken(sb: StringBuilder, raw: String) {
            var i = 0
            while (i < raw.length) {
                val cp = raw.codePointAt(i)
                i += Character.charCount(cp)
                if (cp <= 0x20 || cp == '\u3000'.code) continue
                val mapped = when {
                    cp in 0x30A1..0x30F6 -> cp - 0x60 // Katakana -> Hiragana
                    cp in 'A'.code..'Z'.code -> cp + 32 // ASCII lowercase
                    cp in 0xFF21..0xFF3A -> cp - 0xFF21 + 'a'.code // Full-width A-Z -> a-z
                    cp in 0xFF41..0xFF5A -> cp - 0xFF41 + 'a'.code // Full-width a-z -> a-z
                    cp in 0xFF10..0xFF19 -> cp - 0xFF10 + '0'.code // Full-width 0-9 -> 0-9
                    else -> KANJI_NORM_CODEPOINTS[cp] ?: cp
                }
                sb.appendCodePoint(mapped)
            }
        }

        fun normalizeQueryToken(raw: String): String {
            val sb = StringBuilder(raw.length)
            appendNormalizedToken(sb, raw)
            return sb.toString()
        }

        fun computePrimaryRankTier(hrSumodb: String?, hrOfficial: String?): Int {
            val s = (hrSumodb?.ifBlank { null } ?: hrOfficial).orEmpty()
            if (s.isEmpty() || s.contains("前相") || s.contains("番付外")) return 0
            return when {
                s.contains("横綱") -> 1
                s.contains("大関") -> 2
                s.contains("関脇") -> 3
                s.contains("小結") -> 4
                s.contains("前頭") -> 5
                s.contains("十両") -> 6
                s.contains("幕下") -> 7
                s.contains("三段目") -> 8
                s.contains("序二段") -> 9
                s.contains("序ノ口") || s.contains("序の口") -> 10
                s.startsWith("前") || s.startsWith("東前") || s.startsWith("西前") -> 5
                s.startsWith("十") || s.startsWith("東十") || s.startsWith("西十") -> 6
                s.startsWith("下") || s.startsWith("東下") || s.startsWith("西下") -> 7
                s.startsWith("三") || s.startsWith("東三") || s.startsWith("西三") -> 8
                s.startsWith("二") || s.startsWith("東二") || s.startsWith("西二") -> 9
                s.startsWith("口") || s.startsWith("東口") || s.startsWith("西口") -> 10
                else -> 0
            }
        }

        fun computeRankTierMask(hrSumodb: String?, hrOfficial: String?): Int {
            val t = computePrimaryRankTier(hrSumodb, hrOfficial)
            return if (t in 1..10) 1 shl (t - 1) else 0
        }
    }

    /**
     * Loads all ~12,792 slim rikishi rows once (~50ms, ~2MB total) and builds both the
     * 4 pre-sorted in-memory search views AND all SearchFilterOptions from a single pass.
     */
    private fun ensureSearchIndex(): RikishiSearchIndex {
        rikishiSearchIndexCache?.let { return it }
        synchronized(searchIndexLock) {
            rikishiSearchIndexCache?.let { return it }
            val genAtStart = searchIndexGeneration.get()
            withDb { d ->
                // Load structured shikona change history in one slim scan so renamed wrestlers remain searchable by old shikona (JP/Kana/EN)
                val kaimeiNamesByRid = HashMap<Int, ArrayList<String>>(512)
                runCatching {
                    d.rawQuery(
                        "SELECT rikishi_id, shikona_jp, shikona_kana, shikona_en, old_shikona_jp FROM rikishi_shikona_history",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val rid = c.getInt(0)
                            val bucket = kaimeiNamesByRid.getOrPut(rid) { ArrayList(4) }
                            for (ci in 1..4) {
                                if (!c.isNull(ci)) c.getString(ci)?.takeIf { it.isNotBlank() }?.let { bucket.add(it) }
                            }
                        }
                    }
                }

                // 1. Official active stables first (reuse heyaListCache if already loaded!)
                val heyaList = LinkedHashSet<String>()
                val cachedHeyas = heyaListCache
                if (cachedHeyas != null && cachedHeyas.isNotEmpty()) {
                    for (hi in cachedHeyas) {
                        val h = hi.shortName.trim().removeSuffix("部屋")
                        if (h.isNotEmpty()) heyaList.add(h)
                    }
                } else {
                    d.rawQuery(
                        "SELECT short_name FROM heya WHERE short_name IS NOT NULL AND short_name != '' ORDER BY display_order ASC, heya_id ASC",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val h = c.getString(0)?.trim()?.removeSuffix("部屋")
                            if (!h.isNullOrBlank()) heyaList.add(h)
                        }
                    }
                }

                val entries = ArrayList<IndexedRikishi>(13200)
                val heyaCounts = HashMap<String, Int>(256)
                val presentPrefs = HashSet<String>(64)
                val foreignCounts = HashMap<String, Int>(64)
                val uniCounts = HashMap<String, Int>(64)
                val blobSb = StringBuilder(160)

                d.rawQuery(
                    """
                    SELECT id, nsk_id, sumodb_id, shikona, shikona_search, shikona_kana, shikona_en,
                           real_name, real_name_sumodb, shikona_history, shikona_history_sumodb,
                           toshiyori_history, is_retired, current_rank,
                           highest_rank, highest_rank_sumodb,
                           heya_name, shusshin, university,
                           thumb_local_path, photo_local_path, sumodb_photo_local_path,
                           career_wins, makuuchi_wins, yusho_makuuchi,
                           debut_basho, intai_basho, career_basho_count, makuuchi_basho_count,
                           shukun_count, kanto_count, gino_count, kinboshi_count, jun_yusho_makuuchi,
                           career_losses, makuuchi_losses, career_win_rate, makuuchi_win_rate,
                           max_consecutive_bouts, max_makuuchi_consecutive_bouts
                    FROM rikishi
                    WHERE shikona IS NOT NULL AND shikona NOT LIKE '-%'
                    """,
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getInt(0)
                        val nskId = if (c.isNull(1)) null else c.getInt(1)
                        val sumodbId = if (c.isNull(2)) null else c.getInt(2)
                        val shikona = c.getString(3) ?: ""
                        val shikonaSearch = if (c.isNull(4)) null else c.getString(4)
                        val shikonaKana = if (c.isNull(5)) null else c.getString(5)
                        val shikonaEn = if (c.isNull(6)) null else c.getString(6)
                        val realName = if (c.isNull(7)) null else c.getString(7)
                        val realNameSumodb = if (c.isNull(8)) null else c.getString(8)
                        val shikonaHist = if (c.isNull(9)) null else c.getString(9)
                        val shikonaHistSumodb = if (c.isNull(10)) null else c.getString(10)
                        val toshiyoriHist = if (c.isNull(11)) null else c.getString(11)
                        val isRetired = c.getInt(12) == 1
                        val currentRank = if (c.isNull(13)) null else c.getString(13)
                        val hrOfficial = if (c.isNull(14)) null else c.getString(14)
                        val hrSumodb = if (c.isNull(15)) null else c.getString(15)
                        val heyaName = if (c.isNull(16)) null else c.getString(16)
                        val shusshin = if (c.isNull(17)) null else c.getString(17)
                        val university = if (c.isNull(18)) null else c.getString(18)
                        val thumbPath = if (c.isNull(19)) null else c.getString(19)
                        val photoPath = if (c.isNull(20)) null else c.getString(20)
                        val sumodbPhotoPath = if (c.isNull(21)) null else c.getString(21)
                        val careerWins = if (c.isNull(22)) null else c.getInt(22)
                        val makuuchiWins = if (c.isNull(23)) null else c.getInt(23)
                        val yushoMakuuchi = if (c.isNull(24)) null else c.getInt(24)
                        val debutBasho = if (c.isNull(25)) null else c.getString(25)
                        val intaiBasho = if (c.isNull(26)) null else c.getString(26)
                        val careerBashoCount = if (c.isNull(27)) null else c.getInt(27)
                        val makuuchiBashoCount = if (c.isNull(28)) null else c.getInt(28)
                        val shukun = if (c.isNull(29)) 0 else c.getInt(29)
                        val kanto = if (c.isNull(30)) 0 else c.getInt(30)
                        val gino = if (c.isNull(31)) 0 else c.getInt(31)
                        val kinboshiCount = if (c.isNull(32)) null else c.getInt(32)
                        val junYushoMakuuchi = if (c.isNull(33)) null else c.getInt(33)
                        val careerLosses = if (c.isNull(34)) null else c.getInt(34)
                        val makuuchiLosses = if (c.isNull(35)) null else c.getInt(35)
                        val careerWinRate = if (c.isNull(36)) computeWinRatePct(careerWins, careerLosses) else c.getDouble(36)
                        val makuuchiWinRate = if (c.isNull(37)) computeWinRatePct(makuuchiWins, makuuchiLosses) else c.getDouble(37)
                        val maxConsecutiveBouts = if (c.isNull(38)) null else c.getInt(38)
                        val maxMakuuchiConsecutiveBouts = if (c.isNull(39)) null else c.getInt(39)

                        val isActive = !isRetired && !currentRank.isNullOrBlank()
                        val heyaTrim = heyaName?.trim().orEmpty()
                        val heyaParts: List<String> = if (heyaTrim.isEmpty()) {
                            emptyList()
                        } else if ('→' in heyaTrim) {
                            heyaTrim.split('→').mapNotNull { seg ->
                                seg.trim().removeSuffix("部屋").takeIf { it.isNotEmpty() && it != "-" && !it[0].isDigit() }
                            }.distinct()
                        } else {
                            val norm = heyaTrim.removeSuffix("部屋")
                            if (norm.isNotEmpty() && norm != "-" && !norm[0].isDigit()) listOf(norm) else emptyList()
                        }
                        for (hp in heyaParts) {
                            heyaCounts[hp] = (heyaCounts[hp] ?: 0) + 1
                        }

                        val bpTrim = shusshin?.trim().orEmpty()
                        if (bpTrim.isNotEmpty() && bpTrim != "-" && !bpTrim[0].isDigit()) {
                            val key = when {
                                bpTrim.startsWith("北海道") -> "北海道"
                                bpTrim.startsWith("東京都") -> "東京都"
                                bpTrim.startsWith("京都府") -> "京都府"
                                bpTrim.startsWith("大阪府") -> "大阪府"
                                bpTrim.indexOf('県') in 1..4 -> bpTrim.substring(0, bpTrim.indexOf('県') + 1)
                                bpTrim.startsWith("米国") -> "米国"
                                else -> bpTrim.substringBefore('・').substringBefore('（').substringBefore('(').substringBefore(' ').trim()
                            }
                            if (key.isNotEmpty() && !key[0].isDigit() && key.length <= 12) {
                                if (key in JP_PREF_SET) presentPrefs.add(key)
                                else if (key !in FOREIGN_IGNORE) foreignCounts[key] = (foreignCounts[key] ?: 0) + 1
                            }
                        }

                        val uniTrim = university?.trim().orEmpty()
                        if (uniTrim.isNotEmpty()) {
                            uniCounts[uniTrim] = (uniCounts[uniTrim] ?: 0) + 1
                        }

                        // Match strictly against rikishi name fields (heya / birthplace / university have dedicated dropdown filters)
                        blobSb.setLength(0)
                        fun appendField(v: String?) {
                            if (!v.isNullOrBlank()) {
                                appendNormalizedToken(blobSb, v)
                                blobSb.append('\u0001')
                            }
                        }
                        appendField(shikona)
                        if (!shikonaSearch.isNullOrBlank() && shikonaSearch != shikona) appendField(shikonaSearch)
                        appendField(shikonaKana)
                        appendField(shikonaEn)
                        appendField(realName)
                        if (!realNameSumodb.isNullOrBlank() && realNameSumodb != realName) appendField(realNameSumodb)
                        appendField(shikonaHist)
                        if (!shikonaHistSumodb.isNullOrBlank() && shikonaHistSumodb != shikonaHist) appendField(shikonaHistSumodb)
                        appendField(toshiyoriHist)
                        kaimeiNamesByRid[id]?.forEach { appendField(it) }

                        val summary = RikishiSummary(
                            id = id,
                            nskId = nskId,
                            sumodbId = sumodbId,
                            shikona = shikona,
                            shikonaKana = shikonaKana,
                            shikonaEn = shikonaEn,
                            isRetired = isRetired,
                            currentRank = currentRank,
                            highestRank = hrSumodb ?: hrOfficial,
                            heyaName = heyaName,
                            shusshin = shusshin,
                            university = university,
                            thumbLocalPath = thumbPath,
                            photoLocalPath = photoPath,
                            sumodbPhotoLocalPath = sumodbPhotoPath,
                            careerWins = careerWins,
                            makuuchiWins = makuuchiWins,
                            yushoMakuuchi = yushoMakuuchi
                        )
                        val bpLatest = if ('→' in bpTrim) bpTrim.substringAfterLast('→').trim() else bpTrim
                        entries.add(
                            IndexedRikishi(
                                summary = summary,
                                isActive = isActive,
                                heyaParts = heyaParts,
                                birthplaceTrim = bpTrim,
                                bpLatest = bpLatest,
                                universityTrim = uniTrim,
                                rankTierMask = computeRankTierMask(hrSumodb, hrOfficial),
                                highestRankTier = computePrimaryRankTier(hrSumodb, hrOfficial),
                                searchBlob = blobSb.toString(),
                                debutBasho = debutBasho,
                                intaiBasho = intaiBasho,
                                careerBashoCount = careerBashoCount,
                                makuuchiBashoCount = makuuchiBashoCount,
                                sanshoTotal = shukun + kanto + gino,
                                shukunCount = shukun,
                                kantoCount = kanto,
                                ginoCount = gino,
                                kinboshiCount = kinboshiCount,
                                junYushoMakuuchi = junYushoMakuuchi,
                                careerLosses = careerLosses,
                                makuuchiLosses = makuuchiLosses,
                                careerWinRate = careerWinRate,
                                makuuchiWinRate = makuuchiWinRate,
                                maxConsecutiveBouts = maxConsecutiveBouts,
                                maxMakuuchiConsecutiveBouts = maxMakuuchiConsecutiveBouts
                            )
                        )
                    }
                }

                // Build filter options from the exact same pass (zero extra table scans!)
                heyaCounts.entries.filter { it.value >= 10 }.sortedByDescending { it.value }.forEach { heyaList.add(it.key) }
                val birthplaceList = ArrayList<String>(80)
                JP_PREF_ORDER.filter { it in presentPrefs }.forEach { birthplaceList.add(it) }
                foreignCounts.entries.filter { it.value >= 1 }.sortedByDescending { it.value }.forEach { birthplaceList.add(it.key) }
                val uniList = uniCounts.entries
                    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                    .map { it.key }
                val filterOpts = SearchFilterOptions(heyaList.toList(), birthplaceList, uniList)

                // Eagerly sort ONLY defaultSorted so Search becomes ready ~3x faster; secondary sort modes build lazily on demand
                val defaultSorted = entries.sortedWith(
                    Comparator { a, b ->
                        val act = (if (a.isActive) 0 else 1) - (if (b.isActive) 0 else 1)
                        if (act != 0) return@Comparator act
                        val y = (b.summary.yushoMakuuchi ?: -1) - (a.summary.yushoMakuuchi ?: -1)
                        if (y != 0) return@Comparator y
                        val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                        if (m != 0) return@Comparator m
                        val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                        if (cw != 0) return@Comparator cw
                        a.summary.id - b.summary.id
                    }
                )

                val built = RikishiSearchIndex(
                    defaultSorted = defaultSorted,
                    filterOptions = filterOpts
                )
                if (searchIndexGeneration.get() == genAtStart) {
                    searchFilterCache = filterOpts
                    rikishiSearchIndexCache = built
                }
                return built
            }
        }
    }

    private fun querySearchIndex(
        index: RikishiSearchIndex,
        query: String,
        retiredFilter: Int,
        heya: String?,
        birthplace: String?,
        highestRankTier: String?,
        university: String?,
        sortMode: String,
        limit: Int,
        offset: Int
    ): SearchRikishiPage {
        val source = when (sortMode) {
            "makuuchi_wins" -> index.makuuchiSorted
            "career_wins" -> index.careerSorted
            "yusho" -> index.yushoSorted
            else -> index.defaultSorted
        }
        val heyaFilter = heya?.trim()?.removeSuffix("部屋")?.ifBlank { null }
        val bpFilter = birthplace?.trim()?.ifBlank { null }
        val rankBit = highestRankTier?.trim()?.let { RANK_TIER_BITS[it] } ?: 0
        val uniFilter = university?.trim()?.ifBlank { null }
        val tokens = query.trim()
            .takeIf { it.isNotEmpty() }
            ?.split(SEARCH_SPLIT_REGEX)
            ?.map { normalizeQueryToken(it) }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        // Fast path 1: zero filters -> direct O(1) slice!
        if (retiredFilter == 0 && heyaFilter == null && bpFilter == null && rankBit == 0 && uniFilter == null && tokens.isEmpty()) {
            val total = source.size
            val from = offset.coerceAtMost(total)
            val to = (offset + limit).coerceAtMost(total)
            val page = ArrayList<RikishiSummary>((to - from).coerceAtLeast(0))
            for (i in from until to) page.add(source[i].summary)
            return SearchRikishiPage(page, total)
        }

        // Fast path 2: reuse cached filtered list for instant O(pageSize) pagination (bound to exact index instance)!
        val filterKey = SearchFilterKey(query.trim(), retiredFilter, heyaFilter, bpFilter, highestRankTier?.trim(), uniFilter, sortMode)
        val matchedList = lastSearchFilterCache?.takeIf { it.first === index && it.second == filterKey }?.third ?: run {
            val filtered = ArrayList<IndexedRikishi>(256)
            for (i in 0 until source.size) {
                val item = source[i]
                if (retiredFilter == 1 && !item.isActive) continue
                if (retiredFilter == 2 && item.isActive) continue
                if (heyaFilter != null && heyaFilter !in item.heyaParts) continue
                if (bpFilter != null && !item.birthplaceTrim.startsWith(bpFilter) && !item.bpLatest.startsWith(bpFilter)) continue
                if (rankBit != 0 && (item.rankTierMask and rankBit) == 0) continue
                if (uniFilter != null && item.universityTrim != uniFilter) continue
                if (tokens.isNotEmpty()) {
                    var allOk = true
                    for (t in tokens) {
                        if (!item.searchBlob.contains(t)) {
                            allOk = false
                            break
                        }
                    }
                    if (!allOk) continue
                }
                filtered.add(item)
            }
            if (rikishiSearchIndexCache === index) {
                lastSearchFilterCache = Triple(index, filterKey, filtered)
            }
            filtered
        }
        val total = matchedList.size
        val from = offset.coerceAtMost(total)
        val to = (offset + limit).coerceAtMost(total)
        val page = ArrayList<RikishiSummary>((to - from).coerceAtLeast(0))
        for (i in from until to) page.add(matchedList[i].summary)
        return SearchRikishiPage(page, total)
    }

    /**
     * Strict O(pageSize) synchronous peek — returns null (falling through to Dispatchers.IO searchRikishi)
     * whenever the requested sort order is not yet materialized or a filter scan would be required on Main.
     */
    fun peekSearchRikishi(
        query: String,
        retiredFilter: Int = 0,
        heya: String? = null,
        birthplace: String? = null,
        highestRankTier: String? = null,
        university: String? = null,
        sortMode: String = "default",
        limit: Int = 80,
        offset: Int = 0
    ): SearchRikishiPage? {
        val idx = rikishiSearchIndexCache ?: return null
        val source = idx.peekSortList(sortMode) ?: return null
        val qTrim = query.trim()
        val heyaFilter = heya?.trim()?.removeSuffix("部屋")?.ifBlank { null }
        val bpFilter = birthplace?.trim()?.ifBlank { null }
        val rankTrim = highestRankTier?.trim()?.ifBlank { null }
        val uniFilter = university?.trim()?.ifBlank { null }
        val noFilters = retiredFilter == 0 && heyaFilter == null && bpFilter == null &&
            rankTrim == null && uniFilter == null && qTrim.isEmpty()
        if (noFilters) {
            val total = source.size
            val from = offset.coerceAtMost(total)
            val to = (offset + limit).coerceAtMost(total)
            val page = ArrayList<RikishiSummary>((to - from).coerceAtLeast(0))
            for (i in from until to) page.add(source[i].summary)
            return SearchRikishiPage(page, total)
        }
        val filterKey = SearchFilterKey(qTrim, retiredFilter, heyaFilter, bpFilter, rankTrim, uniFilter, sortMode)
        val cached = lastSearchFilterCache?.takeIf { it.first === idx && it.second == filterKey }?.third ?: return null
        val total = cached.size
        val from = offset.coerceAtMost(total)
        val to = (offset + limit).coerceAtMost(total)
        val page = ArrayList<RikishiSummary>((to - from).coerceAtLeast(0))
        for (i in from until to) page.add(cached[i].summary)
        return SearchRikishiPage(page, total)
    }

    suspend fun getSearchFilterOptions(): SearchFilterOptions = withContext(Dispatchers.IO) {
        searchFilterCache?.let { return@withContext it }
        ensureSearchIndex().filterOptions
    }

    /** Ultra-fast in-memory multi-filter + kanji/kana-normalized search (<3ms per query & <0.1ms pagination). */
    suspend fun searchRikishi(
        query: String,
        retiredFilter: Int = 0, // 0=全時代, 1=現役のみ, 2=引退のみ
        heya: String? = null,
        birthplace: String? = null,
        highestRankTier: String? = null,
        university: String? = null,
        sortMode: String = "default",
        limit: Int = 80,
        offset: Int = 0
    ): SearchRikishiPage =
        withContext(Dispatchers.IO) {
            val idx = ensureSearchIndex()
            querySearchIndex(idx, query, retiredFilter, heya, birthplace, highestRankTier, university, sortMode, limit, offset)
        }

    suspend fun getAllHeya(): List<HeyaItem> = withContext(Dispatchers.IO) {
        heyaListCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<HeyaItem>()
            d.rawQuery(
                """
                SELECT h.heya_id, h.name, h.short_name, h.postal_code, h.address, h.area_group,
                       (SELECT COUNT(*) FROM heya_rikishi_roster hr
                        LEFT JOIN rikishi rk ON rk.nsk_id = hr.nsk_id
                        WHERE hr.heya_id = h.heya_id AND COALESCE(rk.is_retired, 0) = 0) AS rk_cnt,
                       (SELECT COUNT(*) FROM heya_staff s WHERE s.heya_id = h.heya_id) AS st_cnt,
                       (SELECT COUNT(*) FROM heya_rikishi_roster hr
                        LEFT JOIN rikishi rk ON rk.nsk_id = hr.nsk_id
                        WHERE hr.heya_id = h.heya_id AND hr.division_code IN (1, 2) AND COALESCE(rk.is_retired, 0) = 0) AS sek_cnt
                FROM heya h
                WHERE EXISTS (SELECT 1 FROM heya_rikishi_roster hr WHERE hr.heya_id = h.heya_id)
                   OR EXISTS (SELECT 1 FROM heya_staff s WHERE s.heya_id = h.heya_id)
                ORDER BY h.display_order ASC, h.heya_id ASC
                """,
                null
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        HeyaItem(
                            heyaId = c.getInt(0),
                            name = c.getString(1) ?: "",
                            shortName = c.getString(2) ?: "",
                            postalCode = c.str("postal_code"),
                            address = c.str("address"),
                            areaGroup = c.str("area_group"),
                            activeRikishiCount = c.getInt(6),
                            staffCount = c.getInt(7),
                            sekitoriCount = c.getInt(8)
                        )
                    )
                }
            }
            if (cacheGeneration.get() == gen) heyaListCache = out
            out
        }
    }

    suspend fun getHeyaDetail(heyaId: Int): Triple<HeyaItem?, List<HeyaStaffItem>, List<HeyaRosterItem>> =
        withContext(Dispatchers.IO) {
            synchronized(lruLock) { heyaDetailCache[heyaId] }?.let { return@withContext it }
            val gen = cacheGeneration.get()
            withDb { d ->
                val hid = heyaId.toString()
                val heya = d.rawQuery(
                    """
                    SELECT heya_id, name, short_name, postal_code, address, area_group
                    FROM heya WHERE heya_id = ?
                    """,
                    arrayOf(hid)
                ).use { c ->
                    if (!c.moveToFirst()) null else HeyaItem(
                        c.getInt(0), c.getString(1) ?: "", c.getString(2) ?: "",
                        c.str("postal_code"), c.str("address"), c.str("area_group"), 0, 0
                    )
                }
                val staff = ArrayList<HeyaStaffItem>()
                d.rawQuery(
                    """
                    SELECT s.id, s.role, s.role_jp, s.name, s.name_kana, s.title_grade, s.real_name,
                           s.birth_date_raw, s.shusshin, s.debut_raw, s.hired_date_raw, s.name_history,
                           s.photo_local_path, s.former_shikona, s.former_highest_rank, s.career_record_raw,
                           r.id AS linked_rid
                    FROM heya_staff s
                    LEFT JOIN rikishi r ON r.nsk_id = s.linked_rikishi_nsk_id
                    WHERE s.heya_id = ?
                    ORDER BY CASE s.role
                        WHEN 'shisho' THEN 1 WHEN 'toshiyori' THEN 2 WHEN 'wakamonogashira' THEN 3
                        WHEN 'sewanin' THEN 4 WHEN 'gyoji' THEN 5 WHEN 'yobidashi' THEN 6 ELSE 7 END,
                        s.sort_order ASC
                    """,
                    arrayOf(hid)
                ).use { c ->
                    while (c.moveToNext()) {
                        staff.add(
                            HeyaStaffItem(
                                id = c.intOrNull("id") ?: 0,
                                role = c.str("role") ?: "",
                                roleJp = c.str("role_jp") ?: "",
                                name = c.str("name") ?: "",
                                nameKana = c.str("name_kana"),
                                titleGrade = c.str("title_grade"),
                                realName = c.str("real_name"),
                                birthDateRaw = c.str("birth_date_raw"),
                                shusshin = c.str("shusshin"),
                                debutRaw = c.str("debut_raw"),
                                hiredDateRaw = c.str("hired_date_raw"),
                                nameHistory = c.str("name_history"),
                                photoLocalPath = c.str("photo_local_path"),
                                formerShikona = c.str("former_shikona"),
                                formerHighestRank = c.str("former_highest_rank"),
                                careerRecordRaw = c.str("career_record_raw"),
                                linkedRikishiId = c.intOrNull("linked_rid")
                            )
                        )
                    }
                }
                val roster = ArrayList<HeyaRosterItem>()
                d.rawQuery(
                    """
                    SELECT hr.nsk_id, r.id AS rid, hr.division, hr.rank_name, hr.shikona,
                           hr.shikona_kana, COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS thumb_local_path,
                           r.shusshin, r.university,
                           r.career_wins, r.career_losses,
                           r.makuuchi_wins, r.yusho_makuuchi
                    FROM heya_rikishi_roster hr
                    LEFT JOIN rikishi r ON r.nsk_id = hr.nsk_id
                    WHERE hr.heya_id = ? AND COALESCE(r.is_retired, 0) = 0
                    ORDER BY COALESCE(hr.division_code, 9) ASC, hr.sort_order ASC
                    """,
                    arrayOf(hid)
                ).use { c ->
                    while (c.moveToNext()) {
                        roster.add(
                            HeyaRosterItem(
                                nskId = c.getInt(0),
                                rikishiId = c.intOrNull("rid"),
                                division = c.str("division") ?: "",
                                rankName = c.str("rank_name") ?: "",
                                shikona = c.str("shikona") ?: "",
                                shikonaKana = c.str("shikona_kana"),
                                thumbLocalPath = c.str("thumb_local_path"),
                                shusshin = c.str("shusshin"),
                                university = c.str("university"),
                                careerWins = c.intOrNull("career_wins"),
                                careerLosses = c.intOrNull("career_losses"),
                                makuuchiWins = c.intOrNull("makuuchi_wins"),
                                yushoMakuuchi = c.intOrNull("yusho_makuuchi")
                            )
                        )
                    }
                }
                Triple(heya?.copy(activeRikishiCount = roster.size, staffCount = staff.size), staff, roster).also {
                    if (cacheGeneration.get() == gen) synchronized(lruLock) { heyaDetailCache[heyaId] = it }
                }
            }
        }

    suspend fun getAllKimarite(): List<KimariteItem> = withContext(Dispatchers.IO) {
        kimariteListCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<KimariteItem>()
            d.rawQuery(
                """
                SELECT sekitorikun_idx, detail_id, torikumi_kimarite_id, entry_type, category_code,
                       category_jp, name, kana, romaji, description_jp, rank_position, official_count,
                       official_ratio_pct, photo_local_path, thumb_local_path,
                       illust_text_local_path, illust_action_local_path
                FROM kimarite
                ORDER BY category_code ASC, sekitorikun_idx ASC
                """,
                null
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        KimariteItem(
                            sekitorikunIdx = c.intOrNull("sekitorikun_idx") ?: 0,
                            detailId = c.intOrNull("detail_id"),
                            torikumiKimariteId = c.intOrNull("torikumi_kimarite_id"),
                            entryType = c.str("entry_type") ?: "",
                            categoryCode = c.intOrNull("category_code") ?: 0,
                            categoryJp = c.str("category_jp") ?: "",
                            name = c.str("name") ?: "",
                            kana = c.str("kana") ?: "",
                            romaji = c.str("romaji"),
                            descriptionJp = c.str("description_jp"),
                            rankPosition = c.intOrNull("rank_position"),
                            officialCount = c.intOrNull("official_count"),
                            officialRatioPct = c.dblOrNull("official_ratio_pct"),
                            photoLocalPath = c.str("photo_local_path"),
                            thumbLocalPath = c.str("thumb_local_path"),
                            illustTextLocalPath = c.str("illust_text_local_path"),
                            illustActionLocalPath = c.str("illust_action_local_path")
                        )
                    )
                }
            }
            if (cacheGeneration.get() == gen) kimariteListCache = out
            out
        }
    }

    suspend fun getKimariteExtras(detailId: Int): Pair<List<KimariteLeaderItem>, List<KimariteRareItem>> =
        withContext(Dispatchers.IO) {
            withDb { d ->
                val did = detailId.toString()
                val leaders = ArrayList<KimariteLeaderItem>()
                d.rawQuery(
                    """
                    SELECT k.sort_order, k.rank_label, k.shikona, k.intai_note, k.win_count, r.id AS rid,
                           r.heya_name, r.shusshin,
                           COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
                    FROM kimarite_top_rikishi k
                    LEFT JOIN rikishi r ON r.nsk_id = k.linked_nsk_id
                    WHERE k.detail_id = ?
                    ORDER BY k.sort_order ASC
                    """,
                    arrayOf(did)
                ).use { c ->
                    while (c.moveToNext()) {
                        leaders.add(
                            KimariteLeaderItem(
                                sortOrder = c.getInt(0),
                                rankLabel = c.str("rank_label"),
                                shikona = c.str("shikona") ?: "",
                                intaiNote = c.str("intai_note"),
                                winCount = c.getInt(4),
                                rikishiId = c.intOrNull("rid"),
                                heyaName = c.str("heya_name"),
                                shusshin = c.str("shusshin"),
                                thumbLocalPath = c.str("img")
                            )
                        )
                    }
                }
                val rares = ArrayList<KimariteRareItem>()
                d.rawQuery(
                    """
                    SELECT k.bout_date_raw, k.basho_id, k.day, k.rank_at_bout, k.shikona_at_bout,
                           k.current_shikona, r.id AS rid
                    FROM kimarite_rare_winners k
                    LEFT JOIN rikishi r ON r.nsk_id = k.linked_nsk_id
                    WHERE k.detail_id = ?
                    ORDER BY k.sort_order ASC
                    """,
                    arrayOf(did)
                ).use { c ->
                    while (c.moveToNext()) {
                        rares.add(
                            KimariteRareItem(
                                c.str("bout_date_raw") ?: "", c.str("basho_id"), c.intOrNull("day"),
                                c.str("rank_at_bout"), c.str("shikona_at_bout") ?: "", c.str("current_shikona"), c.intOrNull("rid")
                            )
                        )
                    }
                }
                Pair(leaders, rares)
            }
        }

    suspend fun getRekidaiList(roleType: String): List<RekidaiItem> = withContext(Dispatchers.IO) {
        rekidaiCache[roleType]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<RekidaiItem>(80)
            d.rawQuery(
                """
                SELECT y.profile_id, y.role_type, y.list_order, y.generation, y.generation_label, y.era_group,
                       y.shikona, y.shikona_kana, y.real_name,
                       CASE WHEN r.id IS NOT NULL AND (r.is_retired = 0 OR r.intai_basho > '202611') THEN COALESCE(NULLIF(r.heya_name, ''), y.heya_name) ELSE y.heya_name END,
                       y.tenure_raw, y.birth_date_raw, y.shusshin,
                       CASE WHEN r.id IS NOT NULL AND (r.is_retired = 0 OR r.intai_basho > '202611') THEN COALESCE(r.height_cm, y.height_cm) ELSE y.height_cm END,
                       CASE WHEN r.id IS NOT NULL AND (r.is_retired = 0 OR r.intai_basho > '202611') THEN COALESCE(r.weight_kg, y.weight_kg) ELSE y.weight_kg END,
                       y.tokuiwaza, y.thumb_local_path, y.photo_local_path,
                       CASE WHEN r.id IS NOT NULL AND (r.is_retired = 0 OR r.intai_basho > '202611') THEN COALESCE(r.yusho_makuuchi, y.yusho_makuuchi) ELSE y.yusho_makuuchi END,
                       CASE WHEN r.id IS NOT NULL AND (r.is_retired = 0 OR r.intai_basho > '202611') THEN COALESCE(NULLIF(r.career_record_raw, ''), y.career_record_raw) ELSE y.career_record_raw END,
                       CASE WHEN r.id IS NOT NULL AND (r.is_retired = 0 OR r.intai_basho > '202611') THEN COALESCE(NULLIF(r.makuuchi_record_raw, ''), y.makuuchi_record_raw) ELSE y.makuuchi_record_raw END,
                       y.debut_raw,
                       CASE WHEN r.id IS NOT NULL AND (r.is_retired = 0 OR r.intai_basho > '202611') THEN COALESCE(NULLIF(r.intai_raw, ''), y.intai_raw) ELSE y.intai_raw END,
                       y.linked_rikishi_id
                FROM rekidai_yokozuna_ozeki y
                LEFT JOIN rikishi r ON r.id = y.linked_rikishi_id
                WHERE y.role_type = ?
                ORDER BY y.list_order DESC
                """,
                arrayOf(roleType)
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        RekidaiItem(
                            profileId = if (c.isNull(0)) 0 else c.getInt(0),
                            roleType = if (c.isNull(1)) "" else c.getString(1) ?: "",
                            listOrder = if (c.isNull(2)) 0 else c.getInt(2),
                            generation = if (c.isNull(3)) null else c.getInt(3),
                            generationLabel = if (c.isNull(4)) null else c.getString(4),
                            eraGroup = if (c.isNull(5)) null else c.getString(5),
                            shikona = if (c.isNull(6)) "" else c.getString(6) ?: "",
                            shikonaKana = if (c.isNull(7)) null else c.getString(7),
                            realName = if (c.isNull(8)) null else c.getString(8),
                            heyaName = if (c.isNull(9)) null else c.getString(9),
                            tenureRaw = if (c.isNull(10)) null else c.getString(10),
                            birthDateRaw = if (c.isNull(11)) null else c.getString(11),
                            shusshin = if (c.isNull(12)) null else c.getString(12),
                            heightCm = if (c.isNull(13)) null else c.getDouble(13),
                            weightKg = if (c.isNull(14)) null else c.getDouble(14),
                            tokuiwaza = if (c.isNull(15)) null else c.getString(15),
                            thumbLocalPath = if (c.isNull(16)) null else c.getString(16),
                            photoLocalPath = if (c.isNull(17)) null else c.getString(17),
                            yushoMakuuchi = if (c.isNull(18)) null else c.getInt(18),
                            careerRecordRaw = if (c.isNull(19)) null else c.getString(19),
                            makuuchiRecordRaw = if (c.isNull(20)) null else c.getString(20),
                            debutRaw = if (c.isNull(21)) null else c.getString(21),
                            intaiRaw = if (c.isNull(22)) null else c.getString(22),
                            linkedRikishiId = if (c.isNull(23)) null else c.getInt(23)
                        )
                    )
                }
            }
            if (cacheGeneration.get() == gen) rekidaiCache[roleType] = out
            out
        }
    }

    suspend fun getAllTimeYusho(divisionCode: Int = 1): List<AllTimeYushoRow> = withContext(Dispatchers.IO) {
        allTimeYushoCache[divisionCode]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<AllTimeYushoRow>(640)
            d.rawQuery(
                """
                SELECT y.basho_id, y.basho_label, y.division_code, y.division_name, y.rikishi_id,
                       y.rank_jp, y.shikona, y.yusho_count_note, y.record_raw, y.has_playoff,
                       COALESCE(NULLIF(TRIM(b.heya_name_at_basho), ''), r.heya_name) AS heya_name,
                       r.shusshin,
                       COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
                FROM all_time_yusho y
                LEFT JOIN rikishi r ON r.id = y.rikishi_id
                LEFT JOIN banzuke b ON b.basho_id = y.basho_id AND b.rikishi_id = y.rikishi_id
                WHERE y.division_code = ?
                ORDER BY y.basho_id DESC, y.sort_order ASC
                """,
                arrayOf(divisionCode.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        AllTimeYushoRow(
                            bashoId = if (c.isNull(0)) "" else c.getString(0) ?: "",
                            bashoLabel = if (c.isNull(1)) "" else c.getString(1) ?: "",
                            divisionCode = if (c.isNull(2)) 1 else c.getInt(2),
                            divisionName = if (c.isNull(3)) "" else c.getString(3) ?: "",
                            rikishiId = if (c.isNull(4)) null else c.getInt(4),
                            rankJp = if (c.isNull(5)) null else cleanSanyakuRankJp(c.getString(5)),
                            shikona = if (c.isNull(6)) "" else c.getString(6) ?: "",
                            countNote = if (c.isNull(7)) null else c.getString(7),
                            recordRaw = if (c.isNull(8)) null else c.getString(8),
                            hasPlayoff = !c.isNull(9) && c.getInt(9) == 1,
                            heyaName = if (c.isNull(10)) null else c.getString(10),
                            shusshin = if (c.isNull(11)) null else c.getString(11),
                            thumbLocalPath = if (c.isNull(12)) null else c.getString(12)
                        )
                    )
                }
            }
            if (cacheGeneration.get() == gen) allTimeYushoCache[divisionCode] = out
            out
        }
    }

    suspend fun getAllTimeYushoAllDivisions(): List<AllTimeYushoRow> = withContext(Dispatchers.IO) {
        allTimeYushoCache[0]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<AllTimeYushoRow>(3250)
            d.rawQuery(
                """
                SELECT y.basho_id, y.basho_label, y.division_code, y.division_name, y.rikishi_id,
                       y.rank_jp, y.shikona, y.yusho_count_note, y.record_raw, y.has_playoff,
                       COALESCE(NULLIF(TRIM(b.heya_name_at_basho), ''), r.heya_name) AS heya_name
                FROM all_time_yusho y
                LEFT JOIN rikishi r ON r.id = y.rikishi_id
                LEFT JOIN banzuke b ON b.basho_id = y.basho_id AND b.rikishi_id = y.rikishi_id
                ORDER BY y.basho_id DESC, y.division_code ASC, y.sort_order ASC
                """,
                null
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        AllTimeYushoRow(
                            bashoId = if (c.isNull(0)) "" else c.getString(0) ?: "",
                            bashoLabel = if (c.isNull(1)) "" else c.getString(1) ?: "",
                            divisionCode = if (c.isNull(2)) 1 else c.getInt(2),
                            divisionName = if (c.isNull(3)) "" else c.getString(3) ?: "",
                            rikishiId = if (c.isNull(4)) null else c.getInt(4),
                            rankJp = if (c.isNull(5)) null else cleanSanyakuRankJp(c.getString(5)),
                            shikona = if (c.isNull(6)) "" else c.getString(6) ?: "",
                            countNote = if (c.isNull(7)) null else c.getString(7),
                            recordRaw = if (c.isNull(8)) null else c.getString(8),
                            hasPlayoff = !c.isNull(9) && c.getInt(9) == 1,
                            heyaName = if (c.isNull(10)) null else c.getString(10)
                        )
                    )
                }
            }
            val grouped = out.groupBy { it.bashoId }.entries.toList()
            if (cacheGeneration.get() == gen) {
                // Publish grouped cache BEFORE raw cache so concurrent readers hitting allTimeYushoCache[0] always see grouped ready
                allTimeYushoGroupedCache = grouped
                allTimeYushoCache[0] = out
            }
            out
        }
    }

    suspend fun getAllTimeYushoAllDivisionsGrouped(): List<Map.Entry<String, List<AllTimeYushoRow>>> = withContext(Dispatchers.IO) {
        allTimeYushoGroupedCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val raw = getAllTimeYushoAllDivisions()
        allTimeYushoGroupedCache?.let { return@withContext it }
        raw.groupBy { it.bashoId }.entries.toList().also {
            if (cacheGeneration.get() == gen) allTimeYushoGroupedCache = it
        }
    }

    private suspend fun getMakuuchiRunnerUpsPair(): Pair<Map<String, List<MakuuchiRunnerUp>>, Map<Int, Pair<Int, Int>>> =
        withContext(Dispatchers.IO) {
            makuuchiRunnerUpsCache?.let { return@withContext it }
            val gen = cacheGeneration.get()
            withDb { d ->
                data class RawRunnerUp(
                    val bid: String,
                    val rid: Int,
                    val rsRaw: String,
                    val side: String,
                    val rankValue: Int?,
                    val shikona: String,
                    val wins: Int?,
                    val losses: Int?,
                    val recRaw: String?,
                    val isDo: Boolean
                )
                val rawRows = ArrayList<RawRunnerUp>(900)
                val haridashiBashos = LinkedHashSet<String>()
                val doCounts = HashMap<Int, Int>(256)
                val junCounts = HashMap<Int, Int>(256)
                d.rawQuery(
                    """
                    SELECT basho_id, rikishi_id, COALESCE(NULLIF(rank_short_jp, ''), rank_name, '') AS rs,
                           side, shikona, wins, losses, record_raw, award_marks, rank_value
                    FROM banzuke
                    WHERE division_code = 1 AND (award_marks LIKE '%同%' OR award_marks LIKE '%準%')
                    ORDER BY basho_id DESC, rank_order ASC, CASE side WHEN 'east' THEN 0 ELSE 1 END
                    """,
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val bid = c.getString(0) ?: continue
                        val rid = c.getInt(1)
                        val rsRaw = c.getString(2)?.trim().orEmpty()
                        val side = c.getString(3)?.trim().orEmpty()
                        val shikona = (c.getString(4) ?: "").substringBefore(' ').substringBefore('　').trim()
                        val wins = if (c.isNull(5)) null else c.getInt(5)
                        val losses = if (c.isNull(6)) null else c.getInt(6)
                        val recRaw = if (c.isNull(7)) null else c.getString(7)
                        val marks = c.getString(8).orEmpty()
                        val rankValue = if (c.isNull(9)) null else c.getInt(9)
                        val isDo = marks.contains('同')
                        if (isDo) doCounts[rid] = (doCounts[rid] ?: 0) + 1
                        else junCounts[rid] = (junCounts[rid] ?: 0) + 1
                        if (rsRaw == "張出") haridashiBashos.add(bid)
                        rawRows.add(RawRunnerUp(bid, rid, rsRaw, side, rankValue, shikona, wins, losses, recRaw, isDo))
                    }
                }
                val haridashiCutoffs = if (haridashiBashos.isNotEmpty()) {
                    loadHaridashiCutoffsForBashos(d, haridashiBashos.toList())
                } else emptyMap()
                val byBasho = LinkedHashMap<String, ArrayList<MakuuchiRunnerUp>>(520)
                for (r in rawRows) {
                    val sidePrefix = when {
                        r.rsRaw.startsWith("東") || r.rsRaw.startsWith("西") -> ""
                        r.side == "east" -> "東"
                        r.side == "west" -> "西"
                        else -> ""
                    }
                    val rankShort = if (r.rsRaw == "張出") {
                        val tier = resolveEffectiveRankTier(1, r.rankValue ?: 9999, "張出", haridashiCutoffs[r.bid])
                        "$sidePrefix${formatHaridashiRankName(1, tier)}"
                    } else {
                        "$sidePrefix${r.rsRaw}"
                    }
                    byBasho.getOrPut(r.bid) { ArrayList(2) }.add(
                        MakuuchiRunnerUp(
                            bashoId = r.bid,
                            rikishiId = r.rid,
                            rankShortJp = rankShort,
                            shikona = r.shikona,
                            wins = r.wins,
                            losses = r.losses,
                            recordRaw = r.recRaw,
                            isPlayoffTie = r.isDo
                        )
                    )
                }
                val allRids = HashSet<Int>(doCounts.size + junCounts.size)
                allRids.addAll(doCounts.keys)
                allRids.addAll(junCounts.keys)
                val byRikishi = HashMap<Int, Pair<Int, Int>>(allRids.size)
                for (rid in allRids) {
                    byRikishi[rid] = (doCounts[rid] ?: 0) to (junCounts[rid] ?: 0)
                }
                val result = Pair<Map<String, List<MakuuchiRunnerUp>>, Map<Int, Pair<Int, Int>>>(byBasho, byRikishi)
                if (cacheGeneration.get() == gen) makuuchiRunnerUpsCache = result
                result
            }
        }

    suspend fun getMakuuchiRunnerUpsByBasho(): Map<String, List<MakuuchiRunnerUp>> =
        getMakuuchiRunnerUpsPair().first

    suspend fun getMakuuchiDoJunCounts(): Map<Int, Pair<Int, Int>> =
        getMakuuchiRunnerUpsPair().second

    suspend fun getAllTimeSansho(): List<AllTimeSanshoRow> = withContext(Dispatchers.IO) {
        allTimeSanshoCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        withDb { d ->
            val out = ArrayList<AllTimeSanshoRow>(1400)
            d.rawQuery(
                """
                SELECT s.basho_id, s.basho_label, s.award_name, s.rikishi_id, s.rank_jp, s.shikona,
                       s.award_count_note,
                       COALESCE(NULLIF(TRIM(b.heya_name_at_basho), ''), r.heya_name) AS heya_name,
                       b.record_raw, b.wins, b.losses, b.absences
                FROM all_time_sansho s
                LEFT JOIN rikishi r ON r.id = s.rikishi_id
                LEFT JOIN banzuke b ON b.basho_id = s.basho_id AND b.rikishi_id = s.rikishi_id AND b.division_code = 1
                ORDER BY s.basho_id DESC, s.award_name ASC, s.sort_order ASC
                """,
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val rawRec = if (c.isNull(8)) null else c.getString(8)?.trim()
                    val cleanedRec = rawRec
                        ?.replace(SANSHO_EMBEDDED_AWARD_REGEX, " ")
                        ?.trim()
                        ?.removeSurrounding("(", ")")
                        ?.removeSurrounding("（", "）")
                        ?.trim()
                        ?.ifBlank { null }
                    val fallbackRec = if (cleanedRec != null) {
                        cleanedRec
                    } else if (!c.isNull(9) && !c.isNull(10)) {
                        val w = c.getInt(9)
                        val l = c.getInt(10)
                        val abs = if (c.isNull(11)) 0 else c.getInt(11)
                        if (abs > 0) "${w}勝${l}敗${abs}休" else "${w}勝${l}敗"
                    } else null
                    out.add(
                        AllTimeSanshoRow(
                            if (c.isNull(0)) "" else c.getString(0) ?: "",
                            if (c.isNull(1)) "" else c.getString(1) ?: "",
                            if (c.isNull(2)) "" else c.getString(2) ?: "",
                            if (c.isNull(3)) null else c.getInt(3),
                            if (c.isNull(4)) null else cleanSanyakuRankJp(c.getString(4)),
                            if (c.isNull(5)) "" else c.getString(5) ?: "",
                            if (c.isNull(6)) null else c.getString(6),
                            if (c.isNull(7)) null else c.getString(7),
                            fallbackRec
                        )
                    )
                }
            }
            val grouped = out.groupBy { it.bashoId }.entries.toList()
            if (cacheGeneration.get() == gen) {
                // Publish grouped cache BEFORE raw cache so concurrent readers hitting allTimeSanshoCache always see grouped ready
                allTimeSanshoGroupedCache = grouped
                allTimeSanshoCache = out
            }
            out
        }
    }

    suspend fun getAllTimeSanshoGrouped(): List<Map.Entry<String, List<AllTimeSanshoRow>>> = withContext(Dispatchers.IO) {
        allTimeSanshoGroupedCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val raw = getAllTimeSansho()
        allTimeSanshoGroupedCache?.let { return@withContext it }
        raw.groupBy { it.bashoId }.entries.toList().also {
            if (cacheGeneration.get() == gen) allTimeSanshoGroupedCache = it
        }
    }

    /** Recent Makuuchi/Juryo bouts decided by a specific kimarite (for KimariteDetailScreen). */
    suspend fun getRecentBoutsByKimarite(kimariteName: String, limit: Int = 30): List<TorikumiBout> =
        withContext(Dispatchers.IO) {
            withDb { d ->
                val candidates = kimariteMatchCandidates(kimariteName)
                val ph = candidates.joinToString(",") { "?" }
                val out = ArrayList<TorikumiBout>()
                d.rawQuery(
                    """
                    SELECT id, basho_id, division_code, day, bout_date, is_playoff, bout_order,
                           east_rikishi_id, east_rank, east_shikona, east_record_raw,
                           west_rikishi_id, west_rank, west_shikona, west_record_raw,
                           winner_side, winner_rikishi_id, is_fusensho, kimarite_id, kimarite_name, youtube_url
                    FROM torikumi
                    WHERE kimarite_name IN ($ph) AND division_code <= 2
                    ORDER BY basho_id DESC, is_playoff DESC, day DESC
                    LIMIT ${limit.coerceIn(1, 500)}
                    """,
                    candidates.toTypedArray()
                ).use { c ->
                    while (c.moveToNext()) out.add(readTorikumi(c))
                }
                out
            }
        }

    private fun metricKeyForRecordMode(e: IndexedRikishi, mode: String): Long = when (mode) {
        "makuuchi" -> (e.summary.makuuchiWins ?: 0).toLong()
        "makuuchi_win_rate" -> {
            val r = e.makuuchiWinRate?.takeIf { it.isFinite() } ?: 0.0
            kotlin.math.round(r * 100.0).toLong()
        }
        "career_win_rate" -> {
            val r = e.careerWinRate?.takeIf { it.isFinite() } ?: 0.0
            kotlin.math.round(r * 100.0).toLong()
        }
        "yusho" -> (e.summary.yushoMakuuchi ?: 0).toLong()
        "jun_yusho" -> (e.junYushoMakuuchi ?: 0).toLong()
        "sansho" -> e.sanshoTotal.toLong()
        "kinboshi" -> (e.kinboshiCount ?: 0).toLong()
        "makuuchi_bouts", "makuuchi_basho" -> ((e.summary.makuuchiWins ?: 0) + (e.makuuchiLosses ?: 0)).toLong()
        "career_bouts", "career_basho" -> ((e.summary.careerWins ?: 0) + (e.careerLosses ?: 0)).toLong()
        "makuuchi_consecutive_bouts" -> (e.maxMakuuchiConsecutiveBouts ?: 0).toLong()
        "consecutive_bouts" -> (e.maxConsecutiveBouts ?: 0).toLong()
        else -> (e.summary.careerWins ?: 0).toLong()
    }

    private fun computeCachedRecordList(
        index: RikishiSearchIndex,
        mode: String,
        doJunMap: Map<Int, Pair<Int, Int>> = emptyMap()
    ): CachedRecordList {
        // Include EVERY qualifying rikishi (paginated 80/page in UI, O(1) slice in both desc & asc order):
        //  - Award records (yusho / jun_yusho / sansho / kinboshi): >= 1
        //  - Win rate (makuuchi_win_rate): >= 200 Makuuchi bouts (prevents small-sample distortion)
        //  - Win / bout counts (makuuchi / career / makuuchi_bouts / career_bouts): >= 1
        //  - Consecutive streak (consecutive_bouts): >= 2 (1 bout is not a streak)
        val sorted: List<IndexedRikishi> = when (mode) {
            "makuuchi" -> index.defaultSorted
                .filter { (it.summary.makuuchiWins ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.summary.makuuchiWins ?: 0 }
                        .thenByDescending { it.summary.careerWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "yusho" -> index.defaultSorted
                .filter { (it.summary.yushoMakuuchi ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.summary.yushoMakuuchi ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "career" -> index.careerSorted
                .filter { (it.summary.careerWins ?: 0) > 0 }
            "jun_yusho" -> index.defaultSorted
                .filter { (it.junYushoMakuuchi ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.junYushoMakuuchi ?: 0 }
                        .thenByDescending { doJunMap[it.summary.id]?.first ?: 0 }
                        .thenByDescending { it.summary.yushoMakuuchi ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "sansho" -> index.defaultSorted
                .filter { it.sanshoTotal > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.sanshoTotal }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "kinboshi" -> index.defaultSorted
                .filter { (it.kinboshiCount ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.kinboshiCount ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "makuuchi_win_rate" -> index.defaultSorted
                .filter {
                    val bouts = (it.summary.makuuchiWins ?: 0) + (it.makuuchiLosses ?: 0)
                    bouts >= 200 && it.makuuchiWinRate != null && it.makuuchiWinRate.isFinite()
                }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { metricKeyForRecordMode(it, mode) }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "career_win_rate" -> index.defaultSorted
                .filter {
                    val bouts = (it.summary.careerWins ?: 0) + (it.careerLosses ?: 0)
                    bouts >= 200 && it.careerWinRate != null && it.careerWinRate.isFinite()
                }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { metricKeyForRecordMode(it, mode) }
                        .thenByDescending { it.summary.careerWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "makuuchi_bouts", "makuuchi_basho" -> index.defaultSorted
                .filter { ((it.summary.makuuchiWins ?: 0) + (it.makuuchiLosses ?: 0)) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { (it.summary.makuuchiWins ?: 0) + (it.makuuchiLosses ?: 0) }
                        .thenByDescending { it.makuuchiBashoCount ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "career_bouts", "career_basho" -> index.defaultSorted
                .filter { ((it.summary.careerWins ?: 0) + (it.careerLosses ?: 0)) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { (it.summary.careerWins ?: 0) + (it.careerLosses ?: 0) }
                        .thenByDescending { it.careerBashoCount ?: 0 }
                        .thenByDescending { it.summary.careerWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "makuuchi_consecutive_bouts" -> index.defaultSorted
                .filter { (it.maxMakuuchiConsecutiveBouts ?: 0) >= 2 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.maxMakuuchiConsecutiveBouts ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            "consecutive_bouts" -> index.defaultSorted
                .filter { (it.maxConsecutiveBouts ?: 0) >= 2 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.maxConsecutiveBouts ?: 0 }
                        .thenByDescending { it.summary.careerWins ?: 0 }
                        .thenBy { it.summary.id }
                )
            else -> index.careerSorted
                .filter { (it.summary.careerWins ?: 0) > 0 }
        }
        val ranks = IntArray(sorted.size)
        var lastRank = 1
        var prevVal = Long.MIN_VALUE
        for (i in sorted.indices) {
            val v = metricKeyForRecordMode(sorted[i], mode)
            val r = if (i > 0 && v == prevVal) lastRank else (i + 1)
            ranks[i] = r
            lastRank = r
            prevVal = v
        }
        return CachedRecordList(sorted, ranks, doJunMap)
    }

    private fun sliceRecordsPage(
        cached: CachedRecordList,
        ascending: Boolean,
        limit: Int,
        offset: Int
    ): RecordsLeaderboardPage {
        val total = cached.items.size
        if (offset < 0 || offset >= total || limit <= 0) {
            return RecordsLeaderboardPage(emptyList(), total)
        }
        val count = minOf(limit, total - offset)
        val out = ArrayList<RankedRecordItem>(count)
        for (k in 0 until count) {
            val srcIdx = if (ascending) (total - 1 - offset - k) else (offset + k)
            val idxItem = cached.items[srcIdx]
            val base = idxItem.toRankTierEntry()
            val pair = cached.doJunMap[idxItem.summary.id]
            val entry = if (pair != null) {
                base.copy(junYushoDoCount = pair.first, junYushoJunCount = pair.second)
            } else {
                base
            }
            out.add(RankedRecordItem(rank = cached.ranks[srcIdx], entry = entry))
        }
        return RecordsLeaderboardPage(out, total)
    }

    /**
     * Returns true when the latest basho is currently within its active tournament window (start-2d .. end)
     * OR ended within the past 7 days while local Makuuchi/Juryo torikumi is still incomplete (missing days or undecided bouts).
     * Used to enable 30-minute foreground-resume catch-up syncs without waking up during off-season.
     */
    suspend fun hasActiveOrIncompleteLatestBashoTorikumi(): Boolean = withContext(Dispatchers.IO) {
        withDb { d ->
            var latestId: String? = null
            var startDate: String? = null
            var endDate: String? = null
            d.rawQuery(
                "SELECT basho_id, start_date, end_date FROM basho ORDER BY basho_id DESC LIMIT 1",
                null
            ).use { c ->
                if (c.moveToFirst()) {
                    latestId = c.getString(0)
                    startDate = if (c.isNull(1)) null else c.getString(1)
                    endDate = if (c.isNull(2)) null else c.getString(2)
                }
            }
            val bid = latestId?.takeIf { it.isNotBlank() } ?: return@withDb false
            val todayJst = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"))
            var start = startDate?.trim()?.takeIf { it.length >= 10 }?.let {
                runCatching { java.time.LocalDate.parse(it.substring(0, 10)) }.getOrNull()
            }
            if (start == null) {
                // Fallback when basho was live-inserted before start_date was populated: infer from torikumi bout_date
                d.rawQuery(
                    """
                    SELECT day, bout_date FROM torikumi
                    WHERE basho_id = ? AND is_playoff = 0 AND bout_date IS NOT NULL AND LENGTH(bout_date) >= 10
                    ORDER BY day ASC LIMIT 1
                    """,
                    arrayOf(bid)
                ).use { c ->
                    if (c.moveToFirst()) {
                        val dNum = c.getInt(0)
                        val bDate = runCatching {
                            java.time.LocalDate.parse(c.getString(1).trim().substring(0, 10))
                        }.getOrNull()
                        if (bDate != null && dNum in 1..15) {
                            start = bDate.minusDays((dNum - 1).toLong())
                        }
                    }
                }
            }
            if (start == null) {
                // Last-resort heuristic when no dates exist yet: treat current JST YYYYMM basho as active if < 15 days synced
                val curYm = String.format(java.util.Locale.US, "%04d%02d", todayJst.year, todayJst.monthValue)
                if (bid != curYm) return@withDb false
                var maxDay = 0
                d.rawQuery(
                    "SELECT COALESCE(MAX(day), 0) FROM torikumi WHERE basho_id = ? AND division_code = 1 AND is_playoff = 0",
                    arrayOf(bid)
                ).use { c ->
                    if (c.moveToFirst()) maxDay = c.getInt(0)
                }
                return@withDb maxDay < 15
            }
            val startLocal = start!!
            val end = endDate?.trim()?.takeIf { it.length >= 10 }?.let {
                runCatching { java.time.LocalDate.parse(it.substring(0, 10)) }.getOrNull()
            } ?: startLocal.plusDays(14)
            if (!todayJst.isBefore(startLocal.minusDays(2)) && !todayJst.isAfter(end)) {
                return@withDb true
            }
            if (todayJst.isAfter(end) && !todayJst.isAfter(end.plusDays(7))) {
                var maxDay = 0
                d.rawQuery(
                    "SELECT COALESCE(MAX(day), 0) FROM torikumi WHERE basho_id = ? AND division_code = 1 AND is_playoff = 0",
                    arrayOf(bid)
                ).use { c ->
                    if (c.moveToFirst()) maxDay = c.getInt(0)
                }
                if (maxDay < 15) return@withDb true
                var undecided = 0
                d.rawQuery(
                    """
                    SELECT COUNT(1) FROM torikumi
                    WHERE basho_id = ? AND division_code IN (1, 2)
                      AND (winner_side IS NULL OR winner_side = '' OR winner_side = 'none')
                      AND COALESCE(is_fusensho, 0) = 0
                    """,
                    arrayOf(bid)
                ).use { c ->
                    if (c.moveToFirst()) undecided = c.getInt(0)
                }
                if (undecided > 0) return@withDb true
            }
            false
        }
    }

    /** Serves paginated records leaderboards directly from the in-memory RikishiSearchIndex with O(limit) slicing. */
    suspend fun getRecordsPage(
        mode: String,
        ascending: Boolean = false,
        limit: Int = 80,
        offset: Int = 0
    ): RecordsLeaderboardPage = withContext(Dispatchers.IO) {
        val cached = recordsCache[mode] ?: run {
            val gen = cacheGeneration.get()
            val idx = ensureSearchIndex()
            val doJunMap = if (mode == "jun_yusho") getMakuuchiDoJunCounts() else emptyMap()
            computeCachedRecordList(idx, mode, doJunMap)
                .also { if (cacheGeneration.get() == gen) recordsCache[mode] = it }
        }
        sliceRecordsPage(cached, ascending, limit, offset)
    }
}
