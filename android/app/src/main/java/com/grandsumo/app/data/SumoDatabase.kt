package com.grandsumo.app.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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

    private val runtimeIndexLock = Any()
    private val heyaNameLock = Any()
    private val kimariteNameLock = Any()
    private val rankTierLock = Any()
    private val searchIndexLock = Any()
    private val imageInventoryLock = Any()
    private val lruLock = Any()
    private val warmUpMutex = Mutex()

    private class BoundedLru<K, V>(private val maxEntries: Int) : LinkedHashMap<K, V>(maxEntries + 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
    }

    private val rankTierCache = ConcurrentHashMap<Int, List<RikishiRankTierEntry>>()
    private val recordsCache = ConcurrentHashMap<String, List<RikishiRankTierEntry>>()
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
    private var existingImagesSet: Set<String>? = null

    @Volatile
    private var searchFilterCache: SearchFilterOptions? = null

    @Volatile
    private var rikishiSearchIndexCache: RikishiSearchIndex? = null

    @Volatile
    private var lastSearchFilterCache: Pair<SearchFilterKey, List<IndexedRikishi>>? = null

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

    fun peekAllBashos(): List<BashoItem> = allBashosCache ?: emptyList()
    fun peekBashosSince1958(): List<BashoItem> = allBashosSince1958Cache ?: emptyList()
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
    fun peekAllTimeSansho(): List<AllTimeSanshoRow>? = allTimeSanshoCache
    fun peekHasPlayoffs(bashoId: String): Boolean? = hasPlayoffsCache[bashoId]
    fun peekAvailableTorikumiDays(bashoId: String, divisionCode: Int): Set<Int>? =
        availableDaysCache["$bashoId:$divisionCode"]
    fun peekRikishiByHighestRankTier(tier: Int): List<RikishiRankTierEntry>? {
        rankTierCache[tier]?.let { return it }
        if (tier in 1..6) {
            val idx = rikishiSearchIndexCache ?: return null
            return computeSekitoriTierFromIndex(idx, tier).also { rankTierCache[tier] = it }
        }
        return null
    }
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

    fun peekRecordsLeaderboard(mode: String): List<RikishiRankTierEntry> {
        recordsCache[mode]?.let { return it }
        val idx = rikishiSearchIndexCache ?: return emptyList()
        return computeRecordsFromIndex(idx, mode).also { recordsCache[mode] = it }
    }

    /** Scans imagesDir once in background into an O(1) HashSet (~250KB) to eliminate per-row File.exists() syscalls. */
    fun refreshImageInventory(force: Boolean = false): Int {
        if (!force) {
            existingImagesSet?.let { return it.size }
        }
        synchronized(imageInventoryLock) {
            if (!force) {
                existingImagesSet?.let { return it.size }
            }
            val root = imagesDir
            if (!root.exists()) {
                existingImagesSet = emptySet()
                imageFileCache.clear()
                return 0
            }
            val rootPrefix = root.absolutePath.replace('\\', '/').trimEnd('/') + "/"
            val found = HashSet<String>(4096)
            try {
                root.walkTopDown().forEach { f ->
                    if (f.isFile && !f.name.startsWith(".") && f.length() > 0L) {
                        val abs = f.absolutePath.replace('\\', '/')
                        if (abs.startsWith(rootPrefix)) {
                            found.add(abs.substring(rootPrefix.length))
                        }
                    }
                }
            } catch (_: Exception) {
            }
            existingImagesSet = found
            imageFileCache.clear()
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
        rankTierCache.clear()
        allTimeYushoCache.clear()
        allTimeSanshoCache = null
        lastSearchFilterCache = null
    }

    /**
     * Lightweight invalidation used after match-day live Torikumi updates:
     * preserves heavy static caches (3,759-image inventory, 12,794-rikishi search index,
     * heya/kimarite/rekidai/all-time records) so UI refreshes in < 5ms.
     */
    fun invalidateLiveTorikumiCaches(alsoInvalidateBashos: Boolean = false) {
        cacheGeneration.incrementAndGet()
        if (alsoInvalidateBashos) {
            allBashosCache = null
            allBashosByIdCache = null
            allBashosSince1958Cache = null
        }
        homeDigestCache = null
        overviewStatsCache = null
        latestTorikumiBashoCache = null
        hasPlayoffsCache.clear()
        availableDaysCache.clear()
        allTimeYushoCache.clear()
        allTimeSanshoCache = null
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
        overviewStatsCache = null
        latestTorikumiBashoCache = null
        heyaListCache = null
        kimariteListCache = null
        allTimeSanshoCache = null
        searchFilterCache = null
        rikishiSearchIndexCache = null
        lastSearchFilterCache = null
        heyaIdByNameCache = null
        kimariteIdxByNameCache = null
        rankTierCache.clear()
        recordsCache.clear()
        rekidaiCache.clear()
        allTimeYushoCache.clear()
        hasPlayoffsCache.clear()
        availableDaysCache.clear()
        if (!preserveImageInventory) {
            imageFileCache.clear()
            existingImagesSet = null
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
     * so Home, Banzuke, Torikumi, Search, and Records all render on Frame 0 right after startup/sync.
     */
    suspend fun warmUpCoreCaches() = withContext(Dispatchers.IO) {
        warmUpMutex.withLock {
            try {
                // Open DB handle once upfront before fanning out parallel WAL readers
                val d = open()
                coroutineScope {
                    val imgJob = async(Dispatchers.IO) {
                        runCatching {
                            if (existingImagesSet == null && imagesCompleteMarker.exists()) {
                                refreshImageInventory(force = false)
                            }
                        }
                    }
                    // Start RikishiSearchIndex immediately in parallel (no longer blocked behind images/banzuke/torikumi!)
                    val searchJob = async(Dispatchers.IO) {
                        runCatching {
                            ensureSearchIndex()
                            getRecordsLeaderboard("makuuchi")
                        }
                    }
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
                    val metaJob = async(Dispatchers.IO) {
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
                                kimariteIdxByNameCache = buildMap(kims.size) {
                                    for (k in kims) {
                                        val n = k.name.trim()
                                        if (n.isNotEmpty()) put(n, k.sekitorikunIdx)
                                    }
                                }
                            }
                            ensureRuntimeIndexes(d)
                            // Quietly pre-warm default Home archive views so 歴代横綱 / 歴代優勝 / 歴代三賞 open on Frame 0
                            getRekidaiList("yokozuna")
                            getAllTimeYushoAllDivisions()
                            getAllTimeSansho()
                        }
                    }
                    imgJob.await()
                    searchJob.await()
                    coreTabsJob.await()
                    metaJob.await()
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
        val d = open()
        d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.ifBlank { null } else null
        }
    }

    /** Latest basho that actually has torikumi bout rows (prevents landing on empty future basho before Day 1). */
    suspend fun getLatestTorikumiBashoId(): String? = withContext(Dispatchers.IO) {
        latestTorikumiBashoCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        val res = d.rawQuery("SELECT MAX(basho_id) FROM torikumi", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.ifBlank { null } else null
        }
        if (res != null && cacheGeneration.get() == gen) latestTorikumiBashoCache = res
        res
    }

    fun peekLatestTorikumiBashoId(): String? = latestTorikumiBashoCache

    /** Fast cached lookup from stable name (e.g. "二所ノ関" or "二所ノ関部屋") to official active heya_id. */
    fun resolveHeyaIdSync(heyaName: String?): Int? {
        val clean = heyaName?.trim()?.removeSuffix("部屋")?.ifBlank { null } ?: return null
        val map = heyaIdByNameCache ?: synchronized(heyaNameLock) {
            heyaIdByNameCache ?: run {
                val built = HashMap<String, Int>(96)
                val ok = try {
                    val d = open()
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
                    val d = open()
                    d.rawQuery("SELECT sekitorikun_idx, name FROM kimarite", null).use { c ->
                        while (c.moveToNext()) {
                            val idx = c.getInt(0)
                            val name = c.getString(1)?.trim()
                            if (!name.isNullOrBlank()) built[name] = idx
                        }
                    }
                    true
                } catch (_: Exception) {
                    false
                }
                if (ok && built.isNotEmpty()) kimariteIdxByNameCache = built
                built
            }
        }
        val normalized = canonicalKimariteName(clean)
        return map[normalized] ?: map[clean]
    }

    private fun canonicalKimariteName(name: String): String = when (name.trim()) {
        "浴せ倒し" -> "浴びせ倒し"
        "たすき反り" -> "襷反り"
        else -> name.trim()
    }

    private fun kimariteMatchCandidates(name: String): List<String> {
        val canonical = canonicalKimariteName(name)
        return when (canonical) {
            "浴びせ倒し" -> listOf("浴びせ倒し", "浴せ倒し")
            "襷反り" -> listOf("襷反り", "たすき反り")
            else -> listOf(canonical)
        }
    }

    private fun normalizeImageRel(localPath: String): String =
        localPath.replace('\\', '/').removePrefix("images/").removePrefix("/")

    fun isImageFileCached(localPath: String?): Boolean {
        if (localPath.isNullOrBlank()) return true
        if (existingImagesSet != null) return true
        return imageFileCache.containsKey(normalizeImageRel(localPath))
    }

    /** Zero-syscall synchronous check whether an image file is known to exist. */
    fun hasImageSync(localPath: String?): Boolean {
        if (localPath.isNullOrBlank()) return false
        val rel = normalizeImageRel(localPath)
        existingImagesSet?.let { return rel in it }
        val cached = imageFileCache[rel] ?: return false
        return cached !== missingImageSentinel
    }

    fun peekImageFile(localPath: String?): File? {
        if (localPath.isNullOrBlank()) return null
        val rel = normalizeImageRel(localPath)
        existingImagesSet?.let { inv ->
            return if (rel in inv) File(imagesDir, rel) else null
        }
        val cached = imageFileCache[rel] ?: return null
        return if (cached === missingImageSentinel) null else cached
    }

    fun resolveImageFile(localPath: String?): File? {
        if (localPath.isNullOrBlank()) return null
        val rel = normalizeImageRel(localPath)
        existingImagesSet?.let { inv ->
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
     *  - Rejects incomplete/corrupted/schema-incompatible DBs.
     *  - Transparently verifies and adopts complete DBs from older app versions without re-downloading.
     */
    fun isReady(): Boolean {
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
    }

    /** Atomically swaps the SQLite file while holding the DB monitor so concurrent open() calls never observe a missing file. */
    @Synchronized
    fun replaceDatabaseFile(
        tmpFile: File,
        sha256: String,
        schemaVersion: Int = REQUIRED_DB_SCHEMA_VERSION
    ) {
        if (dbCompleteMarker.exists()) dbCompleteMarker.delete()
        close()
        deleteDbCompanionFiles()
        if (dbFile.exists()) dbFile.delete()
        if (!tmpFile.renameTo(dbFile)) {
            tmpFile.copyTo(dbFile, overwrite = true)
            tmpFile.delete()
        }
        open()
        writeDbCompleteMarker(sha256 = sha256, schemaVersion = schemaVersion)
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
        db = opened
        return opened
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

    @Synchronized
    fun close() {
        try {
            db?.close()
        } catch (_: Exception) {
        } finally {
            db = null
            indexesEnsuredForDb = null
            invalidateCaches()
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
        val gen = cacheGeneration.get()
        val basho = getBasho(bashoId) ?: return@withContext null
        val d = open()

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
                    rankJp = c.str("rank_jp"),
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
            ORDER BY award_name ASC, sort_order ASC
            """,
            arrayOf(bashoId)
        ).use { c ->
            while (c.moveToNext()) {
                sansho.add(
                    AllTimeSanshoRow(
                        c.str("basho_id") ?: bashoId, c.str("basho_label") ?: "", c.str("award_name") ?: "",
                        c.intOrNull("rikishi_id"), c.str("rank_jp"), c.str("shikona") ?: "", c.str("award_count_note")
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
        rawSanyaku
            .mapNotNull { w ->
                val tier = resolveEffectiveRankTier(1, w.rv, w.rn, homeCutoffs)
                if (tier !in 1..4) return@mapNotNull null
                val sideJp = when (w.side) {
                    "east" -> "東"
                    "west" -> "西"
                    else -> ""
                }
                val dispRank = if (w.rn == "張出") formatHaridashiRankName(1, tier) else w.rs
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
                        rankJp = c.str("rank_jp"),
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

    suspend fun getOverviewStats(): DbOverviewStats = withContext(Dispatchers.IO) {
        overviewStatsCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        fun countOf(tbl: String): Int =
            d.rawQuery("SELECT COUNT(*) FROM $tbl", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

        val latest = d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val lastPatch = d.rawQuery(
            "SELECT key FROM scrape_meta WHERE key LIKE 'patch_applied:%' ORDER BY updated_at DESC LIMIT 1",
            null
        ).use {
            if (it.moveToFirst()) it.getString(0)?.removePrefix("patch_applied:") else null
        }
        val lastLive = d.rawQuery(
            "SELECT value FROM scrape_meta WHERE key = 'last_live_sync_at'",
            null
        ).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val imgCount = existingImagesSet?.size ?: refreshImageInventory()

        DbOverviewStats(
            dbSizeMb = dbFile.length() / (1024.0 * 1024.0),
            imageFileCount = imgCount,
            latestBashoId = latest,
            totalBasho = countOf("basho"),
            totalRikishi = countOf("rikishi"),
            totalBanzuke = countOf("banzuke"),
            totalTorikumi = countOf("torikumi"),
            lastPatchId = lastPatch,
            lastLiveSyncAt = lastLive
        ).also { if (cacheGeneration.get() == gen) overviewStatsCache = it }
    }

    suspend fun getAllBashos(): List<BashoItem> = withContext(Dispatchers.IO) {
        allBashosCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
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

    suspend fun getBasho(bashoId: String): BashoItem? = withContext(Dispatchers.IO) {
        allBashosByIdCache?.get(bashoId)?.let { return@withContext it }
        val d = open()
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

    suspend fun getBanzuke(bashoId: String, divisionCode: Int): List<BanzukeRow> = withContext(Dispatchers.IO) {
        val cacheKey = "$bashoId:$divisionCode"
        synchronized(lruLock) { banzukeCache[cacheKey] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        val out = ArrayList<BanzukeRow>()
        d.rawQuery(
            """
            SELECT b.basho_id, b.rikishi_id, b.division_code, b.side, b.rank_name, b.full_rank_name,
                   b.rank_short_jp, b.rank_order, b.rank_value, b.shikona, b.shikona_kana,
                   b.pref_name,
                   CASE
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
                        recordRaw = if (c.isNull(16)) null else c.getString(16),
                        wins = if (c.isNull(17)) null else c.getInt(17),
                        losses = if (c.isNull(18)) null else c.getInt(18),
                        absences = if (c.isNull(19)) null else c.getInt(19),
                        hoshiStr = if (c.isNull(20)) null else c.getString(20),
                        isNewHighestRank = !c.isNull(21) && c.getInt(21) == 1,
                        isDivisionDebut = !c.isNull(22) && c.getInt(22) == 1,
                        isRetiredAtBasho = !c.isNull(23) && c.getInt(23) == 1,
                        awardMarks = if (c.isNull(24)) null else c.getString(24),
                        prevRankJp = if (c.isNull(25)) null else c.getString(25),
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
            data class HistSummary(
                val minNormRv: Int?,
                val minTier: Int?,
                val lastBashoId: String?,
                val lastTier: Int?,
                val lastRv: Int?,
                val lastSideNum: Int?,
                val lastNormRv: Int?
            )
            val histStats = HashMap<Int, HistSummary>(out.size)
            d.rawQuery(
                BANZUKE_HISTORY_STATS_SQL,
                arrayOf(bashoId, divisionCode.toString(), bashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    val rid = c.getInt(0)
                    val minNormRv = if (c.isNull(1)) null else c.getInt(1)
                    val minTier = if (c.isNull(2)) null else c.getInt(2)
                    val packed = if (c.isNull(3)) null else c.getString(3)
                    val parts = packed?.split(':')
                    histStats[rid] = HistSummary(
                        minNormRv = minNormRv,
                        minTier = minTier,
                        lastBashoId = parts?.getOrNull(0),
                        lastTier = parts?.getOrNull(1)?.toIntOrNull(),
                        lastRv = parts?.getOrNull(2)?.toIntOrNull(),
                        lastSideNum = parts?.getOrNull(3)?.toIntOrNull(),
                        lastNormRv = parts?.getOrNull(4)?.toIntOrNull()
                    )
                }
            }
            val prevSanyakuCutoffs = if (divisionCode == 1) {
                val prevBashos = HashSet<String>(4)
                for (row in out) {
                    val curTier = resolveEffectiveRankTier(1, row.rankValue, row.rankName, curCutoffs)
                    if (curTier in 1..4) {
                        val h = histStats[row.rikishiId]
                        if (h != null && h.lastTier == curTier && !h.lastBashoId.isNullOrBlank()) {
                            prevBashos.add(h.lastBashoId)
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
                val finalDebut = row.isDivisionDebut || calcDebut
                // 横綱 (tier 1) can never be demoted, so 再昇段 only applies to tiers 2..10 on genuine upward tier jumps
                val finalRePromo = !finalDebut && curTier > 1 && lastPrevTier != null && lastPrevTier > curTier
                val curSideNum = when (row.side) {
                    "east" -> 0
                    "west" -> 1
                    else -> null
                }
                val finalMovement = when {
                    lastPrevTier == null -> row.rankMovement
                    curTier < lastPrevTier -> "up"
                    curTier > lastPrevTier -> "down"
                    curTier in 1..4 && h.lastRv != null && curSideNum != null && h.lastSideNum != null && h.lastSideNum <= 1 -> {
                        val curSlot = sanyakuRelativeSlot(curTier, row.rankValue, curSideNum, curCutoffs)
                        val prevSlot = sanyakuRelativeSlot(lastPrevTier, h.lastRv, h.lastSideNum, prevSanyakuCutoffs[h.lastBashoId])
                        when {
                            curSlot < prevSlot -> "up"
                            curSlot > prevSlot -> "down"
                            else -> "same"
                        }
                    }
                    curTier in 5..10 && h.lastNormRv != null && h.lastNormRv < 99999 && curNormRv < 99999 &&
                        curSideNum != null && h.lastSideNum != null && h.lastSideNum <= 1 -> {
                        val curSlot = curNormRv * 2 + curSideNum
                        val prevSlot = h.lastNormRv * 2 + h.lastSideNum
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
            val needHoshiOrWl = out.any { it.hoshiStr.isNullOrBlank() || it.wins == null }
            val needYushoAward = out.none { it.awardMarks?.contains('優') == true }
            if (needHoshiOrWl || needYushoAward) {
                val synthesized = computeDivisionStatsFromTorikumi(d, bashoId, divisionCode, out)
                if (synthesized != null) {
                    for (i in out.indices) {
                        val row = out[i]
                        val s = synthesized[row.rikishiId] ?: continue
                        val curDecided = countDecidedHoshiMarks(row.hoshiStr)
                        val useHoshi = row.hoshiStr.isNullOrBlank() || s.decidedCount > curDecided
                        val newHoshi = if (useHoshi && s.hoshiStr.isNotEmpty()) s.hoshiStr else row.hoshiStr
                        val newWins = if (s.wins != null && (row.wins == null || s.decidedCount > curDecided)) s.wins else row.wins
                        val newLosses = if (s.losses != null && (row.losses == null || s.decidedCount > curDecided)) s.losses else row.losses
                        val newAbs = if (s.absences != null && (row.absences == null || s.decidedCount > curDecided)) s.absences else row.absences
                        val newRec = if (s.recordRaw != null && (row.recordRaw.isNullOrBlank() || s.decidedCount > curDecided)) {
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

    suspend fun getBashoEvents(bashoId: String): BashoEvents = withContext(Dispatchers.IO) {
        synchronized(lruLock) { bashoEventsCache[bashoId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        val kaimei = ArrayList<BashoKaimeiItem>()
        d.rawQuery(
            """
            SELECT k.rank_jp, k.rikishi_id, k.new_shikona, k.kana, k.old_shikona,
                   COALESCE(NULLIF(b.heya_name_at_basho, ''), r.heya_name) AS heya_name,
                   CASE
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
                        rankJp = if (c.isNull(0)) null else c.getString(0),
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
                        rankJp = if (c.isNull(0)) null else c.getString(0),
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

    suspend fun getTorikumi(bashoId: String, day: Int, divisionCode: Int?, playoffsOnly: Boolean = false): List<TorikumiBout> =
        withContext(Dispatchers.IO) {
            val d = open()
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
            sb.append(
                """
                 ORDER BY t.division_code ASC,
                          t.is_playoff DESC,
                          MIN(COALESCE(be.rank_value, 99999), COALESCE(bw.rank_value, 99999)) ASC,
                          MAX(COALESCE(be.rank_value, 99999), COALESCE(bw.rank_value, 99999)) ASC,
                          t.bout_order DESC
                """
            )
            val out = ArrayList<TorikumiBout>()
            val rawRows = ArrayList<Triple<TorikumiBout, Pair<Int, String>, Pair<Int, String>>>()
            val needsHaridashiSort = (divisionCode == null || divisionCode == 1)
            if (needsHaridashiSort) {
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
                if (hasHaridashi) {
                    val cutoffs = loadHaridashiCutoffsForBashos(d, listOf(bashoId))[bashoId]
                    rawRows.sortWith(
                        compareBy<Triple<TorikumiBout, Pair<Int, String>, Pair<Int, String>>> { it.first.divisionCode }
                            .thenByDescending { if (it.first.isPlayoff) 1 else 0 }
                            .thenBy { (b, e, w) ->
                                val es = effectiveTorikumiRankSortKey(b.divisionCode, e.first, e.second, cutoffs)
                                val ws = effectiveTorikumiRankSortKey(b.divisionCode, w.first, w.second, cutoffs)
                                minOf(es, ws)
                            }
                            .thenBy { (b, e, w) ->
                                val es = effectiveTorikumiRankSortKey(b.divisionCode, e.first, e.second, cutoffs)
                                val ws = effectiveTorikumiRankSortKey(b.divisionCode, w.first, w.second, cutoffs)
                                maxOf(es, ws)
                            }
                            .thenByDescending { it.first.boutOrder }
                    )
                }
                for (row in rawRows) out.add(row.first)
            } else {
                d.rawQuery(sb.toString(), args.toTypedArray()).use { c ->
                    while (c.moveToNext()) {
                        out.add(readTorikumi(c))
                    }
                }
            }
            out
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
            eastRank = if (c.isNull(8)) null else c.getString(8),
            eastShikona = if (c.isNull(9)) "" else c.getString(9) ?: "",
            eastRecordRaw = if (c.isNull(10)) null else c.getString(10),
            westRikishiId = if (c.isNull(11)) 0 else c.getInt(11),
            westRank = if (c.isNull(12)) null else c.getString(12),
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
        val d = open()
        val has = d.rawQuery("SELECT 1 FROM torikumi WHERE basho_id = ? AND is_playoff = 1 LIMIT 1", arrayOf(bashoId)).use {
            it.moveToFirst()
        }
        if (cacheGeneration.get() == gen) hasPlayoffsCache[bashoId] = has
        has
    }

    /**
     * Returns the set of day numbers (1..15, plus 16 if playoff exists) that actually have
     * torikumi bouts for the given (bashoId, divisionCode). Uses covering index idx_torikumi_basho_div_day.
     */
    suspend fun getAvailableTorikumiDays(bashoId: String, divisionCode: Int): Set<Int> = withContext(Dispatchers.IO) {
        val key = "$bashoId:$divisionCode"
        availableDaysCache[key]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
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

    /** Returns true if the specified day slice still has any undecided bouts (winner_side = 'none' / empty) or 0 bouts. */
    suspend fun hasUndecidedTorikumiBouts(
        bashoId: String,
        divisionCode: Int,
        day: Int,
        playoffsOnly: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val d = open()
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

    suspend fun getLatestDayWithBouts(bashoId: String, divisionCode: Int = 1): Int = withContext(Dispatchers.IO) {
        val d = open()
        d.rawQuery(
            "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND division_code = ? AND is_playoff = 0",
            arrayOf(bashoId, divisionCode.toString())
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getInt(0).coerceIn(1, 15) else 15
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

        val d = open()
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

    /** Day-by-day bouts for a single rikishi in a specific basho (SumoDB Rikishi_basho equivalent). */
    suspend fun getRikishiBashoBouts(rikishiId: Int, bashoId: String): List<RikishiBashoBoutRow> = withContext(Dispatchers.IO) {
        val d = open()
        val ridStr = rikishiId.toString()
        val rawBouts = ArrayList<TorikumiBout>()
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
        if (rawBouts.isEmpty()) return@withContext emptyList()

        val oppIds = rawBouts.map { if (it.eastRikishiId == rikishiId) it.westRikishiId else it.eastRikishiId }
        val h2hMap = getBatchH2H(oppIds.map { rikishiId to it })

        // Load opponent final basho records as fallback when bout-level record_raw is absent
        val oppBashoRec = HashMap<Int, String>()
        val uniqueOpps = oppIds.distinct().filter { it > 0 }
        if (uniqueOpps.isNotEmpty()) {
            val placeholders = uniqueOpps.joinToString(",") { "?" }
            val args = Array(uniqueOpps.size + 1) { idx ->
                if (idx == 0) bashoId else uniqueOpps[idx - 1].toString()
            }
            d.rawQuery(
                "SELECT rikishi_id, record_raw FROM banzuke WHERE basho_id = ? AND rikishi_id IN ($placeholders)",
                args
            ).use { c ->
                while (c.moveToNext()) {
                    val rec = c.getString(1)
                    if (!rec.isNullOrBlank()) oppBashoRec[c.getInt(0)] = rec
                }
            }
        }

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
            val mark = when {
                didWin == true -> if (b.isFusensho) '□' else '○'
                didWin == false -> if (b.isFusensho) '■' else '●'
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
                isFusensho = b.isFusensho,
                kimariteName = b.kimariteName,
                opponentId = oppId,
                opponentRank = if (iAmEast) b.westRank else b.eastRank,
                opponentShikona = if (iAmEast) b.westShikona else b.eastShikona,
                opponentRecordRaw = (if (iAmEast) b.westRecordRaw else b.eastRecordRaw)?.ifBlank { null } ?: oppBashoRec[oppId],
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
        val d = open()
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
                        myRank = if (iAmEast) c.getString(7) else c.getString(10),
                        myShikona = (if (iAmEast) c.getString(8) else c.getString(11)) ?: "",
                        myResultMark = mark,
                        opponentId = if (iAmEast) c.getInt(9) else eId,
                        opponentRank = if (iAmEast) c.getString(10) else c.getString(7),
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

    /** Instant offline Yusho Race (優勝争い) computed directly from banzuke + torikumi up to `day`! */
    suspend fun getYushoRace(bashoId: String, day: Int, divisionCode: Int): List<YushoRaceEntry> =
        withContext(Dispatchers.IO) {
            val safeDay = day.coerceIn(1, 15)
            val cacheKey = "$bashoId:$safeDay:$divisionCode"
            synchronized(lruLock) { yushoRaceCache[cacheKey] }?.let { return@withContext it }
            val gen = cacheGeneration.get()
            val d = open()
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

            val wrestlers = LinkedHashMap<Int, WInfo>(rawWrestlers.size)
            val yokozunaIds = HashSet<Int>()
            val maegashiraIds = HashSet<Int>()
            for (w in rawWrestlers) {
                val effTier = resolveEffectiveRankTier(divisionCode, w.rankVal, w.rankName, hCutoffs)
                val dispShort = if (w.rankName == "張出") formatHaridashiRankName(divisionCode, effTier) else w.rankShort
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
            d.rawQuery(
                """
                SELECT day, east_rikishi_id, west_rikishi_id, winner_rikishi_id, is_fusensho, winner_side
                FROM torikumi
                WHERE basho_id = ? AND is_playoff = 0 AND day <= ?
                  AND division_code IN (?, ?, ?)
                """,
                arrayOf(
                    bashoId,
                    safeDay.toString(),
                    divisionCode.toString(),
                    (divisionCode - 1).coerceAtLeast(1).toString(),
                    (divisionCode + 1).coerceAtMost(6).toString()
                )
            ).use { c ->
                while (c.moveToNext()) {
                    val bDay = c.getInt(0)
                    if (bDay !in 1..safeDay) continue
                    val eId = c.getInt(1)
                    val wId = c.getInt(2)
                    val winId = if (c.isNull(3)) null else c.getInt(3)
                    val fusen = c.getInt(4) == 1
                    val wSide = c.getString(5)

                    fun record(rid: Int, oppId: Int) {
                        val arr = marks[rid] ?: return
                        if (winId == rid) {
                            val isKinboshi = divisionCode == 1 && !fusen && rid in maegashiraIds && oppId in yokozunaIds
                            arr[bDay - 1] = when {
                                isKinboshi -> '★'
                                fusen -> '□'
                                else -> '○'
                            }
                            winsMap[rid] = (winsMap[rid] ?: 0) + 1
                        } else if (winId != null) {
                            arr[bDay - 1] = if (fusen) '■' else '●'
                            lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                        } else if (wSide == "draw") {
                            arr[bDay - 1] = '△'
                        }
                    }
                    record(eId, wId)
                    record(wId, eId)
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

    suspend fun getRikishiProfile(rikishiId: Int): RikishiProfile? = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiProfileCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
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
                   sumodb_career_breakdown_json, sumodb_extra_fields_json
            FROM rikishi WHERE id = ?
            """,
            arrayOf(rikishiId.toString())
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            fun s(i: Int) = if (c.isNull(i)) null else c.getString(i)
            fun iv(i: Int) = if (c.isNull(i)) null else c.getInt(i)
            fun dv(i: Int) = if (c.isNull(i)) null else c.getDouble(i)
            RikishiProfile(
                id = iv(0) ?: rikishiId,
                nskId = iv(1),
                sumodbId = iv(2),
                sumoApiId = iv(3),
                isRetired = (iv(4) ?: 0) == 1,
                shikona = s(5) ?: "",
                shikonaKana = s(6),
                shikonaEn = s(7),
                currentRank = s(8),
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
                sumodbExtraFieldsJson = s(63)
            ).also {
                if (cacheGeneration.get() == gen) synchronized(lruLock) { rikishiProfileCache[rikishiId] = it }
            }
        }
    }

    suspend fun getRikishiBanzukeHistory(rikishiId: Int): List<BanzukeRow> = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiBanzukeCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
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
                        recordRaw = if (c.isNull(15)) null else c.getString(15),
                        wins = if (c.isNull(16)) null else c.getInt(16),
                        losses = if (c.isNull(17)) null else c.getInt(17),
                        absences = if (c.isNull(18)) null else c.getInt(18),
                        hoshiStr = if (c.isNull(19)) null else c.getString(19),
                        isNewHighestRank = !c.isNull(20) && c.getInt(20) == 1,
                        isDivisionDebut = !c.isNull(21) && c.getInt(21) == 1,
                        isRetiredAtBasho = !c.isNull(22) && c.getInt(22) == 1,
                        awardMarks = if (c.isNull(23)) null else c.getString(23),
                        prevRankJp = if (c.isNull(24)) null else c.getString(24),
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
                    val finalDebut = row.isDivisionDebut || calcDebut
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
        // Synthesize missing or fresher live hoshi_str / wins / losses from torikumi
        val liveCheckIndices = out.indices.filter { idx ->
            val r = out[idx]
            r.divisionCode in 1..6 && r.bashoId >= "195801" &&
                (r.hoshiStr.isNullOrBlank() || r.wins == null || idx == 0)
        }
        if (liveCheckIndices.isNotEmpty()) {
            val ridStr = rikishiId.toString()
            for (idx in liveCheckIndices) {
                val r = out[idx]
                val divFilterSql = if (r.divisionCode <= 2) " AND division_code = ?" else ""
                val divArgs = if (r.divisionCode <= 2) arrayOf(r.bashoId, r.divisionCode.toString()) else arrayOf(r.bashoId)
                var maxDay = 0
                var distinctDays = 0
                d.rawQuery(
                    "SELECT MAX(day), COUNT(DISTINCT CASE WHEN division_code = ${if (r.divisionCode <= 2) r.divisionCode else 1} THEN day END) " +
                        "FROM torikumi WHERE basho_id = ?$divFilterSql AND is_playoff = 0 " +
                        "AND ((winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1)",
                    divArgs
                ).use { c ->
                    if (c.moveToFirst()) {
                        if (!c.isNull(0)) maxDay = c.getInt(0).coerceIn(0, 15)
                        if (!c.isNull(1)) distinctDays = c.getInt(1)
                    }
                }
                if (maxDay <= 0) continue
                val hasContiguous = distinctDays >= maxDay
                val arr = CharArray(maxDay) { '-' }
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
                    arrayOf(r.bashoId, maxDay.toString(), ridStr, ridStr)
                ).use { c ->
                    while (c.moveToNext()) {
                        val bDay = c.getInt(0)
                        if (bDay !in 1..maxDay) continue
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
                        } else if (bDay == maxDay) {
                            undecidedOnMax = true
                        }
                    }
                }
                val curDecided = countDecidedHoshiMarks(r.hoshiStr)
                val fresher = decided > curDecided
                if (!r.hoshiStr.isNullOrBlank() && r.wins != null && !fresher) continue
                val effDays = if (undecidedOnMax) (maxDay - 1).coerceAtLeast(0) else maxDay
                val isFullBasho = hasContiguous && maxDay == 15 && !undecidedOnMax
                val abs = if (!hasContiguous) null else when {
                    r.divisionCode <= 2 -> (effDays - w - l - dr).coerceAtLeast(0)
                    isFullBasho -> (7 - w - l - dr).coerceAtLeast(0)
                    else -> 0
                }
                val rec = if (hasContiguous) formatRecordRaw(w, l, abs ?: 0, isFullBasho = isFullBasho) else null
                out[idx] = r.copy(
                    hoshiStr = if (r.hoshiStr.isNullOrBlank() || fresher) String(arr) else r.hoshiStr,
                    wins = if (hasContiguous && (r.wins == null || fresher)) w else r.wins,
                    losses = if (hasContiguous && (r.losses == null || fresher)) l else r.losses,
                    absences = if (hasContiguous && (r.absences == null || fresher)) abs else r.absences,
                    recordRaw = if (rec != null && (r.recordRaw.isNullOrBlank() || fresher)) rec else r.recordRaw
                )
            }
        }
        // Patch Kinboshi ('★') onto Makuuchi Maegashira bashos via indexed east/west UNION ALL (<2ms vs 4,920ms!)
        val maegashiraBashos = out.filter {
            !it.hoshiStr.isNullOrBlank() && banzukeRankTier(it.divisionCode, it.rankValue, it.rankName) == 5
        }.map { it.bashoId }.toHashSet()
        if (maegashiraBashos.isNotEmpty()) {
            val ridStr = rikishiId.toString()
            val kinDaysByBasho = HashMap<String, MutableSet<Int>>()
            d.rawQuery(
                """
                SELECT basho_id, day, west_rank
                FROM torikumi
                WHERE east_rikishi_id = ? AND winner_rikishi_id = ? AND division_code = 1 AND is_playoff = 0 AND is_fusensho = 0
                UNION ALL
                SELECT basho_id, day, east_rank
                FROM torikumi
                WHERE west_rikishi_id = ? AND winner_rikishi_id = ? AND division_code = 1 AND is_playoff = 0 AND is_fusensho = 0
                """,
                arrayOf(ridStr, ridStr, ridStr, ridStr)
            ).use { c ->
                while (c.moveToNext()) {
                    val bid = c.getString(0) ?: continue
                    if (bid !in maegashiraBashos) continue
                    val bDay = c.getInt(1)
                    if (bDay !in 1..15) continue
                    val oppRank = if (c.isNull(2)) null else c.getString(2)
                    if (oppRank != null && oppRank.contains("横")) {
                        kinDaysByBasho.getOrPut(bid) { HashSet() }.add(bDay)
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

    suspend fun getRikishiMeasurements(rikishiId: Int): List<MeasurementPoint> = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiMeasurementsCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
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

    suspend fun getRikishiQuestionnaire(nskId: Int): List<QuestionnaireItem> = withContext(Dispatchers.IO) {
        val d = open()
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

    suspend fun getRikishiRelated(nskId: Int): List<RelatedRikishiItem> = withContext(Dispatchers.IO) {
        val d = open()
        val out = ArrayList<RelatedRikishiItem>()
        d.rawQuery(
            """
            SELECT rr.relation_type, rr.section_title, rr.target_nsk_id, r.id AS target_rid,
                   rr.target_rank, rr.target_shikona, rr.target_info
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
                        targetInfo = c.str("target_info")
                    )
                )
            }
        }
        out
    }

    suspend fun getRikishiH2HSummary(rikishiId: Int): List<H2HOpponentSummary> = withContext(Dispatchers.IO) {
        synchronized(lruLock) { rikishiH2HSummaryCache[rikishiId] }?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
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
                WHERE east_rikishi_id = ? AND (winner_rikishi_id IS NOT NULL OR winner_side = 'draw' OR is_fusensho = 1)
                UNION ALL
                SELECT east_rikishi_id AS opp_id, basho_id,
                       CASE WHEN winner_rikishi_id = ? THEN 1 ELSE 0 END AS is_win,
                       CASE WHEN winner_rikishi_id = east_rikishi_id THEN 1 ELSE 0 END AS is_loss
                FROM torikumi
                WHERE west_rikishi_id = ? AND (winner_rikishi_id IS NOT NULL OR winner_side = 'draw' OR is_fusensho = 1)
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

    suspend fun getRikishiH2HBouts(ridA: Int, ridB: Int): List<TorikumiBout> = withContext(Dispatchers.IO) {
        val d = open()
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

    /** Single-pass indexed UNION ALL aggregating both winning & losing kimarite stats at once. */
    suspend fun getRikishiKimariteStatsPair(rikishiId: Int): Pair<List<KimariteCountStat>, List<KimariteCountStat>> =
        withContext(Dispatchers.IO) {
            synchronized(lruLock) { rikishiKimaritePairCache[rikishiId] }?.let { return@withContext it }
            val gen = cacheGeneration.get()
            val d = open()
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
                .sortedByDescending { it.count }
            val losses = lossAgg.entries
                .map { KimariteCountStat(it.key, it.value.first, it.value.second) }
                .sortedByDescending { it.count }
            Pair(wins, losses).also {
                if (cacheGeneration.get() == gen) synchronized(lruLock) { rikishiKimaritePairCache[rikishiId] = it }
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
        val heyaNorm: String,
        val birthplaceTrim: String,
        val universityTrim: String,
        val rankTierMask: Int,
        val highestRankTier: Int,
        val searchBlob: String,
        val debutBasho: String?,
        val intaiBasho: String?,
        val careerBashoCount: Int?,
        val makuuchiBashoCount: Int?,
        val sanshoTotal: Int,
        val kinboshiCount: Int?,
        val junYushoMakuuchi: Int?
    ) {
        fun toRankTierEntry(): RikishiRankTierEntry = RikishiRankTierEntry(
            summary = summary,
            bestRankLabel = summary.highestRank,
            debutBasho = debutBasho,
            intaiBasho = intaiBasho,
            careerBashoCount = careerBashoCount,
            makuuchiBashoCount = makuuchiBashoCount,
            sanshoTotal = sanshoTotal,
            kinboshiCount = kinboshiCount,
            junYushoMakuuchi = junYushoMakuuchi
        )
    }

    private class RikishiSearchIndex(
        val defaultSorted: List<IndexedRikishi>,
        val filterOptions: SearchFilterOptions
    ) {
        // Secondary sort orders are computed lazily on first use (cuts initial index build sorting work by 75%)
        val makuuchiSorted: List<IndexedRikishi> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            defaultSorted.sortedWith(
                Comparator { a, b ->
                    val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                    if (m != 0) return@Comparator m
                    val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                    if (cw != 0) return@Comparator cw
                    a.summary.id - b.summary.id
                }
            )
        }
        val careerSorted: List<IndexedRikishi> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            defaultSorted.sortedWith(
                Comparator { a, b ->
                    val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                    if (cw != 0) return@Comparator cw
                    val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                    if (m != 0) return@Comparator m
                    a.summary.id - b.summary.id
                }
            )
        }
        val yushoSorted: List<IndexedRikishi> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            defaultSorted.sortedWith(
                Comparator { a, b ->
                    val y = (b.summary.yushoMakuuchi ?: -1) - (a.summary.yushoMakuuchi ?: -1)
                    if (y != 0) return@Comparator y
                    val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                    if (m != 0) return@Comparator m
                    a.summary.id - b.summary.id
                }
            )
        }
    }

    companion object {
        const val REQUIRED_DB_SCHEMA_VERSION = 1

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
            if (maxDecidedDay <= 0) return null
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
                                if (winId != null) divPoFinalWinner = winId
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
                    } else if (leaders.size > 1 && divPoDecided > 0 && divPoUndecided == 0 && divPoFinalWinner != null) {
                        for (rid in leaders) {
                            awardPrefixByRid[rid] = if (rid == divPoFinalWinner) "優" else "同"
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
        internal fun recomputeBanzukeFromTorikumi(d: SQLiteDatabase, bashoId: String) {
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
            if (maxDecidedDay <= 0) return

            data class BzMeta(val rid: Int, val div: Int, val existingHoshi: String?, val existingWins: Int?, val existingAward: String?)
            val byRid = HashMap<Int, BzMeta>(700)
            val ridsByDiv = Array(7) { ArrayList<Int>() }
            d.rawQuery(
                "SELECT rikishi_id, division_code, hoshi_str, wins, award_marks FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6",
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
                        existingAward = if (c.isNull(4)) null else c.getString(4)
                    )
                    byRid[rid] = meta
                    ridsByDiv[div].add(rid)
                }
            }
            if (byRid.isEmpty()) return

            val marks = HashMap<Int, CharArray>(byRid.size)
            val winsMap = HashMap<Int, Int>(byRid.size)
            val lossesMap = HashMap<Int, Int>(byRid.size)
            val drawsMap = HashMap<Int, Int>(byRid.size)
            val decidedMap = HashMap<Int, Int>(byRid.size)
            val undecidedOnDivMax = HashSet<Int>()
            for ((rid, meta) in byRid) {
                val targetDay = if (meta.div <= 2) divMaxDecidedDay[meta.div] else maxDecidedDay
                marks[rid] = CharArray(targetDay.coerceAtLeast(0)) { '-' }
            }

            var makuuchiDay15Decided = 0
            var makuuchiDay15Undecided = 0
            val divUndecidedReg = IntArray(7)
            val divPoDecided = IntArray(7)
            val divPoUndecided = IntArray(7)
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
                                if (winId != null) divPoFinalWinner[bDiv] = winId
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
                        } else if (bDay == arr.size) {
                            undecidedOnDivMax.add(rid)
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
                    } else if (leaders.size > 1 && divPoDecided[div] > 0 && divPoUndecided[div] == 0 && divPoFinalWinner[div] != null) {
                        val champ = divPoFinalWinner[div]
                        for (rid in leaders) {
                            awardPrefixByRid[rid] = if (rid == champ) "優" else "同"
                        }
                    }
                }
            }

            for ((rid, meta) in byRid) {
                val targetDay = if (meta.div <= 2) divMaxDecidedDay[meta.div] else maxDecidedDay
                if (targetDay <= 0) continue
                val hasContiguousDays = if (meta.div <= 2) {
                    divDistinctDays[meta.div] >= targetDay
                } else {
                    makuuchiContiguous && divMaxDecidedDay[1] >= targetDay
                }
                val w = winsMap[rid] ?: 0
                val l = lossesMap[rid] ?: 0
                val dr = drawsMap[rid] ?: 0
                val dec = decidedMap[rid] ?: 0
                val effDays = if (rid in undecidedOnDivMax) (targetDay - 1).coerceAtLeast(0) else targetDay
                val divFinished = makuuchiFinished && divUndecidedReg[meta.div] == 0
                val abs = when {
                    meta.div <= 2 -> (effDays - w - l - dr).coerceAtLeast(0)
                    divFinished -> (7 - w - l - dr).coerceAtLeast(0)
                    else -> 0
                }
                val newHoshi = String(marks[rid] ?: CharArray(0))
                val existingDec = countDecidedHoshiMarks(meta.existingHoshi)
                val shouldUpdateHoshi = meta.existingHoshi.isNullOrBlank() || dec > existingDec || (hasContiguousDays && (meta.existingWins == null || dec >= existingDec))
                val prefix = awardPrefixByRid[rid]
                val mergedAward = if (prefix != null) mergeAwardPrefix(meta.existingAward, prefix) else null

                if (!hasContiguousDays) {
                    if (shouldUpdateHoshi && newHoshi.isNotEmpty()) {
                        d.execSQL(
                            "UPDATE banzuke SET hoshi_str = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(newHoshi, bashoId, rid)
                        )
                    }
                    continue
                }

                if (shouldUpdateHoshi && mergedAward != null) {
                    val rec = formatRecordRaw(w, l, abs, isFullBasho = divFinished)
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
                } else if (shouldUpdateHoshi) {
                    val rec = formatRecordRaw(w, l, abs, isFullBasho = divFinished)
                    d.execSQL(
                        """
                        UPDATE banzuke
                        SET wins = ?, losses = ?, absences = ?, hoshi_str = ?,
                            record_raw = COALESCE(?, record_raw)
                        WHERE basho_id = ? AND rikishi_id = ?
                        """.trimIndent(),
                        arrayOf<Any?>(w, l, abs, newHoshi, rec, bashoId, rid)
                    )
                } else if (mergedAward != null && mergedAward != meta.existingAward) {
                    d.execSQL(
                        "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                        arrayOf<Any>(mergedAward, bashoId, rid)
                    )
                }
            }
        }

        internal fun isTsukedashiRank(rankName: String): Boolean = rankName.contains("付出")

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

        private const val BANZUKE_HISTORY_STATS_SQL = """
            WITH cur AS (
                SELECT rikishi_id FROM banzuke WHERE basho_id = ? AND division_code = ?
            ),
            hist AS (
                SELECT
                    b.rikishi_id,
                    b.basho_id,
                    b.division_code,
                    b.side,
                    b.rank_name,
                    b.rank_value,
                    CASE
                        WHEN b.rank_name = '番付外' OR b.rank_value >= 1200 THEN 12
                        WHEN b.division_code = 1 AND b.rank_name = '張出' AND b.rank_value BETWEEN 501 AND 599 THEN
                            COALESCE(
                                (SELECT CASE
                                    WHEN (b.rank_value - 500) < COALESCE(
                                        MIN(CASE WHEN s.rank_value BETWEEN 200 AND 299 THEN s.rank_value % 100 END),
                                        MIN(CASE WHEN s.rank_value BETWEEN 300 AND 399 THEN s.rank_value % 100 END)
                                    ) THEN 1
                                    WHEN (b.rank_value - 500) < MIN(CASE WHEN s.rank_value BETWEEN 300 AND 399 THEN s.rank_value % 100 END) THEN 2
                                    WHEN (b.rank_value - 500) < MIN(CASE WHEN s.rank_value BETWEEN 400 AND 499 THEN s.rank_value % 100 END) THEN 3
                                    WHEN (b.rank_value - 500) <= MAX(CASE WHEN s.rank_value BETWEEN 400 AND 499 THEN s.rank_value % 100 END) + 1 THEN 4
                                    ELSE 5
                                 END
                                 FROM banzuke s
                                 WHERE s.basho_id = b.basho_id AND s.division_code = 1 AND s.rank_value < 500),
                                5
                            )
                        WHEN b.division_code = 1 AND (b.rank_value < 200 OR b.rank_name LIKE '%横%') THEN 1
                        WHEN b.division_code = 1 AND (b.rank_value < 300 OR b.rank_name LIKE '%大関%') THEN 2
                        WHEN b.division_code = 1 AND (b.rank_value < 400 OR b.rank_name LIKE '%関脇%') THEN 3
                        WHEN b.division_code = 1 AND (b.rank_value < 500 OR b.rank_name LIKE '%小結%') THEN 4
                        WHEN b.division_code = 1 THEN 5
                        WHEN b.division_code BETWEEN 2 AND 6 THEN b.division_code + 4
                        WHEN b.division_code = 7 THEN 11
                        ELSE 12
                    END AS tier
                FROM banzuke b
                JOIN cur ON cur.rikishi_id = b.rikishi_id
                WHERE b.basho_id < ?
            ),
            hist_norm AS (
                SELECT
                    rikishi_id,
                    basho_id,
                    side,
                    rank_value,
                    tier,
                    CASE
                        WHEN division_code > 6 OR rank_value IS NULL OR tier > 10 THEN 99999
                        WHEN tier BETWEEN 1 AND 4 THEN tier * 1000
                        WHEN tier = 5 AND rank_name = '張出' AND rank_value BETWEEN 501 AND 599 THEN
                            5000 + MAX(1, (rank_value - 500) - COALESCE(
                                (SELECT MAX(s.rank_value % 100) FROM banzuke s WHERE s.basho_id = hist.basho_id AND s.division_code = 1 AND s.rank_value BETWEEN 400 AND 499),
                                0
                            ))
                        WHEN tier = 5 THEN 5000 + MAX(1, rank_value - 500)
                        WHEN rank_name LIKE '%最下位格付出%' THEN
                            CASE WHEN division_code = 3 THEN 7061 WHEN division_code = 4 THEN 8091 ELSE tier * 1000 + 99 END
                        WHEN rank_name LIKE '%百枚目格付出%' AND division_code = 4 THEN 8100
                        WHEN rank_name LIKE '%付出%' AND division_code IN (3, 4) AND rank_value < (division_code + 4) * 100 THEN
                            tier * 1000 + (rank_value % 100)
                        WHEN division_code = 2 AND rank_value >= 700 THEN
                            6000 + COALESCE(NULLIF(CAST(REPLACE(REPLACE(rank_name, '十両', ''), '枚目', '') AS INTEGER), 0), 14)
                        WHEN division_code BETWEEN 2 AND 6 AND rank_value > (division_code + 4) * 100 THEN
                            tier * 1000 + (rank_value - (division_code + 4) * 100)
                        WHEN division_code BETWEEN 2 AND 6 THEN
                            tier * 1000 + COALESCE(NULLIF(CAST(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(rank_name, '十両', ''), '幕下', ''), '三段目', ''), '序二段', ''), '序ノ口', ''), '枚目', '') AS INTEGER), 0), 99)
                        ELSE 99999
                    END AS norm_rv
                FROM hist
            )
            SELECT
                rikishi_id,
                MIN(CASE WHEN tier <= 10 THEN norm_rv END) AS min_norm_rv,
                MIN(CASE WHEN tier <= 10 THEN tier END) AS min_tier,
                MAX(
                    basho_id || ':' ||
                    CASE WHEN tier < 10 THEN '0' || tier ELSE '' || tier END || ':' ||
                    COALESCE(rank_value, 99999) || ':' ||
                    CASE side WHEN 'east' THEN '0' WHEN 'west' THEN '1' ELSE '2' END || ':' ||
                    norm_rv
                ) AS last_packed
            FROM hist_norm
            GROUP BY rikishi_id
        """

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
                if (cp == ' '.code || cp == '\u3000'.code || cp == '\t'.code) continue
                val mapped = when {
                    cp in 0x30A1..0x30F6 -> cp - 0x60 // Katakana -> Hiragana
                    cp in 'A'.code..'Z'.code -> cp + 32 // ASCII lowercase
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
            val s = (hrSumodb ?: hrOfficial).orEmpty()
            if (s.isEmpty() || s.contains("前相撲") || s.contains("番付外")) return 0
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
            val s1 = hrSumodb.orEmpty()
            val s2 = hrOfficial.orEmpty()
            if (s1.isEmpty() && s2.isEmpty()) return 0
            var mask = 0
            if (s1.contains("横綱") || s2.contains("横綱")) mask = mask or (1 shl 0)
            if (s1.contains("大関") || s2.contains("大関")) mask = mask or (1 shl 1)
            if (s1.contains("関脇") || s2.contains("関脇")) mask = mask or (1 shl 2)
            if (s1.contains("小結") || s2.contains("小結")) mask = mask or (1 shl 3)
            val isMaezumo = s1.contains("前相撲") || s2.contains("前相撲")
            if (!isMaezumo && (
                    s1.contains("前頭") || s2.contains("前頭") ||
                    s1.startsWith("前") || s1.startsWith("東前") || s1.startsWith("西前") ||
                    s2.startsWith("前") || s2.startsWith("東前") || s2.startsWith("西前")
                )
            ) {
                mask = mask or (1 shl 4)
            }
            if (s1.contains("十両") || s2.contains("十両")) mask = mask or (1 shl 5)
            if (s1.contains("幕下") || s2.contains("幕下")) mask = mask or (1 shl 6)
            if (s1.contains("三段目") || s2.contains("三段目")) mask = mask or (1 shl 7)
            if (s1.contains("序二段") || s2.contains("序二段")) mask = mask or (1 shl 8)
            if (s1.contains("序ノ口") || s2.contains("序ノ口") || s1.contains("序の口") || s2.contains("序の口")) {
                mask = mask or (1 shl 9)
            }
            return mask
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
            val d = open()
            // Load structured shikona change history in one slim scan so renamed wrestlers remain searchable by old shikona
            val kaimeiNamesByRid = HashMap<Int, ArrayList<String>>(512)
            runCatching {
                d.rawQuery(
                    "SELECT rikishi_id, shikona_jp, shikona_kana, old_shikona_jp FROM rikishi_shikona_history",
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val rid = c.getInt(0)
                        val bucket = kaimeiNamesByRid.getOrPut(rid) { ArrayList(3) }
                        for (ci in 1..3) {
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
                       shukun_count, kanto_count, gino_count, kinboshi_count, jun_yusho_makuuchi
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

                    val isActive = !isRetired && !currentRank.isNullOrBlank()
                    val heyaTrim = heyaName?.trim().orEmpty()
                    val heyaNorm = heyaTrim.removeSuffix("部屋")
                    if (heyaNorm.isNotEmpty() && heyaNorm != "-" && !heyaNorm[0].isDigit()) {
                        heyaCounts[heyaNorm] = (heyaCounts[heyaNorm] ?: 0) + 1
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
                            blobSb.append('|')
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
                    entries.add(
                        IndexedRikishi(
                            summary = summary,
                            isActive = isActive,
                            heyaNorm = heyaNorm,
                            birthplaceTrim = bpTrim,
                            universityTrim = uniTrim,
                            rankTierMask = computeRankTierMask(hrSumodb, hrOfficial),
                            highestRankTier = computePrimaryRankTier(hrSumodb, hrOfficial),
                            searchBlob = blobSb.toString(),
                            debutBasho = debutBasho,
                            intaiBasho = intaiBasho,
                            careerBashoCount = careerBashoCount,
                            makuuchiBashoCount = makuuchiBashoCount,
                            sanshoTotal = shukun + kanto + gino,
                            kinboshiCount = kinboshiCount,
                            junYushoMakuuchi = junYushoMakuuchi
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
            searchFilterCache = filterOpts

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

        // Fast path 2: reuse cached filtered list for instant O(pageSize) pagination!
        val filterKey = SearchFilterKey(query.trim(), retiredFilter, heyaFilter, bpFilter, highestRankTier?.trim(), uniFilter, sortMode)
        val matchedList = lastSearchFilterCache?.takeIf { it.first == filterKey }?.second ?: run {
            val filtered = ArrayList<IndexedRikishi>(256)
            for (i in 0 until source.size) {
                val item = source[i]
                if (retiredFilter == 1 && !item.isActive) continue
                if (retiredFilter == 2 && item.isActive) continue
                if (heyaFilter != null) {
                    val hLatest = if ('→' in item.heyaNorm) {
                        item.heyaNorm.substringAfterLast('→').trim().removeSuffix("部屋")
                    } else item.heyaNorm
                    if (item.heyaNorm != heyaFilter && hLatest != heyaFilter) continue
                }
                if (bpFilter != null) {
                    val bp = item.birthplaceTrim
                    val bpLatest = if ('→' in bp) bp.substringAfterLast('→').trim() else bp
                    if (!bp.startsWith(bpFilter) && !bpLatest.startsWith(bpFilter)) continue
                }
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
            lastSearchFilterCache = filterKey to filtered
            filtered
        }
        val total = matchedList.size
        val from = offset.coerceAtMost(total)
        val to = (offset + limit).coerceAtMost(total)
        val page = ArrayList<RikishiSummary>((to - from).coerceAtLeast(0))
        for (i in from until to) page.add(matchedList[i].summary)
        return SearchRikishiPage(page, total)
    }

    /** Instant synchronous peek when in-memory search index is warm (frame-0 zero-flicker render). */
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
        return querySearchIndex(idx, query, retiredFilter, heya, birthplace, highestRankTier, university, sortMode, limit, offset)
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
        val d = open()
        val out = ArrayList<HeyaItem>()
        d.rawQuery(
            """
            SELECT h.heya_id, h.name, h.short_name, h.postal_code, h.address, h.area_group,
                   (SELECT COUNT(*) FROM heya_rikishi_roster r WHERE r.heya_id = h.heya_id) AS rk_cnt,
                   (SELECT COUNT(*) FROM heya_staff s WHERE s.heya_id = h.heya_id) AS st_cnt,
                   (SELECT COUNT(*) FROM heya_rikishi_roster r WHERE r.heya_id = h.heya_id AND r.division_code IN (1, 2)) AS sek_cnt
            FROM heya h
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

    suspend fun getHeyaDetail(heyaId: Int): Triple<HeyaItem?, List<HeyaStaffItem>, List<HeyaRosterItem>> =
        withContext(Dispatchers.IO) {
            synchronized(lruLock) { heyaDetailCache[heyaId] }?.let { return@withContext it }
            val gen = cacheGeneration.get()
            val d = open()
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
                       hr.shikona_kana, r.thumb_local_path
                FROM heya_rikishi_roster hr
                LEFT JOIN rikishi r ON r.nsk_id = hr.nsk_id
                WHERE hr.heya_id = ?
                ORDER BY hr.sort_order ASC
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
                            thumbLocalPath = c.str("thumb_local_path")
                        )
                    )
                }
            }
            Triple(heya?.copy(activeRikishiCount = roster.size, staffCount = staff.size), staff, roster).also {
                if (cacheGeneration.get() == gen) synchronized(lruLock) { heyaDetailCache[heyaId] = it }
            }
        }

    suspend fun getAllKimarite(): List<KimariteItem> = withContext(Dispatchers.IO) {
        kimariteListCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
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

    suspend fun getKimariteExtras(detailId: Int): Pair<List<KimariteLeaderItem>, List<KimariteRareItem>> =
        withContext(Dispatchers.IO) {
            val d = open()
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

    suspend fun getRekidaiList(roleType: String): List<RekidaiItem> = withContext(Dispatchers.IO) {
        rekidaiCache[roleType]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        val out = ArrayList<RekidaiItem>(80)
        d.rawQuery(
            """
            SELECT profile_id, role_type, list_order, generation, generation_label, era_group,
                   shikona, shikona_kana, real_name, heya_name, tenure_raw, birth_date_raw,
                   shusshin, height_cm, weight_kg, tokuiwaza, thumb_local_path, photo_local_path,
                   yusho_makuuchi, career_record_raw, makuuchi_record_raw, debut_raw, intai_raw,
                   linked_rikishi_id
            FROM rekidai_yokozuna_ozeki
            WHERE role_type = ?
            ORDER BY list_order DESC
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

    suspend fun getAllTimeYusho(divisionCode: Int = 1): List<AllTimeYushoRow> = withContext(Dispatchers.IO) {
        allTimeYushoCache[divisionCode]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        val out = ArrayList<AllTimeYushoRow>(640)
        d.rawQuery(
            """
            SELECT y.basho_id, y.basho_label, y.division_code, y.division_name, y.rikishi_id,
                   y.rank_jp, y.shikona, y.yusho_count_note, y.record_raw, y.has_playoff,
                   r.heya_name, r.shusshin,
                   COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
            FROM all_time_yusho y
            LEFT JOIN rikishi r ON r.id = y.rikishi_id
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
                        rankJp = if (c.isNull(5)) null else c.getString(5),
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

    suspend fun getAllTimeYushoAllDivisions(): List<AllTimeYushoRow> = withContext(Dispatchers.IO) {
        allTimeYushoCache[0]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        val out = ArrayList<AllTimeYushoRow>(3250)
        d.rawQuery(
            """
            SELECT y.basho_id, y.basho_label, y.division_code, y.division_name, y.rikishi_id,
                   y.rank_jp, y.shikona, y.yusho_count_note, y.record_raw, y.has_playoff,
                   r.heya_name
            FROM all_time_yusho y
            LEFT JOIN rikishi r ON r.id = y.rikishi_id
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
                        rankJp = if (c.isNull(5)) null else c.getString(5),
                        shikona = if (c.isNull(6)) "" else c.getString(6) ?: "",
                        countNote = if (c.isNull(7)) null else c.getString(7),
                        recordRaw = if (c.isNull(8)) null else c.getString(8),
                        hasPlayoff = !c.isNull(9) && c.getInt(9) == 1,
                        heyaName = if (c.isNull(10)) null else c.getString(10)
                    )
                )
            }
        }
        if (cacheGeneration.get() == gen) allTimeYushoCache[0] = out
        out
    }

    suspend fun getAllTimeSansho(): List<AllTimeSanshoRow> = withContext(Dispatchers.IO) {
        allTimeSanshoCache?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val d = open()
        val out = ArrayList<AllTimeSanshoRow>(1400)
        d.rawQuery(
            """
            SELECT s.basho_id, s.basho_label, s.award_name, s.rikishi_id, s.rank_jp, s.shikona,
                   s.award_count_note, r.heya_name
            FROM all_time_sansho s
            LEFT JOIN rikishi r ON r.id = s.rikishi_id
            ORDER BY s.basho_id DESC, s.award_name ASC, s.sort_order ASC
            """,
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    AllTimeSanshoRow(
                        if (c.isNull(0)) "" else c.getString(0) ?: "",
                        if (c.isNull(1)) "" else c.getString(1) ?: "",
                        if (c.isNull(2)) "" else c.getString(2) ?: "",
                        if (c.isNull(3)) null else c.getInt(3),
                        if (c.isNull(4)) null else c.getString(4),
                        if (c.isNull(5)) "" else c.getString(5) ?: "",
                        if (c.isNull(6)) null else c.getString(6),
                        if (c.isNull(7)) null else c.getString(7)
                    )
                )
            }
        }
        if (cacheGeneration.get() == gen) allTimeSanshoCache = out
        out
    }

    /** Recent Makuuchi/Juryo bouts decided by a specific kimarite (for KimariteDetailScreen). */
    suspend fun getRecentBoutsByKimarite(kimariteName: String, limit: Int = 30): List<TorikumiBout> =
        withContext(Dispatchers.IO) {
            val d = open()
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

    private fun computeSekitoriTierFromIndex(index: RikishiSearchIndex, tier: Int): List<RikishiRankTierEntry> {
        // Every Sekitori (横綱..十両, tier 1..6) already has highest_rank populated in rikishi:
        // pure O(N) in-memory filter over pre-sorted defaultSorted (<1ms, zero SQL!).
        val matched = ArrayList<IndexedRikishi>(if (tier <= 4) 240 else 1300)
        for (item in index.defaultSorted) {
            if (item.highestRankTier == tier) matched.add(item)
        }
        return matched.map { it.toRankTierEntry() }
    }

    /**
     * All-time rikishi list grouped by highest rank tier 1..10 (横綱..序ノ口, matching SumoDB Rikishi_stat?kaku=1..10).
     *  - Tiers 1..6 (横綱..十両): served in <1ms directly from in-memory RikishiSearchIndex (zero SQL!).
     *  - Tiers 7..10 (幕下..序ノ口): scans ONLY the tiny covering index idx_banzuke_div (no 120MB table scan)
     *    and joins in RAM with RikishiSearchIndex (~5x faster than full banzuke scan).
     */
    suspend fun getRikishiByHighestRankTier(tier: Int): List<RikishiRankTierEntry> = withContext(Dispatchers.IO) {
        rankTierCache[tier]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        if (tier in 1..6) {
            val idx = ensureSearchIndex()
            return@withContext computeSekitoriTierFromIndex(idx, tier).also {
                if (cacheGeneration.get() == gen) rankTierCache[tier] = it
            }
        }
        synchronized(rankTierLock) {
            rankTierCache[tier]?.let { return@withContext it }
            val genInner = cacheGeneration.get()
            val idx = ensureSearchIndex()
            val d = open()
            // Covering index scan on idx_banzuke_div(basho_id, division_code, rank_order) + WITHOUT ROWID PK(basho_id, rikishi_id)
            // avoids touching the ~120MB banzuke data pages while filling lower-division best tiers & last_basho.
            val bBestTier = HashMap<Int, Int>(12000)
            val bLastBasho = HashMap<Int, String>(12000)
            try {
                d.rawQuery(
                    """
                    SELECT rikishi_id, MIN(division_code), MAX(basho_id)
                    FROM banzuke INDEXED BY idx_banzuke_div
                    WHERE division_code BETWEEN 3 AND 6
                    GROUP BY +rikishi_id
                    """,
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val rid = c.getInt(0)
                        val minDiv = c.getInt(1)
                        val lastB = if (c.isNull(2)) "" else c.getString(2).orEmpty()
                        if (minDiv in 3..6) {
                            bBestTier[rid] = minDiv + 4 // div 3..6 -> tier 7..10
                            bLastBasho[rid] = lastB
                        }
                    }
                }
            } catch (_: Exception) {
                // Fallback without INDEXED BY hint in case a custom DB omits idx_banzuke_div
                d.rawQuery(
                    """
                    SELECT rikishi_id, MIN(division_code), MAX(basho_id)
                    FROM banzuke
                    WHERE division_code BETWEEN 3 AND 6
                    GROUP BY +rikishi_id
                    """,
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val rid = c.getInt(0)
                        val minDiv = c.getInt(1)
                        val lastB = if (c.isNull(2)) "" else c.getString(2).orEmpty()
                        if (minDiv in 3..6) {
                            bBestTier[rid] = minDiv + 4
                            bLastBasho[rid] = lastB
                        }
                    }
                }
            }

            val rawBuckets = (7..10).associateWith { ArrayList<Pair<IndexedRikishi, String>>(2500) }
            for (item in idx.defaultSorted) {
                val hrTier = item.highestRankTier
                if (hrTier in 1..6) continue
                val bTier = bBestTier[item.summary.id]
                val bestTier = when {
                    hrTier in 7..10 && bTier != null -> minOf(hrTier, bTier)
                    hrTier in 7..10 -> hrTier
                    bTier != null -> bTier
                    else -> 0
                }
                if (bestTier in 7..10) {
                    val lastB = bLastBasho[item.summary.id] ?: item.intaiBasho ?: item.debutBasho ?: ""
                    rawBuckets[bestTier]?.add(item to lastB)
                }
            }
            val cmp = Comparator<Pair<IndexedRikishi, String>> { p1, p2 ->
                val a = p1.first
                val b = p2.first
                val act = (if (a.isActive) 0 else 1) - (if (b.isActive) 0 else 1)
                if (act != 0) return@Comparator act
                val y = (b.summary.yushoMakuuchi ?: -1) - (a.summary.yushoMakuuchi ?: -1)
                if (y != 0) return@Comparator y
                val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                if (m != 0) return@Comparator m
                val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                if (cw != 0) return@Comparator cw
                val lb = p2.second.compareTo(p1.second)
                if (lb != 0) return@Comparator lb
                a.summary.id - b.summary.id
            }
            var requested: List<RikishiRankTierEntry> = emptyList()
            rawBuckets.forEach { (k, list) ->
                list.sortWith(cmp)
                val mapped = list.map { it.first.toRankTierEntry() }
                if (k == tier) requested = mapped
                if (cacheGeneration.get() == genInner) rankTierCache[k] = mapped
            }
            requested
        }
    }

    private fun computeRecordsFromIndex(index: RikishiSearchIndex, mode: String): List<RikishiRankTierEntry> {
        // Filter positive entries BEFORE sorting so Top-100 leaderboards never trigger unnecessary full 12,794-item sorts
        return when (mode) {
            "makuuchi" -> index.defaultSorted
                .filter { (it.summary.makuuchiWins ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.summary.makuuchiWins ?: 0 }
                        .thenByDescending { it.summary.careerWins ?: 0 }
                        .thenBy { it.summary.id }
                )
                .take(100)
                .map { it.toRankTierEntry() }
            "yusho" -> index.defaultSorted
                .filter { (it.summary.yushoMakuuchi ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.summary.yushoMakuuchi ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                        .thenBy { it.summary.id }
                )
                .take(100)
                .map { it.toRankTierEntry() }
            "career" -> index.careerSorted
                .asSequence()
                .filter { (it.summary.careerWins ?: 0) > 0 }
                .take(100)
                .map { it.toRankTierEntry() }
                .toList()
            "jun_yusho" -> index.defaultSorted
                .filter { (it.junYushoMakuuchi ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.junYushoMakuuchi ?: 0 }
                        .thenByDescending { it.summary.yushoMakuuchi ?: 0 }
                )
                .take(100)
                .map { it.toRankTierEntry() }
            "sansho" -> index.defaultSorted
                .filter { it.sanshoTotal > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.sanshoTotal }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                )
                .take(100)
                .map { it.toRankTierEntry() }
            "kinboshi" -> index.defaultSorted
                .filter { (it.kinboshiCount ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.kinboshiCount ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                )
                .take(100)
                .map { it.toRankTierEntry() }
            "makuuchi_basho" -> index.defaultSorted
                .filter { (it.makuuchiBashoCount ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.makuuchiBashoCount ?: 0 }
                        .thenByDescending { it.summary.makuuchiWins ?: 0 }
                )
                .take(100)
                .map { it.toRankTierEntry() }
            "career_basho" -> index.defaultSorted
                .filter { (it.careerBashoCount ?: 0) > 0 }
                .sortedWith(
                    compareByDescending<IndexedRikishi> { it.careerBashoCount ?: 0 }
                        .thenByDescending { it.summary.careerWins ?: 0 }
                )
                .take(100)
                .map { it.toRankTierEntry() }
            else -> index.careerSorted
                .asSequence()
                .filter { (it.summary.careerWins ?: 0) > 0 }
                .take(100)
                .map { it.toRankTierEntry() }
                .toList()
        }
    }

    /** Serves all 8 records leaderboards directly from the in-memory RikishiSearchIndex (<1ms, zero SQL!). */
    suspend fun getRecordsLeaderboard(mode: String): List<RikishiRankTierEntry> = withContext(Dispatchers.IO) {
        recordsCache[mode]?.let { return@withContext it }
        val gen = cacheGeneration.get()
        val idx = ensureSearchIndex()
        computeRecordsFromIndex(idx, mode).also { if (cacheGeneration.get() == gen) recordsCache[mode] = it }
    }
}
