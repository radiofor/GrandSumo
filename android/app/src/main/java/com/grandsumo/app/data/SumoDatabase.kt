package com.grandsumo.app.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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

    private val rankTierCache = ConcurrentHashMap<Int, List<RikishiRankTierEntry>>()
    private val recordsCache = ConcurrentHashMap<String, List<RikishiRankTierEntry>>()
    private val imageFileCache = ConcurrentHashMap<String, File>()
    private val missingImageSentinel = File("")

    @Volatile
    private var searchFilterCache: SearchFilterOptions? = null

    @Volatile
    private var rikishiSearchIndexCache: RikishiSearchIndex? = null

    private val searchIndexLock = Any()

    @Volatile
    private var overviewStatsCache: DbOverviewStats? = null

    @Volatile
    private var heyaIdByNameCache: Map<String, Int>? = null

    @Volatile
    private var kimariteIdxByNameCache: Map<String, Int>? = null

    @Volatile
    private var allBashosCache: List<BashoItem>? = null

    @Volatile
    private var homeDigestCache: Pair<String, HomeBashoDigest>? = null

    @Volatile
    private var heyaListCache: List<HeyaItem>? = null

    @Volatile
    private var kimariteListCache: List<KimariteItem>? = null

    fun peekAllBashos(): List<BashoItem> = allBashosCache ?: emptyList()
    fun peekHomeDigest(bashoId: String? = null): HomeBashoDigest? {
        val pair = homeDigestCache ?: return null
        return if (bashoId == null || pair.first == bashoId) pair.second else null
    }
    fun peekOverviewStats(): DbOverviewStats? = overviewStatsCache
    fun peekSearchFilterOptions(): SearchFilterOptions? = searchFilterCache ?: rikishiSearchIndexCache?.filterOptions
    fun isSearchIndexReady(): Boolean = rikishiSearchIndexCache != null
    fun peekAllHeya(): List<HeyaItem> = heyaListCache ?: emptyList()
    fun peekAllKimarite(): List<KimariteItem> = kimariteListCache ?: emptyList()
    fun peekRecordsLeaderboard(mode: String): List<RikishiRankTierEntry> = recordsCache[mode] ?: emptyList()
    fun peekRikishiByHighestRankTier(tier: Int): List<RikishiRankTierEntry>? = rankTierCache[tier]

    fun clearImagePathCache() {
        imageFileCache.clear()
    }

    fun invalidateCaches() {
        allBashosCache = null
        homeDigestCache = null
        overviewStatsCache = null
        heyaListCache = null
        kimariteListCache = null
        searchFilterCache = null
        rikishiSearchIndexCache = null
        heyaIdByNameCache = null
        kimariteIdxByNameCache = null
        rankTierCache.clear()
        recordsCache.clear()
        imageFileCache.clear()
    }

    /** Pre-warms lightweight core metadata caches in background so tab switches render on frame 0. */
    suspend fun warmUpCoreCaches() = withContext(Dispatchers.IO) {
        try {
            val bashos = getAllBashos()
            bashos.firstOrNull()?.bashoId?.let { latest ->
                getHomeBashoDigest(latest)
            }
            val heyas = getAllHeya()
            if (heyas.isNotEmpty() && heyaIdByNameCache == null) {
                heyaIdByNameCache = buildMap {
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
                kimariteIdxByNameCache = buildMap {
                    for (k in kims) {
                        val n = k.name.trim()
                        if (n.isNotEmpty()) put(n, k.sekitorikunIdx)
                    }
                }
            }
            // Build the ~1.4MB in-memory search index + filter options in one single slim scan (~50ms)
            ensureSearchIndex()
            // Run secondary torikumi/yusho index creation quietly in background so open() never blocks
            ensureRuntimeIndexes(open())
        } catch (_: Exception) {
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

    /** Fast cached lookup from stable name (e.g. "二所ノ関" or "二所ノ関部屋") to official active heya_id. */
    fun resolveHeyaIdSync(heyaName: String?): Int? {
        val clean = heyaName?.trim()?.removeSuffix("部屋")?.ifBlank { null } ?: return null
        val map = heyaIdByNameCache ?: synchronized(this) {
            heyaIdByNameCache ?: run {
                val built = HashMap<String, Int>()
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

    /** Fast cached lookup from kimarite name (e.g. "寄り切り") to kimarite.sekitorikun_idx. */
    fun resolveKimariteIdxSync(kimariteName: String?): Int? {
        val clean = kimariteName?.trim()?.ifBlank { null } ?: return null
        val map = kimariteIdxByNameCache ?: synchronized(this) {
            kimariteIdxByNameCache ?: run {
                val built = HashMap<String, Int>()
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
        return imageFileCache.containsKey(normalizeImageRel(localPath))
    }

    fun peekImageFile(localPath: String?): File? {
        if (localPath.isNullOrBlank()) return null
        val cached = imageFileCache[normalizeImageRel(localPath)] ?: return null
        return if (cached === missingImageSentinel) null else cached
    }

    fun resolveImageFile(localPath: String?): File? {
        if (localPath.isNullOrBlank()) return null
        val rel = normalizeImageRel(localPath)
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

    fun deleteDbCompanionFiles() {
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            val f = File(dbFile.absolutePath + suffix)
            if (f.exists()) f.delete()
        }
    }

    fun isReady(): Boolean {
        if (!dbFile.exists() || dbFile.length() < 1024 * 1024L) return false
        return try {
            val d = open()
            d.rawQuery("SELECT 1 FROM basho LIMIT 1", null).use { it.moveToFirst() }
        } catch (_: Exception) {
            false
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
            opened.rawQuery("PRAGMA busy_timeout = 5000", null).use { }
            opened.rawQuery("PRAGMA synchronous = NORMAL", null).use { }
        } catch (_: Exception) {
        }
        db = opened
        return opened
    }

    private fun ensureRuntimeIndexes(d: SQLiteDatabase) {
        if (indexesEnsuredForDb === d) return
        try {
            d.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_torikumi_kimarite_name ON torikumi(kimarite_name, division_code, basho_id DESC, day DESC)"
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
        d.rawQuery(
            """
            SELECT b.rikishi_id, b.side, COALESCE(b.rank_short_jp, b.rank_name) AS rs,
                   b.shikona, b.record_raw,
                   COALESCE(r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path) AS img
            FROM banzuke b
            LEFT JOIN rikishi r ON r.id = b.rikishi_id
            WHERE b.basho_id = ? AND b.division_code = 1 AND b.rank_value < 500
            ORDER BY b.rank_order ASC, CASE b.side WHEN 'east' THEN 0 ELSE 1 END
            """,
            arrayOf(bashoId)
        ).use { c ->
            while (c.moveToNext()) {
                val sideJp = when (c.getString(1)) {
                    "east" -> "東"
                    "west" -> "西"
                    else -> ""
                }
                sanyaku.add(
                    HomeSanyakuItem(
                        rikishiId = c.getInt(0),
                        rankShortJp = "$sideJp${c.getString(2) ?: ""}",
                        shikona = c.getString(3) ?: "",
                        recordRaw = c.str("record_raw"),
                        thumbLocalPath = c.str("img")
                    )
                )
            }
        }

        HomeBashoDigest(basho, champ, champThumb, sansho, sanyaku).also {
            homeDigestCache = bashoId to it
        }
    }

    suspend fun getOverviewStats(forceRefresh: Boolean = false): DbOverviewStats = withContext(Dispatchers.IO) {
        if (!forceRefresh) overviewStatsCache?.let { return@withContext it }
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
        val imgCount = if (imagesDir.exists()) {
            imagesDir.walkTopDown().count { it.isFile && !it.name.startsWith(".") }
        } else 0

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
        ).also { overviewStatsCache = it }
    }

    suspend fun getAllBashos(): List<BashoItem> = withContext(Dispatchers.IO) {
        allBashosCache?.let { return@withContext it }
        val d = open()
        val out = ArrayList<BashoItem>(840)
        d.rawQuery(
            """
            SELECT basho_id, year, month, name_jp, sumodb_label, venue_jp, venue_en,
                   date_range_jp, start_date, end_date, torikumi_pdfs_json
            FROM basho
            ORDER BY basho_id DESC
            """,
            null
        ).use { c ->
            while (c.moveToNext()) {
                val bid = c.str("basho_id") ?: continue
                out.add(
                    BashoItem(
                        bashoId = bid,
                        year = c.intOrNull("year") ?: 0,
                        month = c.intOrNull("month") ?: 0,
                        nameJp = c.str("name_jp") ?: "",
                        sumodbLabel = c.str("sumodb_label"),
                        venueJp = c.str("venue_jp"),
                        venueEn = c.str("venue_en"),
                        dateRangeJp = c.str("date_range_jp"),
                        startDate = c.str("start_date"),
                        endDate = c.str("end_date"),
                        torikumiPdfsJson = c.str("torikumi_pdfs_json")
                    )
                )
            }
        }
        allBashosCache = out
        out
    }

    suspend fun getBasho(bashoId: String): BashoItem? = withContext(Dispatchers.IO) {
        val d = open()
        d.rawQuery(
            """
            SELECT basho_id, year, month, name_jp, sumodb_label, venue_jp, venue_en,
                   date_range_jp, start_date, end_date, torikumi_pdfs_json
            FROM basho WHERE basho_id = ?
            """,
            arrayOf(bashoId)
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            BashoItem(
                bashoId = c.str("basho_id") ?: bashoId,
                year = c.intOrNull("year") ?: 0,
                month = c.intOrNull("month") ?: 0,
                nameJp = c.str("name_jp") ?: "",
                sumodbLabel = c.str("sumodb_label"),
                venueJp = c.str("venue_jp"),
                venueEn = c.str("venue_en"),
                dateRangeJp = c.str("date_range_jp"),
                startDate = c.str("start_date"),
                endDate = c.str("end_date"),
                torikumiPdfsJson = c.str("torikumi_pdfs_json")
            )
        }
    }

    suspend fun getBanzuke(bashoId: String, divisionCode: Int): List<BanzukeRow> = withContext(Dispatchers.IO) {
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
                out.add(readBanzukeRow(c))
            }
        }
        // Highlight Kinboshi days (Maegashira defeating Yokozuna in Makuuchi regulation bout) with '★' in hoshi_str
        if (divisionCode == 1 && out.isNotEmpty()) {
            val yokozunaIds = out.filter { it.rankName.contains("横") || (it.rankShortJp?.contains("横") == true) }
                .map { it.rikishiId }.toSet()
            val maegashiraIds = out.filter {
                val rk = it.rankShortJp ?: it.rankName
                rk.contains("前") && !rk.contains("横") && !rk.contains("大") && !rk.contains("関") && !rk.contains("小")
            }.map { it.rikishiId }.toSet()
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
                        val patched = h.mapIndexed { idx, ch ->
                            if ((idx + 1) in days && ch == '○') '★' else ch
                        }.joinToString("")
                        if (patched != h) out[i] = row.copy(hoshiStr = patched)
                    }
                }
            }
        }
        out
    }

    private fun readBanzukeRow(c: Cursor) = BanzukeRow(
        bashoId = c.str("basho_id") ?: "",
        rikishiId = c.intOrNull("rikishi_id") ?: 0,
        divisionCode = c.intOrNull("division_code") ?: 1,
        side = c.str("side") ?: "none",
        rankName = c.str("rank_name") ?: "",
        fullRankName = c.str("full_rank_name") ?: "",
        rankShortJp = c.str("rank_short_jp"),
        rankOrder = c.intOrNull("rank_order") ?: 0,
        rankValue = c.intOrNull("rank_value") ?: 9999,
        shikona = c.str("shikona") ?: "",
        shikonaKana = c.str("shikona_kana"),
        prefName = c.str("pref_name"),
        shusshin = c.str("shusshin") ?: c.str("pref_name"),
        heyaNameAtBasho = c.str("heya_name_at_basho"),
        heightCm = c.dblOrNull("height_cm"),
        weightKg = c.dblOrNull("weight_kg"),
        recordRaw = c.str("record_raw"),
        wins = c.intOrNull("wins"),
        losses = c.intOrNull("losses"),
        absences = c.intOrNull("absences"),
        hoshiStr = c.str("hoshi_str"),
        isNewHighestRank = (c.intOrNull("is_new_highest_rank") ?: 0) == 1,
        isDivisionDebut = (c.intOrNull("is_division_debut") ?: 0) == 1,
        isRetiredAtBasho = (c.intOrNull("is_retired_at_basho") ?: 0) == 1,
        awardMarks = c.str("award_marks"),
        prevRankJp = c.str("prev_rank_jp"),
        prevRecordRaw = c.str("prev_record_raw"),
        rankMovement = c.str("rank_movement"),
        rankDelta = c.intOrNull("rank_delta"),
        thumbLocalPath = c.str("thumb_img")
    )

    suspend fun getBashoEvents(bashoId: String): BashoEvents = withContext(Dispatchers.IO) {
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
                        rankJp = c.str("rank_jp"),
                        rikishiId = c.intOrNull("rikishi_id"),
                        newShikona = c.str("new_shikona") ?: "",
                        kana = c.str("kana"),
                        oldShikona = c.str("old_shikona"),
                        heyaName = c.str("heya_name"),
                        shusshin = c.str("shusshin"),
                        highestRank = c.str("hr"),
                        thumbLocalPath = c.str("img")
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
                        rikishiId = c.intOrNull("rikishi_id"),
                        shikona = c.str("shikona") ?: "",
                        kana = c.str("kana"),
                        heyaName = c.str("heya_name"),
                        shusshin = c.str("shusshin"),
                        birthDateRaw = c.str("birth_date_raw"),
                        highestRank = c.str("hr"),
                        thumbLocalPath = c.str("img")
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
                        rankJp = c.str("rank_jp"),
                        rikishiId = c.intOrNull("rikishi_id"),
                        shikona = c.str("shikona") ?: "",
                        kana = c.str("kana"),
                        heyaName = c.str("heya_name"),
                        shusshin = c.str("shusshin"),
                        highestRank = c.str("hr"),
                        debutRaw = c.str("debut_raw"),
                        careerWins = c.intOrNull("career_wins"),
                        careerLosses = c.intOrNull("career_losses"),
                        thumbLocalPath = c.str("img")
                    )
                )
            }
        }
        BashoEvents(kaimei, shindeshi, intai)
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
            d.rawQuery(sb.toString(), args.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    out.add(readTorikumi(c))
                }
            }
            out
        }

    private fun readTorikumi(c: Cursor) = TorikumiBout(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        bashoId = c.str("basho_id") ?: "",
        divisionCode = c.intOrNull("division_code") ?: 1,
        day = c.intOrNull("day") ?: 1,
        boutDate = c.str("bout_date"),
        isPlayoff = (c.intOrNull("is_playoff") ?: 0) == 1,
        boutOrder = c.intOrNull("bout_order") ?: 0,
        eastRikishiId = c.intOrNull("east_rikishi_id") ?: 0,
        eastRank = c.str("east_rank"),
        eastShikona = c.str("east_shikona") ?: "",
        eastRecordRaw = c.str("east_record_raw"),
        westRikishiId = c.intOrNull("west_rikishi_id") ?: 0,
        westRank = c.str("west_rank"),
        westShikona = c.str("west_shikona") ?: "",
        westRecordRaw = c.str("west_record_raw"),
        winnerSide = c.str("winner_side"),
        winnerRikishiId = c.intOrNull("winner_rikishi_id"),
        isFusensho = (c.intOrNull("is_fusensho") ?: 0) == 1,
        kimariteId = c.intOrNull("kimarite_id"),
        kimariteName = c.str("kimarite_name"),
        youtubeUrl = c.str("youtube_url"),
        eastThumbPath = c.str("east_thumb"),
        westThumbPath = c.str("west_thumb")
    )

    suspend fun hasPlayoffs(bashoId: String): Boolean = withContext(Dispatchers.IO) {
        val d = open()
        d.rawQuery("SELECT 1 FROM torikumi WHERE basho_id = ? AND is_playoff = 1 LIMIT 1", arrayOf(bashoId)).use {
            it.moveToFirst()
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

    /** Fast batched lookup of all-time H2H (winsFirst - winsSecond) for a list of (idA, idB) pairs in 1 query. */
    suspend fun getBatchH2H(pairs: List<Pair<Int, Int>>): Map<Pair<Int, Int>, H2HRecord> = withContext(Dispatchers.IO) {
        if (pairs.isEmpty()) return@withContext emptyMap()
        val validPairs = LinkedHashSet<Pair<Int, Int>>()
        val canonicalSet = HashSet<Pair<Int, Int>>()
        val involvedIds = LinkedHashSet<Int>()
        for ((a, b) in pairs) {
            if (a <= 0 || b <= 0 || a == b) continue
            validPairs.add(a to b)
            canonicalSet.add(if (a < b) a to b else b to a)
            involvedIds.add(a)
            involvedIds.add(b)
        }
        if (canonicalSet.isEmpty()) return@withContext emptyMap()

        val d = open()
        // Count wins for canonical (minId, maxId) -> intArrayOf(winsMin, winsMax)
        val counts = HashMap<Pair<Int, Int>, IntArray>(canonicalSet.size)
        val allIds = involvedIds.toList()
        // Query in chunks (SQLite max host parameters = 999; 400 IDs * 2 IN clauses = 800)
        val chunkSize = 400
        if (allIds.size <= chunkSize) {
            val ph = allIds.joinToString(",") { "?" }
            val args = Array(allIds.size * 2) { idx -> allIds[idx % allIds.size].toString() }
            d.rawQuery(
                """
                SELECT east_rikishi_id, west_rikishi_id, winner_rikishi_id
                FROM torikumi
                WHERE east_rikishi_id IN ($ph) AND west_rikishi_id IN ($ph)
                  AND winner_rikishi_id IS NOT NULL
                """,
                args
            ).use { c ->
                while (c.moveToNext()) {
                    val e = c.getInt(0)
                    val w = c.getInt(1)
                    val win = c.getInt(2)
                    val canon = if (e < w) e to w else w to e
                    if (canon !in canonicalSet) continue
                    val arr = counts.getOrPut(canon) { IntArray(2) }
                    if (win == canon.first) arr[0]++ else if (win == canon.second) arr[1]++
                }
            }
        } else {
            // Fallback for >400 unique IDs: batch by pair chunks of 200 pairs (800 params)
            val canonList = canonicalSet.toList()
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
            WHERE t.east_rikishi_id = ? AND t.basho_id = ?
            UNION ALL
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
            SELECT t.id, t.basho_id, t.division_code, t.day,
                   COALESCE(
                       NULLIF(t.bout_date, ''),
                       CASE
                           WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                           WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                           ELSE NULL
                       END
                   ) AS bout_date,
                   t.is_playoff,
                   t.east_rikishi_id, t.east_rank, t.east_shikona,
                   t.west_rikishi_id, t.west_rank, t.west_shikona,
                   t.winner_rikishi_id, t.is_fusensho, t.kimarite_name, t.youtube_url,
                   COALESCE(rw.thumb_local_path, rw.photo_local_path, rw.sumodb_photo_local_path) AS opp_thumb
            FROM torikumi t
            LEFT JOIN basho bs ON bs.basho_id = t.basho_id
            LEFT JOIN rikishi rw ON rw.id = t.west_rikishi_id
            WHERE t.east_rikishi_id = ? AND t.kimarite_name IN ($kimPlaceholders) AND $winCond
            UNION ALL
            SELECT t.id, t.basho_id, t.division_code, t.day,
                   COALESCE(
                       NULLIF(t.bout_date, ''),
                       CASE
                           WHEN t.is_playoff = 1 THEN COALESCE(NULLIF(bs.end_date, ''), date(bs.start_date, '+14 days'))
                           WHEN bs.start_date IS NOT NULL AND bs.start_date != '' THEN date(bs.start_date, '+' || (t.day - 1) || ' days')
                           ELSE NULL
                       END
                   ) AS bout_date,
                   t.is_playoff,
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
            val d = open()
            // 1. Load division wrestlers
            data class WInfo(val rid: Int, val side: String, val rankShort: String, val shikona: String, val rankVal: Int)
            val wrestlers = LinkedHashMap<Int, WInfo>()
            d.rawQuery(
                """
                SELECT rikishi_id, side, COALESCE(rank_short_jp, rank_name) AS rs, shikona, COALESCE(rank_value, 9999) AS rv
                FROM banzuke
                WHERE basho_id = ? AND division_code = ?
                ORDER BY rank_value ASC, CASE side WHEN 'east' THEN 0 ELSE 1 END
                """,
                arrayOf(bashoId, divisionCode.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    val rid = c.getInt(0)
                    wrestlers[rid] = WInfo(rid, c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "", c.getInt(4))
                }
            }
            if (wrestlers.isEmpty()) return@withContext emptyList()

            // 2. Scan bouts for this basho up to `safeDay` (including cross-division bouts where one wrestler is in this division!)
            val safeDay = day.coerceIn(1, 15)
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

                    fun record(rid: Int) {
                        val arr = marks[rid] ?: return
                        if (winId == rid) {
                            arr[bDay - 1] = if (fusen) '□' else '○'
                            winsMap[rid] = (winsMap[rid] ?: 0) + 1
                        } else if (winId != null) {
                            arr[bDay - 1] = if (fusen) '■' else '●'
                            lossesMap[rid] = (lossesMap[rid] ?: 0) + 1
                        } else if (wSide == "draw") {
                            arr[bDay - 1] = '△'
                        }
                    }
                    record(eId)
                    record(wId)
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
                    .thenBy { wrestlers[it.rikishiId]?.rankVal ?: 9999 }
            )
        }

    suspend fun getRikishiProfile(rikishiId: Int): RikishiProfile? = withContext(Dispatchers.IO) {
        val d = open()
        d.rawQuery("SELECT * FROM rikishi WHERE id = ?", arrayOf(rikishiId.toString())).use { c ->
            if (!c.moveToFirst()) return@withContext null
            RikishiProfile(
                id = c.intOrNull("id") ?: rikishiId,
                nskId = c.intOrNull("nsk_id"),
                sumodbId = c.intOrNull("sumodb_id"),
                sumoApiId = c.intOrNull("sumo_api_id"),
                isRetired = (c.intOrNull("is_retired") ?: 0) == 1,
                shikona = c.str("shikona") ?: "",
                shikonaKana = c.str("shikona_kana"),
                shikonaEn = c.str("shikona_en"),
                currentRank = c.str("current_rank"),
                currentRankEn = c.str("current_rank_en"),
                realName = c.str("real_name"),
                realNameSumodb = c.str("real_name_sumodb"),
                shikonaHistory = c.str("shikona_history"),
                shikonaHistorySumodb = c.str("shikona_history_sumodb"),
                toshiyoriHistory = c.str("toshiyori_history"),
                university = c.str("university"),
                heyaId = c.intOrNull("heya_id"),
                heyaName = c.str("heya_name"),
                heyaEn = c.str("heya_en"),
                birthDateRaw = c.str("birth_date_raw"),
                birthDate = c.str("birth_date"),
                shusshin = c.str("shusshin"),
                shusshinEn = c.str("shusshin_en"),
                heightCm = c.dblOrNull("height_cm"),
                weightKg = c.dblOrNull("weight_kg"),
                tokuiwaza = c.str("tokuiwaza"),
                debutRaw = c.str("debut_raw"),
                debutBasho = c.str("debut_basho"),
                shinJuryoRaw = c.str("shin_juryo_raw"),
                shinNyumakuRaw = c.str("shin_nyumaku_raw"),
                shinSanyakuRaw = c.str("shin_sanyaku_raw"),
                ozekiPromoRaw = c.str("ozeki_promo_raw"),
                yokozunaPromoRaw = c.str("yokozuna_promo_raw"),
                highestRank = c.str("highest_rank"),
                highestRankSumodb = c.str("highest_rank_sumodb"),
                intaiRaw = c.str("intai_raw"),
                intaiBasho = c.str("intai_basho"),
                photoLocalPath = c.str("photo_local_path"),
                thumbLocalPath = c.str("thumb_local_path"),
                sumodbPhotoLocalPath = c.str("sumodb_photo_local_path"),
                tegataLocalPath = c.str("tegata_local_path"),
                careerRecordRaw = c.str("career_record_raw"),
                careerWins = c.intOrNull("career_wins"),
                careerLosses = c.intOrNull("career_losses"),
                careerAbsences = c.intOrNull("career_absences"),
                careerBashoCount = c.intOrNull("career_basho_count"),
                makuuchiRecordRaw = c.str("makuuchi_record_raw"),
                makuuchiWins = c.intOrNull("makuuchi_wins"),
                makuuchiLosses = c.intOrNull("makuuchi_losses"),
                makuuchiAbsences = c.intOrNull("makuuchi_absences"),
                makuuchiBashoCount = c.intOrNull("makuuchi_basho_count"),
                yushoMakuuchi = c.intOrNull("yusho_makuuchi"),
                yushoJuryo = c.intOrNull("yusho_juryo"),
                yushoMakushita = c.intOrNull("yusho_makushita"),
                yushoSandanme = c.intOrNull("yusho_sandanme"),
                yushoJonidan = c.intOrNull("yusho_jonidan"),
                yushoJonokuchi = c.intOrNull("yusho_jonokuchi"),
                junYushoMakuuchi = c.intOrNull("jun_yusho_makuuchi"),
                shukunCount = c.intOrNull("shukun_count"),
                kantoCount = c.intOrNull("kanto_count"),
                ginoCount = c.intOrNull("gino_count"),
                kinboshiCount = c.intOrNull("kinboshi_count"),
                sumodbCareerBreakdownJson = c.str("sumodb_career_breakdown_json"),
                sumodbExtraFieldsJson = c.str("sumodb_extra_fields_json"),
                youtubeVideosJson = c.str("youtube_videos_json")
            )
        }
    }

    suspend fun getRikishiBanzukeHistory(rikishiId: Int): List<BanzukeRow> = withContext(Dispatchers.IO) {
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
            while (c.moveToNext()) out.add(readBanzukeRow(c))
        }
        // Patch Kinboshi ('★') onto Makuuchi Maegashira bashos via a single indexed torikumi query
        val maegashiraBashos = out.filter {
            it.divisionCode == 1 && !it.hoshiStr.isNullOrBlank() && run {
                val rk = it.rankShortJp ?: it.rankName
                rk.contains("前") && !rk.contains("横") && !rk.contains("大") && !rk.contains("関") && !rk.contains("小")
            }
        }.map { it.bashoId }.toSet()
        if (maegashiraBashos.isNotEmpty()) {
            val ridStr = rikishiId.toString()
            val kinDaysByBasho = HashMap<String, MutableSet<Int>>()
            d.rawQuery(
                """
                SELECT basho_id, day, east_rikishi_id, east_rank, west_rank
                FROM torikumi
                WHERE winner_rikishi_id = ? AND division_code = 1 AND is_playoff = 0 AND is_fusensho = 0
                """,
                arrayOf(ridStr)
            ).use { c ->
                while (c.moveToNext()) {
                    val bid = c.getString(0) ?: continue
                    if (bid !in maegashiraBashos) continue
                    val bDay = c.getInt(1)
                    if (bDay !in 1..15) continue
                    val oppRank = if (c.getInt(2) == rikishiId) c.getString(4) else c.getString(3)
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
                    var dayCounter = 0
                    val sb = StringBuilder(h.length)
                    for (ch in h) {
                        if (ch in "○●□■★☆△-–") {
                            dayCounter++
                            sb.append(if (dayCounter in days && ch == '○') '★' else ch)
                        } else {
                            sb.append(ch)
                        }
                    }
                    val patched = sb.toString()
                    if (patched != h) out[i] = row.copy(hoshiStr = patched)
                }
            }
        }
        out
    }

    suspend fun getRikishiMeasurements(rikishiId: Int): List<MeasurementPoint> = withContext(Dispatchers.IO) {
        val d = open()
        val out = ArrayList<MeasurementPoint>()
        d.rawQuery(
            "SELECT basho_id, height_cm, weight_kg FROM rikishi_measurements WHERE rikishi_id = ? ORDER BY basho_id ASC",
            arrayOf(rikishiId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val bid = c.str("basho_id") ?: continue
                out.add(MeasurementPoint(bid, c.dblOrNull("height_cm"), c.dblOrNull("weight_kg")))
            }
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
                FROM torikumi WHERE east_rikishi_id = ?
                UNION ALL
                SELECT east_rikishi_id AS opp_id, basho_id,
                       CASE WHEN winner_rikishi_id = ? THEN 1 ELSE 0 END AS is_win,
                       CASE WHEN winner_rikishi_id = east_rikishi_id THEN 1 ELSE 0 END AS is_loss
                FROM torikumi WHERE west_rikishi_id = ?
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
                        opponentKana = c.str("opp_kana"),
                        opponentHighestRank = c.str("hr"),
                        opponentHeyaName = c.str("heya_name"),
                        opponentThumbPath = c.str("img"),
                        wins = c.getInt(6),
                        losses = c.getInt(7),
                        totalBouts = c.getInt(8),
                        lastBashoId = c.getString(9) ?: ""
                    )
                )
            }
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

    suspend fun getRikishiKimariteStats(rikishiId: Int, asWinner: Boolean = true): List<KimariteCountStat> =
        withContext(Dispatchers.IO) {
            val d = open()
            val rid = rikishiId.toString()
            val cond = if (asWinner) "winner_rikishi_id = ?" else "winner_rikishi_id IS NOT NULL AND winner_rikishi_id != ?"
            val out = ArrayList<KimariteCountStat>()
            d.rawQuery(
                """
                SELECT kimarite_name, MAX(kimarite_id) AS kid, COUNT(*) AS cnt
                FROM torikumi
                WHERE (east_rikishi_id = ? OR west_rikishi_id = ?)
                  AND $cond AND kimarite_name IS NOT NULL
                GROUP BY kimarite_name
                ORDER BY cnt DESC
                """,
                arrayOf(rid, rid, rid)
            ).use { c ->
                while (c.moveToNext()) {
                    out.add(KimariteCountStat(c.getString(0), if (c.isNull(1)) null else c.getInt(1), c.getInt(2)))
                }
            }
            out
        }

    private class IndexedRikishi(
        val summary: RikishiSummary,
        val isActive: Boolean,
        val heyaNorm: String,
        val birthplaceTrim: String,
        val universityTrim: String,
        val rankTierMask: Int,
        val searchBlob: String
    )

    private class RikishiSearchIndex(
        val defaultSorted: List<IndexedRikishi>,
        val makuuchiSorted: List<IndexedRikishi>,
        val careerSorted: List<IndexedRikishi>,
        val yushoSorted: List<IndexedRikishi>,
        val filterOptions: SearchFilterOptions
    )

    private companion object SearchNormalization {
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

        fun normalizeQueryToken(raw: String): String {
            val sb = StringBuilder(raw.length)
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
            return sb.toString()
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
            val d = open()

            // 1. Official active stables first (ordered by display_order)
            val heyaList = LinkedHashSet<String>()
            d.rawQuery(
                "SELECT short_name FROM heya WHERE short_name IS NOT NULL AND short_name != '' ORDER BY display_order ASC, heya_id ASC",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val h = c.getString(0)?.trim()?.removeSuffix("部屋")
                    if (!h.isNullOrBlank()) heyaList.add(h)
                }
            }

            val entries = ArrayList<IndexedRikishi>(13200)
            val heyaCounts = HashMap<String, Int>(256)
            val presentPrefs = HashSet<String>(64)
            val foreignCounts = HashMap<String, Int>(64)
            val uniCounts = HashMap<String, Int>(64)

            d.rawQuery(
                """
                SELECT id, nsk_id, sumodb_id, shikona, shikona_search, shikona_kana, shikona_en,
                       real_name, real_name_sumodb, shikona_history, shikona_history_sumodb,
                       toshiyori_history, is_retired, current_rank,
                       highest_rank, highest_rank_sumodb,
                       heya_name, heya_en, shusshin, university,
                       thumb_local_path, photo_local_path, sumodb_photo_local_path,
                       career_wins, makuuchi_wins, yusho_makuuchi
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
                    val heyaEn = if (c.isNull(17)) null else c.getString(17)
                    val shusshin = if (c.isNull(18)) null else c.getString(18)
                    val university = if (c.isNull(19)) null else c.getString(19)
                    val thumbPath = if (c.isNull(20)) null else c.getString(20)
                    val photoPath = if (c.isNull(21)) null else c.getString(21)
                    val sumodbPhotoPath = if (c.isNull(22)) null else c.getString(22)
                    val careerWins = if (c.isNull(23)) null else c.getInt(23)
                    val makuuchiWins = if (c.isNull(24)) null else c.getInt(24)
                    val yushoMakuuchi = if (c.isNull(25)) null else c.getInt(25)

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

                    val blobSb = StringBuilder(96)
                    fun appendField(v: String?) {
                        if (!v.isNullOrBlank()) {
                            blobSb.append(normalizeQueryToken(v)).append('|')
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
                    appendField(heyaName)
                    appendField(heyaEn)
                    appendField(shusshin)
                    appendField(university)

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
                            searchBlob = blobSb.toString()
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

            // Pre-sort 4 lightweight reference lists so every sort mode is a pure O(N) linear scan (<3ms)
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
            val makuuchiSorted = entries.sortedWith(
                Comparator { a, b ->
                    val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                    if (m != 0) return@Comparator m
                    val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                    if (cw != 0) return@Comparator cw
                    a.summary.id - b.summary.id
                }
            )
            val careerSorted = entries.sortedWith(
                Comparator { a, b ->
                    val cw = (b.summary.careerWins ?: -1) - (a.summary.careerWins ?: -1)
                    if (cw != 0) return@Comparator cw
                    val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                    if (m != 0) return@Comparator m
                    a.summary.id - b.summary.id
                }
            )
            val yushoSorted = entries.sortedWith(
                Comparator { a, b ->
                    val y = (b.summary.yushoMakuuchi ?: -1) - (a.summary.yushoMakuuchi ?: -1)
                    if (y != 0) return@Comparator y
                    val m = (b.summary.makuuchiWins ?: -1) - (a.summary.makuuchiWins ?: -1)
                    if (m != 0) return@Comparator m
                    a.summary.id - b.summary.id
                }
            )

            return RikishiSearchIndex(
                defaultSorted = defaultSorted,
                makuuchiSorted = makuuchiSorted,
                careerSorted = careerSorted,
                yushoSorted = yushoSorted,
                filterOptions = filterOpts
            ).also { rikishiSearchIndexCache = it }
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

        // Fast path: zero filters -> direct O(1) slice!
        if (retiredFilter == 0 && heyaFilter == null && bpFilter == null && rankBit == 0 && uniFilter == null && tokens.isEmpty()) {
            val total = source.size
            val from = offset.coerceAtMost(total)
            val to = (offset + limit).coerceAtMost(total)
            val page = ArrayList<RikishiSummary>((to - from).coerceAtLeast(0))
            for (i in from until to) page.add(source[i].summary)
            return SearchRikishiPage(page, total)
        }

        val page = ArrayList<RikishiSummary>(limit.coerceAtMost(128))
        var matched = 0
        val endOffset = offset + limit
        for (i in 0 until source.size) {
            val item = source[i]
            if (retiredFilter == 1 && !item.isActive) continue
            if (retiredFilter == 2 && item.isActive) continue
            if (heyaFilter != null && item.heyaNorm != heyaFilter) continue
            if (bpFilter != null && !item.birthplaceTrim.startsWith(bpFilter)) continue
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
            if (matched >= offset && matched < endOffset) {
                page.add(item.summary)
            }
            matched++
        }
        return SearchRikishiPage(page, matched)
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

    private fun readRikishiSummary(c: Cursor) = RikishiSummary(
        id = c.intOrNull("id") ?: 0,
        nskId = c.intOrNull("nsk_id"),
        sumodbId = c.intOrNull("sumodb_id"),
        shikona = c.str("shikona") ?: "",
        shikonaKana = c.str("shikona_kana"),
        shikonaEn = c.str("shikona_en"),
        isRetired = (c.intOrNull("is_retired") ?: 0) == 1,
        currentRank = c.str("current_rank"),
        highestRank = c.str("highest_rank"),
        heyaName = c.str("heya_name"),
        shusshin = c.str("shusshin"),
        university = c.str("university"),
        thumbLocalPath = c.str("thumb_local_path"),
        photoLocalPath = c.str("photo_local_path"),
        sumodbPhotoLocalPath = c.str("sumodb_photo_local_path"),
        careerWins = c.intOrNull("career_wins"),
        makuuchiWins = c.intOrNull("makuuchi_wins"),
        yushoMakuuchi = c.intOrNull("yusho_makuuchi")
    )

    suspend fun getAllHeya(): List<HeyaItem> = withContext(Dispatchers.IO) {
        heyaListCache?.let { return@withContext it }
        val d = open()
        val out = ArrayList<HeyaItem>()
        d.rawQuery(
            """
            SELECT h.heya_id, h.name, h.short_name, h.postal_code, h.address, h.area_group,
                   (SELECT COUNT(*) FROM heya_rikishi_roster r WHERE r.heya_id = h.heya_id) AS rk_cnt,
                   (SELECT COUNT(*) FROM heya_staff s WHERE s.heya_id = h.heya_id) AS st_cnt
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
                        staffCount = c.getInt(7)
                    )
                )
            }
        }
        heyaListCache = out
        out
    }

    suspend fun getHeyaDetail(heyaId: Int): Triple<HeyaItem?, List<HeyaStaffItem>, List<HeyaRosterItem>> =
        withContext(Dispatchers.IO) {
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
            Triple(heya?.copy(activeRikishiCount = roster.size, staffCount = staff.size), staff, roster)
        }

    suspend fun getAllKimarite(): List<KimariteItem> = withContext(Dispatchers.IO) {
        kimariteListCache?.let { return@withContext it }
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
        kimariteListCache = out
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
        val d = open()
        val out = ArrayList<RekidaiItem>()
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
                        profileId = c.intOrNull("profile_id") ?: 0,
                        roleType = c.str("role_type") ?: "",
                        listOrder = c.intOrNull("list_order") ?: 0,
                        generation = c.intOrNull("generation"),
                        generationLabel = c.str("generation_label"),
                        eraGroup = c.str("era_group"),
                        shikona = c.str("shikona") ?: "",
                        shikonaKana = c.str("shikona_kana"),
                        realName = c.str("real_name"),
                        heyaName = c.str("heya_name"),
                        tenureRaw = c.str("tenure_raw"),
                        birthDateRaw = c.str("birth_date_raw"),
                        shusshin = c.str("shusshin"),
                        heightCm = c.dblOrNull("height_cm"),
                        weightKg = c.dblOrNull("weight_kg"),
                        tokuiwaza = c.str("tokuiwaza"),
                        thumbLocalPath = c.str("thumb_local_path"),
                        photoLocalPath = c.str("photo_local_path"),
                        yushoMakuuchi = c.intOrNull("yusho_makuuchi"),
                        careerRecordRaw = c.str("career_record_raw"),
                        makuuchiRecordRaw = c.str("makuuchi_record_raw"),
                        debutRaw = c.str("debut_raw"),
                        intaiRaw = c.str("intai_raw"),
                        linkedRikishiId = c.intOrNull("linked_rikishi_id")
                    )
                )
            }
        }
        out
    }

    suspend fun getAllTimeYusho(divisionCode: Int = 1): List<AllTimeYushoRow> = withContext(Dispatchers.IO) {
        val d = open()
        val out = ArrayList<AllTimeYushoRow>()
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
                        bashoId = c.str("basho_id") ?: "",
                        bashoLabel = c.str("basho_label") ?: "",
                        divisionCode = c.intOrNull("division_code") ?: 1,
                        divisionName = c.str("division_name") ?: "",
                        rikishiId = c.intOrNull("rikishi_id"),
                        rankJp = c.str("rank_jp"),
                        shikona = c.str("shikona") ?: "",
                        countNote = c.str("yusho_count_note"),
                        recordRaw = c.str("record_raw"),
                        hasPlayoff = (c.intOrNull("has_playoff") ?: 0) == 1,
                        heyaName = c.str("heya_name"),
                        shusshin = c.str("shusshin"),
                        thumbLocalPath = c.str("img")
                    )
                )
            }
        }
        out
    }

    suspend fun getAllTimeYushoAllDivisions(): List<AllTimeYushoRow> = withContext(Dispatchers.IO) {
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
                        bashoId = c.str("basho_id") ?: "",
                        bashoLabel = c.str("basho_label") ?: "",
                        divisionCode = c.intOrNull("division_code") ?: 1,
                        divisionName = c.str("division_name") ?: "",
                        rikishiId = c.intOrNull("rikishi_id"),
                        rankJp = c.str("rank_jp"),
                        shikona = c.str("shikona") ?: "",
                        countNote = c.str("yusho_count_note"),
                        recordRaw = c.str("record_raw"),
                        hasPlayoff = (c.intOrNull("has_playoff") ?: 0) == 1,
                        heyaName = c.str("heya_name")
                    )
                )
            }
        }
        out
    }

    suspend fun getAllTimeSansho(): List<AllTimeSanshoRow> = withContext(Dispatchers.IO) {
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
                        c.str("basho_id") ?: "", c.str("basho_label") ?: "", c.str("award_name") ?: "",
                        c.intOrNull("rikishi_id"), c.str("rank_jp"), c.str("shikona") ?: "", c.str("award_count_note"),
                        c.str("heya_name")
                    )
                )
            }
        }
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

    /** All-time rikishi list grouped by highest rank tier 1..10 (横綱..序ノ口, matching SumoDB Rikishi_stat?kaku=1..10). */
    suspend fun getRikishiByHighestRankTier(tier: Int): List<RikishiRankTierEntry> = withContext(Dispatchers.IO) {
        rankTierCache[tier]?.let { return@withContext it }
        val d = open()
        val buckets = (1..10).associateWith { ArrayList<RikishiRankTierEntry>() }
        d.rawQuery(
            """
            WITH b_best AS (
                SELECT rikishi_id,
                       MIN(CASE
                           WHEN division_code = 1 AND rank_value < 200 THEN 1
                           WHEN division_code = 1 AND rank_value < 300 THEN 2
                           WHEN division_code = 1 AND rank_value < 400 THEN 3
                           WHEN division_code = 1 AND rank_value < 500 THEN 4
                           WHEN division_code = 1 THEN 5
                           ELSE division_code + 4
                       END) AS b_tier,
                       MAX(basho_id) AS last_b
                FROM banzuke
                WHERE division_code <= 6
                GROUP BY rikishi_id
            ),
            ranked AS (
                SELECT r.id, r.nsk_id, r.sumodb_id, r.shikona, r.shikona_kana, r.shikona_en,
                       r.is_retired, r.current_rank, r.highest_rank, r.highest_rank_sumodb,
                       r.heya_name, r.shusshin, r.university,
                       r.thumb_local_path, r.photo_local_path, r.sumodb_photo_local_path,
                       r.career_wins, r.makuuchi_wins, r.yusho_makuuchi,
                       r.debut_basho, r.intai_basho, r.career_basho_count, r.makuuchi_basho_count,
                       (COALESCE(r.shukun_count, 0) + COALESCE(r.kanto_count, 0) + COALESCE(r.gino_count, 0)) AS sansho_tot,
                       r.kinboshi_count, r.jun_yusho_makuuchi,
                       bb.last_b,
                       CASE
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%前相撲%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%番付外%' THEN NULL
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%横綱%' THEN 1
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%大関%' THEN 2
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%関脇%' THEN 3
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%小結%' THEN 4
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%前頭%' THEN 5
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%十両%' THEN 6
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%幕下%' THEN 7
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%三段目%' THEN 8
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%序二段%' THEN 9
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%序ノ口%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '%序の口%' THEN 10
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '前%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '東前%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '西前%' THEN 5
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '十%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '東十%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '西十%' THEN 6
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '下%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '東下%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '西下%' THEN 7
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '三%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '東三%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '西三%' THEN 8
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '二%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '東二%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '西二%' THEN 9
                           WHEN COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '口%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '東口%'
                             OR COALESCE(r.highest_rank_sumodb, r.highest_rank, '') LIKE '西口%' THEN 10
                           ELSE NULL
                       END AS hr_tier,
                       bb.b_tier
                FROM rikishi r
                LEFT JOIN b_best bb ON bb.rikishi_id = r.id
                WHERE r.shikona NOT LIKE '-%'
            )
            SELECT id, nsk_id, sumodb_id, shikona, shikona_kana, shikona_en,
                   is_retired, current_rank, COALESCE(highest_rank_sumodb, highest_rank) AS highest_rank,
                   highest_rank_sumodb,
                   heya_name, shusshin, university,
                   thumb_local_path, photo_local_path, sumodb_photo_local_path,
                   career_wins, makuuchi_wins, yusho_makuuchi,
                   debut_basho, intai_basho, career_basho_count, makuuchi_basho_count,
                   sansho_tot, kinboshi_count, jun_yusho_makuuchi,
                   CASE
                       WHEN hr_tier IS NOT NULL AND b_tier IS NOT NULL THEN CASE WHEN hr_tier < b_tier THEN hr_tier ELSE b_tier END
                       ELSE COALESCE(hr_tier, b_tier)
                   END AS best_tier
            FROM ranked
            WHERE hr_tier IS NOT NULL OR b_tier IS NOT NULL
            ORDER BY CASE WHEN is_retired = 0 AND current_rank IS NOT NULL AND current_rank != '' THEN 0 ELSE 1 END,
                     yusho_makuuchi DESC,
                     makuuchi_wins DESC,
                     career_wins DESC,
                     last_b DESC,
                     id ASC
            """,
            null
        ).use { c ->
            while (c.moveToNext()) {
                val t = c.intOrNull("best_tier") ?: continue
                buckets[t]?.add(readRankTierEntry(c))
            }
        }
        buckets.forEach { (k, v) -> rankTierCache[k] = v }
        rankTierCache[tier] ?: emptyList()
    }

    private fun readRankTierEntry(c: Cursor) = RikishiRankTierEntry(
        summary = readRikishiSummary(c),
        bestRankLabel = c.str("highest_rank_sumodb") ?: c.str("highest_rank"),
        debutBasho = c.str("debut_basho"),
        intaiBasho = c.str("intai_basho"),
        careerBashoCount = c.intOrNull("career_basho_count"),
        makuuchiBashoCount = c.intOrNull("makuuchi_basho_count"),
        sanshoTotal = c.intOrNull("sansho_tot"),
        kinboshiCount = c.intOrNull("kinboshi_count"),
        junYushoMakuuchi = c.intOrNull("jun_yusho_makuuchi")
    )

    suspend fun getRecordsLeaderboard(mode: String): List<RikishiRankTierEntry> = withContext(Dispatchers.IO) {
        recordsCache[mode]?.let { return@withContext it }
        val d = open()
        val (whereCol, orderCol) = when (mode) {
            "makuuchi" -> "makuuchi_wins IS NOT NULL AND makuuchi_wins > 0" to "makuuchi_wins DESC, career_wins DESC"
            "yusho" -> "yusho_makuuchi IS NOT NULL AND yusho_makuuchi > 0" to "yusho_makuuchi DESC, makuuchi_wins DESC"
            "jun_yusho" -> "jun_yusho_makuuchi IS NOT NULL AND jun_yusho_makuuchi > 0" to "jun_yusho_makuuchi DESC, yusho_makuuchi DESC"
            "sansho" -> "(COALESCE(shukun_count,0)+COALESCE(kanto_count,0)+COALESCE(gino_count,0)) > 0" to "sansho_tot DESC, makuuchi_wins DESC"
            "kinboshi" -> "kinboshi_count IS NOT NULL AND kinboshi_count > 0" to "kinboshi_count DESC, makuuchi_wins DESC"
            "makuuchi_basho" -> "makuuchi_basho_count IS NOT NULL AND makuuchi_basho_count > 0" to "makuuchi_basho_count DESC, makuuchi_wins DESC"
            "career_basho" -> "career_basho_count IS NOT NULL AND career_basho_count > 0" to "career_basho_count DESC, career_wins DESC"
            else -> "career_wins IS NOT NULL AND career_wins > 0" to "career_wins DESC, makuuchi_wins DESC"
        }
        val out = ArrayList<RikishiRankTierEntry>()
        d.rawQuery(
            """
            SELECT id, nsk_id, sumodb_id, shikona, shikona_kana, shikona_en,
                   is_retired, current_rank, COALESCE(highest_rank_sumodb, highest_rank) AS highest_rank,
                   highest_rank_sumodb,
                   heya_name, shusshin, university,
                   thumb_local_path, photo_local_path, sumodb_photo_local_path,
                   career_wins, makuuchi_wins, yusho_makuuchi,
                   debut_basho, intai_basho, career_basho_count, makuuchi_basho_count,
                   (COALESCE(shukun_count, 0) + COALESCE(kanto_count, 0) + COALESCE(gino_count, 0)) AS sansho_tot,
                   kinboshi_count, jun_yusho_makuuchi
            FROM rikishi
            WHERE $whereCol
            ORDER BY $orderCol
            LIMIT 100
            """,
            null
        ).use { c -> while (c.moveToNext()) out.add(readRankTierEntry(c)) }
        recordsCache[mode] = out
        out
    }
}
