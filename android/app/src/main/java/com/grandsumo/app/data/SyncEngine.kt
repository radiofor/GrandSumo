package com.grandsumo.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Dual-Engine Data Sync Manager (Layer A + Layer B):
 *  - Bootstrap: Unpack bundled offline DB & images from APK assets/
 *  - Layer A: On-launch check of manifest.json -> download & apply lightweight grandsumo_patch_v1
 *  - Layer B: On-demand / match-day live refresh of active basho daily bouts from SumoDB into local SQLite
 */
class SyncEngine(
    private val context: Context,
    private val database: SumoDatabase
) {
    private val writeMutex = Mutex()

    companion object {
        const val DEFAULT_RELEASE_BASE_URL =
            "https://github.com/radiofor/GrandSumo/releases/download/data-latest"

        private val MEDIA_CDN_BASES = listOf(
            "https://fastly.jsdelivr.net/gh/radiofor/GrandSumo@media",
            "https://gcore.jsdelivr.net/gh/radiofor/GrandSumo@media",
            "https://quantil.jsdelivr.net/gh/radiofor/GrandSumo@media",
            "https://testingcf.jsdelivr.net/gh/radiofor/GrandSumo@media",
            "https://gh-proxy.com/https://raw.githubusercontent.com/radiofor/GrandSumo/media",
            "https://cdn.jsdelivr.net/gh/radiofor/GrandSumo@media",
            "https://raw.githubusercontent.com/radiofor/GrandSumo/media"
        )

        /** GitHub Release asset mirrors supporting HTTP Range (206) for China no-VPN bootstrap & base DB refresh. */
        private val RELEASE_ASSET_PROXY_BASES = listOf(
            "https://gh-proxy.org/$DEFAULT_RELEASE_BASE_URL",
            "https://hk.gh-proxy.org/$DEFAULT_RELEASE_BASE_URL",
            "https://v6.gh-proxy.com/$DEFAULT_RELEASE_BASE_URL",
            "https://cdn.gh-proxy.org/$DEFAULT_RELEASE_BASE_URL",
            "https://ghproxy.net/$DEFAULT_RELEASE_BASE_URL"
        )

        private const val SYNC_PREFS_NAME = "grandsumo_sync_prefs"
        private const val KEY_LAST_LIVE_CHECK_MS = "last_live_check_epoch_ms"
        private const val KEY_LAST_SYNC_COMPLETED_MS = "last_sync_completed_epoch_ms"
        private const val KEY_LAST_SUCCESSFUL_FULL_SYNC_MS = "last_successful_full_sync_epoch_ms"
        private const val KEY_LAST_CHECK_HAD_CHANGES = "last_check_had_changes"
        private const val KEY_LAST_CHECK_STATUS_MSG = "last_check_status_msg"
        private const val KEY_LAST_CHECK_OUTCOME_KIND = "last_check_outcome_kind"
        private const val KEY_SYNC_HISTORY_JSON = "sync_update_history_v1"
        private const val KEY_PENDING_FORCED_IMAGES = "pending_forced_images_v1"
        private const val KEY_MISSING_IMAGE_404_JSON = "missing_image_404_ttl_v1"
        private const val KEY_LAST_GITHUB_CHECK_MS = "last_github_check_epoch_ms"
        private const val KEY_RESULTS_ETAG = "results_latest_etag"
        private const val KEY_RESULTS_LAST_MODIFIED = "results_latest_last_modified"
        private const val MISSING_404_TTL_MS = 7L * 86_400_000L
        private val NON_DATA_LOG_KINDS = setOf("up_to_date", "warning", "error")
        private const val SUMODB_LATEST_RESULTS_URL = "https://sumodb.sumogames.de/Results.aspx?l=j"
        private const val SUMODB_YUSHO_URL = "https://sumodb.sumogames.de/Yusho.aspx?l=j"
        private const val SUMODB_SANSHO_URL = "https://sumodb.sumogames.de/Sansho.aspx?l=j"
        private const val SUMO_API_BASE = "https://sumo-api.com/api"
        private const val JSA_BASE = "https://www.sumo.or.jp"
        private const val JSA_TOPICS_URL = "https://www.sumo.or.jp/ResultBanzuke/topics/"
        private const val JSA_KAIMEI_URL = "https://www.sumo.or.jp/ResultBanzuke/kaimei_rikishi/"
        private const val JSA_SEARCH_URL = "https://www.sumo.or.jp/ResultRikishiData/search/"
        private const val JSA_CHAMPIONS_URL = "https://www.sumo.or.jp/ResultData/champions/"
        private const val JSA_DAICHO_CHAMPIONS_URL = "https://www.sumo.or.jp/ResultRikishiDataDaicho/champions/"
        private const val JSA_DAICHO_REFERER = "https://www.sumo.or.jp/ResultRikishiDataDaicho/search/"
        private val JSA_PROFILE_ID_REGEX = Regex("/ResultRikishiData/profile/(\\d+)/")
        private val JSA_PREF_ID_REGEX = Regex("pref_id=(\\d+)")
        private val JSA_HEYA_ID_REGEX = Regex("/ResultRikishiDataSumoBeya/detail/(\\d+)/")
        private val JSA_JP_BASHO_REGEX = Regex("(令和|平成|昭和)\\s*(元|[一二三四五六七八九十0-9０-９]+)\\s*年\\s*([一二三四五六七八九十0-9０-９]+)\\s*月")
        private val SUMO_API_DIVISIONS = listOf(
            1 to "Makuuchi",
            2 to "Juryo",
            3 to "Makushita",
            4 to "Sandanme",
            5 to "Jonidan",
            6 to "Jonokuchi"
        )
        private const val MOBILE_BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"
        private const val GITHUB_COOLDOWN_MS = 15L * 60_000L          // 15 min: skip redundant GitHub hits on rapid live pulls
        private const val ACTIVE_WINDOW_COOLDOWN_MS = 20L * 60_000L   // 20 min during honbasho / odd-month window
        private const val BANZUKE_WINDOW_COOLDOWN_MS = 60L * 60_000L  // 1 hour during even-month banzuke announcement window
        private const val OFF_SEASON_COOLDOWN_MS = 6L * 3_600_000L    // 6 hours during off-season
        private const val MAX_GAP_BACKFILL_DAYS = 2
        private val TOKYO_ZONE: ZoneId = ZoneId.of("Asia/Tokyo")

        private val SAFE_PATCH_ID_REGEX = Regex("^[A-Za-z0-9._-]+$")
        private val BASHO_ID_REGEX = Regex("^\\d{6}$")
        private val BASHO_PARAM_REGEX = Regex("b=(\\d{6})")
        private val RIKISHI_ID_PARAM_REGEX = Regex("[?&]r=(\\d+)")
        private val H2_JP_DATE_REGEX = Regex("(\\d{4})年\\s*(\\d{1,2})月\\s*(\\d{1,2})日")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val COUNT_NOTE_REGEX = Regex("\\(([^)]+)\\)\\s*$")

        private val ALLOWED_PATCH_TABLES = setOf(
            "basho", "rikishi", "banzuke", "torikumi",
            "basho_awards", "basho_kaimei", "basho_shindeshi", "basho_intai",
            "all_time_yusho", "all_time_sansho",
            "rikishi_measurements", "rikishi_shikona_history", "rikishi_questionnaire", "rikishi_related",
            "heya", "heya_staff", "heya_rikishi_roster",
            "kimarite", "kimarite_top_rikishi", "kimarite_rare_winners",
            "rekidai_yokozuna_ozeki"
        )

        private val BASHO_SCOPED_REPLACE_TABLES = setOf(
            "banzuke", "basho_awards", "basho_kaimei", "basho_shindeshi",
            "basho_intai", "all_time_yusho", "all_time_sansho", "rikishi_shikona_history"
        )

        private val KANJI_VARIANT_CODEPOINTS: Map<Int, Int> = mapOf(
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
    }

    private val syncPrefs by lazy {
        context.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE)
    }

    val baseUrl: String = DEFAULT_RELEASE_BASE_URL
    val autoCheckOnLaunch: Boolean = true

    // =========================================================================
    // 0. Zero-Config First-Launch Bootstrap (Resumable Cloud Download + Strict Verification)
    // =========================================================================

    private val dbPartFile: File
        get() = File(database.dataRootDir, "sumo_release.db.gz.part")

    private val dbPartMetaFile: File
        get() = File(database.dataRootDir, "sumo_release.db.gz.part.meta")

    private val imagesPartFile: File
        get() = File(database.dataRootDir, "images_pack.zip.part")

    private val imagesPartMetaFile: File
        get() = File(database.dataRootDir, "images_pack.zip.part.meta")

    /**
     * Reads any previously saved partial download progress for the next incomplete stage
     * (DB if DB is not yet ready, otherwise Images). Returns (savedBytes, expectedTotalBytes, isImagesStage).
     */
    fun peekPartialBootstrapState(): Triple<Long, Long, Boolean> {
        val needDb = !database.hasDbFileQuick()
        val part = if (needDb) dbPartFile else imagesPartFile
        val meta = if (needDb) dbPartMetaFile else imagesPartMetaFile
        if (!part.exists()) return Triple(0L, 0L, !needDb)
        val saved = part.length().coerceAtLeast(0L)
        if (saved <= 0L) return Triple(0L, 0L, !needDb)
        val total = runCatching {
            val parts = meta.takeIf { it.exists() }?.readText()?.trim()?.split("|")
            parts?.getOrNull(1)?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
        return Triple(saved, total, !needDb)
    }

    private class HttpStatusException(val code: Int, urlStr: String) : java.io.IOException("HTTP $code: $urlStr")

    private data class TorikumiSliceKey(
        val bashoId: String,
        val day: Int,
        val isPlayoff: Int,
        val divisionCode: Int
    )

    private fun sweepOrphanBootstrapTempFiles() {
        runCatching {
            clearResumablePart(dbPartFile)
            clearResumablePart(imagesPartFile)
            val tmpDb = File(database.dataRootDir, "sumo_release.db.tmp")
            if (tmpDb.exists()) tmpDb.delete()
        }
    }

    private fun enqueuePendingForcedImages(entries: List<Pair<String, String>>) {
        if (entries.isEmpty()) return
        synchronized(syncPrefs) {
            val map = LinkedHashMap<String, String>()
            runCatching {
                val raw = syncPrefs.getString(KEY_PENDING_FORCED_IMAGES, null)
                if (!raw.isNullOrBlank()) {
                    val arr = JSONArray(raw)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val lp = normalizeRelPath(o.optString("lp", ""))
                        val u = o.optString("url", "").trim()
                        if (lp.isNotBlank() && u.isNotBlank()) map[lp] = u
                    }
                }
            }
            for ((rawLp, rawUrl) in entries) {
                val lp = normalizeRelPath(rawLp)
                val u = rawUrl.trim()
                if (lp.isNotBlank() && u.isNotBlank()) map[lp] = u
            }
            val trimmed = map.entries.toList().takeLast(300)
            val outArr = JSONArray()
            for ((lp, u) in trimmed) {
                outArr.put(JSONObject().put("lp", lp).put("url", u))
            }
            syncPrefs.edit().putString(KEY_PENDING_FORCED_IMAGES, outArr.toString()).apply()
        }
    }

    private fun loadPendingForcedImages(): List<Pair<String, String>> = synchronized(syncPrefs) {
        val raw = syncPrefs.getString(KEY_PENDING_FORCED_IMAGES, null) ?: return emptyList()
        runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val lp = normalizeRelPath(o.optString("lp", ""))
                    val u = o.optString("url", "").trim()
                    if (lp.isNotBlank() && u.isNotBlank()) add(lp to u)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun removePendingForcedImages(succeededRelPaths: Set<String>) {
        if (succeededRelPaths.isEmpty()) return
        synchronized(syncPrefs) {
            val current = loadPendingForcedImages().filter { it.first !in succeededRelPaths }
            val outArr = JSONArray()
            for ((lp, u) in current) {
                outArr.put(JSONObject().put("lp", lp).put("url", u))
            }
            syncPrefs.edit().putString(KEY_PENDING_FORCED_IMAGES, outArr.toString()).apply()
        }
    }

    private fun enqueueManifestUpdatedImages(mf: JSONObject) {
        val arr = mf.optJSONArray("updated_images") ?: return
        val list = ArrayList<Pair<String, String>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val lp = normalizeRelPath(o.optString("local_path", ""))
            val u = o.optString("url", "").trim()
            if (lp.isNotBlank() && u.isNotBlank()) list.add(lp to u)
        }
        enqueuePendingForcedImages(list)
    }

    private fun loadActive404CooldownSet(nowMs: Long = System.currentTimeMillis()): Set<String> = synchronized(syncPrefs) {
        val raw = syncPrefs.getString(KEY_MISSING_IMAGE_404_JSON, null) ?: return emptySet()
        runCatching {
            val o = JSONObject(raw)
            val active = HashSet<String>()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                val exp = o.optLong(k, 0L)
                if (exp > nowMs) active.add(k)
            }
            active
        }.getOrDefault(emptySet())
    }

    private fun recordMissingImage404s(relPaths: Set<String>, nowMs: Long = System.currentTimeMillis()) {
        if (relPaths.isEmpty()) return
        synchronized(syncPrefs) {
            val map = LinkedHashMap<String, Long>()
            runCatching {
                val raw = syncPrefs.getString(KEY_MISSING_IMAGE_404_JSON, null)
                if (!raw.isNullOrBlank()) {
                    val o = JSONObject(raw)
                    val it = o.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        val exp = o.optLong(k, 0L)
                        if (exp > nowMs) map[k] = exp
                    }
                }
            }
            val expAt = nowMs + MISSING_404_TTL_MS
            for (rel in relPaths) map[rel] = expAt
            val trimmed = map.entries.toList().takeLast(600)
            val out = JSONObject()
            for ((k, v) in trimmed) out.put(k, v)
            syncPrefs.edit().putString(KEY_MISSING_IMAGE_404_JSON, out.toString()).apply()
        }
    }

    /**
     * Prepares BOTH the complete SQLite database AND the 3,759-image portrait/kimarite pack
     * before entering the main app so Frame 0 has 100% complete data & portraits:
     *  - Both downloads support HTTP Range (206 Partial Content) resumable download + multi-mirror fallback + Pause/Resume.
     *  - Both enforce full SHA-256 verification before extraction.
     *  - DB enforces PRAGMA quick_check + core 4-table non-empty validation + `.db_complete_v1` marker.
     *  - Images enforce full unzip + `.unpacked_v2` marker + immediate O(1) inventory build.
     */
    suspend fun initializeAllInitialData(onProgress: (BootstrapProgress) -> Unit): Result<Unit> =
        withContext(Dispatchers.IO) {
            writeMutex.withLock {
                try {
                    val dbAlreadyReady = database.isReady()
                    val imagesAlreadyReady = database.hasImagesReadyQuick()
                    if (dbAlreadyReady && imagesAlreadyReady) {
                        sweepOrphanBootstrapTempFiles()
                        database.refreshImageInventory()
                        onProgress(BootstrapProgress(BootstrapStage.Ready, "準備完了", 1f))
                        return@withLock Result.success(Unit)
                    }

                    database.dataRootDir.mkdirs()
                    val assetList = context.assets.list("") ?: emptyArray()
                    var cachedManifestResult: ManifestFetchResult? = null
                    var cachedManifest: JSONObject? = null
                    suspend fun fetchManifestOnce(forceAuthoritative: Boolean = false): JSONObject {
                        if (!forceAuthoritative) {
                            cachedManifest?.let { return it }
                        }
                        val (saved, savedTot, isImg) = peekPartialBootstrapState()
                        onProgress(
                            BootstrapProgress(
                                stage = BootstrapStage.Checking,
                                message = if (isImg) "画像パック情報を確認中..." else "最新のデータ情報を確認中...",
                                fraction = if (saved > 0L && savedTot > 0L) (saved.toFloat() / savedTot.toFloat()).coerceIn(0f, 0.99f) else null,
                                downloadedBytes = saved,
                                totalBytes = savedTot,
                                resumedFromBytes = saved
                            )
                        )
                        val fetched = if (forceAuthoritative) fetchManifestAuthoritative() else fetchManifestResilient()
                        val loaded = JSONObject(fetched.text)
                        currentCoroutineContext().ensureActive()
                        cachedManifestResult = fetched
                        cachedManifest = loaded
                        return loaded
                    }

                    // -----------------------------------------------------------------
                    // Phase 1 & 2: SQLite Database (Download + SHA-256 + Extract + Verify)
                    // -----------------------------------------------------------------
                    if (!dbAlreadyReady) {
                        if (database.dbCompleteMarker.exists()) {
                            database.dbCompleteMarker.delete()
                        }
                        val tmpFile = File(database.dataRootDir, "sumo_release.db.tmp")
                        try {
                            if (tmpFile.exists()) tmpFile.delete()
                            val bundledDb = when {
                                "sumo_release.db.bin" in assetList -> "sumo_release.db.bin"
                                "sumo_release.db" in assetList -> "sumo_release.db"
                                else -> null
                            }

                            if (bundledDb != null) {
                                onProgress(BootstrapProgress(BootstrapStage.ExtractingDb, "同梱データベースを展開中...", 0.10f))
                                context.assets.open(bundledDb).use { raw ->
                                    unpackStreamToTempDb(raw, tmpFile, 320L * 1024 * 1024) { done, est ->
                                        val frac = (0.10f + 0.80f * (done.toFloat() / est.toFloat())).coerceIn(0.10f, 0.90f)
                                        onProgress(BootstrapProgress(BootstrapStage.ExtractingDb, "同梱データベースを展開中...", frac, done, est))
                                    }
                                }
                                validateTempDatabase(tmpFile, onProgress)
                                swapDatabaseFileAndMarkComplete(tmpFile, sha256 = "bundled")
                            } else {
                                var mf = fetchManifestOnce()
                                var remoteSchemaVer = mf.optInt("schema_version", SumoDatabase.REQUIRED_DB_SCHEMA_VERSION)
                                if (remoteSchemaVer > SumoDatabase.REQUIRED_DB_SCHEMA_VERSION) {
                                    error("新しいアプリバージョンが必要です（DBスキーマ v$remoteSchemaVer）")
                                }
                                val artifacts = mf.optJSONObject("artifacts")
                                val gzMeta = artifacts?.optJSONObject("sumo_release.db.gz")
                                val dbMeta = artifacts?.optJSONObject("sumo_release.db")
                                var expectedGzSha = gzMeta?.optString("sha256", "")?.ifBlank { null }
                                val manifestGzBytes = gzMeta?.optLong("size_bytes", 0L) ?: 0L
                                val estUncompressedBytes = (dbMeta?.optLong("size_bytes", 0L) ?: 0L)
                                    .takeIf { it > 0L } ?: (320L * 1024 * 1024)

                                val partFile = dbPartFile
                                val actualGzSha = downloadReleaseAssetResumable(
                                    assetName = "sumo_release.db.gz",
                                    partFile = partFile,
                                    expectedSha = expectedGzSha,
                                    expectedTotalBytes = manifestGzBytes,
                                    preferMirror = cachedManifestResult?.viaCdnMirror == true,
                                    strictExpectedSize = cachedManifestResult?.fromAuthoritativeOrigin == true || expectedGzSha == null,
                                    expectedMagic = byteArrayOf(0x1F.toByte(), 0x8B.toByte()),
                                    onDownloading = { done, total, speed, resumedFrom ->
                                        val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                                        val msg = if (resumedFrom > 0L) {
                                            "データベースを前回の続きから取得中..."
                                        } else {
                                            "データベースをダウンロード中..."
                                        }
                                        onProgress(
                                            BootstrapProgress(
                                                stage = BootstrapStage.DownloadingDb,
                                                message = msg,
                                                fraction = frac,
                                                downloadedBytes = done,
                                                totalBytes = total,
                                                speedBytesPerSec = speed,
                                                resumedFromBytes = resumedFrom
                                            )
                                        )
                                    },
                                    onVerifying = { total ->
                                        onProgress(
                                            BootstrapProgress(
                                                stage = BootstrapStage.VerifyingDb,
                                                message = "データベースの整合性（SHA-256）を検証中...",
                                                fraction = 1f,
                                                downloadedBytes = total,
                                                totalBytes = total
                                            )
                                        )
                                    }
                                )

                                // If manifest came from a cached CDN POP during a weekly base rebuild, re-fetch
                                // authoritative manifest and re-check SHA-256 before discarding an 80 MB download!
                                if (expectedGzSha != null && !actualGzSha.equals(expectedGzSha, ignoreCase = true) &&
                                    cachedManifestResult?.fromAuthoritativeOrigin != true
                                ) {
                                    val freshMf = runCatching { fetchManifestOnce(forceAuthoritative = true) }.getOrNull()
                                    if (freshMf != null) {
                                        mf = freshMf
                                        remoteSchemaVer = mf.optInt("schema_version", SumoDatabase.REQUIRED_DB_SCHEMA_VERSION)
                                        expectedGzSha = mf.optJSONObject("artifacts")
                                            ?.optJSONObject("sumo_release.db.gz")
                                            ?.optString("sha256", "")
                                            ?.ifBlank { null }
                                    }
                                }
                                if (remoteSchemaVer > SumoDatabase.REQUIRED_DB_SCHEMA_VERSION) {
                                    clearResumablePart(partFile)
                                    error("新しいアプリバージョンが必要です（DBスキーマ v$remoteSchemaVer）")
                                }
                                if (expectedGzSha != null && !actualGzSha.equals(expectedGzSha, ignoreCase = true)) {
                                    clearResumablePart(partFile)
                                    error("データベースの整合性検証（SHA-256）に失敗しました。再試行してください。")
                                }

                                currentCoroutineContext().ensureActive()
                                onProgress(
                                    BootstrapProgress(
                                        stage = BootstrapStage.ExtractingDb,
                                        message = "データベースを展開中...",
                                        fraction = 0f,
                                        downloadedBytes = 0L,
                                        totalBytes = estUncompressedBytes
                                    )
                                )
                                FileInputStream(partFile).use { fis ->
                                    unpackStreamToTempDb(fis, tmpFile, estUncompressedBytes) { written, est ->
                                        val frac = (written.toFloat() / est.toFloat()).coerceIn(0f, 0.99f)
                                        onProgress(
                                            BootstrapProgress(
                                                stage = BootstrapStage.ExtractingDb,
                                                message = "データベースを展開中...",
                                                fraction = frac,
                                                downloadedBytes = written,
                                                totalBytes = est
                                            )
                                        )
                                    }
                                }

                                validateTempDatabase(tmpFile, onProgress)
                                swapDatabaseFileAndMarkComplete(tmpFile, sha256 = actualGzSha, schemaVersion = remoteSchemaVer)
                                runCatching { markBakedPatchesApplied(mf) }
                                clearResumablePart(partFile)
                            }
                        } finally {
                            if (tmpFile.exists()) tmpFile.delete()
                        }
                    }

                    // -----------------------------------------------------------------
                    // Phase 3 & 4: Portrait & Kimarite Image Pack (Resumable + SHA-256 + Unzip)
                    // -----------------------------------------------------------------
                    if (!database.hasImagesReadyQuick()) {
                        val marker = database.imagesCompleteMarker
                        if (marker.exists()) marker.delete()

                        if ("images_pack.zip" in assetList) {
                            onProgress(
                                BootstrapProgress(
                                    stage = BootstrapStage.ExtractingImages,
                                    message = "力士・決まり手画像を展開中...",
                                    fraction = 0f,
                                    detailCount = 0,
                                    detailTotal = 3759
                                )
                            )
                            if (database.imagesDir.exists()) database.imagesDir.deleteRecursively()
                            database.imagesDir.mkdirs()
                            context.assets.open("images_pack.zip").use { raw ->
                                unzipIntoImages(raw) { count ->
                                    val frac = (count.toFloat() / 3759f).coerceIn(0f, 0.99f)
                                    onProgress(
                                        BootstrapProgress(
                                            stage = BootstrapStage.ExtractingImages,
                                            message = "力士・決まり手画像を展開中...",
                                            fraction = frac,
                                            detailCount = count,
                                            detailTotal = 3759
                                        )
                                    )
                                }
                            }
                            marker.writeText("ok")
                        } else {
                            var mf = fetchManifestOnce()
                            val zipMeta = mf.optJSONObject("artifacts")?.optJSONObject("images_pack.zip")
                            val imgCountExpected = mf.optJSONObject("images")?.optInt("file_count", 3759)
                                ?.takeIf { it > 0 } ?: 3759
                            var expectedZipSha = zipMeta?.optString("sha256", "")?.ifBlank { null }
                            val expectedZipBytes = zipMeta?.optLong("size_bytes", 0L) ?: 0L

                            val partFile = imagesPartFile
                            val actualZipSha = downloadReleaseAssetResumable(
                                assetName = "images_pack.zip",
                                partFile = partFile,
                                expectedSha = expectedZipSha,
                                expectedTotalBytes = expectedZipBytes,
                                preferMirror = cachedManifestResult?.viaCdnMirror == true,
                                strictExpectedSize = cachedManifestResult?.fromAuthoritativeOrigin == true || expectedZipSha == null,
                                expectedMagic = byteArrayOf(0x50, 0x4B, 0x03, 0x04),
                                onDownloading = { done, total, speed, resumedFrom ->
                                    val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                                    val msg = if (resumedFrom > 0L) {
                                        "力士・決まり手画像を前回の続きから取得中..."
                                    } else {
                                        "力士・決まり手画像をダウンロード中..."
                                    }
                                    onProgress(
                                        BootstrapProgress(
                                            stage = BootstrapStage.DownloadingImages,
                                            message = msg,
                                            fraction = frac,
                                            downloadedBytes = done,
                                            totalBytes = total,
                                            speedBytesPerSec = speed,
                                            resumedFromBytes = resumedFrom
                                        )
                                    )
                                },
                                onVerifying = { total ->
                                    onProgress(
                                        BootstrapProgress(
                                            stage = BootstrapStage.VerifyingImages,
                                            message = "画像パックの整合性（SHA-256）を検証中...",
                                            fraction = 1f,
                                            downloadedBytes = total,
                                            totalBytes = total
                                        )
                                    )
                                }
                            )

                            if (expectedZipSha != null && !actualZipSha.equals(expectedZipSha, ignoreCase = true) &&
                                cachedManifestResult?.fromAuthoritativeOrigin != true
                            ) {
                                val freshMf = runCatching { fetchManifestOnce(forceAuthoritative = true) }.getOrNull()
                                if (freshMf != null) {
                                    mf = freshMf
                                    expectedZipSha = mf.optJSONObject("artifacts")
                                        ?.optJSONObject("images_pack.zip")
                                        ?.optString("sha256", "")
                                        ?.ifBlank { null }
                                }
                            }
                            if (expectedZipSha != null && !actualZipSha.equals(expectedZipSha, ignoreCase = true)) {
                                clearResumablePart(partFile)
                                error("画像パックの整合性検証（SHA-256）に失敗しました。再試行してください。")
                            }

                            currentCoroutineContext().ensureActive()
                            onProgress(
                                BootstrapProgress(
                                    stage = BootstrapStage.ExtractingImages,
                                    message = "力士・決まり手画像を展開中...",
                                    fraction = 0f,
                                    detailCount = 0,
                                    detailTotal = imgCountExpected
                                )
                            )
                            if (database.imagesDir.exists()) database.imagesDir.deleteRecursively()
                            database.imagesDir.mkdirs()
                            FileInputStream(partFile).use { fis ->
                                unzipIntoImages(fis) { count ->
                                    val frac = (count.toFloat() / imgCountExpected.toFloat()).coerceIn(0f, 0.99f)
                                    onProgress(
                                        BootstrapProgress(
                                            stage = BootstrapStage.ExtractingImages,
                                            message = "力士・決まり手画像を展開中...",
                                            fraction = frac,
                                            detailCount = count,
                                            detailTotal = imgCountExpected
                                        )
                                    )
                                }
                            }
                            marker.writeText("ok|$actualZipSha|${Instant.now()}")
                            enqueueManifestUpdatedImages(mf)
                            clearResumablePart(partFile)
                        }
                    }

                    sweepOrphanBootstrapTempFiles()
                    database.refreshImageInventory(force = true)
                    onProgress(BootstrapProgress(BootstrapStage.Ready, "準備完了", 1f))
                    Result.success(Unit)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }

    private suspend fun validateTempDatabase(
        tmpFile: File,
        onProgress: (BootstrapProgress) -> Unit
    ) {
        currentCoroutineContext().ensureActive()
        onProgress(
            BootstrapProgress(
                stage = BootstrapStage.ValidatingDb,
                message = "データベースの完全性を検証中...",
                fraction = 0.96f
            )
        )
        val testDb = SQLiteDatabase.openDatabase(
            tmpFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        try {
            val integrity = testDb.rawQuery("PRAGMA quick_check", null).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            if (!integrity.equals("ok", ignoreCase = true)) {
                error("データベースの整合性チェックに失敗しました（$integrity）")
            }
            val requiredTables = arrayOf("basho", "rikishi", "banzuke", "torikumi")
            for (tbl in requiredTables) {
                val hasRow = testDb.rawQuery("SELECT 1 FROM $tbl LIMIT 1", null).use { it.moveToFirst() }
                if (!hasRow) {
                    error("データベースが不完全です（$tbl テーブルが空です）")
                }
            }
        } finally {
            testDb.close()
        }
    }

    private suspend fun unpackStreamToTempDb(
        raw: InputStream,
        tmpFile: File,
        estTotalBytes: Long,
        onBytes: (Long, Long) -> Unit
    ) {
        BufferedInputStream(raw, 128 * 1024).use { bis ->
            bis.mark(4)
            val b0 = bis.read()
            val b1 = bis.read()
            bis.reset()
            val isGzip = (b0 == 0x1F && b1 == 0x8B)
            val src: InputStream = if (isGzip) GZIPInputStream(bis, 128 * 1024) else bis
            src.use { stream ->
                BufferedOutputStream(FileOutputStream(tmpFile), 128 * 1024).use { out ->
                    val buf = ByteArray(128 * 1024)
                    var written = 0L
                    var lastEmit = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                        if (written - lastEmit >= 8L * 1024 * 1024) {
                            lastEmit = written
                            onBytes(written, estTotalBytes)
                        }
                    }
                    onBytes(written, estTotalBytes.coerceAtLeast(written))
                }
            }
        }
    }

    private fun markBakedPatchesApplied(mf: JSONObject) {
        val baseDbPatchId = mf.optString("base_db_patch_id", "").ifBlank { null } ?: return
        val patches = mf.optJSONArray("patches") ?: JSONArray()
        var baseIdx = -1
        for (i in 0 until patches.length()) {
            if (patches.getJSONObject(i).optString("patch_id", "") == baseDbPatchId) {
                baseIdx = i
                break
            }
        }
        val d = database.open()
        val nowIso = Instant.now().toString()
        d.beginTransactionNonExclusive()
        try {
            // Only stamp manifest entries up to baseIdx when baseDbPatchId is still present in patches[].
            // If baseDbPatchId was evicted past the 30-patch retention cap, never stamp newer patches as applied!
            if (baseIdx >= 0) {
                for (i in 0..baseIdx) {
                    val p = patches.getJSONObject(i)
                    val pid = p.optString("patch_id", "").trim()
                    if (pid.isBlank()) continue
                    val createdIso = p.optString("created_at", "").ifBlank { p.optString("generated_at", "") }.trim().ifBlank { nowIso }
                    val cv = ContentValues().apply {
                        put("key", "patch_applied:$pid")
                        put("value", p.optString("basho_id", ""))
                        put("updated_at", createdIso)
                    }
                    d.insertWithOnConflict("scrape_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            } else {
                val derivedBid = baseDbPatchId.substringBefore("_").takeIf { BASHO_ID_REGEX.matches(it) }
                    ?: mf.optString("latest_basho_id", "")
                val baseTs = mf.optString("base_db_rebuilt_at", "")
                    .ifBlank { mf.optString("updated_at", "") }
                    .trim()
                    .ifBlank { nowIso }
                val baseCv = ContentValues().apply {
                    put("key", "patch_applied:$baseDbPatchId")
                    put("value", derivedBid)
                    put("updated_at", baseTs)
                }
                d.insertWithOnConflict("scrape_meta", null, baseCv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        val bakedIds = HashSet<String>()
        if (baseIdx >= 0) {
            for (i in 0..baseIdx) {
                val pid = patches.getJSONObject(i).optString("patch_id", "").trim()
                if (pid.isNotBlank()) bakedIds.add(pid)
            }
        }
        bakedIds.add(baseDbPatchId)
        ingestAppliedPatchesFromManifest(mf, bakedIds)
    }

    private fun swapDatabaseFileAndMarkComplete(
        tmpFile: File,
        sha256: String,
        schemaVersion: Int = SumoDatabase.REQUIRED_DB_SCHEMA_VERSION
    ) {
        database.replaceDatabaseFile(tmpFile = tmpFile, sha256 = sha256, schemaVersion = schemaVersion)
    }

    private suspend fun unzipIntoImages(input: InputStream, onProgressCount: (Int) -> Unit = {}): Int {
        database.imagesDir.mkdirs()
        val rootPath = database.imagesDir.toPath().toAbsolutePath().normalize()
        val createdDirs = HashSet<File>(64)
        var extracted = 0
        ZipInputStream(BufferedInputStream(input, 64 * 1024)).use { zis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zis.nextEntry ?: break
                val cleanName = normalizeRelPath(entry.name)
                if (cleanName.isBlank()) {
                    zis.closeEntry()
                    continue
                }
                if (cleanName.contains("..")) {
                    val norm = rootPath.resolve(cleanName).normalize()
                    if (!norm.startsWith(rootPath)) {
                        throw SecurityException("Invalid zip path: ${entry.name}")
                    }
                }
                val dest = File(database.imagesDir, cleanName)
                if (entry.isDirectory) {
                    if (createdDirs.add(dest)) dest.mkdirs()
                } else {
                    dest.parentFile?.let { p ->
                        if (createdDirs.add(p)) p.mkdirs()
                    }
                    FileOutputStream(dest).use { out ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    extracted++
                    if (extracted % 120 == 0) {
                        onProgressCount(extracted)
                    }
                }
                zis.closeEntry()
            }
        }
        onProgressCount(extracted)
        return extracted
    }

    private data class ManifestFetchResult(
        val text: String,
        val viaCdnMirror: Boolean,
        val fromAuthoritativeOrigin: Boolean
    )

    private fun normalizeRelPath(raw: String): String {
        var rel = raw.replace('\\', '/').trimStart('/')
        while (rel.startsWith("images/")) {
            rel = rel.removePrefix("images/").trimStart('/')
        }
        return rel
    }

    private fun extractMediaRelFromUrl(urlStr: String): String? {
        val jsdIdx = urlStr.indexOf("/gh/radiofor/GrandSumo@media/")
        if (jsdIdx >= 0) {
            return urlStr.substring(jsdIdx + "/gh/radiofor/GrandSumo@media/".length).trimStart('/')
        }
        val rawIdx = urlStr.indexOf("raw.githubusercontent.com/radiofor/GrandSumo/media/")
        if (rawIdx >= 0) {
            return urlStr.substring(rawIdx + "raw.githubusercontent.com/radiofor/GrandSumo/media/".length).trimStart('/')
        }
        return null
    }

    private suspend fun fetchTextCancellable(
        urlStr: String,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 20_000
    ): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Pragma", "no-cache")
            setRequestProperty("User-Agent", if (urlStr.contains("sumo.or.jp")) MOBILE_BROWSER_UA else "GrandSumoAndroid/1.0")
            setRequestProperty("Accept-Language", "ja,en;q=0.8")
            setRequestProperty("Accept-Encoding", "gzip")
        }
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                CoroutineScope(Dispatchers.IO).launch { runCatching { conn.disconnect() } }
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            val code = conn.responseCode
            if (code !in 200..299) {
                throw HttpStatusException(code, urlStr)
            }
            val isGzip = conn.contentEncoding?.equals("gzip", ignoreCase = true) == true
            val stream = if (isGzip) GZIPInputStream(BufferedInputStream(conn.inputStream)) else BufferedInputStream(conn.inputStream)
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            cancelHandle?.dispose()
            conn.disconnect()
        }
    }

    private data class ManifestFreshnessKey(
        val updatedAt: String,
        val patchStamp: String,
        val latestPatchId: String,
        val patchCount: Int
    )

    private fun extractManifestFreshnessKey(jsonText: String): ManifestFreshnessKey =
        runCatching {
            val o = JSONObject(jsonText)
            val pid = o.optString("latest_patch_id", "").trim()
            val stamp = if ('_' in pid) pid.substringAfter('_') else ""
            ManifestFreshnessKey(
                updatedAt = o.optString("updated_at", "").trim(),
                patchStamp = stamp,
                latestPatchId = pid,
                patchCount = o.optJSONArray("patches")?.length() ?: 0
            )
        }.getOrDefault(ManifestFreshnessKey("", "", "", 0))

    private fun pickFresherManifest(a: ManifestFetchResult?, b: ManifestFetchResult?): ManifestFetchResult? {
        if (a == null) return b
        if (b == null) return a
        val ka = extractManifestFreshnessKey(a.text)
        val kb = extractManifestFreshnessKey(b.text)
        return when {
            ka.updatedAt != kb.updatedAt && ka.updatedAt.isNotBlank() && kb.updatedAt.isNotBlank() ->
                if (ka.updatedAt > kb.updatedAt) a else b
            ka.patchStamp != kb.patchStamp && ka.patchStamp.isNotBlank() && kb.patchStamp.isNotBlank() ->
                if (ka.patchStamp > kb.patchStamp) a else b
            ka.latestPatchId != kb.latestPatchId && (ka.latestPatchId.isNotBlank() || kb.latestPatchId.isNotBlank()) ->
                when {
                    ka.latestPatchId.isBlank() -> b
                    kb.latestPatchId.isBlank() -> a
                    else -> if (ka.latestPatchId > kb.latestPatchId) a else b
                }
            ka.patchCount != kb.patchCount -> if (ka.patchCount > kb.patchCount) a else b
            a.fromAuthoritativeOrigin && !b.fromAuthoritativeOrigin -> a
            else -> b
        }
    }

    /**
     * Fetches manifest.json strictly from zero-cache / authoritative origins (direct GitHub Release,
     * raw.githubusercontent.com, or zero-cache origin proxies) to resolve stale CDN SHA-256 mismatches.
     */
    private suspend fun fetchManifestAuthoritative(): ManifestFetchResult {
        val urls = listOf(
            "$baseUrl/manifest.json" to false,
            "https://gh-proxy.org/$baseUrl/manifest.json" to true,
            "https://gh-proxy.com/https://raw.githubusercontent.com/radiofor/GrandSumo/media/sync/manifest.json" to true,
            "https://raw.githubusercontent.com/radiofor/GrandSumo/media/sync/manifest.json" to true
        )
        val raceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val parentHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) raceScope.cancel()
        }
        val winner = CompletableDeferred<ManifestFetchResult>()
        val remaining = AtomicInteger(urls.size)
        try {
            for ((u, viaMirror) in urls) {
                raceScope.launch {
                    try {
                        val txt = fetchTextCancellable(u, connectTimeoutMs = 6_000, readTimeoutMs = 8_000)
                        val obj = JSONObject(txt)
                        if (!obj.has("patches") && !obj.has("artifacts")) error("Invalid manifest JSON")
                        winner.complete(ManifestFetchResult(txt, viaCdnMirror = viaMirror, fromAuthoritativeOrigin = true))
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (remaining.decrementAndGet() == 0) winner.completeExceptionally(t)
                    }
                }
            }
            return winner.await()
        } finally {
            parentHandle?.dispose()
            raceScope.cancel()
        }
    }

    /**
     * Races all mainland-friendly CDN & zero-cache proxy mirrors in parallel.
     * If a cached jsDelivr edge responds first, waits briefly (up to 1.2s) for the zero-cache origin proxy
     * and picks whichever manifest has the newer latest_patch_id / updated_at so a stale POP never wins.
     */
    private suspend fun fetchManifestFromCdnMirrors(): ManifestFetchResult {
        val mirrorBases = MEDIA_CDN_BASES.filter { !it.startsWith("https://raw.githubusercontent.com/") }
        val raceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val parentHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) raceScope.cancel()
        }
        val firstAny = CompletableDeferred<ManifestFetchResult>()
        val zeroCacheResult = CompletableDeferred<ManifestFetchResult?>()
        val remaining = AtomicInteger(mirrorBases.size)
        val hasZeroCacheMirror = mirrorBases.any { it.contains("gh-proxy.com") }
        if (!hasZeroCacheMirror) zeroCacheResult.complete(null)
        try {
            for (cdnBase in mirrorBases) {
                val isZeroCacheProxy = cdnBase.contains("gh-proxy.com")
                raceScope.launch {
                    try {
                        val txt = fetchTextCancellable(
                            "$cdnBase/sync/manifest.json",
                            connectTimeoutMs = 5_000,
                            readTimeoutMs = 7_000
                        )
                        val obj = JSONObject(txt)
                        if (!obj.has("patches") && !obj.has("artifacts")) {
                            error("Invalid manifest JSON from $cdnBase")
                        }
                        val res = ManifestFetchResult(
                            text = txt,
                            viaCdnMirror = true,
                            fromAuthoritativeOrigin = isZeroCacheProxy
                        )
                        if (isZeroCacheProxy) zeroCacheResult.complete(res)
                        firstAny.complete(res)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        if (isZeroCacheProxy) zeroCacheResult.complete(null)
                        if (remaining.decrementAndGet() == 0) {
                            firstAny.completeExceptionally(t)
                        }
                    }
                }
            }
            val first = firstAny.await()
            if (first.fromAuthoritativeOrigin || !hasZeroCacheMirror) {
                return first
            }
            // Give the zero-cache origin proxy a brief 1.2s window to beat any stale jsDelivr edge POP
            val freshOrigin = withTimeoutOrNull(1_200L) { zeroCacheResult.await() }
            return pickFresherManifest(first, freshOrigin) ?: first
        } finally {
            parentHandle?.dispose()
            raceScope.cancel()
        }
    }

    private suspend fun fetchManifestResilient(): ManifestFetchResult {
        // Detached race scope ensures winning immediately never blocks on a blackholed losing TCP socket.
        // Races authoritative origins (GitHub Release + raw.githubusercontent.com) alongside parallel China-friendly mirrors.
        val raceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val parentHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) raceScope.cancel()
        }
        val ghJob = raceScope.async {
            suspendCancellableCatching {
                val txt = fetchTextCancellable(
                    "$baseUrl/manifest.json",
                    connectTimeoutMs = 6_000,
                    readTimeoutMs = 9_000
                )
                val obj = JSONObject(txt)
                if (!obj.has("patches") && !obj.has("artifacts")) {
                    error("Invalid manifest JSON from GitHub")
                }
                ManifestFetchResult(txt, viaCdnMirror = false, fromAuthoritativeOrigin = true)
            }
        }
        val rawJob = raceScope.async {
            suspendCancellableCatching {
                val txt = fetchTextCancellable(
                    "https://raw.githubusercontent.com/radiofor/GrandSumo/media/sync/manifest.json",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 8_000
                )
                val obj = JSONObject(txt)
                if (!obj.has("patches") && !obj.has("artifacts")) {
                    error("Invalid manifest JSON from raw.githubusercontent.com")
                }
                ManifestFetchResult(txt, viaCdnMirror = true, fromAuthoritativeOrigin = true)
            }
        }
        val cdnJob = raceScope.async {
            suspendCancellableCatching { fetchManifestFromCdnMirrors() }
        }
        try {
            // Give GitHub Release a brief 1.5s head start (instant outside GFW/VPN); never stall mainland users
            val fastGh = withTimeoutOrNull(1_500L) { ghJob.await() }
            if (fastGh != null && fastGh.isSuccess) {
                return fastGh.getOrThrow()
            }
            // Race China-friendly parallel mirrors alongside raw.githubusercontent.com with zero artificial stall
            val firstNonGh = CompletableDeferred<ManifestFetchResult?>()
            val nonGhRemaining = AtomicInteger(2)
            raceScope.launch {
                val r = runCatching { cdnJob.await() }.getOrNull()
                if (r != null && r.isSuccess) {
                    firstNonGh.complete(r.getOrThrow())
                } else if (nonGhRemaining.decrementAndGet() == 0) {
                    firstNonGh.complete(null)
                }
            }
            raceScope.launch {
                val r = runCatching { rawJob.await() }.getOrNull()
                if (r != null && r.isSuccess) {
                    firstNonGh.complete(r.getOrThrow())
                } else if (nonGhRemaining.decrementAndGet() == 0) {
                    firstNonGh.complete(null)
                }
            }
            val raced = firstNonGh.await()
            if (raced != null) {
                var best: ManifestFetchResult = raced
                if (ghJob.isCompleted) pickFresherManifest(best, runCatching { ghJob.await().getOrNull() }.getOrNull())?.let { best = it }
                if (rawJob.isCompleted) pickFresherManifest(best, runCatching { rawJob.await().getOrNull() }.getOrNull())?.let { best = it }
                if (cdnJob.isCompleted) pickFresherManifest(best, runCatching { cdnJob.await().getOrNull() }.getOrNull())?.let { best = it }
                return best
            }
            val slowGh = fastGh ?: ghJob.await()
            if (slowGh.isSuccess) {
                return slowGh.getOrThrow()
            }
            val cdnErr = runCatching { cdnJob.await().exceptionOrNull() }.getOrNull()
            val rawErr = runCatching { rawJob.await().exceptionOrNull() }.getOrNull()
            throw (slowGh.exceptionOrNull() ?: rawErr ?: cdnErr ?: IllegalStateException("manifest取得失敗"))
        } finally {
            parentHandle?.dispose()
            raceScope.cancel()
        }
    }

    private suspend fun downloadReleaseAssetResumable(
        assetName: String,
        partFile: File,
        expectedSha: String?,
        expectedTotalBytes: Long,
        preferMirror: Boolean,
        strictExpectedSize: Boolean = true,
        expectedMagic: ByteArray?,
        onDownloading: (done: Long, total: Long, speedBps: Long, resumedFrom: Long) -> Unit,
        onVerifying: (total: Long) -> Unit
    ): String {
        val directUrl = "$baseUrl/$assetName"
        val mirrorUrls = RELEASE_ASSET_PROXY_BASES.map { "$it/$assetName" }
        val candidates = if (preferMirror) mirrorUrls + directUrl else listOf(directUrl) + mirrorUrls
        var lastErr: Throwable? = null
        for (url in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                return downloadFileResumable(
                    urlStr = url,
                    partFile = partFile,
                    expectedSha = expectedSha,
                    expectedTotalBytes = expectedTotalBytes,
                    strictExpectedSize = strictExpectedSize,
                    expectedMagic = expectedMagic,
                    onDownloading = onDownloading,
                    onVerifying = onVerifying
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw (lastErr ?: IllegalStateException("ダウンロードに失敗しました: $assetName"))
    }

    private suspend fun downloadPatchWithMirrors(
        root: String,
        relFile: String,
        dest: File,
        expectedSha: String?,
        preferCdn: Boolean,
        onBytes: (Long, Long) -> Unit
    ): Pair<String, Boolean> {
        val cleanName = relFile.substringAfterLast('/')
        val ghUrls = listOf("$root/$cleanName")
        val cdnUrls = MEDIA_CDN_BASES.map { "$it/sync/patches/$cleanName" }
        val candidates = if (preferCdn) {
            cdnUrls.map { it to true } + ghUrls.map { it to false }
        } else {
            ghUrls.map { it to false } + cdnUrls.map { it to true }
        }
        var lastErr: Throwable? = null
        for ((url, isCdn) in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                val sha = downloadFile(url, dest, verifyGzip = cleanName.endsWith(".gz"), readTimeoutMs = 25_000, onBytes = onBytes)
                if (expectedSha != null && !sha.equals(expectedSha, ignoreCase = true)) {
                    if (dest.exists()) dest.delete()
                    error("SHA-256不一致: $url")
                }
                return sha to isCdn
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw (lastErr ?: IllegalStateException("パッチ取得失敗: $cleanName"))
    }

    private suspend fun downloadImageWithMirrors(
        urlStr: String,
        dest: File,
        readTimeoutMs: Int = 12_000
    ) {
        val mediaRel = extractMediaRelFromUrl(urlStr)
        val candidates = if (mediaRel != null) {
            MEDIA_CDN_BASES.map { "$it/$mediaRel" }
        } else {
            listOf(urlStr)
        }
        var lastErr: Throwable? = null
        var confirmed404: HttpStatusException? = null
        var cdn404Count = 0
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                dest.parentFile?.mkdirs()
                downloadFile(candidate, dest, verifyImage = true, readTimeoutMs = readTimeoutMs) { _, _ -> }
                return
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastErr = t
                if (t is HttpStatusException && (t.code == 404 || t.code == 410)) {
                    cdn404Count++
                    if (confirmed404 == null || candidate.contains("gh-proxy.com") || candidate.startsWith("https://raw.githubusercontent.com/")) {
                        confirmed404 = t
                    }
                    // Authoritative zero-cache origin proxy confirmed 404 -> no need to wait on GFW-blocked raw.githubusercontent.com
                    if (candidate.contains("gh-proxy.com") || candidate.startsWith("https://raw.githubusercontent.com/")) {
                        throw t
                    }
                }
            }
        }
        if (confirmed404 != null && cdn404Count >= 2) {
            throw confirmed404
        }
        throw (lastErr ?: IllegalStateException("画像取得失敗: $urlStr"))
    }

    // =========================================================================
    // 1. Layer A: Check manifest.json & Apply Lightweight Incremental Patches
    // =========================================================================

    suspend fun checkAndApplyCloudPatches(
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<CloudPatchResult> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            suspendCancellableCatching {
                checkAndApplyCloudPatchesLocked(onProgress)
            }
        }
    }

    private suspend fun checkAndApplyCloudPatchesLocked(
        onProgress: (SyncProgress) -> Unit,
        prefetchedManifest: ManifestFetchResult? = null,
        invalidateOnChange: Boolean = true,
        attemptedImagePathsOut: MutableSet<String>? = null
    ): CloudPatchResult {
        val root = baseUrl
        if (root.isBlank()) return CloudPatchResult(0, "配信URL未設定（スキップ）")
        if (!database.isReady()) return CloudPatchResult(0, "ローカルDB未構築")

        onProgress(SyncProgress(true, "パッチを確認中..."))
        val mfFetched = prefetchedManifest ?: fetchManifestResilient()
        var preferCdn = mfFetched.viaCdnMirror
        val mf = JSONObject(mfFetched.text)
        val remoteSchemaVer = mf.optInt("schema_version", SumoDatabase.REQUIRED_DB_SCHEMA_VERSION)
        if (remoteSchemaVer > SumoDatabase.REQUIRED_DB_SCHEMA_VERSION) {
            recordGitHubCheckNow()
            return CloudPatchResult(0, "新しいアプリバージョンが必要です（DBスキーマ v$remoteSchemaVer）")
        }

        val patches = mf.optJSONArray("patches") ?: JSONArray()
        val remoteLatestBasho = mf.optString("latest_basho_id", "").trim().ifBlank { null }

        // Detect whether local DB is too old to be bridged by retained incremental patches alone
        var d = database.open()
        val localLatestBasho = d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim()?.ifBlank { null } else null
        }
        val localLatestIncomplete = if (!localLatestBasho.isNullOrBlank()) {
            d.rawQuery(
                "SELECT COUNT(*) FROM torikumi WHERE basho_id = ? AND division_code = 1 AND day = 15 AND is_playoff = 0 " +
                    "AND ((winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1)",
                arrayOf(localLatestBasho)
            ).use { c -> !c.moveToFirst() || c.getInt(0) == 0 }
        } else false
        val localAppliedBeforeSwap = HashSet<String>()
        d.rawQuery("SELECT key FROM scrape_meta WHERE key LIKE 'patch_applied:%'", null).use { c ->
            while (c.moveToNext()) localAppliedBeforeSwap.add(c.getString(0).removePrefix("patch_applied:"))
        }
        val remoteBasePatchId = mf.optString("base_db_patch_id", "").trim().ifBlank { null }
        var replacedBase = false
        if (needsFullBaseRefresh(localLatestBasho, remoteLatestBasho, patches, localLatestIncomplete, localAppliedBeforeSwap, remoteBasePatchId)) {
            refreshBaseDatabaseFromManifestLocked(mf, remoteSchemaVer, mfFetched, onProgress)
            replacedBase = true
            d = database.open()
        }

        if (patches.length() == 0) {
            if (mfFetched.fromAuthoritativeOrigin || replacedBase) {
                recordGitHubCheckNow()
            } else {
                recordGitHubShortCooldown(3L * 60_000L)
            }
            return if (replacedBase) {
                CloudPatchResult(1, "最新データベース（${remoteLatestBasho ?: ""}）へ更新しました")
            } else {
                CloudPatchResult(0, "すでに最新の状態です")
            }
        }

        val applied = HashSet<String>()
        d.rawQuery("SELECT key FROM scrape_meta WHERE key LIKE 'patch_applied:%'", null).use { c ->
            while (c.moveToNext()) {
                applied.add(c.getString(0).removePrefix("patch_applied:"))
            }
        }
        // Enrich local update history with manifest row_summary for already-applied patches (even when up-to-date)
        ingestAppliedPatchesFromManifest(mf, applied)

        val pendingPatches = ArrayList<JSONObject>()
        for (i in 0 until patches.length()) {
            val p = patches.getJSONObject(i)
            val patchId = p.getString("patch_id").trim()
            if (patchId !in applied) pendingPatches.add(p)
        }

        var appliedCount = if (replacedBase) 1 else 0
        var partialError: String? = null
        var loopCompleted = false
        try {
            val totalPending = pendingPatches.size
            for ((idx, p) in pendingPatches.withIndex()) {
                val patchId = p.getString("patch_id").trim()
                if (!SAFE_PATCH_ID_REGEX.matches(patchId)) {
                    error("不正なパッチIDです: $patchId")
                }
                val relFile = p.getString("file").trimStart('/')
                val expectedSha = p.optString("sha256", "").ifBlank { null }
                val stepPrefix = if (totalPending > 1) " (${idx + 1}/$totalPending)" else ""
                val stepBaseFrac = idx.toFloat() / totalPending.coerceAtLeast(1).toFloat()
                val stepSpan = 1f / totalPending.coerceAtLeast(1).toFloat()

                onProgress(SyncProgress(true, "パッチ取得$stepPrefix", fraction = (stepBaseFrac + stepSpan * 0.15f).coerceIn(0.05f, 0.95f)))
                val tmpPatch = File(database.dataRootDir, "patch_$patchId.json.gz.dl")
                try {
                    val (actualPatchSha, usedCdn) = downloadPatchWithMirrors(
                        root = root,
                        relFile = relFile,
                        dest = tmpPatch,
                        expectedSha = expectedSha,
                        preferCdn = preferCdn
                    ) { done, tot ->
                        if (tot > 0L) {
                            val f = stepBaseFrac + stepSpan * (0.15f + 0.45f * (done.toFloat() / tot.toFloat()).coerceIn(0f, 1f))
                            onProgress(SyncProgress(true, "パッチ取得$stepPrefix", fraction = f.coerceIn(0.05f, 0.95f)))
                        }
                    }
                    preferCdn = usedCdn
                    if (expectedSha != null && !actualPatchSha.equals(expectedSha, ignoreCase = true)) {
                        error("パッチ $patchId のSHA-256検証に失敗しました")
                    }
                    onProgress(SyncProgress(true, "パッチ適用$stepPrefix", fraction = (stepBaseFrac + stepSpan * 0.70f).coerceIn(0.05f, 0.98f)))
                    val jsonText = FileInputStream(tmpPatch).use { fis ->
                        GZIPInputStream(BufferedInputStream(fis)).use { gz ->
                            gz.readBytes().toString(Charsets.UTF_8)
                        }
                    }
                    val dbCommitted = applyPatchJson(d, JSONObject(jsonText), onProgress, attemptedImagePathsOut)
                    if (dbCommitted) appliedCount++
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    // If earlier patches (or base DB replacement) already committed, preserve appliedCount
                    // so callers still invalidate DB & bitmap caches and refresh the UI cleanly!
                    if (appliedCount > 0) {
                        partialError = e.message ?: "一部パッチ取得失敗"
                        break
                    }
                    throw e
                } finally {
                    if (tmpPatch.exists()) tmpPatch.delete()
                }
            }
            loopCompleted = true
        } finally {
            if (appliedCount > 0 && (invalidateOnChange || !loopCompleted)) {
                database.invalidateCaches(preserveImageInventory = true)
            }
        }
        if (partialError == null) {
            if (mfFetched.fromAuthoritativeOrigin || appliedCount > 0) {
                recordGitHubCheckNow()
            } else {
                // Short 3-minute cooldown for CDN-only fallback avoids 3.7s stalls on rapid pull-to-refresh
                // while still picking up jsDelivr edge purges quickly.
                recordGitHubShortCooldown(3L * 60_000L)
            }
        }
        val patchOnlyCount = if (replacedBase) appliedCount - 1 else appliedCount
        val baseMsg = when {
            replacedBase && patchOnlyCount > 0 ->
                "最新ベースDB（${remoteLatestBasho ?: ""}）へ更新し、増分パッチ${patchOnlyCount}件を適用しました"
            replacedBase ->
                "古いデータベースを最新ベース（${remoteLatestBasho ?: ""}）へ自動更新しました"
            appliedCount == 0 ->
                "すでに最新の状態です"
            else ->
                "増分パッチを${appliedCount}件適用しました"
        }
        val msg = if (partialError != null) "$baseMsg（後続パッチ保留）" else baseMsg
        return CloudPatchResult(appliedCount, msg)
    }

    /**
     * Checks whether the local DB is too old to be brought up to date by the retained incremental
     * patches in manifest.json alone (either missing intermediate honbasho OR pruned intermediate patches
     * within the same honbasho when base_db_patch_id has already moved past local applied patches).
     */
    private fun needsFullBaseRefresh(
        localLatestBasho: String?,
        remoteLatestBasho: String?,
        patches: JSONArray,
        localLatestIncomplete: Boolean = false,
        localAppliedPatches: Set<String> = emptySet(),
        remoteBasePatchId: String? = null
    ): Boolean {
        if (remoteLatestBasho.isNullOrBlank() || !BASHO_ID_REGEX.matches(remoteLatestBasho)) return false
        if (localLatestBasho.isNullOrBlank() || !BASHO_ID_REGEX.matches(localLatestBasho)) return true
        // Even within the same basho, if local DB has applied patches older than patches[0] while base_db_patch_id
        // is already present in patches[] (and not applied locally), intermediate patches were evicted -> base refresh!
        if (patches.length() > 0 && !remoteBasePatchId.isNullOrBlank() && remoteBasePatchId !in localAppliedPatches && localAppliedPatches.isNotEmpty()) {
            val firstPatchId = patches.optJSONObject(0)?.optString("patch_id", "")?.trim().orEmpty()
            val firstStamp = if ('_' in firstPatchId) firstPatchId.substringAfter('_') else ""
            val maxLocalStamp = localAppliedPatches
                .mapNotNull { pid -> if ('_' in pid) pid.substringAfter('_') else null }
                .maxOrNull()
                .orEmpty()
            var anyOverlap = false
            for (i in 0 until patches.length()) {
                val pid = patches.optJSONObject(i)?.optString("patch_id", "")?.trim().orEmpty()
                if (pid in localAppliedPatches) {
                    anyOverlap = true
                    break
                }
            }
            if (!anyOverlap && firstStamp.isNotBlank() && maxLocalStamp.isNotBlank() && maxLocalStamp < firstStamp) {
                return true
            }
        }
        if (localLatestBasho >= remoteLatestBasho) return false

        val patchBashos = HashSet<String>()
        for (i in 0 until patches.length()) {
            val bid = patches.optJSONObject(i)?.optString("basho_id", "")?.trim().orEmpty()
            if (BASHO_ID_REGEX.matches(bid)) patchBashos.add(bid)
        }
        if (localLatestIncomplete && localLatestBasho !in patchBashos) return true

        val localYr = localLatestBasho.substring(0, 4).toIntOrNull() ?: return true
        val localMo = localLatestBasho.substring(4, 6).toIntOrNull() ?: return true
        val remoteYr = remoteLatestBasho.substring(0, 4).toIntOrNull() ?: return false
        val remoteMo = remoteLatestBasho.substring(4, 6).toIntOrNull() ?: return false

        var yr = localYr
        var mo = localMo
        var steps = 0
        while (steps < 120) {
            steps++
            mo += 2
            if (mo > 11) {
                mo = 1
                yr += 1
            }
            if (yr > remoteYr || (yr == remoteYr && mo > remoteMo)) break
            val expectedBid = String.format(Locale.US, "%04d%02d", yr, mo)
            if (expectedBid !in patchBashos) {
                return true
            }
        }
        return false
    }

    /**
     * Safely downloads, verifies (SHA-256 + PRAGMA quick_check), and atomically swaps a fresh base DB
     * when the existing local DB is too far behind for incremental patches alone.
     * Existing local DB remains completely intact if download is interrupted mid-way.
     */
    private suspend fun refreshBaseDatabaseFromManifestLocked(
        mfInitial: JSONObject,
        remoteSchemaVerInitial: Int,
        mfFetched: ManifestFetchResult,
        onProgress: (SyncProgress) -> Unit
    ) {
        var mf = mfInitial
        var remoteSchemaVer = remoteSchemaVerInitial
        val artifacts = mf.optJSONObject("artifacts")
        val gzMeta = artifacts?.optJSONObject("sumo_release.db.gz")
        val dbMeta = artifacts?.optJSONObject("sumo_release.db")
        var expectedGzSha = gzMeta?.optString("sha256", "")?.ifBlank { null }
        val manifestGzBytes = gzMeta?.optLong("size_bytes", 0L) ?: 0L
        val estUncompressedBytes = (dbMeta?.optLong("size_bytes", 0L) ?: 0L)
            .takeIf { it > 0L } ?: (320L * 1024 * 1024)

        val partFile = dbPartFile
        val tmpFile = File(database.dataRootDir, "sumo_release.db.tmp")
        try {
            if (tmpFile.exists()) tmpFile.delete()
            val actualGzSha = downloadReleaseAssetResumable(
                assetName = "sumo_release.db.gz",
                partFile = partFile,
                expectedSha = expectedGzSha,
                expectedTotalBytes = manifestGzBytes,
                preferMirror = mfFetched.viaCdnMirror,
                strictExpectedSize = mfFetched.fromAuthoritativeOrigin || expectedGzSha == null,
                expectedMagic = byteArrayOf(0x1F.toByte(), 0x8B.toByte()),
                onDownloading = { done, total, _, _ ->
                    val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 0.85f) else null
                    val label = if (total > 0L) {
                        String.format(Locale.US, "最新ベースDBを取得中... %.1f / %.1f MB", done / 1048576.0, total / 1048576.0)
                    } else {
                        String.format(Locale.US, "最新ベースDBを取得中... %.1f MB", done / 1048576.0)
                    }
                    onProgress(SyncProgress(true, label, frac))
                },
                onVerifying = { _ ->
                    onProgress(SyncProgress(true, "ベースDBの整合性を検証中...", 0.86f))
                }
            )
            if (expectedGzSha != null && !actualGzSha.equals(expectedGzSha, ignoreCase = true) && !mfFetched.fromAuthoritativeOrigin) {
                val freshMf = runCatching { JSONObject(fetchManifestAuthoritative().text) }.getOrNull()
                if (freshMf != null) {
                    mf = freshMf
                    remoteSchemaVer = mf.optInt("schema_version", SumoDatabase.REQUIRED_DB_SCHEMA_VERSION)
                    expectedGzSha = mf.optJSONObject("artifacts")
                        ?.optJSONObject("sumo_release.db.gz")
                        ?.optString("sha256", "")
                        ?.ifBlank { null }
                }
            }
            if (remoteSchemaVer > SumoDatabase.REQUIRED_DB_SCHEMA_VERSION) {
                clearResumablePart(partFile)
                error("新しいアプリバージョンが必要です（DBスキーマ v$remoteSchemaVer）")
            }
            if (expectedGzSha != null && !actualGzSha.equals(expectedGzSha, ignoreCase = true)) {
                clearResumablePart(partFile)
                error("ベースDBのSHA-256検証に失敗しました")
            }

            onProgress(SyncProgress(true, "最新ベースDBを展開中...", 0.88f))
            FileInputStream(partFile).use { fis ->
                unpackStreamToTempDb(fis, tmpFile, estUncompressedBytes) { written, est ->
                    val frac = (0.88f + 0.08f * (written.toFloat() / est.toFloat())).coerceIn(0.88f, 0.96f)
                    onProgress(SyncProgress(true, "最新ベースDBを展開中...", frac))
                }
            }

            validateTempDatabase(tmpFile) {
                onProgress(SyncProgress(true, "データベース完全性を検証中...", 0.97f))
            }
            swapDatabaseFileAndMarkComplete(tmpFile, sha256 = actualGzSha, schemaVersion = remoteSchemaVer)
            runCatching { markBakedPatchesApplied(mf) }
            enqueueManifestUpdatedImages(mf)
            clearResumablePart(partFile)
            val remoteBid = mf.optString("latest_basho_id", "").trim().ifBlank { null }
            recordSyncHistoryEntries(
                listOf(
                    SyncHistoryEntry(
                        id = "base_db:${remoteBid ?: "latest"}_${System.currentTimeMillis()}",
                        timestampMs = System.currentTimeMillis(),
                        kind = "base_db",
                        bashoId = remoteBid,
                        title = "ベースデータベース更新",
                        details = listOfNotNull(
                            remoteBid?.let { "最新収録場所：${formatBashoLabelJp(it)}" },
                            "全収録データを最新スナップショットへ更新"
                        )
                    )
                )
            )
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private suspend fun applyPatchJson(
        d: SQLiteDatabase,
        patch: JSONObject,
        onProgress: (SyncProgress) -> Unit = {},
        attemptedImagePathsOut: MutableSet<String>? = null
    ): Boolean {
        if (patch.optString("format") != "grandsumo_patch_v1") {
            error("未対応のパッチ形式です: ${patch.optString("format")}")
        }
        val patchId = patch.getString("patch_id")
        val bashoId = patch.optString("basho_id", "")
        val tablesObj = patch.optJSONObject("tables") ?: JSONObject()

        d.beginTransactionNonExclusive()
        try {
            // Apply rikishi first if present so ID remapping completes before banzuke/torikumi inserts
            val orderedTables = ArrayList<String>().apply {
                val it = tablesObj.keys()
                while (it.hasNext()) add(it.next())
            }.sortedBy { if (it == "rikishi") 0 else 1 }

            val patchedBanzukeBashos = HashSet<String>()
            val patchedTorikumiBashos = HashSet<String>()
            val patchedKaimeiBashos = HashSet<String>()
            val awardPatchedBashos = HashSet<String>()
            val patchedRikishiIds = HashSet<Int>()
            var patchedHeyaRoster = false
            for (tbl in orderedTables) {
                if (tbl !in ALLOWED_PATCH_TABLES) continue
                val rows = tablesObj.optJSONArray(tbl) ?: continue
                if (rows.length() == 0) continue

                val validCols = HashSet<String>()
                d.rawQuery("PRAGMA table_info($tbl)", null).use { c ->
                    while (c.moveToNext()) validCols.add(c.getString(1))
                }
                if (validCols.isEmpty()) continue

                val skippedTorikumiSlices = HashSet<TorikumiSliceKey>()
                if (tbl == "rikishi") {
                    reconcilePatchedRikishiIds(d, rows)
                    for (i in 0 until rows.length()) {
                        val rid = rows.getJSONObject(i).optInt("id", -1)
                        if (rid > 0) patchedRikishiIds.add(rid)
                    }
                } else if (tbl == "heya" && rows.length() >= 35) {
                    val patchHeyaIds = ArrayList<Int>(rows.length())
                    for (i in 0 until rows.length()) {
                        val hid = rows.getJSONObject(i).optInt("heya_id", 0)
                        if (hid > 0) patchHeyaIds.add(hid)
                    }
                    if (patchHeyaIds.size >= 35) {
                        val ph = patchHeyaIds.joinToString(",") { "?" }
                        d.execSQL(
                            "DELETE FROM heya WHERE heya_id NOT IN ($ph)",
                            patchHeyaIds.map { it as Any }.toTypedArray()
                        )
                    }
                } else if (tbl == "torikumi") {
                    // Replace per (basho_id, day, is_playoff, division_code) so fresher live Makuuchi/Juryo results
                    // are NEVER overwritten by a lower-division-heavy older cloud patch!
                    val sliceDecidedCount = HashMap<TorikumiSliceKey, Int>()
                    for (i in 0 until rows.length()) {
                        val r = rows.getJSONObject(i)
                        val bid = r.optString("basho_id", "")
                        if (bid.isNotBlank() && r.has("day")) {
                            val key = TorikumiSliceKey(
                                bashoId = bid,
                                day = r.optInt("day", 0),
                                isPlayoff = r.optInt("is_playoff", 0),
                                divisionCode = r.optInt("division_code", 0)
                            )
                            val ws = r.optString("winner_side", "").trim().lowercase(Locale.US)
                            val decidedInc = if ((ws.isNotEmpty() && ws != "none") || r.optInt("is_fusensho", 0) == 1) 1 else 0
                            sliceDecidedCount[key] = (sliceDecidedCount[key] ?: 0) + decidedInc
                            patchedTorikumiBashos.add(bid)
                        }
                    }
                    sliceDecidedCount.forEach { (slice, patchDecided) ->
                        val localDecided = if (slice.divisionCode > 0) {
                            d.rawQuery(
                                "SELECT SUM(CASE WHEN (winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1 THEN 1 ELSE 0 END) " +
                                    "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND division_code = ?",
                                arrayOf(slice.bashoId, slice.day.toString(), slice.isPlayoff.toString(), slice.divisionCode.toString())
                            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
                        } else {
                            d.rawQuery(
                                "SELECT SUM(CASE WHEN (winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1 THEN 1 ELSE 0 END) " +
                                    "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                                arrayOf(slice.bashoId, slice.day.toString(), slice.isPlayoff.toString())
                            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
                        }
                        if (localDecided > patchDecided) {
                            skippedTorikumiSlices.add(slice)
                        } else if (slice.divisionCode > 0) {
                            d.execSQL(
                                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND division_code = ?",
                                arrayOf<Any>(slice.bashoId, slice.day, slice.isPlayoff, slice.divisionCode)
                            )
                        } else {
                            d.execSQL(
                                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                                arrayOf<Any>(slice.bashoId, slice.day, slice.isPlayoff)
                            )
                        }
                    }
                } else if (tbl in BASHO_SCOPED_REPLACE_TABLES) {
                    val bidCounts = HashMap<String, Int>()
                    for (i in 0 until rows.length()) {
                        val bid = rows.getJSONObject(i).optString("basho_id", "")
                        if (bid.isNotBlank()) bidCounts[bid] = (bidCounts[bid] ?: 0) + 1
                    }
                    bidCounts.forEach { (bid, pcnt) ->
                        if (tbl == "banzuke") {
                            val exCnt = d.rawQuery(
                                "SELECT COUNT(*) FROM banzuke WHERE basho_id = ?",
                                arrayOf(bid)
                            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
                            if (pcnt >= 400 || exCnt == 0 || pcnt >= (exCnt * 4) / 5) {
                                d.execSQL("DELETE FROM banzuke WHERE basho_id = ?", arrayOf<Any>(bid))
                            }
                        } else {
                            d.execSQL("DELETE FROM $tbl WHERE basho_id = ?", arrayOf<Any>(bid))
                        }
                    }
                    if (tbl == "banzuke") patchedBanzukeBashos.addAll(bidCounts.keys)
                    if (tbl == "basho_kaimei") patchedKaimeiBashos.addAll(bidCounts.keys)
                    if (tbl == "all_time_yusho" || tbl == "all_time_sansho") awardPatchedBashos.addAll(bidCounts.keys)
                } else if ((tbl == "heya_rikishi_roster" || tbl == "heya_staff") && rows.length() > 0) {
                    val knownHeyaIds = HashSet<Int>()
                    val patchHeyaArr = tablesObj.optJSONArray("heya")
                    if (patchHeyaArr != null && patchHeyaArr.length() > 0) {
                        for (i in 0 until patchHeyaArr.length()) {
                            val hid = patchHeyaArr.getJSONObject(i).optInt("heya_id", 0)
                            if (hid > 0) knownHeyaIds.add(hid)
                        }
                    } else {
                        d.rawQuery("SELECT heya_id FROM heya", null).use { c ->
                            while (c.moveToNext()) knownHeyaIds.add(c.getInt(0))
                        }
                    }
                    val patchHeyaIds = HashSet<Int>()
                    val shishoHeyaIds = HashSet<Int>()
                    for (i in 0 until rows.length()) {
                        val r = rows.getJSONObject(i)
                        val hid = r.optInt("heya_id", 0)
                        if (hid > 0) {
                            patchHeyaIds.add(hid)
                            if (tbl == "heya_staff" && r.optString("role", "") == "shisho") {
                                shishoHeyaIds.add(hid)
                            }
                        }
                    }
                    val completeCover = rows.length() >= 100 &&
                        knownHeyaIds.isNotEmpty() &&
                        patchHeyaIds.containsAll(knownHeyaIds) &&
                        (tbl != "heya_staff" || shishoHeyaIds.containsAll(knownHeyaIds))
                    if (completeCover) {
                        d.execSQL("DELETE FROM $tbl")
                    } else {
                        // Guard against incomplete or single-stable repair patches: replace only stables present in this patch
                        patchHeyaIds.forEach { hid ->
                            d.execSQL("DELETE FROM $tbl WHERE heya_id = ?", arrayOf<Any>(hid))
                        }
                    }
                    if (tbl == "heya_rikishi_roster") patchedHeyaRoster = true
                } else if (tbl == "rikishi_questionnaire") {
                    val nskIds = HashSet<Int>()
                    for (i in 0 until rows.length()) {
                        rows.getJSONObject(i).optInt("nsk_id", 0).takeIf { it > 0 }?.let { nskIds.add(it) }
                    }
                    nskIds.forEach { nid ->
                        d.execSQL("DELETE FROM rikishi_questionnaire WHERE nsk_id = ?", arrayOf<Any>(nid))
                    }
                } else if (tbl == "rikishi_related") {
                    val srcNskIds = HashSet<Int>()
                    for (i in 0 until rows.length()) {
                        rows.getJSONObject(i).optInt("source_nsk_id", 0).takeIf { it > 0 }?.let { srcNskIds.add(it) }
                    }
                    srcNskIds.forEach { nid ->
                        d.execSQL("DELETE FROM rikishi_related WHERE source_nsk_id = ?", arrayOf<Any>(nid))
                    }
                }

                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    if (tbl == "torikumi" && skippedTorikumiSlices.isNotEmpty()) {
                        val slice = TorikumiSliceKey(
                            bashoId = row.optString("basho_id", ""),
                            day = row.optInt("day", 0),
                            isPlayoff = row.optInt("is_playoff", 0),
                            divisionCode = row.optInt("division_code", 0)
                        )
                        if (slice in skippedTorikumiSlices) continue
                    }
                    val cv = ContentValues()
                    val keys = row.keys()
                    while (keys.hasNext()) {
                        val col = keys.next()
                        if (col !in validCols) continue
                        // Never copy server-side auto-increment torikumi.id: avoids overwriting newer local days!
                        if (tbl == "torikumi" && col == "id") continue
                        if (row.isNull(col)) {
                            cv.putNull(col)
                        } else {
                            when (val v = row.get(col)) {
                                is Int -> cv.put(col, v)
                                is Long -> cv.put(col, v)
                                is Double -> cv.put(col, v)
                                is Boolean -> cv.put(col, if (v) 1 else 0)
                                else -> {
                                    val s = v.toString()
                                    if (tbl == "torikumi" && col == "kimarite_name") {
                                        cv.put(col, canonicalKimariteName(s))
                                    } else {
                                        cv.put(col, s)
                                    }
                                }
                            }
                        }
                    }
                    if (tbl == "torikumi") {
                        d.insert(tbl, null, cv)
                    } else if (tbl == "rikishi" && cv.containsKey("id")) {
                        // Clear any non-PK UNIQUE collisions on other rows before upsert so split/reassigned IDs
                        // never fail with SQLiteConstraintException or get silently skipped by CONFLICT_IGNORE.
                        val ridVal = cv.getAsLong("id")
                        if (ridVal != null) {
                            for (ucol in arrayOf("nsk_id", "sumo_api_id", "sumodb_id")) {
                                val uval = cv.get(ucol)
                                if (uval != null) {
                                    d.execSQL(
                                        "UPDATE rikishi SET $ucol = NULL WHERE $ucol = ? AND id != ?",
                                        arrayOf(uval, ridVal)
                                    )
                                }
                            }
                        }
                        // Partial-column upsert preserves columns absent from older patches (e.g. v9 win-rate/streak)
                        // and never overwrites existing non-empty local portrait/tegata paths with null/blank.
                        val inserted = d.insertWithOnConflict(tbl, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                        if (inserted == -1L && ridVal != null) {
                            val updateCols = ArrayList<String>(cv.size())
                            val updateArgs = ArrayList<Any?>(cv.size() + 1)
                            for (col in cv.keySet()) {
                                if (col == "id") continue
                                val rawVal = cv.get(col)
                                if (col == "photo_local_path" || col == "thumb_local_path" ||
                                    col == "sumodb_photo_local_path" || col == "tegata_local_path"
                                ) {
                                    updateCols.add("$col = COALESCE(NULLIF(TRIM(?), ''), $col)")
                                    updateArgs.add(rawVal?.toString())
                                } else {
                                    updateCols.add("$col = ?")
                                    updateArgs.add(rawVal)
                                }
                            }
                            if (updateCols.isNotEmpty()) {
                                updateArgs.add(ridVal)
                                d.execSQL(
                                    "UPDATE rikishi SET ${updateCols.joinToString(", ")} WHERE id = ?",
                                    updateArgs.toTypedArray()
                                )
                            }
                        }
                    } else {
                        d.insertWithOnConflict(tbl, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
                }
            }

            // Re-apply any newer local torikumi results onto replaced banzuke/torikumi bashos & recompute rikishi aggregates
            val recomputeBanzukeBashos = LinkedHashSet<String>(patchedBanzukeBashos).apply {
                addAll(patchedTorikumiBashos)
            }
            val aggregateBashos = LinkedHashSet<String>(recomputeBanzukeBashos).apply {
                addAll(patchedKaimeiBashos)
                addAll(awardPatchedBashos)
                if (bashoId.isNotBlank()) add(bashoId)
            }
            for (bid in recomputeBanzukeBashos) {
                val hasLocalTori = d.rawQuery(
                    "SELECT 1 FROM torikumi WHERE basho_id = ? LIMIT 1",
                    arrayOf(bid)
                ).use { it.moveToFirst() }
                if (hasLocalTori) {
                    SumoDatabase.recomputeBanzukeFromTorikumi(d, bid)
                }
            }
            for (bid in aggregateBashos) {
                SumoDatabase.recomputeRikishiAggregatesForBasho(d, bid, skipCareerRikishiIds = emptySet())
                SumoDatabase.reconcileBashoDerivedFields(d, bid, skipRoster = patchedHeyaRoster)
            }
            // Ensure patched rikishi outside aggregateBashos (e.g. historical fixes or older 82-col patches)
            // never have stale/NULL win rates or consecutive bout streaks without re-scanning wrestlers already refreshed above.
            if (patchedRikishiIds.isNotEmpty()) {
                val alreadyRefreshedInAgg = HashSet<Int>(patchedRikishiIds.size)
                for (bid in aggregateBashos) {
                    d.rawQuery("SELECT rikishi_id FROM banzuke WHERE basho_id = ?", arrayOf(bid)).use { c ->
                        while (c.moveToNext()) alreadyRefreshedInAgg.add(c.getInt(0))
                    }
                    d.rawQuery(
                        "SELECT east_rikishi_id, west_rikishi_id FROM torikumi WHERE basho_id = ?",
                        arrayOf(bid)
                    ).use { c ->
                        while (c.moveToNext()) {
                            alreadyRefreshedInAgg.add(c.getInt(0))
                            alreadyRefreshedInAgg.add(c.getInt(1))
                        }
                    }
                }
                val patchedList = patchedRikishiIds.toList()
                val streakRefreshIds = ArrayList<Int>()
                for (start in patchedList.indices step 400) {
                    val sub = patchedList.subList(start, (start + 400).coerceAtMost(patchedList.size))
                    val ph = sub.joinToString(",") { "?" }
                    val args = sub.map { it.toString() }.toTypedArray()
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
                        WHERE id IN ($ph)
                        """.trimIndent(),
                        args
                    )
                    d.rawQuery(
                        "SELECT id, max_consecutive_bouts FROM rikishi WHERE id IN ($ph) AND (COALESCE(career_wins, 0) + COALESCE(career_losses, 0)) > 0",
                        args
                    ).use { c ->
                        while (c.moveToNext()) {
                            val rid = c.getInt(0)
                            if (rid !in alreadyRefreshedInAgg || c.isNull(1)) {
                                streakRefreshIds.add(rid)
                            }
                        }
                    }
                }
                if (streakRefreshIds.isNotEmpty()) {
                    SumoDatabase.recomputeConsecutiveStreaksForRikishiIds(d, streakRefreshIds)
                }
            }

            // In-memory RikishiSearchIndex handles all searches; no FTS5 virtual-table rebuild needed.

            val metaCv = ContentValues().apply {
                put("key", "patch_applied:$patchId")
                put("value", bashoId)
                put("updated_at", Instant.now().toString())
            }
            d.insertWithOnConflict("scrape_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }

        // Download any missing or force-updated new_images concurrently (capped at 120 unique files, 6 parallel sockets)
        // after DB transaction commits. Entire post-commit section is guarded so DB cache invalidation and
        // patch history logging are guaranteed even if image path inspection or downloads throw/cancel.
        val downloaded = AtomicInteger(0)
        try {
            val unpackMarker = File(database.imagesDir, ".unpacked_v2")
            val newImages = if (unpackMarker.exists()) patch.optJSONArray("new_images") else null
            if (newImages != null && newImages.length() > 0) {
                val canonicalRootPrefix = runCatching {
                    database.imagesDir.canonicalPath.trimEnd(File.separatorChar) + File.separator
                }.getOrNull()
                if (canonicalRootPrefix != null) {
                    val seenCanonical = HashSet<String>(120)
                    val forcedDownloads = ArrayList<Triple<String, String, File>>()
                    val missingDownloads = ArrayList<Triple<String, String, File>>()
                    for (i in 0 until newImages.length()) {
                        val im = newImages.optJSONObject(i) ?: continue
                        val lp = normalizeRelPath(im.optString("local_path", ""))
                        val url = im.optString("url", "")
                        val forceOverwrite = im.optBoolean("force", false)
                        if (lp.isBlank() || url.isBlank()) continue
                        val dest = File(database.imagesDir, lp)
                        val canonPath = runCatching { dest.canonicalPath }.getOrNull() ?: continue
                        if (!canonPath.startsWith(canonicalRootPrefix)) continue
                        if (!seenCanonical.add(canonPath)) continue
                        if (forceOverwrite) {
                            forcedDownloads.add(Triple(lp, url, dest))
                        } else if (!dest.exists() || dest.length() == 0L) {
                            missingDownloads.add(Triple(lp, url, dest))
                        }
                    }
                    val forcedCapped = forcedDownloads.take(1_500)
                    val missingCapped = missingDownloads.take((120 - forcedCapped.size).coerceAtLeast(0))
                    val toDownload = forcedCapped.map { it to true } + missingCapped.map { it to false }
                    val failedForced = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
                    if (toDownload.isNotEmpty()) {
                        attemptedImagePathsOut?.let { out ->
                            for ((item, _) in toDownload) {
                                runCatching { item.third.canonicalPath }.getOrNull()?.let { out.add(it) }
                            }
                        }
                        val completed = AtomicInteger(0)
                        val consecutiveFailures = AtomicInteger(0)
                        val totalImg = toDownload.size
                        val sem = Semaphore(6)
                        onProgress(SyncProgress(true, "画像取得 (0/$totalImg)", fraction = 0f))
                        try {
                            coroutineScope {
                                val jobs = toDownload.map { (item, isForced) ->
                                    val (lp, url, dest) = item
                                    async(Dispatchers.IO) {
                                        sem.withPermit {
                                            if (consecutiveFailures.get() >= 8) {
                                                if (isForced) failedForced.add(lp to url)
                                                return@withPermit
                                            }
                                            val res = suspendCancellableCatching {
                                                downloadImageWithMirrors(url, dest, readTimeoutMs = 12_000)
                                            }
                                            if (res.isSuccess) {
                                                consecutiveFailures.set(0)
                                                downloaded.incrementAndGet()
                                            } else {
                                                val err = res.exceptionOrNull()
                                                val is404 = err is HttpStatusException && (err.code == 404 || err.code == 410)
                                                if (!is404) {
                                                    consecutiveFailures.incrementAndGet()
                                                    if (isForced) failedForced.add(lp to url)
                                                }
                                            }
                                            val doneNow = completed.incrementAndGet()
                                            if (doneNow == totalImg || doneNow % 3 == 0) {
                                                onProgress(
                                                    SyncProgress(
                                                        true,
                                                        "画像取得 ($doneNow/$totalImg)",
                                                        fraction = (doneNow.toFloat() / totalImg.toFloat()).coerceIn(0.02f, 0.99f)
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                                for (j in jobs) j.await()
                            }
                        } finally {
                            if (failedForced.isNotEmpty()) {
                                enqueuePendingForcedImages(failedForced.toList())
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            // DB patch is already committed; invalidate caches before propagating any failure or cancellation
            database.invalidateCaches(preserveImageInventory = true)
            throw t
        } finally {
            if (downloaded.get() > 0) {
                database.refreshImageInventory(force = true)
                com.grandsumo.app.ui.theme.clearLocalBitmapCache()
            }
            recordPatchAppliedHistory(patch, downloaded.get())
        }
        return true
    }

    /**
     * Self-healing portrait backfill:
     *  1. Retries any persisted failed `force: true` portrait overwrites (from patches or fresh-install updated_images).
     *  2. Scans local DB image references (`ext/`, official `rikishi/`, `yokozuna/`, `sumodb/`, `heya_staff`, `kimarite`)
     *     and downloads missing files using multi-mirror fallback.
     *  3. Separates HTTP 404/410 (7-day cooldown, never trips circuit breaker) from network/5xx errors.
     */
    private suspend fun healMissingLocalImagesLocked(
        d: SQLiteDatabase,
        onProgress: (SyncProgress) -> Unit,
        skipCanonicalPaths: Set<String> = emptySet()
    ): Int {
        if (!database.imagesCompleteMarker.exists()) return 0
        database.refreshImageInventory(force = false)
        val canonicalRootPrefix = database.imagesDir.canonicalPath.trimEnd(File.separatorChar) + File.separator
        val seenCanonical = HashSet<String>(512)
        val active404s = loadActive404CooldownSet()
        // (relPath, url, dest, isForcedRetry)
        val queue = ArrayList<Pair<Triple<String, String, File>, Boolean>>()

        // 1. Persisted pending force-overwrites (portrait updated in-place on JSA / fresh install after images_pack.zip)
        for ((rel, url) in loadPendingForcedImages()) {
            val dest = File(database.imagesDir, rel)
            val canon = runCatching { dest.canonicalPath }.getOrNull() ?: continue
            if (!canon.startsWith(canonicalRootPrefix)) continue
            if (canon in skipCanonicalPaths || !seenCanonical.add(canon)) continue
            queue.add(Triple(rel, url, dest) to true)
        }

        fun checkRel(raw: String?, explicitUrl: String? = null) {
            if (raw.isNullOrBlank()) return
            val rel = normalizeRelPath(raw)
            if (rel.isBlank() || rel in active404s) return
            // O(1) memory check avoids ~10,000 blocking stat/realpath syscalls per sync when images are intact
            if (database.hasImageSync(rel)) return
            val dest = File(database.imagesDir, rel)
            val canon = runCatching { dest.canonicalPath }.getOrNull() ?: return
            if (!canon.startsWith(canonicalRootPrefix)) return
            if (canon in skipCanonicalPaths || !seenCanonical.add(canon)) return
            if (dest.exists() && dest.length() > 0L) return
            val cleanExplicit = explicitUrl?.trim()?.let { u ->
                when {
                    u.startsWith("http://") || u.startsWith("https://") -> u
                    u.startsWith("/") -> "$JSA_BASE$u"
                    else -> null
                }
            }
            val url = when {
                rel.startsWith("ext/") -> "${MEDIA_CDN_BASES[0]}/$rel"
                rel.startsWith("yokozuna/") -> cleanExplicit ?: "https://www.sumo.or.jp/images/$rel"
                rel.startsWith("img/") -> cleanExplicit ?: "https://www.sumo.or.jp/$rel"
                rel.startsWith("rikishi/") || rel.startsWith("oyakata/") || rel.startsWith("gyoji/") ||
                    rel.startsWith("yobidashi/") || rel.startsWith("tokoyama/") ->
                    cleanExplicit ?: "https://www.sumo.or.jp/img/sumo_data/$rel"
                rel.startsWith("sumodb/rikishi/") || rel.startsWith("sumodb/tegata/") ->
                    cleanExplicit ?: "https://sumodb.sumogames.de/pics/${rel.substringAfterLast('/')}"
                else -> return
            }
            queue.add(Triple(rel, url, dest) to false)
        }

        d.rawQuery(
            "SELECT photo_local_path, thumb_local_path, sumodb_photo_local_path, tegata_local_path, " +
                "photo_url, thumb_url, sumodb_photo_url, tegata_url FROM rikishi " +
                "WHERE photo_local_path IS NOT NULL OR thumb_local_path IS NOT NULL OR sumodb_photo_local_path IS NOT NULL OR tegata_local_path IS NOT NULL",
            null
        ).use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(0)) checkRel(c.getString(0), if (c.isNull(4)) null else c.getString(4))
                if (!c.isNull(1)) checkRel(c.getString(1), if (c.isNull(5)) null else c.getString(5))
                if (!c.isNull(2)) checkRel(c.getString(2), if (c.isNull(6)) null else c.getString(6))
                if (!c.isNull(3)) checkRel(c.getString(3), if (c.isNull(7)) null else c.getString(7))
            }
        }
        d.rawQuery(
            "SELECT photo_local_path, thumb_local_path, photo_url, thumb_url FROM rekidai_yokozuna_ozeki " +
                "WHERE photo_local_path IS NOT NULL OR thumb_local_path IS NOT NULL",
            null
        ).use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(0)) checkRel(c.getString(0), if (c.isNull(2)) null else c.getString(2))
                if (!c.isNull(1)) checkRel(c.getString(1), if (c.isNull(3)) null else c.getString(3))
            }
        }
        runCatching {
            d.rawQuery(
                "SELECT photo_local_path, photo_url, former_rikishi_photo_local_path, former_rikishi_photo_url " +
                    "FROM heya_staff WHERE photo_local_path IS NOT NULL OR former_rikishi_photo_local_path IS NOT NULL",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    if (!c.isNull(0)) checkRel(c.getString(0), if (c.isNull(1)) null else c.getString(1))
                    if (!c.isNull(2)) checkRel(c.getString(2), if (c.isNull(3)) null else c.getString(3))
                }
            }
        }
        runCatching {
            d.rawQuery(
                "SELECT photo_local_path, thumb_local_path, illust_text_local_path, illust_action_local_path FROM kimarite",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    for (idx in 0..3) {
                        if (!c.isNull(idx)) checkRel(c.getString(idx))
                    }
                }
            }
        }
        if (queue.isEmpty()) return 0

        val batch = queue.take(300)
        val total = batch.size
        val downloaded = AtomicInteger(0)
        val completed = AtomicInteger(0)
        val consecutiveNetFailures = AtomicInteger(0)
        val resolvedForcedRels = java.util.Collections.synchronizedSet(HashSet<String>())
        val newly404Rels = java.util.Collections.synchronizedSet(HashSet<String>())
        val sem = Semaphore(6)
        onProgress(SyncProgress(true, "画像補完 (0/$total)", fraction = 0f))
        try {
            coroutineScope {
                val jobs = batch.map { (item, isForcedRetry) ->
                    val (rel, url, dest) = item
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            if (consecutiveNetFailures.get() >= 8) return@withPermit
                            val res = suspendCancellableCatching {
                                downloadImageWithMirrors(url, dest, readTimeoutMs = 12_000)
                            }
                            if (res.isSuccess) {
                                consecutiveNetFailures.set(0)
                                downloaded.incrementAndGet()
                                if (isForcedRetry) resolvedForcedRels.add(rel)
                            } else {
                                val err = res.exceptionOrNull()
                                val is404 = err is HttpStatusException && (err.code == 404 || err.code == 410)
                                if (is404) {
                                    newly404Rels.add(rel)
                                    if (isForcedRetry) resolvedForcedRels.add(rel)
                                } else {
                                    consecutiveNetFailures.incrementAndGet()
                                }
                            }
                            val doneNow = completed.incrementAndGet()
                            if (doneNow == total || doneNow % 3 == 0) {
                                onProgress(
                                    SyncProgress(
                                        true,
                                        "画像補完 ($doneNow/$total)",
                                        fraction = (doneNow.toFloat() / total.toFloat()).coerceIn(0.02f, 0.99f)
                                    )
                                )
                            }
                        }
                    }
                }
                for (j in jobs) j.await()
            }
        } finally {
            if (resolvedForcedRels.isNotEmpty()) {
                removePendingForcedImages(resolvedForcedRels)
            }
            if (newly404Rels.isNotEmpty()) {
                recordMissingImage404s(newly404Rels)
            }
            if (downloaded.get() > 0) {
                database.refreshImageInventory(force = true)
                com.grandsumo.app.ui.theme.clearLocalBitmapCache()
            }
        }
        return downloaded.get()
    }

    /**
     * If a phone live-sync created a temporary local rikishi.id for a debutant that differs from
     * the cloud patch's canonical rikishi.id (matched via sumodb_id or nsk_id), remap all local
     * foreign keys before inserting the canonical row so preserved local bouts stay consistent.
     */
    private fun reconcilePatchedRikishiIds(d: SQLiteDatabase, rikishiRows: JSONArray) {
        if (rikishiRows.length() == 0) return
        val sdbLookup = HashSet<Int>()
        val nskLookup = HashSet<Int>()
        val apiLookup = HashSet<Int>()
        for (i in 0 until rikishiRows.length()) {
            val row = rikishiRows.getJSONObject(i)
            if (!row.isNull("sumodb_id")) row.optInt("sumodb_id", 0).takeIf { it > 0 }?.let { sdbLookup.add(it) }
            if (!row.isNull("nsk_id")) row.optInt("nsk_id", 0).takeIf { it > 0 }?.let { nskLookup.add(it) }
            if (!row.isNull("sumo_api_id")) row.optInt("sumo_api_id", 0).takeIf { it > 0 }?.let { apiLookup.add(it) }
        }
        val localBySumodb = HashMap<Int, Int>(sdbLookup.size)
        val localByNsk = HashMap<Int, Int>(nskLookup.size)
        val localByApi = HashMap<Int, Int>(apiLookup.size)
        if (sdbLookup.isNotEmpty()) {
            val sdbList = sdbLookup.toList()
            for (start in sdbList.indices step 500) {
                val sub = sdbList.subList(start, (start + 500).coerceAtMost(sdbList.size))
                val ph = sub.joinToString(",") { "?" }
                d.rawQuery("SELECT sumodb_id, id FROM rikishi WHERE sumodb_id IN ($ph)", sub.map { it.toString() }.toTypedArray()).use { c ->
                    while (c.moveToNext()) localBySumodb[c.getInt(0)] = c.getInt(1)
                }
            }
        }
        if (nskLookup.isNotEmpty()) {
            val nskList = nskLookup.toList()
            for (start in nskList.indices step 500) {
                val sub = nskList.subList(start, (start + 500).coerceAtMost(nskList.size))
                val ph = sub.joinToString(",") { "?" }
                d.rawQuery("SELECT nsk_id, id FROM rikishi WHERE nsk_id IN ($ph)", sub.map { it.toString() }.toTypedArray()).use { c ->
                    while (c.moveToNext()) localByNsk[c.getInt(0)] = c.getInt(1)
                }
            }
        }
        if (apiLookup.isNotEmpty()) {
            val apiList = apiLookup.toList()
            for (start in apiList.indices step 500) {
                val sub = apiList.subList(start, (start + 500).coerceAtMost(apiList.size))
                val ph = sub.joinToString(",") { "?" }
                d.rawQuery("SELECT sumo_api_id, id FROM rikishi WHERE sumo_api_id IN ($ph)", sub.map { it.toString() }.toTypedArray()).use { c ->
                    while (c.moveToNext()) localByApi[c.getInt(0)] = c.getInt(1)
                }
            }
        }
        // Collect all canonical patch rows FIRST so we NEVER merge/delete a local row whose id is itself
        // another canonical wrestler in this patch (protects split-mismerge repairs!).
        val patchRowsById = HashMap<Int, Triple<Int?, Int?, Int?>>(rikishiRows.length())
        for (i in 0 until rikishiRows.length()) {
            val row = rikishiRows.getJSONObject(i)
            val patchId = row.optInt("id", 0)
            if (patchId <= 0) continue
            val sdb = if (row.isNull("sumodb_id")) null else row.optInt("sumodb_id", 0).takeIf { it > 0 }
            val nsk = if (row.isNull("nsk_id")) null else row.optInt("nsk_id", 0).takeIf { it > 0 }
            val api = if (row.isNull("sumo_api_id")) null else row.optInt("sumo_api_id", 0).takeIf { it > 0 }
            patchRowsById[patchId] = Triple(sdb, nsk, api)
        }
        val remaps = ArrayList<Pair<Int, Int>>()
        val alreadyRemappedSources = HashSet<Int>()
        for ((patchId, idsTriple) in patchRowsById) {
            val (sdb, nsk, api) = idsTriple
            val localMatches = LinkedHashSet<Int>(3)
            sdb?.let { localBySumodb[it] }?.let { localMatches.add(it) }
            nsk?.let { localByNsk[it] }?.let { localMatches.add(it) }
            api?.let { localByApi[it] }?.let { localMatches.add(it) }
            for (existingLocalId in localMatches) {
                if (existingLocalId != patchId && existingLocalId !in patchRowsById && alreadyRemappedSources.add(existingLocalId)) {
                    remaps.add(existingLocalId to patchId)
                }
            }
        }

        // Also detect unrelated local live-sync rookies whose auto-assigned id collides with a different wrestler's patchId
        val collidingUnrelated = ArrayList<Int>()
        val remappedSources = remaps.mapTo(HashSet()) { it.first }
        if (patchRowsById.isNotEmpty()) {
            val pIds = patchRowsById.keys.toList()
            for (start in pIds.indices step 500) {
                val sub = pIds.subList(start, (start + 500).coerceAtMost(pIds.size))
                val ph = sub.joinToString(",") { "?" }
                d.rawQuery(
                    "SELECT id, sumodb_id, nsk_id, sumo_api_id, data_source FROM rikishi WHERE id IN ($ph)",
                    sub.map { it.toString() }.toTypedArray()
                ).use { c ->
                    while (c.moveToNext()) {
                        val lid = c.getInt(0)
                        if (lid in remappedSources) continue
                        val lsdb = if (c.isNull(1)) null else c.getInt(1)
                        val lnsk = if (c.isNull(2)) null else c.getInt(2)
                        val lapi = if (c.isNull(3)) null else c.getInt(3)
                        val lsrc = c.getString(4)
                        if (lsrc != "live_sumodb" && lsrc != "jsa") continue
                        val (psdb, pnsk, papi) = patchRowsById[lid] ?: continue
                        val sameWrestler = (lsdb != null && lsdb == psdb) ||
                            (lnsk != null && lnsk == pnsk) ||
                            (lapi != null && lapi == papi)
                        if (!sameWrestler) collidingUnrelated.add(lid)
                    }
                }
            }
        }
        if (remaps.isEmpty() && collidingUnrelated.isEmpty()) return

        fun repointAllReferences(fromId: Int, toId: Int) {
            d.execSQL("UPDATE torikumi SET east_rikishi_id = ? WHERE east_rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("UPDATE torikumi SET west_rikishi_id = ? WHERE west_rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL(
                "UPDATE torikumi SET winner_rikishi_id = ? WHERE winner_rikishi_id = ? AND (east_rikishi_id = ? OR west_rikishi_id = ?)",
                arrayOf<Any>(toId, fromId, toId, toId)
            )
            d.execSQL("UPDATE OR IGNORE banzuke SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("DELETE FROM banzuke WHERE rikishi_id = ?", arrayOf<Any>(fromId))
            d.execSQL("UPDATE basho_kaimei SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("UPDATE basho_shindeshi SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("UPDATE basho_intai SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("UPDATE all_time_yusho SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("UPDATE all_time_sansho SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("UPDATE rekidai_yokozuna_ozeki SET linked_rikishi_id = ? WHERE linked_rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("UPDATE OR IGNORE rikishi_shikona_history SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("DELETE FROM rikishi_shikona_history WHERE rikishi_id = ?", arrayOf<Any>(fromId))
            d.execSQL("UPDATE OR IGNORE rikishi_measurements SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(toId, fromId))
            d.execSQL("DELETE FROM rikishi_measurements WHERE rikishi_id = ?", arrayOf<Any>(fromId))
        }

        // Relocate unrelated local live-sync rookies to free high IDs so patch CONFLICT_REPLACE never clobbers them
        if (collidingUnrelated.isNotEmpty()) {
            val maxExisting = d.rawQuery("SELECT COALESCE(MAX(id), 0) FROM rikishi", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            var nextFreeId = maxOf(maxExisting, patchRowsById.keys.maxOrNull() ?: 0) + 1
            for (oldId in collidingUnrelated) {
                val newId = nextFreeId++
                d.execSQL("UPDATE rikishi SET id = ? WHERE id = ?", arrayOf<Any>(newId, oldId))
                repointAllReferences(oldId, newId)
            }
        }

        // Phase 1: move every conflicting local ID to a unique negative placeholder and delete the duplicate rikishi row
        val tempPairs = ArrayList<Pair<Int, Int>>(remaps.size)
        remaps.forEachIndexed { idx, (oldId, targetId) ->
            val tempId = -(idx + 1_000_000)
            repointAllReferences(oldId, tempId)
            d.execSQL("DELETE FROM rikishi WHERE id = ?", arrayOf<Any>(oldId))
            tempPairs.add(tempId to targetId)
        }
        // Phase 2: move negative placeholders onto their canonical patchId
        for ((tempId, targetId) in tempPairs) {
            repointAllReferences(tempId, targetId)
        }
    }

    // =========================================================================
    // 4. Layer B: Live Match-Day Direct Refresh from SumoDB into Local SQLite
    // =========================================================================

    private fun shouldAutoCheckWebsite(d: SQLiteDatabase): Boolean {
        val lastCheckMs = syncPrefs.getLong(KEY_LAST_LIVE_CHECK_MS, 0L)
        if (lastCheckMs <= 0L) return true

        val latestBasho = d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim()?.ifBlank { null } else null
        }
        val maxDecidedDay = if (!latestBasho.isNullOrBlank()) {
            d.rawQuery(
                "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND is_playoff = 0 " +
                    "AND winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none'",
                arrayOf(latestBasho)
            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
        } else {
            0
        }

        val nowJp = LocalDate.now(TOKYO_ZONE)
        val currentYm = String.format(Locale.US, "%04d%02d", nowJp.year, nowJp.monthValue)
        val nextMonthDate = nowJp.plusMonths(1)
        val nextYm = String.format(Locale.US, "%04d%02d", nextMonthDate.year, nextMonthDate.monthValue)
        val isOddMonthWindow = (nowJp.monthValue % 2 == 1) &&
            (latestBasho == null || latestBasho < currentYm || nowJp.dayOfMonth <= 28)
        val isBanzukeReleaseWindow = (nowJp.monthValue % 2 == 0) &&
            nowJp.dayOfMonth >= 19 &&
            (latestBasho == null || latestBasho < nextYm)
        val isActiveWindow = (maxDecidedDay in 1..14) || isOddMonthWindow
        val cooldownMs = when {
            isActiveWindow -> ACTIVE_WINDOW_COOLDOWN_MS
            isBanzukeReleaseWindow -> BANZUKE_WINDOW_COOLDOWN_MS
            else -> OFF_SEASON_COOLDOWN_MS
        }
        return (System.currentTimeMillis() - lastCheckMs) >= cooldownMs
    }

    private fun recordLiveCheckNow() {
        syncPrefs.edit().putLong(KEY_LAST_LIVE_CHECK_MS, System.currentTimeMillis()).apply()
    }

    private fun shouldCheckGitHubNow(): Boolean {
        val lastMs = syncPrefs.getLong(KEY_LAST_GITHUB_CHECK_MS, 0L)
        return (System.currentTimeMillis() - lastMs) >= GITHUB_COOLDOWN_MS
    }

    private fun recordGitHubCheckNow() {
        syncPrefs.edit().putLong(KEY_LAST_GITHUB_CHECK_MS, System.currentTimeMillis()).apply()
    }

    private fun recordGitHubShortCooldown(cooldownMs: Long) {
        val effCooldown = cooldownMs.coerceIn(0L, GITHUB_COOLDOWN_MS)
        val backdated = System.currentTimeMillis() - (GITHUB_COOLDOWN_MS - effCooldown)
        syncPrefs.edit().putLong(KEY_LAST_GITHUB_CHECK_MS, backdated).apply()
    }

    private fun clearResultsHttpCache() {
        syncPrefs.edit()
            .remove(KEY_RESULTS_ETAG)
            .remove(KEY_RESULTS_LAST_MODIFIED)
            .apply()
    }

    private fun saveResultsHttpCache(etag: String?, lastModified: String?) {
        syncPrefs.edit().apply {
            if (!etag.isNullOrBlank()) putString(KEY_RESULTS_ETAG, etag) else remove(KEY_RESULTS_ETAG)
            if (!lastModified.isNullOrBlank()) putString(KEY_RESULTS_LAST_MODIFIED, lastModified) else remove(KEY_RESULTS_LAST_MODIFIED)
        }.apply()
    }

    fun getLastSyncCompletedEpochMs(): Long =
        syncPrefs.getLong(KEY_LAST_SYNC_COMPLETED_MS, 0L)

    fun getLastSuccessfulFullSyncEpochMs(): Long = synchronized(syncPrefs) {
        val explicit = syncPrefs.getLong(KEY_LAST_SUCCESSFUL_FULL_SYNC_MS, 0L)
        if (explicit > 0L) return@synchronized explicit
        // Smooth migration for existing installs: trust prior check timestamp only when its outcome was clean success
        val kind = syncPrefs.getString(KEY_LAST_CHECK_OUTCOME_KIND, "").orEmpty()
        if (kind == "updated" || kind == "up_to_date") {
            syncPrefs.getLong(KEY_LAST_SYNC_COMPLETED_MS, 0L)
        } else {
            0L
        }
    }

    fun markLastSuccessfulFullSync(epochMs: Long) = synchronized(syncPrefs) {
        val prev = syncPrefs.getLong(KEY_LAST_SUCCESSFUL_FULL_SYNC_MS, 0L)
        if (epochMs > prev) {
            syncPrefs.edit().putLong(KEY_LAST_SUCCESSFUL_FULL_SYNC_MS, epochMs).apply()
        }
    }

    fun getLastCheckSummary(): LastSyncCheckSummary = synchronized(syncPrefs) {
        LastSyncCheckSummary(
            checkedAtMs = syncPrefs.getLong(KEY_LAST_SYNC_COMPLETED_MS, 0L),
            hadChanges = syncPrefs.getBoolean(KEY_LAST_CHECK_HAD_CHANGES, false),
            statusMessage = syncPrefs.getString(KEY_LAST_CHECK_STATUS_MSG, "").orEmpty(),
            outcomeKind = syncPrefs.getString(KEY_LAST_CHECK_OUTCOME_KIND, "").orEmpty()
        )
    }

    fun getSyncHistory(): List<SyncHistoryEntry> {
        val raw = syncPrefs.getString(KEY_SYNC_HISTORY_JSON, null)?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<SyncHistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                if (id.isBlank()) continue
                val detailsArr = o.optJSONArray("details")
                val details = ArrayList<String>(detailsArr?.length() ?: 0)
                if (detailsArr != null) {
                    for (j in 0 until detailsArr.length()) {
                        detailsArr.optString(j, "").trim().takeIf { it.isNotBlank() }?.let { details.add(it) }
                    }
                }
                out.add(
                    SyncHistoryEntry(
                        id = id,
                        timestampMs = o.optLong("ts", 0L),
                        kind = o.optString("kind", "patch"),
                        bashoId = o.optString("bashoId", "").trim().ifBlank { null },
                        title = o.optString("title", "データ更新"),
                        details = details
                    )
                )
            }
            out.sortedByDescending { it.timestampMs }
        }.getOrDefault(emptyList())
    }

    private fun recordSyncCompletedNow(
        hadChanges: Boolean = false,
        statusMessage: String = "",
        outcomeKind: String = if (hadChanges) "updated" else "up_to_date"
    ): Long = synchronized(syncPrefs) {
        val now = System.currentTimeMillis()
        syncPrefs.edit()
            .putLong(KEY_LAST_SYNC_COMPLETED_MS, now)
            .putBoolean(KEY_LAST_CHECK_HAD_CHANGES, hadChanges)
            .putString(KEY_LAST_CHECK_STATUS_MSG, statusMessage)
            .putString(KEY_LAST_CHECK_OUTCOME_KIND, outcomeKind)
            .apply()
        now
    }

    private fun formatBashoLabelJp(bashoId: String): String {
        if (bashoId.length != 6) return bashoId
        val yr = bashoId.substring(0, 4).toIntOrNull() ?: return bashoId
        val mo = bashoId.substring(4, 6).toIntOrNull() ?: return bashoId
        return "${yr}年${mo}月"
    }

    private fun formatCountJp(n: Int): String = String.format(Locale.US, "%,d", n)

    private fun summarizePatchDetails(
        rowCounts: Map<String, Int>,
        newImagesCount: Int = 0,
        customSummary: String? = null
    ): List<String> {
        val out = ArrayList<String>(6)
        val banzuke = rowCounts["banzuke"] ?: 0
        val torikumi = rowCounts["torikumi"] ?: 0
        val rikishi = rowCounts["rikishi"] ?: 0
        val meas = rowCounts["rikishi_measurements"] ?: 0
        val yusho = rowCounts["all_time_yusho"] ?: 0
        val sansho = rowCounts["all_time_sansho"] ?: 0
        val awards = rowCounts["basho_awards"] ?: 0
        val kaimei = maxOf(rowCounts["basho_kaimei"] ?: 0, rowCounts["rikishi_shikona_history"] ?: 0)
        val shindeshi = rowCounts["basho_shindeshi"] ?: 0
        val intai = rowCounts["basho_intai"] ?: 0
        val heyaStaff = rowCounts["heya_staff"] ?: 0
        val heya = rowCounts["heya"] ?: 0
        val rekidai = rowCounts["rekidai_yokozuna_ozeki"] ?: 0
        val kimarite = rowCounts["kimarite"] ?: 0
        val imgs = maxOf(newImagesCount, rowCounts["new_images"] ?: 0)

        if (banzuke > 0) out.add("番付 ${formatCountJp(banzuke)}件")
        if (torikumi > 0) out.add("取組 ${formatCountJp(torikumi)}番")
        if (rikishi > 0) out.add("力士情報 ${formatCountJp(rikishi)}名")
        if (meas > 0) out.add("体格計測 ${formatCountJp(meas)}件")
        if (yusho > 0 && sansho > 0) {
            out.add("優勝 ${formatCountJp(yusho)}件・三賞 ${formatCountJp(sansho)}件")
        } else if (yusho > 0) {
            out.add("各段優勝 ${formatCountJp(yusho)}件")
        } else if (sansho > 0) {
            out.add("三賞 ${formatCountJp(sansho)}件")
        } else if (awards > 0) {
            out.add("各賞 ${formatCountJp(awards)}件")
        }
        if (kaimei > 0) out.add("改名 ${formatCountJp(kaimei)}件")
        if (shindeshi > 0) out.add("新弟子 ${formatCountJp(shindeshi)}名")
        if (intai > 0) out.add("引退 ${formatCountJp(intai)}名")
        if (heyaStaff > 0) {
            out.add("部屋・協会員 ${formatCountJp(heyaStaff)}名")
        } else if (heya > 0) {
            out.add("相撲部屋 ${formatCountJp(heya)}部屋")
        }
        if (rekidai > 0) out.add("横綱・大関図鑑 ${formatCountJp(rekidai)}名")
        if (kimarite > 0) out.add("決まり手 ${formatCountJp(kimarite)}種")
        if (imgs > 0) out.add("画像 ${formatCountJp(imgs)}枚")

        val note = customSummary?.trim().orEmpty()
        if (note.isNotBlank()) {
            val localizedNote = when {
                note.contains("consecutive-bout", ignoreCase = true) && note.contains("shikona", ignoreCase = true) ->
                    "連続出場記録・四股名表記を補完"
                note.any { it.code > 0x2E80 } -> note
                else -> null
            }
            if (localizedNote != null) out.add(localizedNote)
        }
        if (out.isEmpty()) out.add("データベース内容を更新")
        return out
    }

    private fun formatNetworkErrorBrief(err: Throwable?): String {
        if (err == null) return "ネットワーク接続エラー"
        val cls = err::class.java.simpleName
        val raw = err.message?.trim().orEmpty()
        val hint = when {
            cls.contains("UnknownHost", ignoreCase = true) || raw.contains("Unable to resolve host", ignoreCase = true) ->
                "DNS解決失敗（オフラインまたは接続制限）"
            cls.contains("SocketTimeout", ignoreCase = true) || raw.contains("timed out", ignoreCase = true) ->
                "接続タイムアウト"
            cls.contains("ConnectException", ignoreCase = true) || raw.contains("ECONNREFUSED", ignoreCase = true) ->
                "接続拒否（サーバーに到達できません）"
            cls.contains("SSL", ignoreCase = true) || cls.contains("Cert", ignoreCase = true) ->
                "SSL/TLS接続エラー"
            raw.contains("reset", ignoreCase = true) || raw.contains("EOF", ignoreCase = true) ->
                "接続が途中で切断されました"
            raw.startsWith("HTTP ") -> raw.take(48)
            raw.isNotBlank() -> raw.take(48)
            else -> cls.ifBlank { "通信エラー" }
        }
        return hint
    }

    suspend fun recordSyncCheckLog(
        kind: String,
        title: String,
        details: List<String>,
        hadChanges: Boolean,
        statusMessage: String
    ): Long = withContext(Dispatchers.IO) {
        val nowMs = recordSyncCompletedNow(
            hadChanges = hadChanges,
            statusMessage = statusMessage,
            outcomeKind = kind
        )
        recordSyncHistoryEntries(
            listOf(
                SyncHistoryEntry(
                    id = if (kind == "up_to_date") "check:up_to_date_latest" else "check:${kind}_$nowMs",
                    timestampMs = nowMs,
                    kind = kind,
                    bashoId = null,
                    title = title,
                    details = details
                )
            )
        )
        nowMs
    }

    fun formatNetworkFailureDetail(err: Throwable?): String = formatNetworkErrorBrief(err)

    private fun recordSyncHistoryEntries(newEntries: List<SyncHistoryEntry>) {
        if (newEntries.isEmpty()) return
        synchronized(syncPrefs) {
            val merged = LinkedHashMap<String, SyncHistoryEntry>(40)
            for (e in getSyncHistory()) {
                merged[e.id] = e
            }
            for (e in newEntries) {
                if (e.kind == "up_to_date") {
                    // Coalesce repeated no-change checks into the single latest up_to_date log entry
                    // so routine launches never spam or evict real data-update history!
                    val existingUpToDateKeys = merged.entries
                        .filter { it.value.kind == "up_to_date" }
                        .map { it.key }
                    for (k in existingUpToDateKeys) merged.remove(k)
                    merged[e.id] = e
                    continue
                }
                val existing = merged[e.id]
                // Prefer newer or richer details when deduplicating by id
                if (existing == null ||
                    (e.details.size > existing.details.size && existing.details.firstOrNull()?.startsWith("増分パッチ適用済") == true) ||
                    (e.timestampMs > 0L && existing.timestampMs == 0L)
                ) {
                    merged[e.id] = e
                } else if (e.details.isNotEmpty() && existing.details != e.details && existing.details.all { it.startsWith("増分パッチ") }) {
                    merged[e.id] = e
                }
            }
            // Partition retention: real data updates (up to 20) are NEVER evicted by check/error logs (up to 10)
            val allValues = merged.values.sortedByDescending { it.timestampMs }
            val realUpdates = allValues.filter { it.kind !in NON_DATA_LOG_KINDS }.take(20)
            val checkLogs = allValues.filter { it.kind in NON_DATA_LOG_KINDS }.take(10)
            val sorted = (realUpdates + checkLogs).sortedByDescending { it.timestampMs }
            val arr = JSONArray()
            for (e in sorted) {
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("ts", e.timestampMs)
                        put("kind", e.kind)
                        if (!e.bashoId.isNullOrBlank()) put("bashoId", e.bashoId)
                        put("title", e.title)
                        put("details", JSONArray(e.details))
                    }
                )
            }
            syncPrefs.edit().putString(KEY_SYNC_HISTORY_JSON, arr.toString()).apply()
        }
    }

    private fun recordPatchAppliedHistory(patch: JSONObject, downloadedImagesCount: Int) {
        val patchId = patch.optString("patch_id", "").trim()
        if (patchId.isBlank()) return
        val bashoId = patch.optString("basho_id", "").trim().ifBlank { null }
        val tablesObj = patch.optJSONObject("tables") ?: JSONObject()
        val counts = LinkedHashMap<String, Int>()
        val keys = tablesObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val n = tablesObj.optJSONArray(k)?.length() ?: 0
            if (n > 0) counts[k] = n
        }
        val details = summarizePatchDetails(
            rowCounts = counts,
            newImagesCount = downloadedImagesCount,
            customSummary = patch.optString("summary", "").ifBlank { null }
        )
        val title = if (bashoId != null) "${formatBashoLabelJp(bashoId)} クラウド更新" else "クラウド更新"
        recordSyncHistoryEntries(
            listOf(
                SyncHistoryEntry(
                    id = "patch:$patchId",
                    timestampMs = System.currentTimeMillis(),
                    kind = "patch",
                    bashoId = bashoId,
                    title = title,
                    details = details
                )
            )
        )
    }

    private fun ingestAppliedPatchesFromManifest(mf: JSONObject, appliedPatchIds: Set<String>) {
        if (appliedPatchIds.isEmpty()) return
        val patches = mf.optJSONArray("patches") ?: return
        val entries = ArrayList<SyncHistoryEntry>(patches.length())
        for (i in 0 until patches.length()) {
            val p = patches.optJSONObject(i) ?: continue
            val pid = p.optString("patch_id", "").trim()
            if (pid.isBlank() || pid !in appliedPatchIds) continue
            val bashoId = p.optString("basho_id", "").trim().ifBlank { null }
            val createdIso = p.optString("created_at", "").ifBlank { p.optString("generated_at", "") }.trim()
            val ts = createdIso.takeIf { it.isNotBlank() }
                ?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
                ?: 0L
            val summaryObj = p.optJSONObject("row_summary") ?: p.optJSONObject("row_counts")
            val counts = LinkedHashMap<String, Int>()
            if (summaryObj != null) {
                val keys = summaryObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = summaryObj.optInt(k, 0)
                    if (v > 0) counts[k] = v
                }
            }
            val details = summarizePatchDetails(
                rowCounts = counts,
                newImagesCount = counts["new_images"] ?: 0,
                customSummary = p.optString("summary", "").ifBlank { null }
            )
            val title = if (bashoId != null) "${formatBashoLabelJp(bashoId)} クラウド更新" else "クラウド更新"
            entries.add(
                SyncHistoryEntry(
                    id = "patch:$pid",
                    timestampMs = ts,
                    kind = "patch",
                    bashoId = bashoId,
                    title = title,
                    details = details
                )
            )
        }
        if (entries.isNotEmpty()) {
            recordSyncHistoryEntries(entries)
        }
    }

    private inline fun <T> suspendCancellableCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun getLocalLatestBashoAndDay(d: SQLiteDatabase): Pair<String, Int> {
        val toriBid = d.rawQuery("SELECT MAX(basho_id) FROM torikumi", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
        }
        if (toriBid.isNotBlank()) {
            val day = d.rawQuery(
                "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND is_playoff = 0",
                arrayOf(toriBid)
            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
            return toriBid to day.coerceIn(0, 15)
        }
        val bashoBid = d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
        }
        return bashoBid to 0
    }

    private data class ConditionalHtmlResult(
        val notModified: Boolean,
        val html: String?,
        val etag: String?,
        val lastModified: String?
    )

    private fun fetchResultsHtmlConditional(
        urlStr: String,
        useCache: Boolean
    ): ConditionalHtmlResult {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 10_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", MOBILE_BROWSER_UA)
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("Accept-Language", "ja,en;q=0.7")
            if (useCache) {
                syncPrefs.getString(KEY_RESULTS_ETAG, null)?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("If-None-Match", it)
                }
                syncPrefs.getString(KEY_RESULTS_LAST_MODIFIED, null)?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("If-Modified-Since", it)
                }
            }
        }
        try {
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return ConditionalHtmlResult(
                    notModified = true,
                    html = null,
                    etag = conn.getHeaderField("ETag"),
                    lastModified = conn.getHeaderField("Last-Modified")
                )
            }
            if (code !in 200..299) {
                error("HTTP $code: $urlStr")
            }
            val rawStream = conn.inputStream
            val isGzip = conn.contentEncoding?.equals("gzip", ignoreCase = true) == true
            val stream = if (isGzip) GZIPInputStream(BufferedInputStream(rawStream)) else BufferedInputStream(rawStream)
            val html = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return ConditionalHtmlResult(
                notModified = false,
                html = html,
                etag = conn.getHeaderField("ETag"),
                lastModified = conn.getHeaderField("Last-Modified")
            )
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Fast unified 2-stage refresh (used by Home manual refresh, Torikumi pull-to-refresh, and launch auto-sync):
     *  - When allowGitHubCooldown=true and GitHub was checked within 15 min, skips GitHub and hits SumoDB directly (~0.5-1.2s).
     *  - When both GitHub and SumoDB need checking, runs both HTTP fetches IN PARALLEL, then still applies
     *    GitHub patches strictly before SumoDB live bouts so data consistency is 100% preserved.
     *  - Uses HTTP ETag / If-Modified-Since + GZIP so unchanged pages return 304 Not Modified in ~0.2s.
     *  - Invokes onInterimLiveUpdated immediately after writing the latest match day so UI updates right away.
     */
    suspend fun syncAllLatest(
        forceLiveCheck: Boolean = true,
        allowGitHubCooldown: Boolean = false,
        onProgress: (SyncProgress) -> Unit = {},
        onInterimLiveUpdated: (insertedNewBasho: Boolean) -> Unit = {}
    ): Result<LiveRefreshResult> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            var anyDbCommitted = false
            var returnedNormally = false
            try {
                suspendCancellableCatching {
                val shouldCheckGitHub = baseUrl.isNotBlank() &&
                    (!allowGitHubCooldown || shouldCheckGitHubNow())
                val shouldCheckSite = forceLiveCheck || shouldAutoCheckWebsite(database.open())

                // Run resilient cloud manifest (GitHub + CDN mirrors), SumoDB Results, AND JSA topics IN PARALLEL
                var prefetchedManifest: Result<ManifestFetchResult>? = null
                var prefetchedLive: Result<ConditionalHtmlResult>? = null
                var prefetchedJsaTopics: Result<String>? = null
                if (shouldCheckSite) {
                    onProgress(SyncProgress(true, "最新データ確認中..."))
                    coroutineScope {
                        val mfJob = if (shouldCheckGitHub) {
                            async(Dispatchers.IO) {
                                suspendCancellableCatching { fetchManifestResilient() }
                            }
                        } else null
                        val siteJob = async(Dispatchers.IO) {
                            suspendCancellableCatching {
                                fetchResultsHtmlConditional(SUMODB_LATEST_RESULTS_URL, useCache = true)
                            }
                        }
                        val jsaJob = async(Dispatchers.IO) {
                            suspendCancellableCatching {
                                fetchText(JSA_TOPICS_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
                            }
                        }
                        prefetchedManifest = mfJob?.await()
                        prefetchedLive = siteJob.await()
                        prefetchedJsaTopics = jsaJob.await()
                    }
                }

                var patchApplied = 0
                var patchNote: String? = null
                var patchFailure: Throwable? = null
                val attemptedPatchImages = HashSet<String>()
                if (shouldCheckGitHub) {
                    val mfRes = prefetchedManifest
                    if (mfRes != null && mfRes.isFailure) {
                        patchFailure = mfRes.exceptionOrNull()
                    } else {
                        suspendCancellableCatching {
                            checkAndApplyCloudPatchesLocked(
                                onProgress = onProgress,
                                prefetchedManifest = mfRes?.getOrNull(),
                                invalidateOnChange = false,
                                attemptedImagePathsOut = attemptedPatchImages
                            )
                        }.onSuccess { res ->
                            patchApplied = res.appliedCount
                            if (res.changed) {
                                anyDbCommitted = true
                                patchNote = res.message
                                clearResultsHttpCache()
                            }
                        }.onFailure { err ->
                            patchFailure = err
                        }
                    }
                }

                // Self-heal any missing local portrait files only when cloud/CDN was reachable (avoids offline stall
                // and skips any paths already attempted by applyPatchJson in this same sync cycle).
                val healedImages = if (shouldCheckGitHub && patchFailure == null) {
                    suspendCancellableCatching {
                        healMissingLocalImagesLocked(database.open(), onProgress, skipCanonicalPaths = attemptedPatchImages)
                    }.getOrDefault(0)
                } else 0
                val healedNote = if (healedImages > 0) "画像${healedImages}枚を補完" else null
                val cloudWarn = if (patchFailure != null && patchApplied == 0) {
                    "クラウド通信失敗: ${formatNetworkErrorBrief(patchFailure)}（取組のみ確認済）"
                } else null

                if (!shouldCheckSite) {
                    val (localBid, localDay) = getLocalLatestBashoAndDay(database.open())
                    if (patchApplied == 0 && healedImages == 0 && patchFailure != null) {
                        throw patchFailure!!
                    }
                    if (healedImages > 0) {
                        recordSyncHistoryEntries(
                            listOf(
                                SyncHistoryEntry(
                                    id = "images:${System.currentTimeMillis()}",
                                    timestampMs = System.currentTimeMillis(),
                                    kind = "images",
                                    title = "収録画像の補完",
                                    details = listOf("未取得画像 ${formatCountJp(healedImages)}枚をダウンロード")
                                )
                            )
                        )
                    }
                    val changedNow = patchApplied > 0 || healedImages > 0
                    val msg = listOfNotNull(patchNote, healedNote).joinToString(" ／ ").ifBlank { "最新状態です" }
                    if (changedNow) {
                        recordSyncCompletedNow(
                            hadChanges = true,
                            statusMessage = msg,
                            outcomeKind = "updated"
                        )
                    }
                    returnedNormally = true
                    return@suspendCancellableCatching LiveRefreshResult(
                        bashoId = localBid,
                        dayParam = localDay,
                        upsertedCount = 0,
                        message = msg,
                        patchAppliedCount = patchApplied,
                        liveChecked = false,
                        liveChanged = false,
                        healedImagesCount = healedImages,
                        cloudWarning = cloudWarn,
                        cloudChecked = shouldCheckGitHub
                    )
                }

                // Check JSA Official SSR first for any newly announced Banzuke (always published before SumoDB!)
                var jsaBanzukeUpdatedId: String? = null
                var jsaBanzukeNote: String? = null
                suspendCancellableCatching {
                    checkAndSyncJsaBanzukeLocked(
                        prefetchedTopicsHtml = prefetchedJsaTopics?.getOrNull(),
                        onProgress = onProgress
                    )
                }.onSuccess { res ->
                    if (res != null) {
                        anyDbCommitted = true
                        jsaBanzukeUpdatedId = res.first
                        jsaBanzukeNote = res.second
                    }
                }

                // If a cloud patch was just applied and our parallel site fetch got 304, re-fetch cleanly without cache
                val usablePrefetchedLive = if (patchApplied > 0 && prefetchedLive?.getOrNull()?.notModified == true) {
                    null
                } else {
                    prefetchedLive
                }

                val liveAttempt = suspendCancellableCatching {
                    refreshLatestLiveLocked(
                        onProgress = onProgress,
                        prefetchedResponse = usablePrefetchedLive,
                        allowConditionalCache = (patchApplied == 0),
                        onInterimLiveUpdated = onInterimLiveUpdated
                    )
                }.let { firstAttempt ->
                    if (firstAttempt.isSuccess) firstAttempt
                    else {
                        val sumodbErr = firstAttempt.exceptionOrNull()!!
                        // Automatic fast fallback to public sumo-api.com when SumoDB is slow/unreachable
                        suspendCancellableCatching {
                            refreshLatestFromSumoApiLocked(
                                onProgress = onProgress,
                                onInterimLiveUpdated = onInterimLiveUpdated
                            )
                        }.let { fb -> if (fb.isSuccess) fb else Result.failure(sumodbErr) }
                    }
                }
                if (liveAttempt.isFailure) {
                    if (patchApplied > 0 || healedImages > 0 || jsaBanzukeUpdatedId != null) {
                        val nowMs = System.currentTimeMillis()
                        val hist = ArrayList<SyncHistoryEntry>(3)
                        if (jsaBanzukeUpdatedId != null) {
                            hist.add(
                                SyncHistoryEntry(
                                    id = "banzuke:${jsaBanzukeUpdatedId}_$nowMs",
                                    timestampMs = nowMs,
                                    kind = "banzuke",
                                    bashoId = jsaBanzukeUpdatedId,
                                    title = "${formatBashoLabelJp(jsaBanzukeUpdatedId!!)} 新番付反映",
                                    details = listOfNotNull(jsaBanzukeNote)
                                )
                            )
                        }
                        if (healedImages > 0) {
                            hist.add(
                                SyncHistoryEntry(
                                    id = "images:$nowMs",
                                    timestampMs = nowMs,
                                    kind = "images",
                                    title = "収録画像の補完",
                                    details = listOf("未取得画像 ${formatCountJp(healedImages)}枚をダウンロード")
                                )
                            )
                        }
                        if (cloudWarn != null && patchApplied == 0) {
                            hist.add(
                                SyncHistoryEntry(
                                    id = "check:warning_$nowMs",
                                    timestampMs = nowMs,
                                    kind = "warning",
                                    bashoId = null,
                                    title = "クラウド通信失敗（ネットワーク問題）",
                                    details = listOf(cloudWarn)
                                )
                            )
                        }
                        recordSyncHistoryEntries(hist)
                        val (localBid, localDay) = getLocalLatestBashoAndDay(database.open())
                        val msg = listOfNotNull(jsaBanzukeNote, patchNote, healedNote)
                            .joinToString(" ／ ")
                            .ifBlank { "最新データを適用しました" }
                        val partialWarn = cloudWarn != null && patchApplied == 0 && healedImages == 0
                        recordSyncCompletedNow(
                            hadChanges = true,
                            statusMessage = if (partialWarn) "$msg（$cloudWarn）" else msg,
                            outcomeKind = if (partialWarn) "warning" else "updated"
                        )
                        returnedNormally = true
                        return@suspendCancellableCatching LiveRefreshResult(
                            bashoId = jsaBanzukeUpdatedId ?: localBid,
                            dayParam = if (jsaBanzukeUpdatedId != null) 0 else localDay,
                            upsertedCount = 0,
                            message = msg,
                            patchAppliedCount = patchApplied,
                            liveChecked = false,
                            liveChanged = false,
                            insertedNewBasho = jsaBanzukeUpdatedId != null,
                            banzukeUpdatedBashoId = jsaBanzukeUpdatedId,
                            healedImagesCount = healedImages,
                            cloudWarning = cloudWarn,
                            cloudChecked = shouldCheckGitHub
                        )
                    }
                    throw liveAttempt.exceptionOrNull()!!
                }

                val liveRes = liveAttempt.getOrThrow()
                if (liveRes.liveChanged) anyDbCommitted = true
                // After Senshuraku (day 15 decided), check JSA official first then SumoDB fallback for Yusho & Sansho
                val awardsPair = suspendCancellableCatching {
                    checkAndSyncChampionsAndSanshoLocked(database.open(), onProgress)
                }.getOrNull()
                val awardsBashoId = awardsPair?.first
                val awardsNote = awardsPair?.second
                if (awardsNote != null) anyDbCommitted = true
                val nowMs = System.currentTimeMillis()
                val newHist = ArrayList<SyncHistoryEntry>(5)
                if (jsaBanzukeUpdatedId != null) {
                    newHist.add(
                        SyncHistoryEntry(
                            id = "banzuke:${jsaBanzukeUpdatedId}_$nowMs",
                            timestampMs = nowMs,
                            kind = "banzuke",
                            bashoId = jsaBanzukeUpdatedId,
                            title = "${formatBashoLabelJp(jsaBanzukeUpdatedId!!)} 新番付反映",
                            details = listOfNotNull(jsaBanzukeNote)
                        )
                    )
                }
                if (liveRes.liveChanged) {
                    val dayText = when {
                        liveRes.dayParam == 16 -> "優勝決定戦"
                        liveRes.dayParam == 15 -> "千秋楽"
                        liveRes.dayParam in 1..14 -> "${liveRes.dayParam}日目"
                        else -> ""
                    }
                    val title = listOf(formatBashoLabelJp(liveRes.bashoId), dayText, "取組速報")
                        .filter { it.isNotBlank() }.joinToString(" ")
                    val det = buildList {
                        if (liveRes.upsertedCount > 0) add("取組 ${formatCountJp(liveRes.upsertedCount)}番を更新")
                        if (liveRes.insertedNewBasho) add("新規場所レコードを作成")
                        if (liveRes.rikishiInserted) add("新規力士プロフィールを追加")
                        if (isEmpty() && liveRes.message.isNotBlank()) add(liveRes.message)
                    }
                    newHist.add(
                        SyncHistoryEntry(
                            id = "live:${liveRes.bashoId}_d${liveRes.dayParam}_$nowMs",
                            timestampMs = nowMs,
                            kind = "live",
                            bashoId = liveRes.bashoId.ifBlank { null },
                            title = title,
                            details = det
                        )
                    )
                }
                if (awardsNote != null) {
                    val awBid = awardsBashoId?.takeIf { it.isNotBlank() } ?: liveRes.bashoId.ifBlank { null }
                    val awTitle = if (awBid != null) "${formatBashoLabelJp(awBid)} 優勝・三賞更新" else "優勝・三賞更新"
                    newHist.add(
                        SyncHistoryEntry(
                            id = "awards:${awBid ?: "latest"}_$nowMs",
                            timestampMs = nowMs,
                            kind = "awards",
                            bashoId = awBid,
                            title = awTitle,
                            details = listOf(awardsNote)
                        )
                    )
                }
                if (healedImages > 0) {
                    newHist.add(
                        SyncHistoryEntry(
                            id = "images:$nowMs",
                            timestampMs = nowMs,
                            kind = "images",
                            title = "収録画像の補完",
                            details = listOf("未取得画像 ${formatCountJp(healedImages)}枚をダウンロード")
                        )
                    )
                }
                if (cloudWarn != null && patchApplied == 0 && (liveRes.liveChanged || jsaBanzukeUpdatedId != null || awardsNote != null)) {
                    newHist.add(
                        SyncHistoryEntry(
                            id = "check:warning_$nowMs",
                            timestampMs = nowMs,
                            kind = "warning",
                            bashoId = null,
                            title = "クラウド通信失敗（取組のみ反映）",
                            details = listOf(cloudWarn)
                        )
                    )
                }
                recordSyncHistoryEntries(newHist)
                // Cache invalidation is performed once atomically by GrandSumoApp.notifyDataUpdated()
                // right before bumping dataRevision, avoiding triple redundant wipes of search/image caches.
                val combined = buildList {
                    if (jsaBanzukeNote != null) add(jsaBanzukeNote)
                    if (awardsNote != null) add(awardsNote)
                    if (patchNote != null) add(patchNote)
                    if (healedNote != null) add(healedNote)
                    if (liveRes.liveChanged || isEmpty()) add(liveRes.message)
                }.joinToString(" ／ ")
                val finalResult = liveRes.copy(
                    message = combined,
                    patchAppliedCount = patchApplied,
                    liveChanged = liveRes.liveChanged || awardsNote != null,
                    insertedNewBasho = liveRes.insertedNewBasho || jsaBanzukeUpdatedId != null,
                    banzukeUpdatedBashoId = jsaBanzukeUpdatedId,
                    awardsUpdated = awardsNote != null,
                    healedImagesCount = healedImages,
                    cloudWarning = cloudWarn,
                    cloudChecked = shouldCheckGitHub
                )
                if (finalResult.changed) {
                    val isPartialWarn = cloudWarn != null && patchApplied == 0 && healedImages == 0
                    recordSyncCompletedNow(
                        hadChanges = true,
                        statusMessage = if (isPartialWarn) "$combined（$cloudWarn）" else combined,
                        outcomeKind = if (isPartialWarn) "warning" else "updated"
                    )
                }
                returnedNormally = true
                finalResult
                }
            } finally {
                if (anyDbCommitted && !returnedNormally) {
                    database.invalidateCaches(preserveImageInventory = true)
                }
            }
        }
    }

    private suspend fun refreshLatestLiveLocked(
        onProgress: (SyncProgress) -> Unit,
        prefetchedResponse: Result<ConditionalHtmlResult>? = null,
        allowConditionalCache: Boolean = true,
        onInterimLiveUpdated: (insertedNewBasho: Boolean) -> Unit = {}
    ): LiveRefreshResult {
        val d = database.open()
        onProgress(SyncProgress(true, "最新の取組を確認中..."))

        val httpRes = prefetchedResponse?.getOrThrow()
            ?: fetchResultsHtmlConditional(SUMODB_LATEST_RESULTS_URL, useCache = allowConditionalCache)

        if (httpRes.notModified) {
            val (localBid, localDay) = getLocalLatestBashoAndDay(d)
            // Even on 304 Not Modified for the latest page, still backfill any earlier missing/undecided gap days!
            var gapWritten = 0
            var gapDaysUpdated = 0
            var gapRikishiInserted = false
            val hasLocalPlayoff = localBid.isNotBlank() && d.rawQuery(
                "SELECT 1 FROM torikumi WHERE basho_id = ? AND is_playoff = 1 LIMIT 1",
                arrayOf(localBid)
            ).use { it.moveToFirst() }
            val maxCheckDay = if (hasLocalPlayoff) 15 else (minOf(localDay, 15) - 1)
            if (localBid.isNotBlank() && maxCheckDay >= 1) {
                val (gapDays, _) = findGapTorikumiDays(d, localBid, maxCheckDay, MAX_GAP_BACKFILL_DAYS)
                try {
                    for ((idx, gapDay) in gapDays.reversed().withIndex()) {
                        suspendCancellableCatching {
                            if (idx > 0) delay(100)
                            onProgress(SyncProgress(true, "${localBid} ${gapDay}日目の未反映分を補完中..."))
                            val gUrl = "https://sumodb.sumogames.de/Results.aspx?b=$localBid&d=$gapDay&l=j"
                            val gRes = fetchResultsHtmlConditional(gUrl, useCache = false)
                            if (!gRes.html.isNullOrBlank()) {
                                val gDoc = Jsoup.parse(gRes.html, gUrl)
                                val gOut = upsertResultsDocument(d, gDoc, localBid, gapDay, null, deferRecompute = true)
                                if (gOut.changed) {
                                    gapWritten += gOut.writtenCount
                                    gapDaysUpdated++
                                    if (gOut.rikishiInserted) gapRikishiInserted = true
                                }
                            }
                        }
                    }
                } finally {
                    if (gapDaysUpdated > 0) {
                        recomputeBashoStandingsInTx(d, localBid)
                        database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = false)
                    }
                }
            }
            recordLiveCheckNow()
            return LiveRefreshResult(
                bashoId = localBid,
                dayParam = localDay,
                upsertedCount = gapWritten,
                message = if (gapDaysUpdated > 0) "${gapDaysUpdated}日分の取組を補完しました（${gapWritten}番）" else "データはすでに最新状態です",
                liveChecked = true,
                liveChanged = gapDaysUpdated > 0,
                rikishiInserted = gapRikishiInserted
            )
        }

        val doc = Jsoup.parse(httpRes.html.orEmpty(), SUMODB_LATEST_RESULTS_URL)
        val hasSumodbDom = doc.selectFirst("select#xbasho option[selected]") != null ||
            doc.selectFirst("select#xday option[selected]") != null ||
            doc.selectFirst("table.tk_table") != null
        if (!hasSumodbDom) {
            throw IllegalStateException("SumoDBの応答形式が不正です")
        }

        val latestBashoId = doc.selectFirst("select#xbasho option[selected]")?.attr("value")?.trim()
            ?.takeIf { BASHO_ID_REGEX.matches(it) }
            ?: d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            ?: error("最新場所を特定できませんでした")

        val latestSumodbLabel = doc.selectFirst("select#xbasho option[selected]")?.text()?.trim()?.ifBlank { null }
        val latestDayParam = doc.selectFirst("select#xday option[selected]")?.attr("value")?.trim()?.toIntOrNull()
            ?.coerceIn(1, 16)
            ?: 15

        val label = if (latestDayParam == 16) "決定戦" else "${latestDayParam}日目"
        onProgress(SyncProgress(true, "${latestSumodbLabel ?: latestBashoId} $label を反映中..."))

        val mainOut = upsertResultsDocument(
            d = d,
            doc = doc,
            bashoId = latestBashoId,
            dayParam = latestDayParam,
            sumodbLabel = latestSumodbLabel
        )

        // Immediately notify UI once the latest match day is persisted (zero wait for playoff/backfill!)
        if (mainOut.changed) {
            database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = mainOut.insertedNewBasho)
            onInterimLiveUpdated(mainOut.insertedNewBasho)
        }

        // Only fetch d=16 playoff if main changed OR local playoff slice is still missing/undecided
        val hasPlayoffOption = doc.selectFirst("select#xday option[value=16]") != null
        val playoffNeedsFetch = latestDayParam == 15 && hasPlayoffOption && (
            mainOut.changed || d.rawQuery(
                "SELECT COUNT(*), SUM(CASE WHEN winner_side IS NULL OR winner_side = '' OR winner_side = 'none' THEN 1 ELSE 0 END) " +
                    "FROM torikumi WHERE basho_id = ? AND is_playoff = 1",
                arrayOf(latestBashoId)
            ).use { c -> !c.moveToFirst() || c.getInt(0) == 0 || (!c.isNull(1) && c.getInt(1) > 0) }
        )

        var playoffOut = SliceUpsertOutcome(0, false, false)
        var hadSubFetchFailure = false
        var backfillBouts = 0
        var backfillDays = 0
        var backfillRikishiInserted = false
        var hasMoreGapDays = false
        var deferredRecomputeDone = false
        try {
            if (playoffNeedsFetch) {
                suspendCancellableCatching {
                    val pRes = fetchResultsHtmlConditional(
                        "https://sumodb.sumogames.de/Results.aspx?b=$latestBashoId&d=16&l=j",
                        useCache = false
                    )
                    if (!pRes.html.isNullOrBlank()) {
                        val pDoc = Jsoup.parse(pRes.html, "https://sumodb.sumogames.de/Results.aspx?b=$latestBashoId&d=16&l=j")
                        playoffOut = upsertResultsDocument(d, pDoc, latestBashoId, 16, latestSumodbLabel, deferRecompute = true)
                    }
                }.onFailure { hadSubFetchFailure = true }
            }

            // Politely backfill up to MAX_GAP_BACKFILL_DAYS recent earlier days if missing or still undecided.
            // When SumoDB defaults to d=16 (playoff day), Day 15 regulation bouts MUST still be checked!
            val maxCheckDay = if (latestDayParam == 16) 15 else (latestDayParam - 1).coerceAtLeast(0)
            if (maxCheckDay >= 1) {
                val (gapDays, moreGaps) = findGapTorikumiDays(d, latestBashoId, maxCheckDay, MAX_GAP_BACKFILL_DAYS)
                hasMoreGapDays = moreGaps
                for ((idx, gapDay) in gapDays.reversed().withIndex()) {
                    suspendCancellableCatching {
                        if (idx > 0) delay(100)
                        onProgress(SyncProgress(true, "${latestSumodbLabel ?: latestBashoId} ${gapDay}日目の未反映分を補完中..."))
                        val gUrl = "https://sumodb.sumogames.de/Results.aspx?b=$latestBashoId&d=$gapDay&l=j"
                        val gRes = fetchResultsHtmlConditional(gUrl, useCache = false)
                        if (!gRes.html.isNullOrBlank()) {
                            val gDoc = Jsoup.parse(gRes.html, gUrl)
                            val gOut = upsertResultsDocument(d, gDoc, latestBashoId, gapDay, latestSumodbLabel, deferRecompute = true)
                            if (gOut.changed) {
                                backfillBouts += gOut.writtenCount
                                backfillDays++
                                if (gOut.rikishiInserted) backfillRikishiInserted = true
                            }
                        }
                    }.onFailure { hadSubFetchFailure = true }
                }
            }
        } finally {
            if ((playoffOut.changed || backfillDays > 0) && !deferredRecomputeDone) {
                deferredRecomputeDone = true
                recomputeBashoStandingsInTx(d, latestBashoId)
                database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = mainOut.insertedNewBasho || playoffOut.insertedNewBasho)
            }
        }

        if (!hadSubFetchFailure && !hasMoreGapDays) {
            saveResultsHttpCache(httpRes.etag, httpRes.lastModified)
        }
        recordLiveCheckNow()

        val anyChanged = mainOut.changed || playoffOut.changed || backfillDays > 0
        val insertedNewBasho = mainOut.insertedNewBasho || playoffOut.insertedNewBasho
        val rikishiInserted = mainOut.rikishiInserted || playoffOut.rikishiInserted || backfillRikishiInserted
        val totalWritten = mainOut.writtenCount + playoffOut.writtenCount + backfillBouts
        if (playoffOut.changed || backfillDays > 0) {
            database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = insertedNewBasho)
        }

        val displayBasho = latestSumodbLabel ?: latestBashoId
        val msg = when {
            !anyChanged && mainOut.parsedCount == 0 ->
                "$displayBasho $label の取組データはまだ公開されていません"
            !anyChanged ->
                "データはすでに最新状態です（$displayBasho $label）"
            playoffOut.changed && backfillDays > 0 ->
                "$displayBasho $label・決定戦および前日までの未反映分（計${totalWritten}番）を更新しました"
            playoffOut.changed ->
                "$displayBasho $label（${mainOut.writtenCount}番）＋決定戦（${playoffOut.writtenCount}番）を更新しました"
            backfillDays > 0 && mainOut.changed ->
                "$displayBasho $label と未反映${backfillDays}日分（計${totalWritten}番）を更新しました"
            backfillDays > 0 ->
                "$displayBasho の未反映${backfillDays}日分（${backfillBouts}番）を補完しました"
            else ->
                "$displayBasho $label の最新取組（${mainOut.writtenCount}番）を更新しました"
        }
        return LiveRefreshResult(
            bashoId = latestBashoId,
            dayParam = latestDayParam,
            upsertedCount = totalWritten,
            message = msg,
            liveChecked = true,
            liveChanged = anyChanged,
            insertedNewBasho = insertedNewBasho,
            rikishiInserted = rikishiInserted
        )
    }

    /**
     * Compliant automatic fallback using the public sumo-api.com REST JSON API when SumoDB
     * times out or is temporarily unreachable. Maps every wrestler and kimarite back to pure
     * Japanese using local rikishi.sumo_api_id, banzuke, and kimarite.romaji tables.
     */
    private suspend fun refreshLatestFromSumoApiLocked(
        onProgress: (SyncProgress) -> Unit,
        onInterimLiveUpdated: (insertedNewBasho: Boolean) -> Unit
    ): LiveRefreshResult {
        val d = database.open()
        onProgress(SyncProgress(true, "予備データソースから最新取組を確認中..."))

        val nowJp = LocalDate.now(TOKYO_ZONE)
        val (localToriBid, localToriDay) = getLocalLatestBashoAndDay(d)
        val localMaxBasho = d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
        }
        val currentYm = String.format(Locale.US, "%04d%02d", nowJp.year, nowJp.monthValue)
        val prevOddDate = nowJp.minusMonths(1)
        val prevOddYm = String.format(Locale.US, "%04d%02d", prevOddDate.year, prevOddDate.monthValue)
        val candidateBids = buildList {
            if (nowJp.monthValue % 2 == 1) add(currentYm) else add(prevOddYm)
            if (localMaxBasho.isNotBlank() && localMaxBasho !in this) add(localMaxBasho)
            if (localToriBid.isNotBlank() && localToriBid !in this) add(localToriBid)
        }
        if (candidateBids.isEmpty()) error("最新場所を特定できませんでした")

        var targetBid: String? = null
        var startDate: LocalDate? = null
        var endDateIso: String? = null
        var venueEnApi: String? = null
        for (bid in candidateBids) {
            val meta = suspendCancellableCatching {
                JSONObject(fetchText("$SUMO_API_BASE/basho/$bid", connectTimeoutMs = 5_000, readTimeoutMs = 8_000))
            }.getOrNull() ?: continue
            val stStr = meta.optString("startDate", "").take(10)
            val parsedSt = runCatching { LocalDate.parse(stStr) }.getOrNull()
            // Skip future unstarted bashos (e.g. 202701 in Dec) so fallback resolves to the active/most-recent started basho
            if (parsedSt != null && !nowJp.isBefore(parsedSt)) {
                targetBid = bid
                startDate = parsedSt
                endDateIso = meta.optString("endDate", "").take(10).takeIf { it.length == 10 }
                venueEnApi = meta.optString("location", "").trim().ifBlank { null }
                break
            }
        }
        val bashoId = targetBid ?: localToriBid.ifBlank { error("予備ソースから最新場所を取得できませんでした") }
        var targetDay = if (startDate != null) {
            (ChronoUnit.DAYS.between(startDate, nowJp).toInt() + 1).coerceIn(1, 15)
        } else {
            if (localToriDay > 0) localToriDay.coerceIn(1, 15) else 1
        }

        // Fetch Makuuchi first to confirm targetDay has published bouts (step back 1 day if morning pre-publish)
        var makuuchiJson = suspendCancellableCatching {
            JSONObject(fetchText("$SUMO_API_BASE/basho/$bashoId/torikumi/Makuuchi/$targetDay", connectTimeoutMs = 5_000, readTimeoutMs = 8_000))
        }.getOrNull()
        if ((makuuchiJson?.optJSONArray("torikumi")?.length() ?: 0) == 0 && targetDay > 1) {
            targetDay -= 1
            makuuchiJson = suspendCancellableCatching {
                JSONObject(fetchText("$SUMO_API_BASE/basho/$bashoId/torikumi/Makuuchi/$targetDay", connectTimeoutMs = 5_000, readTimeoutMs = 8_000))
            }.getOrNull()
        }
        if (makuuchiJson == null) error("予備ソースから取組を取得できませんでした")

        // Fetch all remaining 5 divisions in parallel (~0.7s total)
        val divPayloads = HashMap<Int, JSONArray>(6)
        makuuchiJson.optJSONArray("torikumi")?.let { if (it.length() > 0) divPayloads[1] = it }
        coroutineScope {
            val jobs = SUMO_API_DIVISIONS.drop(1).map { (divCode, divName) ->
                divCode to async(Dispatchers.IO) {
                    suspendCancellableCatching {
                        val txt = fetchText(
                            "$SUMO_API_BASE/basho/$bashoId/torikumi/$divName/$targetDay",
                            connectTimeoutMs = 5_000,
                            readTimeoutMs = 8_000
                        )
                        JSONObject(txt).optJSONArray("torikumi")
                    }.getOrNull()
                }
            }
            for ((divCode, job) in jobs) {
                job.await()?.let { if (it.length() > 0) divPayloads[divCode] = it }
            }
        }
        if (divPayloads.isEmpty()) error("予備ソースに該当日の取組データがありません")

        val apiIds = HashSet<Int>()
        for (arr in divPayloads.values) {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                obj.optInt("eastId", 0).takeIf { it > 0 }?.let { apiIds.add(it) }
                obj.optInt("westId", 0).takeIf { it > 0 }?.let { apiIds.add(it) }
            }
        }

        // Resolve local rikishi_id, Japanese shikona, and Japanese rank_short_jp
        val apiToRid = HashMap<Int, Int>(apiIds.size)
        val ridToShikona = HashMap<Int, String>(apiIds.size)
        val apiIdList = apiIds.toList()
        for (start in apiIdList.indices step 500) {
            val sub = apiIdList.subList(start, (start + 500).coerceAtMost(apiIdList.size))
            val ph = sub.joinToString(",") { "?" }
            d.rawQuery(
                "SELECT sumo_api_id, id, shikona FROM rikishi WHERE sumo_api_id IN ($ph)",
                sub.map { it.toString() }.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val aid = c.getInt(0)
                    val rid = c.getInt(1)
                    apiToRid[aid] = rid
                    ridToShikona[rid] = c.getString(2)?.substringBefore(" ")?.trim().orEmpty()
                }
            }
        }

        val ridToRank = HashMap<Int, String>(apiToRid.size)
        val ridToExistingRec = HashMap<Int, String>(apiToRid.size)
        val resolvedRids = apiToRid.values.toList()
        for (start in resolvedRids.indices step 500) {
            val sub = resolvedRids.subList(start, (start + 500).coerceAtMost(resolvedRids.size))
            val ph = sub.joinToString(",") { "?" }
            d.rawQuery(
                "SELECT rikishi_id, side, rank_short_jp, record_raw FROM banzuke WHERE basho_id = ? AND rikishi_id IN ($ph)",
                (listOf(bashoId) + sub.map { it.toString() }).toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val rid = c.getInt(0)
                    val sidePrefix = when (c.getString(1)) {
                        "east" -> "東"
                        "west" -> "西"
                        else -> ""
                    }
                    c.getString(2)?.trim()?.takeIf { it.isNotEmpty() }?.let { ridToRank[rid] = "$sidePrefix$it" }
                    c.getString(3)?.trim()?.takeIf { it.isNotEmpty() }?.let { ridToExistingRec[rid] = it }
                }
            }
        }

        // Map kimarite romaji -> Japanese name & torikumi_kimarite_id
        val romajiToKim = HashMap<String, Pair<String, Int?>>()
        d.rawQuery("SELECT LOWER(romaji), name, torikumi_kimarite_id FROM kimarite WHERE romaji IS NOT NULL AND romaji != ''", null).use { c ->
            while (c.moveToNext()) {
                val rom = c.getString(0)?.trim()?.lowercase(Locale.US) ?: continue
                val nm = c.getString(1)?.trim() ?: continue
                val kid = if (c.isNull(2)) null else c.getInt(2)
                romajiToKim[rom] = nm to kid
            }
        }

        // Build prior W-L counts before targetDay so record_raw stays accurate on live days
        val priorWins = HashMap<Int, Int>()
        val priorLosses = HashMap<Int, Int>()
        d.rawQuery(
            "SELECT east_rikishi_id, west_rikishi_id, winner_side FROM torikumi " +
                "WHERE basho_id = ? AND is_playoff = 0 AND day < ? AND winner_side IN ('east', 'west')",
            arrayOf(bashoId, targetDay.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val eId = c.getInt(0)
                val wId = c.getInt(1)
                val ws = c.getString(2)
                if (ws == "east") {
                    priorWins[eId] = (priorWins[eId] ?: 0) + 1
                    priorLosses[wId] = (priorLosses[wId] ?: 0) + 1
                } else if (ws == "west") {
                    priorWins[wId] = (priorWins[wId] ?: 0) + 1
                    priorLosses[eId] = (priorLosses[eId] ?: 0) + 1
                }
            }
        }

        data class ApiBoutRow(
            val divCode: Int,
            val boutOrder: Int,
            val eRid: Int,
            val wRid: Int,
            val eRank: String?,
            val wRank: String?,
            val eShikona: String,
            val wShikona: String,
            val eRec: String?,
            val wRec: String?,
            val winnerSide: String,
            val winnerRid: Int?,
            val isFusen: Int,
            val kimId: Int?,
            val kimName: String?
        )

        val rowsToWrite = ArrayList<ApiBoutRow>()
        val skippedByDiv = HashMap<Int, Int>(6)
        val rowsByDiv = HashMap<Int, MutableList<ApiBoutRow>>(6)
        var incomingDecided = 0
        for ((divCode, _) in SUMO_API_DIVISIONS) {
            val arr = divPayloads[divCode] ?: continue
            var order = 0
            var skipped = 0
            val divList = ArrayList<ApiBoutRow>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val eApi = obj.optInt("eastId", 0)
                val wApi = obj.optInt("westId", 0)
                val eRid = apiToRid[eApi]
                val wRid = apiToRid[wApi]
                if (eRid == null || wRid == null) {
                    skipped++
                    continue
                }
                val eSh = ridToShikona[eRid]?.ifBlank { null } ?: obj.optString("eastShikona", "").trim()
                val wSh = ridToShikona[wRid]?.ifBlank { null } ?: obj.optString("westShikona", "").trim()
                val winApi = obj.optInt("winnerId", 0)
                val kimRom = obj.optString("kimarite", "").trim().lowercase(Locale.US)
                val isFusen = if (kimRom == "fusensho" || kimRom == "fusen") 1 else 0
                val mappedKim = if (kimRom.isNotEmpty() && isFusen == 0) romajiToKim[kimRom] else null
                val winnerSide = when (winApi) {
                    eApi -> "east"
                    wApi -> "west"
                    else -> "none"
                }
                val winnerRid = when (winnerSide) {
                    "east" -> eRid
                    "west" -> wRid
                    else -> null
                }
                if (winnerSide != "none" || isFusen == 1) incomingDecided++

                val eW = (priorWins[eRid] ?: 0) + if (winnerSide == "east") 1 else 0
                val eL = (priorLosses[eRid] ?: 0) + if (winnerSide == "west") 1 else 0
                val wW = (priorWins[wRid] ?: 0) + if (winnerSide == "west") 1 else 0
                val wL = (priorLosses[wRid] ?: 0) + if (winnerSide == "east") 1 else 0
                val eRec = if (eW + eL > 0) "$eW-$eL" else ridToExistingRec[eRid]
                val wRec = if (wW + wL > 0) "$wW-$wL" else ridToExistingRec[wRid]

                order++
                val row = ApiBoutRow(
                    divCode = divCode,
                    boutOrder = order,
                    eRid = eRid,
                    wRid = wRid,
                    eRank = ridToRank[eRid],
                    wRank = ridToRank[wRid],
                    eShikona = eSh,
                    wShikona = wSh,
                    eRec = eRec,
                    wRec = wRec,
                    winnerSide = winnerSide,
                    winnerRid = winnerRid,
                    isFusen = isFusen,
                    kimId = mappedKim?.second,
                    kimName = if (isFusen == 1) "不戦" else mappedKim?.first
                )
                divList.add(row)
                rowsToWrite.add(row)
            }
            if (divList.isNotEmpty()) {
                rowsByDiv[divCode] = divList
                skippedByDiv[divCode] = skipped
            }
        }

        if (rowsToWrite.isEmpty()) error("予備ソースから有効な取組をマッピングできませんでした")

        // Compare per division so unmapped lower-division rookies can never mask newly decided Makuuchi/Juryo bouts
        val fetchedDivs = rowsByDiv.keys.sorted()
        val fetchedDivPh = fetchedDivs.joinToString(",") { "?" }
        val localByDiv = HashMap<Int, Pair<Int, Int>>()
        d.rawQuery(
            "SELECT division_code, COUNT(*), SUM(CASE WHEN (winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1 THEN 1 ELSE 0 END) " +
                "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0 AND division_code IN ($fetchedDivPh) GROUP BY division_code",
            (listOf(bashoId, targetDay.toString()) + fetchedDivs.map { it.toString() }).toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                localByDiv[c.getInt(0)] = c.getInt(1) to (if (c.isNull(2)) 0 else c.getInt(2))
            }
        }
        val divsToUpdate = LinkedHashMap<Int, List<ApiBoutRow>>()
        for ((divCode, divRows) in rowsByDiv) {
            val hadSkipped = (skippedByDiv[divCode] ?: 0) > 0
            if (hadSkipped) {
                // Per-bout comparison: never overwrite locally-decided bouts with undecided fallback rows
                val localBoutDecided = HashMap<Long, Boolean>()
                d.rawQuery(
                    "SELECT east_rikishi_id, west_rikishi_id, winner_side, is_fusensho " +
                        "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0 AND division_code = ?",
                    arrayOf(bashoId, targetDay.toString(), divCode.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        val eId = c.getInt(0)
                        val wId = c.getInt(1)
                        val pairKey = (minOf(eId, wId).toLong() shl 32) or (maxOf(eId, wId).toLong() and 0xffffffffL)
                        val ws = c.getString(2)?.trim().orEmpty()
                        val isDec = (ws.isNotEmpty() && ws != "none") || c.getInt(3) == 1
                        localBoutDecided[pairKey] = isDec
                    }
                }
                val advancing = divRows.filter { r ->
                    val pairKey = (minOf(r.eRid, r.wRid).toLong() shl 32) or (maxOf(r.eRid, r.wRid).toLong() and 0xffffffffL)
                    val incDec = (r.winnerSide.isNotBlank() && r.winnerSide != "none") || r.isFusen == 1
                    val locDec = localBoutDecided[pairKey]
                    locDec == null || (!locDec && incDec)
                }
                if (advancing.isNotEmpty()) {
                    divsToUpdate[divCode] = advancing
                }
            } else {
                val divIncomingDecided = divRows.count { (it.winnerSide.isNotBlank() && it.winnerSide != "none") || it.isFusen == 1 }
                val (locCnt, locDec) = localByDiv[divCode] ?: (0 to 0)
                val alreadyUpToDate = locCnt >= divRows.size && locDec >= divIncomingDecided
                if (!alreadyUpToDate) {
                    divsToUpdate[divCode] = divRows
                }
            }
        }

        val bExists = d.rawQuery("SELECT 1 FROM basho WHERE basho_id = ? LIMIT 1", arrayOf(bashoId)).use { it.moveToFirst() }
        val startIso = startDate?.toString()
        val computedEndIso = endDateIso ?: startDate?.plusDays(14)?.toString()
        val dateRangeJp = formatJpDateRangeFromIso(startIso, computedEndIso)
        val yr = bashoId.take(4).toIntOrNull() ?: nowJp.year
        val mo = bashoId.drop(4).take(2).toIntOrNull() ?: nowJp.monthValue
        val fallbackLabel = formatSumodbLabelFromId(bashoId)
        val fallbackNameJp = "${yr}年${mo}月場所"
        val fallbackVenueJp = venueJpForMonth(mo)

        val bashoLabel = d.rawQuery("SELECT COALESCE(sumodb_label, name_jp, basho_id) FROM basho WHERE basho_id = ?", arrayOf(bashoId)).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim()?.ifBlank { fallbackLabel } ?: fallbackLabel else fallbackLabel
        }
        if (divsToUpdate.isEmpty()) {
            recordLiveCheckNow()
            return LiveRefreshResult(
                bashoId = bashoId,
                dayParam = targetDay,
                upsertedCount = 0,
                message = "データはすでに最新状態です（$bashoLabel ${targetDay}日目）",
                liveChecked = true,
                liveChanged = false
            )
        }

        val boutDateStr = startDate?.plusDays((targetDay - 1).toLong())?.toString()
        val maxExistingDay = d.rawQuery(
            "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND is_playoff = 0",
            arrayOf(bashoId)
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
        val shouldUpdateBanzukeRec = targetDay >= maxExistingDay
        var writtenCount = 0
        var insertedNewBasho = false
        var bashoMetaChanged = false

        d.beginTransactionNonExclusive()
        try {
            if (!bExists) {
                val bcv = ContentValues().apply {
                    put("basho_id", bashoId)
                    put("year", yr)
                    put("month", mo)
                    put("name_jp", fallbackNameJp)
                    put("sumodb_label", fallbackLabel)
                    if (fallbackVenueJp != null) put("venue_jp", fallbackVenueJp)
                    if (venueEnApi != null) put("venue_en", venueEnApi)
                    if (dateRangeJp != null) put("date_range_jp", dateRangeJp)
                    if (startIso != null) put("start_date", startIso)
                    if (computedEndIso != null) put("end_date", computedEndIso)
                }
                d.insertWithOnConflict("basho", null, bcv, SQLiteDatabase.CONFLICT_IGNORE)
                insertedNewBasho = true
            } else if (startIso != null || venueEnApi != null) {
                val updStmt = d.compileStatement(
                    """
                    UPDATE basho SET
                        venue_jp = COALESCE(NULLIF(venue_jp, ''), ?),
                        venue_en = COALESCE(NULLIF(venue_en, ''), ?),
                        date_range_jp = COALESCE(NULLIF(date_range_jp, ''), ?),
                        start_date = COALESCE(NULLIF(start_date, ''), ?),
                        end_date = COALESCE(NULLIF(end_date, ''), ?)
                    WHERE basho_id = ?
                      AND ((start_date IS NULL OR start_date = '') OR (end_date IS NULL OR end_date = '')
                           OR (date_range_jp IS NULL OR date_range_jp = '') OR (venue_en IS NULL OR venue_en = ''))
                    """.trimIndent()
                )
                try {
                    if (fallbackVenueJp != null) updStmt.bindString(1, fallbackVenueJp) else updStmt.bindNull(1)
                    if (venueEnApi != null) updStmt.bindString(2, venueEnApi) else updStmt.bindNull(2)
                    if (dateRangeJp != null) updStmt.bindString(3, dateRangeJp) else updStmt.bindNull(3)
                    if (startIso != null) updStmt.bindString(4, startIso) else updStmt.bindNull(4)
                    if (computedEndIso != null) updStmt.bindString(5, computedEndIso) else updStmt.bindNull(5)
                    updStmt.bindString(6, bashoId)
                    if (updStmt.executeUpdateDelete() > 0) bashoMetaChanged = true
                } finally {
                    updStmt.close()
                }
            }
            // Only replace divisions that fetched completely; for divisions with unmapped rookies, upsert advancing bout pairs
            for ((divCode, divRows) in divsToUpdate) {
                val hadSkipped = (skippedByDiv[divCode] ?: 0) > 0
                if (!hadSkipped) {
                    d.execSQL(
                        "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0 AND division_code = ?",
                        arrayOf<Any>(bashoId, targetDay, divCode)
                    )
                }
                for (r in divRows) {
                    var preservedBoutOrder = r.boutOrder
                    if (hadSkipped) {
                        val existingOrder = d.rawQuery(
                            "SELECT bout_order FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0 AND division_code = ? " +
                                "AND ((east_rikishi_id = ? AND west_rikishi_id = ?) OR (east_rikishi_id = ? AND west_rikishi_id = ?)) LIMIT 1",
                            arrayOf(bashoId, targetDay.toString(), divCode.toString(), r.eRid.toString(), r.wRid.toString(), r.wRid.toString(), r.eRid.toString())
                        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null }
                        if (existingOrder != null) preservedBoutOrder = existingOrder
                        d.execSQL(
                            "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0 AND division_code = ? " +
                                "AND ((east_rikishi_id = ? AND west_rikishi_id = ?) OR (east_rikishi_id = ? AND west_rikishi_id = ?))",
                            arrayOf<Any>(bashoId, targetDay, divCode, r.eRid, r.wRid, r.wRid, r.eRid)
                        )
                    }
                    val cv = ContentValues().apply {
                        put("basho_id", bashoId)
                        put("division_code", r.divCode)
                        put("day", targetDay)
                        if (!boutDateStr.isNullOrBlank()) put("bout_date", boutDateStr)
                        put("is_playoff", 0)
                        put("bout_order", preservedBoutOrder)
                        put("east_rikishi_id", r.eRid)
                        put("east_rank", r.eRank)
                        put("east_shikona", r.eShikona)
                        put("east_record_raw", r.eRec)
                        put("west_rikishi_id", r.wRid)
                        put("west_rank", r.wRank)
                        put("west_shikona", r.wShikona)
                        put("west_record_raw", r.wRec)
                        put("winner_side", r.winnerSide)
                        if (r.winnerRid != null) put("winner_rikishi_id", r.winnerRid) else putNull("winner_rikishi_id")
                        put("is_fusensho", r.isFusen)
                        if (r.kimId != null) put("kimarite_id", r.kimId) else putNull("kimarite_id")
                        put("kimarite_name", r.kimName)
                    }
                    d.insert("torikumi", null, cv)
                    writtenCount++

                    if (shouldUpdateBanzukeRec) {
                        if (!r.eRec.isNullOrBlank()) {
                            d.execSQL(
                                "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ? AND (record_raw IS NULL OR record_raw = '')",
                                arrayOf<Any>(r.eRec, bashoId, r.eRid)
                            )
                        }
                        if (!r.wRec.isNullOrBlank()) {
                            d.execSQL(
                                "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ? AND (record_raw IS NULL OR record_raw = '')",
                                arrayOf<Any>(r.wRec, bashoId, r.wRid)
                            )
                        }
                    }
                }
            }
            SumoDatabase.recomputeBanzukeFromTorikumi(d, bashoId)
            SumoDatabase.recomputeRikishiAggregatesForBasho(d, bashoId)
            val metaCv = ContentValues().apply {
                put("key", "last_live_sync_at")
                put("value", "${bashoId}_d${targetDay} (${Instant.now()})")
                put("updated_at", Instant.now().toString())
            }
            d.insertWithOnConflict("scrape_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }

        val refreshBashos = insertedNewBasho || bashoMetaChanged
        database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = refreshBashos)
        onInterimLiveUpdated(refreshBashos)
        recordLiveCheckNow()

        return LiveRefreshResult(
            bashoId = bashoId,
            dayParam = targetDay,
            upsertedCount = writtenCount,
            message = "$bashoLabel ${targetDay}日目の最新取組（${writtenCount}番）を更新しました",
            liveChecked = true,
            liveChanged = true,
            insertedNewBasho = insertedNewBasho
        )
    }

    private data class SliceUpsertOutcome(
        val writtenCount: Int,
        val changed: Boolean,
        val insertedNewBasho: Boolean,
        val parsedCount: Int = writtenCount,
        val rikishiInserted: Boolean = false
    )

    private data class ParsedBout(
        val divCode: Int,
        val boutOrder: Int,
        val eSdb: Int,
        val wSdb: Int,
        val eShikona: String,
        val wShikona: String,
        val eRank: String?,
        val wRank: String?,
        val eRec: String?,
        val wRec: String?,
        val eGif: String,
        val wGif: String,
        val ytUrl: String?,
        val kimName: String?
    )

    private fun resolveBoutOutcome(pb: ParsedBout, eRid: Int, wRid: Int): Triple<String, Int, Int?> = when {
        "fusensho" in pb.eGif -> Triple("east", 1, eRid)
        "fusensho" in pb.wGif -> Triple("west", 1, wRid)
        "shiro" in pb.eGif || "hansokugachi" in pb.eGif -> Triple("east", 0, eRid)
        "shiro" in pb.wGif || "hansokugachi" in pb.wGif -> Triple("west", 0, wRid)
        "hikiwake" in pb.eGif || "itamiwake" in pb.eGif || "azukari" in pb.eGif -> Triple("draw", 0, null)
        else -> Triple("none", 0, null)
    }

    private fun isSliceIdenticalToDb(
        d: SQLiteDatabase,
        bashoId: String,
        storeDay: Int,
        isPlayoff: Int,
        liveBoutDate: String?,
        parsed: List<ParsedBout>,
        sdbToRid: Map<Int, Int>
    ): Boolean {
        // Any brand-new rikishi means local DB does not have this slice yet
        for (pb in parsed) {
            if (pb.eSdb !in sdbToRid || pb.wSdb !in sdbToRid) return false
        }
        val sortedIncoming = parsed.sortedWith(compareBy<ParsedBout> { it.divCode }.thenBy { it.boutOrder })
        var idx = 0
        d.rawQuery(
            "SELECT division_code, bout_order, east_rikishi_id, west_rikishi_id, " +
                "east_rank, west_rank, east_record_raw, west_record_raw, " +
                "winner_side, is_fusensho, kimarite_name, youtube_url, bout_date " +
                "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? " +
                "ORDER BY division_code ASC, bout_order ASC",
            arrayOf(bashoId, storeDay.toString(), isPlayoff.toString())
        ).use { c ->
            while (c.moveToNext()) {
                if (idx >= sortedIncoming.size) return false
                val pb = sortedIncoming[idx++]
                val eRid = sdbToRid[pb.eSdb] ?: return false
                val wRid = sdbToRid[pb.wSdb] ?: return false
                val (winnerSide, isFusen, _) = resolveBoutOutcome(pb, eRid, wRid)

                if (c.getInt(0) != pb.divCode) return false
                if (c.getInt(1) != pb.boutOrder) return false
                if (c.getInt(2) != eRid) return false
                if (c.getInt(3) != wRid) return false
                if ((c.getString(4)?.trim() ?: "") != (pb.eRank?.trim() ?: "")) return false
                if ((c.getString(5)?.trim() ?: "") != (pb.wRank?.trim() ?: "")) return false
                if ((c.getString(6)?.trim() ?: "") != (pb.eRec?.trim() ?: "")) return false
                if ((c.getString(7)?.trim() ?: "") != (pb.wRec?.trim() ?: "")) return false
                if ((c.getString(8)?.trim() ?: "none") != winnerSide) return false
                if (c.getInt(9) != isFusen) return false
                if ((c.getString(10)?.trim() ?: "") != (pb.kimName?.trim() ?: "")) return false
                if ((c.getString(11)?.trim() ?: "") != (pb.ytUrl?.trim() ?: "")) return false
                val dbDate = c.getString(12)?.trim() ?: ""
                val newDate = liveBoutDate?.trim() ?: ""
                if (newDate.isNotEmpty() && dbDate != newDate) return false
            }
        }
        return idx == sortedIncoming.size
    }

    /** Single GROUP BY day scan (~0.6ms via idx_torikumi_basho_playoff_day) to locate missing/undecided earlier days. */
    private fun findGapTorikumiDays(
        d: SQLiteDatabase,
        bashoId: String,
        maxCheckDay: Int,
        limit: Int
    ): Pair<List<Int>, Boolean> {
        val totalByDay = IntArray(16)
        val undecidedByDay = IntArray(16)
        d.rawQuery(
            """
            SELECT day, COUNT(*),
                   SUM(CASE WHEN (winner_side IS NULL OR winner_side = '' OR winner_side = 'none') AND COALESCE(is_fusensho, 0) = 0 THEN 1 ELSE 0 END)
            FROM torikumi
            WHERE basho_id = ? AND is_playoff = 0 AND day BETWEEN 1 AND ?
            GROUP BY day
            """,
            arrayOf(bashoId, maxCheckDay.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val dy = c.getInt(0)
                if (dy in 1..15) {
                    totalByDay[dy] = c.getInt(1)
                    undecidedByDay[dy] = if (c.isNull(2)) 0 else c.getInt(2)
                }
            }
        }
        val gapDays = ArrayList<Int>(limit)
        var hasMore = false
        for (candDay in maxCheckDay downTo 1) {
            if (totalByDay[candDay] == 0 || undecidedByDay[candDay] > 0) {
                if (gapDays.size < limit) {
                    gapDays.add(candDay)
                } else {
                    hasMore = true
                    break
                }
            }
        }
        return gapDays to hasMore
    }

    private fun recomputeBashoStandingsInTx(d: SQLiteDatabase, bashoId: String) {
        d.beginTransactionNonExclusive()
        try {
            SumoDatabase.recomputeBanzukeFromTorikumi(d, bashoId)
            SumoDatabase.recomputeRikishiAggregatesForBasho(d, bashoId)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun upsertResultsDocument(
        d: SQLiteDatabase,
        doc: org.jsoup.nodes.Document,
        bashoId: String,
        dayParam: Int,
        sumodbLabel: String?,
        deferRecompute: Boolean = false
    ): SliceUpsertOutcome {
        val divMap = mapOf("幕内" to 1, "十両" to 2, "幕下" to 3, "三段目" to 4, "序二段" to 5, "序ノ口" to 6)

        // 1. Parse all bouts into memory FIRST — never DELETE existing local bouts if HTML changed or is empty!
        val parsed = ArrayList<ParsedBout>()
        for (tbl in doc.select("table.tk_table")) {
            val rows = tbl.select("tr")
            if (rows.size <= 1) continue
            val header = rows[0].text()
            val divCode = divMap.entries.firstOrNull { header.contains(it.key) }?.value ?: continue

            var boutOrder = 0
            for (rIdx in 1 until rows.size) {
                val tds = rows[rIdx].select("td")
                if (tds.size < 5) continue

                val eGif = tds[0].selectFirst("img")?.attr("src")?.lowercase(Locale.US) ?: ""
                val wGif = tds[4].selectFirst("img")?.attr("src")?.lowercase(Locale.US) ?: ""

                val eLink = tds[1].selectFirst("a[href*=Rikishi.aspx]") ?: continue
                val wLink = tds[3].selectFirst("a[href*=Rikishi.aspx]") ?: continue

                val eSdb = RIKISHI_ID_PARAM_REGEX.find(eLink.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: continue
                val wSdb = RIKISHI_ID_PARAM_REGEX.find(wLink.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: continue

                val eShikona = eLink.text().trim()
                val wShikona = wLink.text().trim()
                val eRank = tds[1].selectFirst("font")?.text()?.trim()
                val wRank = tds[3].selectFirst("font")?.text()?.trim()
                val eRec = tds[1].selectFirst("a[href*=Rikishi_basho.aspx]")?.text()?.trim()
                val wRec = tds[3].selectFirst("a[href*=Rikishi_basho.aspx]")?.text()?.trim()

                val ytUrl = tds[2].selectFirst("a[href*=youtube.com/embed/]")?.attr("href")
                val kimClone = tds[2].clone()
                kimClone.select("a").remove()
                val kimRaw = kimClone.text().trim().ifBlank { null }
                val kimName = kimRaw?.let { canonicalKimariteName(it) }

                boutOrder++
                parsed.add(
                    ParsedBout(
                        divCode, boutOrder, eSdb, wSdb, eShikona, wShikona,
                        eRank, wRank, eRec, wRec, eGif, wGif, ytUrl, kimName
                    )
                )
            }
        }
        if (parsed.isEmpty()) return SliceUpsertOutcome(0, changed = false, insertedNewBasho = false, parsedCount = 0)

        val neededSdbs = HashSet<Int>(parsed.size * 2).apply {
            for (pb in parsed) {
                add(pb.eSdb)
                add(pb.wSdb)
            }
        }.toList()
        val sdbToRid = HashMap<Int, Int>(neededSdbs.size)
        for (start in neededSdbs.indices step 500) {
            val sub = neededSdbs.subList(start, (start + 500).coerceAtMost(neededSdbs.size))
            val ph = sub.joinToString(",") { "?" }
            d.rawQuery("SELECT sumodb_id, id FROM rikishi WHERE sumodb_id IN ($ph)", sub.map { it.toString() }.toTypedArray()).use { c ->
                while (c.moveToNext()) sdbToRid[c.getInt(0)] = c.getInt(1)
            }
        }

        val isPlayoff = if (dayParam == 16) 1 else 0
        val storeDay = if (dayParam == 16) 15 else dayParam

        // Determine bout_date (existing DB -> basho start/end -> SumoDB <h2> Japanese date)
        var liveBoutDate: String? = d.rawQuery(
            "SELECT bout_date FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND bout_date IS NOT NULL AND bout_date != '' LIMIT 1",
            arrayOf(bashoId, storeDay.toString(), isPlayoff.toString())
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

        if (liveBoutDate.isNullOrBlank()) {
            liveBoutDate = d.rawQuery(
                "SELECT start_date, end_date FROM basho WHERE basho_id = ?",
                arrayOf(bashoId)
            ).use { c ->
                if (c.moveToFirst()) {
                    val st = c.getString(0)?.trim()?.ifBlank { null }
                    val en = c.getString(1)?.trim()?.ifBlank { null }
                    when {
                        isPlayoff == 1 && en != null -> en
                        isPlayoff == 1 && st != null -> runCatching { LocalDate.parse(st).plusDays(14).toString() }.getOrNull()
                        st != null && storeDay in 1..15 -> runCatching { LocalDate.parse(st).plusDays((storeDay - 1).toLong()).toString() }.getOrNull()
                        else -> null
                    }
                } else null
            }
        }
        if (liveBoutDate.isNullOrBlank()) {
            val h2Text = doc.selectFirst("h2")?.text() ?: ""
            H2_JP_DATE_REGEX.find(h2Text)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val da = m.groupValues[3].toIntOrNull()
                if (y != null && mo in 1..12 && da in 1..31) {
                    liveBoutDate = String.format(Locale.US, "%04d-%02d-%02d", y, mo, da)
                }
            }
        }

        val bExists = d.rawQuery("SELECT 1 FROM basho WHERE basho_id = ?", arrayOf(bashoId)).use { it.moveToFirst() }
        if (bExists && isSliceIdenticalToDb(d, bashoId, storeDay, isPlayoff, liveBoutDate, parsed, sdbToRid)) {
            return SliceUpsertOutcome(writtenCount = 0, changed = false, insertedNewBasho = false, parsedCount = parsed.size)
        }
        // Per-division regression guard is enforced inside the division loop below so fresher results in one division
        // never block valid updates in another division.

        val kimNameToId = HashMap<String, Int>()
        d.rawQuery("SELECT name, torikumi_kimarite_id FROM kimarite WHERE torikumi_kimarite_id IS NOT NULL", null).use { c ->
            while (c.moveToNext()) kimNameToId[c.getString(0)] = c.getInt(1)
        }
        kimNameToId["浴びせ倒し"] = kimNameToId["浴びせ倒し"] ?: 3
        kimNameToId["襷反り"] = kimNameToId["襷反り"] ?: 50

        // Determine if storeDay is >= the latest day already in DB for this basho (so we don't overwrite final records with Day 3!)
        val maxExistingDay = d.rawQuery(
            "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND is_playoff = 0",
            arrayOf(bashoId)
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
        val shouldUpdateBanzukeRec = (isPlayoff == 1) || (storeDay >= maxExistingDay)

        var upserted = 0
        var insertedNewBasho = false
        var rikishiInserted = false
        d.beginTransactionNonExclusive()
        try {
            val inferredDates: Pair<String, String>? = liveBoutDate?.takeIf { it.length >= 10 && storeDay in 1..15 }?.let { bd ->
                runCatching {
                    val dLocal = java.time.LocalDate.parse(bd.substring(0, 10))
                    val sLocal = if (isPlayoff == 1) dLocal.minusDays(14) else dLocal.minusDays((storeDay - 1).toLong())
                    sLocal.toString() to sLocal.plusDays(14).toString()
                }.getOrNull()
            }
            if (!bExists) {
                val h1 = doc.selectFirst("h1")?.text()?.replace(Regex("\\d+日目|決定戦"), "")?.trim()
                    ?: "${bashoId.take(4)}年${bashoId.drop(4).toIntOrNull() ?: 1}月場所"
                val bcv = ContentValues().apply {
                    put("basho_id", bashoId)
                    put("year", bashoId.take(4).toIntOrNull() ?: 2026)
                    put("month", bashoId.drop(4).toIntOrNull() ?: 1)
                    put("name_jp", h1)
                    if (!sumodbLabel.isNullOrBlank()) put("sumodb_label", sumodbLabel)
                    if (inferredDates != null) {
                        put("start_date", inferredDates.first)
                        put("end_date", inferredDates.second)
                    }
                }
                d.insertWithOnConflict("basho", null, bcv, SQLiteDatabase.CONFLICT_IGNORE)
                insertedNewBasho = true
            } else if (inferredDates != null) {
                d.execSQL(
                    "UPDATE basho SET start_date = COALESCE(NULLIF(start_date, ''), ?), end_date = COALESCE(NULLIF(end_date, ''), ?) WHERE basho_id = ? AND (start_date IS NULL OR start_date = '' OR end_date IS NULL OR end_date = '')",
                    arrayOf(inferredDates.first, inferredDates.second, bashoId)
                )
            }

            // Replace per division so a partial HTML page missing a division never wipes existing bouts
            val parsedByDiv = parsed.groupBy { it.divCode }
            for ((divCode, divBouts) in parsedByDiv) {
                val localDivDecided = d.rawQuery(
                    "SELECT SUM(CASE WHEN (winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none') OR is_fusensho = 1 THEN 1 ELSE 0 END) " +
                        "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND division_code = ?",
                    arrayOf(bashoId, storeDay.toString(), isPlayoff.toString(), divCode.toString())
                ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
                val incomingDivDecided = divBouts.count { pb ->
                    val (ws, fs, _) = resolveBoutOutcome(pb, 1, 2)
                    (ws.isNotBlank() && ws != "none") || fs == 1
                }
                if (localDivDecided > incomingDivDecided) continue

                d.execSQL(
                    "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ? AND division_code = ?",
                    arrayOf<Any>(bashoId, storeDay, isPlayoff, divCode)
                )

                for (pb in divBouts) {
                    val eRid = ensureRikishiId(d, sdbToRid, pb.eSdb, pb.eShikona, pb.eRank) { rikishiInserted = true }
                    val wRid = ensureRikishiId(d, sdbToRid, pb.wSdb, pb.wShikona, pb.wRank) { rikishiInserted = true }
                    val kimId = pb.kimName?.let { kimNameToId[it] }
                    val (winnerSide, isFusen, winnerRid) = resolveBoutOutcome(pb, eRid, wRid)

                    val cv = ContentValues().apply {
                        put("basho_id", bashoId)
                        put("division_code", pb.divCode)
                        put("day", storeDay)
                        if (!liveBoutDate.isNullOrBlank()) put("bout_date", liveBoutDate)
                        put("is_playoff", isPlayoff)
                        put("bout_order", pb.boutOrder)
                        put("east_rikishi_id", eRid)
                        put("east_rank", pb.eRank)
                        put("east_shikona", pb.eShikona)
                        put("east_record_raw", pb.eRec)
                        put("west_rikishi_id", wRid)
                        put("west_rank", pb.wRank)
                        put("west_shikona", pb.wShikona)
                        put("west_record_raw", pb.wRec)
                        put("winner_side", winnerSide)
                        if (winnerRid != null) put("winner_rikishi_id", winnerRid) else putNull("winner_rikishi_id")
                        put("is_fusensho", isFusen)
                        if (kimId != null) put("kimarite_id", kimId) else putNull("kimarite_id")
                        put("kimarite_name", pb.kimName)
                        put("youtube_url", pb.ytUrl)
                    }
                    d.insert("torikumi", null, cv)
                    upserted++

                    if (shouldUpdateBanzukeRec) {
                        if (!pb.eRec.isNullOrBlank()) {
                            d.execSQL(
                                "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ? AND (record_raw IS NULL OR record_raw = '')",
                                arrayOf<Any>(pb.eRec, bashoId, eRid)
                            )
                        }
                        if (!pb.wRec.isNullOrBlank()) {
                            d.execSQL(
                                "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ? AND (record_raw IS NULL OR record_raw = '')",
                                arrayOf<Any>(pb.wRec, bashoId, wRid)
                            )
                        }
                    }
                }
            }

            if (upserted > 0 && !deferRecompute) {
                SumoDatabase.recomputeBanzukeFromTorikumi(d, bashoId)
                SumoDatabase.recomputeRikishiAggregatesForBasho(d, bashoId)
            }
            if (upserted > 0 || insertedNewBasho) {
                val metaCv = ContentValues().apply {
                    put("key", "last_live_sync_at")
                    put("value", "${bashoId}_d${dayParam} (${Instant.now()})")
                    put("updated_at", Instant.now().toString())
                }
                d.insertWithOnConflict("scrape_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        return SliceUpsertOutcome(
            writtenCount = upserted,
            changed = upserted > 0 || insertedNewBasho,
            insertedNewBasho = insertedNewBasho,
            parsedCount = parsed.size,
            rikishiInserted = rikishiInserted
        )
    }

    private fun ensureRikishiId(
        d: SQLiteDatabase,
        cache: MutableMap<Int, Int>,
        sumodbId: Int,
        shikona: String,
        rankHint: String? = null,
        onInserted: () -> Unit = {}
    ): Int {
        cache[sumodbId]?.let { return it }
        // Reconcile against any active JSA-first rikishi row (sumodb_id IS NULL) before creating a duplicate
        val norm = normalizeSearchText(shikona)
        if (norm.isNotBlank()) {
            val matchedIds = ArrayList<Int>(2)
            d.rawQuery(
                "SELECT id FROM rikishi WHERE sumodb_id IS NULL AND is_retired = 0 AND (shikona_search = ? OR shikona = ? OR shikona LIKE ?)",
                arrayOf(norm, shikona, "$shikona %")
            ).use { c ->
                while (c.moveToNext()) matchedIds.add(c.getInt(0))
            }
            if (matchedIds.size == 1) {
                val matchedRid = matchedIds[0]
                d.execSQL("UPDATE rikishi SET sumodb_id = ? WHERE id = ?", arrayOf<Any>(sumodbId, matchedRid))
                cache[sumodbId] = matchedRid
                return matchedRid
            }
        }
        val cv = ContentValues().apply {
            put("sumodb_id", sumodbId)
            put("data_source", "live_sumodb")
            put("is_retired", 0)
            put("shikona", shikona)
            put("shikona_search", norm)
            if (!rankHint.isNullOrBlank()) put("current_rank", rankHint)
        }
        val inserted = d.insertWithOnConflict("rikishi", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        val rid = if (inserted > 0L) {
            onInserted()
            inserted.toInt()
        } else {
            d.rawQuery("SELECT id FROM rikishi WHERE sumodb_id = ?", arrayOf(sumodbId.toString())).use { c ->
                if (c.moveToFirst()) c.getInt(0) else error("力士IDの登録に失敗しました (sumodb_id=$sumodbId)")
            }
        }
        cache[sumodbId] = rid
        return rid
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun canonicalKimariteName(name: String): String = when (name.trim()) {
        "浴せ倒し" -> "浴びせ倒し"
        "たすき反り" -> "襷反り"
        "ずぶねり" -> "頭捻り"
        "つかみ投げ" -> "掴み投げ"
        else -> name.trim()
    }

    // =========================================================================
    // 4b. Direct Official JSA (sumo.or.jp) SSR New-Banzuke & Kaimei Sync
    // =========================================================================

    private data class JsaBanzukeEntry(
        val divCode: Int,
        val nskId: Int,
        val fullRankName: String,
        val shikona: String,
        val kana: String?,
        val prefId: Int?,
        val prefName: String?,
        val heyaId: Int?,
        val heyaName: String?
    )

    private data class JsaKaimeiEntry(
        val rankRaw: String,
        val newShikona: String,
        val kana: String?,
        val oldShikona: String
    )

    private fun parseKanjiNumJp(raw: String): Int {
        val s = raw.trim()
            .replace('０', '0').replace('１', '1').replace('２', '2').replace('３', '3').replace('４', '4')
            .replace('５', '5').replace('６', '6').replace('７', '7').replace('８', '8').replace('９', '9')
        if (s.isEmpty() || s == "筆頭" || s == "元") return 1
        s.toIntOrNull()?.let { return it }
        val digits = mapOf('〇' to 0, '零' to 0, '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        var total = 0
        var rem = s
        val hIdx = rem.indexOf('百')
        if (hIdx >= 0) {
            val hStr = rem.substring(0, hIdx)
            val h = if (hStr.isEmpty()) 1 else (digits[hStr[0]] ?: 1)
            total += h * 100
            rem = rem.substring(hIdx + 1)
        }
        val tIdx = rem.indexOf('十')
        if (tIdx >= 0) {
            val tStr = rem.substring(0, tIdx)
            val t = if (tStr.isEmpty()) 1 else (digits[tStr[0]] ?: 1)
            total += t * 10
            rem = rem.substring(tIdx + 1)
        }
        if (rem.isNotEmpty()) {
            total += digits[rem[0]] ?: 0
        }
        return if (total > 0) total else 1
    }

    private fun parseJsaBashoLabelToId(label: String): String? {
        val m = JSA_JP_BASHO_REGEX.find(label) ?: return null
        val eraOffset = when (m.groupValues[1]) {
            "令和" -> 2018
            "平成" -> 1988
            "昭和" -> 1925
            else -> return null
        }
        val yr = eraOffset + parseKanjiNumJp(m.groupValues[2])
        val mo = parseKanjiNumJp(m.groupValues[3])
        if (mo !in 1..12) return null
        return String.format(Locale.US, "%04d%02d", yr, mo)
    }

    private fun parseJsaRank(fullRank: String, divCode: Int): Quadruple<String, String, String, Int> {
        var s = fullRank.trim()
        if (s.startsWith("張出")) s = s.substring(2).trim()
        val side = if (s.startsWith("西")) "west" else "east"
        var rankName = if (s.startsWith("東") || s.startsWith("西")) s.substring(1) else s
        if (rankName.startsWith("張出")) rankName = rankName.substring(2).trim()
        for (san in listOf("横綱大関", "横綱", "大関", "関脇", "小結")) {
            if (rankName.startsWith(san)) return Quadruple(side, san, san, 1)
        }
        if (rankName.contains("付出")) {
            val shortP = when {
                rankName.startsWith("幕下") || divCode == 3 -> "下"
                rankName.startsWith("三段目") || divCode == 4 -> "三"
                else -> when (divCode) { 1 -> "前"; 2 -> "十"; 3 -> "下"; 4 -> "三"; 5 -> "二"; else -> "口" }
            }
            if (rankName.contains("最下位格付出")) {
                val num = if (shortP == "下") 61 else 91
                return Quadruple(side, rankName, "${shortP}付出", num)
            }
            val cleaned = rankName
                .removePrefix("幕下").removePrefix("三段目")
                .replace("枚目格付出", "").replace("格付出", "").replace("付出", "").trim()
            val num = parseKanjiNumJp(cleaned)
            return Quadruple(side, rankName, "${shortP}${num}付出", num)
        }
        val prefixes = listOf(
            "前頭" to "前", "十両" to "十", "幕下" to "下",
            "三段目" to "三", "序二段" to "二", "序ノ口" to "口"
        )
        for ((pref, shortP) in prefixes) {
            if (rankName.startsWith(pref)) {
                val rest = rankName.removePrefix(pref).replace("枚目", "").trim()
                val num = parseKanjiNumJp(rest)
                return Quadruple(side, rankName, "$shortP$num", num)
            }
        }
        val fb = when (divCode) { 1 -> "前"; 2 -> "十"; 3 -> "下"; 4 -> "三"; 5 -> "二"; else -> "口" }
        return Quadruple(side, rankName, "${fb}1", 1)
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun formatSumodbLabelFromId(bashoId: String): String {
        val yr = bashoId.take(4).toIntOrNull() ?: return bashoId
        val mo = bashoId.drop(4).take(2).toIntOrNull() ?: return bashoId
        val reiwa = yr - 2018
        val era = if (reiwa >= 1) "令和${if (reiwa == 1) "元" else reiwa}" else "${yr}年"
        val season = when (mo) { 1 -> "初"; 3 -> "春"; 5 -> "夏"; 7 -> "名古屋"; 9 -> "秋"; 11 -> "九州"; else -> "${mo}月" }
        return "$era$season"
    }

    private fun venueJpForMonth(month: Int): String? = when (month) {
        1, 5, 9 -> "両国国技館(東京)"
        3 -> "エディオンアリーナ大阪(大阪)"
        7 -> "IGアリーナ(名古屋)"
        11 -> "福岡国際センター(福岡)"
        else -> null
    }

    private fun formatJpDateRangeFromIso(startIso: String?, endIso: String?): String? {
        if (startIso.isNullOrBlank() || endIso.isNullOrBlank() || startIso.length < 10 || endIso.length < 10) return null
        return runCatching {
            val sy = startIso.substring(0, 4).toInt()
            val sm = startIso.substring(5, 7).toInt()
            val sd = startIso.substring(8, 10).toInt()
            val ey = endIso.substring(0, 4).toInt()
            val em = endIso.substring(5, 7).toInt()
            val ed = endIso.substring(8, 10).toInt()
            val sEra = if (sy >= 2019) "令和${if (sy == 2019) "元" else sy - 2018}" else "$sy"
            val eEra = if (ey >= 2019) "令和${if (ey == 2019) "元" else ey - 2018}" else "$ey"
            "${sEra}年${sm}月${sd}日 ～ ${eEra}年${em}月${ed}日"
        }.getOrNull()
    }

    private fun fetchJsaDivisionEntries(divCode: Int): List<JsaBanzukeEntry> {
        val list = ArrayList<JsaBanzukeEntry>()
        val seenNsk = HashSet<Int>()
        var page = 1
        while (page <= 8) {
            val html = postFormText(
                JSA_SEARCH_URL,
                "kakuzuke_id=$divCode&pref_id=&p=$page&v=50",
                connectTimeoutMs = 6_000,
                readTimeoutMs = 10_000
            )
            val doc = Jsoup.parse(html)
            var pageCount = 0
            for (tr in doc.select("tr")) {
                val profLink = tr.selectFirst("a[href*=/ResultRikishiData/profile/]") ?: continue
                val nskId = JSA_PROFILE_ID_REGEX.find(profLink.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: continue
                if (!seenNsk.add(nskId)) continue
                val fullRank = tr.selectFirst("th")?.text()?.trim().orEmpty()
                val shikona = profLink.selectFirst("span.fntB")?.text()?.trim()
                    ?: profLink.text().substringBefore("(").trim()
                if (fullRank.isBlank() || shikona.isBlank()) continue
                val profText = profLink.text()
                val kana = profText.substringAfter("(", "").substringBefore(")", "").trim().ifBlank { null }
                val prefLink = tr.selectFirst("a[href*=pref_id=]")
                val prefId = prefLink?.attr("href")?.let { JSA_PREF_ID_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
                val prefName = prefLink?.text()?.trim()?.ifBlank { null }
                val heyaLink = tr.selectFirst("a[href*=/ResultRikishiDataSumoBeya/detail/]")
                val heyaId = heyaLink?.attr("href")?.let { JSA_HEYA_ID_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
                val heyaName = heyaLink?.text()?.trim()?.ifBlank { null }
                list.add(
                    JsaBanzukeEntry(
                        divCode = divCode,
                        nskId = nskId,
                        fullRankName = fullRank,
                        shikona = shikona,
                        kana = kana,
                        prefId = prefId,
                        prefName = prefName,
                        heyaId = heyaId,
                        heyaName = heyaName
                    )
                )
                pageCount++
            }
            if (pageCount < 50) break
            page++
        }
        return list
    }

    /**
     * Checks JSA official public SSR topics page; if JSA has published a newer Banzuke than
     * local DB (e.g. 202701 released 2 weeks before Day 1 while SumoDB is still on 202611),
     * fetches all 6 divisions + official Kaimei table directly from sumo.or.jp in parallel
     * (~1.5s) and writes them atomically into local SQLite.
     */
    private suspend fun checkAndSyncJsaBanzukeLocked(
        prefetchedTopicsHtml: String?,
        onProgress: (SyncProgress) -> Unit
    ): Pair<String, String>? {
        val topicsHtml = prefetchedTopicsHtml
            ?: fetchText(JSA_TOPICS_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
        val topicsDoc = Jsoup.parse(topicsHtml)
        val jsaNameJp = topicsDoc.selectFirst("p.mdDate")?.text()?.trim().orEmpty()
        val jsaBashoId = parseJsaBashoLabelToId(jsaNameJp) ?: return null

        val d = database.open()
        val localMaxBz = d.rawQuery("SELECT MAX(basho_id) FROM banzuke", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
        }
        // Never downgrade or re-sync an older basho if local DB already has a newer banzuke!
        if (localMaxBz.isNotBlank() && jsaBashoId < localMaxBz) return null
        val localCountForJsa = if (localMaxBz == jsaBashoId) {
            d.rawQuery("SELECT COUNT(*) FROM banzuke WHERE basho_id = ?", arrayOf(jsaBashoId)).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
        } else 0
        // Already have this basho's full banzuke locally — 0 extra HTTP requests!
        if (jsaBashoId == localMaxBz && localCountForJsa >= 400) return null

        onProgress(SyncProgress(true, "公式サイトから${jsaNameJp}の番付を取得中..."))

        // Fetch all 6 divisions + official Kaimei + sumo-api ISO dates IN PARALLEL
        val (divMap, kaimeiList, apiDates) = coroutineScope {
            val divJobs = (1..6).map { divCode ->
                divCode to async(Dispatchers.IO) { fetchJsaDivisionEntries(divCode) }
            }
            val kaimeiJob = async(Dispatchers.IO) {
                suspendCancellableCatching {
                    val kmHtml = fetchText(JSA_KAIMEI_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
                    val kmDoc = Jsoup.parse(kmHtml)
                    val kmLabel = kmDoc.selectFirst("p.mdDate")?.text()?.trim().orEmpty()
                    if (parseJsaBashoLabelToId(kmLabel) != jsaBashoId) {
                        emptyList()
                    } else {
                        kmDoc.select("table tr").mapNotNull { tr ->
                            val tds = tr.select("td")
                            if (tds.size < 3) return@mapNotNull null
                            val rkRaw = tds[0].text().trim()
                            val newName = tds[1].selectFirst("span.fntB")?.text()?.trim()
                                ?: tds[1].text().substringBefore("(").trim()
                            val kana = tds[1].text().substringAfter("(", "").substringBefore(")", "").trim().ifBlank { null }
                            val oldName = tds[2].text().trim()
                            if (newName.isBlank() || oldName.isBlank()) null
                            else JsaKaimeiEntry(rkRaw, newName, kana, oldName)
                        }
                    }
                }.getOrDefault(emptyList())
            }
            val apiJob = async(Dispatchers.IO) {
                suspendCancellableCatching {
                    val obj = JSONObject(fetchText("$SUMO_API_BASE/basho/$jsaBashoId", connectTimeoutMs = 4_000, readTimeoutMs = 6_000))
                    val st = obj.optString("startDate", "").take(10).ifBlank { null }
                    val en = obj.optString("endDate", "").take(10).ifBlank { null }
                    val loc = obj.optString("location", "").ifBlank { null }
                    Triple(st, en, loc)
                }.getOrNull()
            }
            val divs = divJobs.associate { (code, job) -> code to job.await() }
            Triple(divs, kaimeiJob.await(), apiJob.await())
        }

        val totalRows = divMap.values.sumOf { it.size }
        if (
            totalRows < 400 ||
            (divMap[1]?.size ?: 0) < 30 ||
            (divMap[2]?.size ?: 0) < 20 ||
            (1..6).any { divMap[it].isNullOrEmpty() }
        ) return null

        val yr = jsaBashoId.take(4).toInt()
        val mo = jsaBashoId.drop(4).take(2).toInt()
        val sumodbLabel = formatSumodbLabelFromId(jsaBashoId)
        val venueJp = venueJpForMonth(mo)
        val startIso = apiDates?.first
        val endIso = apiDates?.second
        val venueEn = apiDates?.third
        val dateRangeJp = formatJpDateRangeFromIso(startIso, endIso)
        val isLatestBasho = localMaxBz.isBlank() || jsaBashoId >= localMaxBz

        d.beginTransactionNonExclusive()
        try {
            // 1. Upsert basho metadata
            val hasBasho = d.rawQuery("SELECT 1 FROM basho WHERE basho_id = ?", arrayOf(jsaBashoId)).use { it.moveToFirst() }
            if (hasBasho) {
                d.execSQL(
                    """
                    UPDATE basho SET
                        name_jp = COALESCE(NULLIF(?, ''), name_jp),
                        sumodb_label = COALESCE(sumodb_label, ?),
                        venue_jp = COALESCE(venue_jp, ?),
                        venue_en = COALESCE(venue_en, ?),
                        date_range_jp = COALESCE(date_range_jp, ?),
                        start_date = COALESCE(start_date, ?),
                        end_date = COALESCE(end_date, ?)
                    WHERE basho_id = ?
                    """.trimIndent(),
                    arrayOf<Any?>(jsaNameJp, sumodbLabel, venueJp, venueEn, dateRangeJp, startIso, endIso, jsaBashoId)
                )
            } else {
                val bcv = ContentValues().apply {
                    put("basho_id", jsaBashoId)
                    put("year", yr)
                    put("month", mo)
                    put("name_jp", jsaNameJp.ifBlank { "${yr}年${mo}月場所" })
                    put("sumodb_label", sumodbLabel)
                    if (venueJp != null) put("venue_jp", venueJp)
                    if (venueEn != null) put("venue_en", venueEn)
                    if (dateRangeJp != null) put("date_range_jp", dateRangeJp)
                    if (startIso != null) put("start_date", startIso)
                    if (endIso != null) put("end_date", endIso)
                }
                d.insertWithOnConflict("basho", null, bcv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            // 2. Load lookup maps (nsk_id -> (id, shikona), previous basho rank map, heya map)
            val nskToRikishi = HashMap<Int, Pair<Int, String>>(4096)
            d.rawQuery("SELECT nsk_id, id, shikona FROM rikishi WHERE nsk_id IS NOT NULL", null).use { c ->
                while (c.moveToNext()) nskToRikishi[c.getInt(0)] = c.getInt(1) to (c.getString(2) ?: "")
            }
            val prevBid = d.rawQuery("SELECT MAX(basho_id) FROM banzuke WHERE basho_id < ?", arrayOf(jsaBashoId)).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            data class PrevRankInfo(
                val divCode: Int,
                val rv: Int?,
                val rankName: String,
                val side: String?,
                val rankShort: String?,
                val recordRaw: String?
            )
            val prevRankMap = HashMap<Int, PrevRankInfo>(700)
            if (!prevBid.isNullOrBlank()) {
                d.rawQuery(
                    "SELECT rikishi_id, division_code, rank_value, COALESCE(rank_name, ''), side, rank_short_jp, record_raw FROM banzuke WHERE basho_id = ?",
                    arrayOf(prevBid)
                ).use { c ->
                    while (c.moveToNext()) {
                        val rv = if (c.isNull(2)) null else c.getInt(2)
                        prevRankMap[c.getInt(0)] = PrevRankInfo(
                            divCode = c.getInt(1),
                            rv = rv,
                            rankName = c.getString(3) ?: "",
                            side = c.getString(4),
                            rankShort = c.getString(5),
                            recordRaw = c.getString(6)
                        )
                    }
                }
            }
            val heyaToId = HashMap<String, Int>(96)
            d.rawQuery("SELECT heya_id, short_name, name FROM heya", null).use { c ->
                while (c.moveToNext()) {
                    val hid = c.getInt(0)
                    c.getString(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { heyaToId[it] = hid }
                    c.getString(2)?.trim()?.takeIf { it.isNotEmpty() }?.let { heyaToId[it] = hid }
                }
            }

            val nameToRid = HashMap<String, Int>(totalRows)
            val kaimeiOldByNew = kaimeiList.associate { it.newShikona.trim() to it.oldShikona.trim() }

            fun appendShikonaHistoryIfChanged(rid: Int, oldBase: String?, newBase: String, kana: String?, fullNew: String? = null) {
                val cleanNew = SumoDatabase.extractBaseShikona(newBase)
                if (cleanNew.isEmpty()) return
                val cleanOld = oldBase?.let { SumoDatabase.extractBaseShikona(it) }?.takeIf { it.isNotEmpty() }
                if (cleanOld != null && SumoDatabase.normalizeShikonaGlyphs(cleanOld) == SumoDatabase.normalizeShikonaGlyphs(cleanNew)) return
                var curHist: String? = null
                var curHistSdb: String? = null
                d.rawQuery(
                    "SELECT shikona_history, shikona_history_sumodb FROM rikishi WHERE id = ?",
                    arrayOf(rid.toString())
                ).use { c ->
                    if (c.moveToFirst()) {
                        curHist = if (c.isNull(0)) null else c.getString(0)
                        curHistSdb = if (c.isNull(1)) null else c.getString(1)
                    }
                }
                val updatedHist = SumoDatabase.appendShikonaToHistoryString(curHist, cleanOld, cleanNew)
                val updatedHistSdb = if (!curHistSdb.isNullOrBlank()) {
                    SumoDatabase.appendShikonaToHistoryString(curHistSdb, cleanOld, fullNew?.trim()?.ifBlank { cleanNew } ?: cleanNew)
                } else null
                if (updatedHist != curHist || updatedHistSdb != curHistSdb) {
                    d.execSQL(
                        "UPDATE rikishi SET shikona_history = COALESCE(?, shikona_history), shikona_history_sumodb = COALESCE(?, shikona_history_sumodb) WHERE id = ?",
                        arrayOf<Any?>(updatedHist, updatedHistSdb, rid)
                    )
                }
                // SQLite 3.19 (API 26–28) compatible upsert: INSERT OR IGNORE + UPDATE
                d.execSQL(
                    """
                    INSERT OR IGNORE INTO rikishi_shikona_history (rikishi_id, basho_id, shikona_jp, shikona_kana, old_shikona_jp)
                    VALUES (?, ?, ?, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any?>(rid, jsaBashoId, cleanNew, kana, cleanOld)
                )
                d.execSQL(
                    """
                    UPDATE rikishi_shikona_history SET
                        shikona_jp = ?,
                        shikona_kana = COALESCE(?, shikona_kana),
                        old_shikona_jp = COALESCE(?, old_shikona_jp)
                    WHERE rikishi_id = ? AND basho_id = ?
                    """.trimIndent(),
                    arrayOf<Any?>(cleanNew, kana, cleanOld, rid, jsaBashoId)
                )
            }

            // 3. Upsert all 6 divisions in official order
            for (divCode in 1..6) {
                val entries = divMap[divCode].orEmpty()
                var curOrder = 0
                var lastBaseRank = ""
                val seenSides = HashSet<String>(2)
                for (item in entries) {
                    val (side, rankName, rankShort, num) = parseJsaRank(item.fullRankName, divCode)
                    if (rankName != lastBaseRank || side in seenSides) {
                        curOrder++
                        seenSides.clear()
                        seenSides.add(side)
                        lastBaseRank = rankName
                    } else {
                        seenSides.add(side)
                    }
                    val rv = if (divCode == 1) {
                        when (rankName) {
                            "横綱", "横綱大関" -> 100 + curOrder
                            "大関" -> 200 + curOrder
                            "関脇" -> 300 + curOrder
                            "小結" -> 400 + curOrder
                            else -> 500 + num
                        }
                    } else {
                        val baseV = when (divCode) { 2 -> 600; 3 -> 700; 4 -> 800; 5 -> 900; else -> 1000 }
                        baseV + num
                    }

                    val heyaId = item.heyaId ?: item.heyaName?.let { heyaToId[it] }
                    var existing = nskToRikishi[item.nskId]
                    // Reconcile ONLY genuinely recent/active local rookies (nsk_id IS NULL) — never pre-1958 historical SumoDB wrestlers!
                    if (existing == null) {
                        val recentCutoffYear = (jsaBashoId.take(4).toIntOrNull() ?: 2026) - 3
                        val recentCutoff = "${recentCutoffYear}01"
                        val lookupNames = buildList {
                            add(item.shikona)
                            kaimeiOldByNew[item.shikona]?.takeIf { it.isNotBlank() && it != item.shikona }?.let { add(it) }
                        }
                        for (candName in lookupNames) {
                            val normJ = normalizeSearchText(candName)
                            if (normJ.isBlank()) continue
                            val cands = ArrayList<Triple<Int, String, String?>>(2)
                            d.rawQuery(
                                """
                                SELECT id, shikona, heya_name FROM rikishi
                                WHERE nsk_id IS NULL AND is_retired = 0
                                  AND (data_source IN ('live_sumodb', 'jsa')
                                       OR (current_rank IS NOT NULL AND current_rank != '')
                                       OR (debut_basho IS NOT NULL AND debut_basho >= ?))
                                  AND (shikona_search = ? OR shikona = ? OR shikona LIKE ?)
                                """.trimIndent(),
                                arrayOf(recentCutoff, normJ, candName, "$candName %")
                            ).use { c ->
                                while (c.moveToNext()) cands.add(Triple(c.getInt(0), c.getString(1) ?: "", c.getString(2)))
                            }
                            val cleanH = item.heyaName?.trim()?.removeSuffix("部屋")?.ifBlank { null }
                            val compatible = cands.filter { cand ->
                                val ch = cand.third?.trim()?.removeSuffix("部屋")?.ifBlank { null }
                                cleanH == null || ch == null || ch == cleanH
                            }
                            val matched = if (compatible.size == 1) compatible[0] else null
                            if (matched != null) {
                                d.execSQL(
                                    "UPDATE rikishi SET nsk_id = ?, official_profile_url = COALESCE(official_profile_url, ?) WHERE id = ?",
                                    arrayOf<Any>(item.nskId, "/ResultRikishiData/profile/${item.nskId}/", matched.first)
                                )
                                existing = matched.first to matched.second
                                nskToRikishi[item.nskId] = existing
                                break
                            }
                        }
                    }

                    val rid: Int
                    val finalShikona: String
                    if (existing != null) {
                        rid = existing.first
                        val exName = existing.second
                        val exParts = exName.split(" ", limit = 2)
                        val exBase = exParts.firstOrNull().orEmpty()
                        if (exBase == item.shikona || normalizeSearchText(exBase) == normalizeSearchText(item.shikona)) {
                            finalShikona = exName
                        } else {
                            finalShikona = if (exParts.size == 2 && exParts[1].isNotBlank()) "${item.shikona} ${exParts[1]}" else item.shikona
                            d.execSQL(
                                "UPDATE rikishi SET shikona = ?, shikona_search = ?, shikona_kana = COALESCE(?, shikona_kana) WHERE id = ?",
                                arrayOf<Any?>(finalShikona, normalizeSearchText(finalShikona), item.kana, rid)
                            )
                            appendShikonaHistoryIfChanged(rid, exBase, item.shikona, item.kana, finalShikona)
                            nskToRikishi[item.nskId] = rid to finalShikona
                        }
                    } else {
                        val rcv = ContentValues().apply {
                            put("nsk_id", item.nskId)
                            put("data_source", "jsa")
                            put("official_profile_url", "/ResultRikishiData/profile/${item.nskId}/")
                            put("is_retired", 0)
                            put("shikona", item.shikona)
                            put("shikona_search", normalizeSearchText(item.shikona))
                            put("shikona_history", item.shikona)
                            if (item.kana != null) put("shikona_kana", item.kana)
                            put("current_rank", item.fullRankName)
                            if (heyaId != null) put("heya_id", heyaId)
                            if (item.heyaName != null) put("heya_name", item.heyaName)
                            if (item.prefName != null) put("shusshin", item.prefName)
                            put("debut_basho", jsaBashoId)
                            put("highest_rank", rankName)
                        }
                        val insertedId = d.insert("rikishi", null, rcv).toInt()
                        rid = if (insertedId > 0) insertedId else d.rawQuery(
                            "SELECT id FROM rikishi WHERE nsk_id = ? LIMIT 1",
                            arrayOf(item.nskId.toString())
                        ).use { c -> if (c.moveToFirst()) c.getInt(0) else -1 }
                        if (rid <= 0) continue
                        finalShikona = item.shikona
                        nskToRikishi[item.nskId] = rid to finalShikona
                    }

                    nameToRid[item.shikona] = rid

                    val prev = prevRankMap[rid]
                    val pRv = prev?.rv
                    val pSide = prev?.side
                    val pRankDisp = prev?.rankShort?.let { rs ->
                        when (pSide) {
                            "east" -> "東$rs"
                            "west" -> "西$rs"
                            else -> rs
                        }
                    }
                    val (mv, delta) = if (prev == null || pRv == null) {
                        "debut" to null
                    } else {
                        val curNorm = SumoDatabase.banzukeNormCareerRankValue(divCode, rv, rankName)
                        val prevNorm = SumoDatabase.banzukeNormCareerRankValue(prev.divCode, pRv, prev.rankName)
                        val curSlot = curNorm * 2 + if (side == "west") 1 else 0
                        val prvSlot = prevNorm * 2 + if (pSide == "west") 1 else 0
                        val dSlot = prvSlot - curSlot
                        val mStr = when {
                            dSlot > 0 -> "up"
                            dSlot < 0 -> "down"
                            else -> "same"
                        }
                        mStr to dSlot
                    }

                    // SQLite 3.19 (API 26–28) compatible upsert: INSERT OR IGNORE + UPDATE (preserving existing W/L/hoshi)
                    d.execSQL(
                        """
                        INSERT OR IGNORE INTO banzuke (
                            basho_id, rikishi_id, division_code, side,
                            rank_name, full_rank_name, rank_short_jp, rank_order, rank_value,
                            shikona, shikona_kana, pref_id, pref_name, heya_name_at_basho,
                            prev_rank_jp, prev_record_raw, rank_movement, rank_delta
                        )
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent(),
                        arrayOf<Any?>(
                            jsaBashoId, rid, divCode, side,
                            rankName, item.fullRankName, rankShort, curOrder, rv,
                            finalShikona, item.kana, item.prefId, item.prefName, item.heyaName,
                            pRankDisp, prev?.recordRaw, mv, delta
                        )
                    )
                    d.execSQL(
                        """
                        UPDATE banzuke SET
                            division_code = ?,
                            side = ?,
                            rank_name = ?,
                            full_rank_name = ?,
                            rank_short_jp = ?,
                            rank_order = ?,
                            rank_value = ?,
                            shikona = ?,
                            shikona_kana = COALESCE(?, shikona_kana),
                            pref_id = COALESCE(?, pref_id),
                            pref_name = COALESCE(?, pref_name),
                            heya_name_at_basho = COALESCE(?, heya_name_at_basho),
                            prev_rank_jp = COALESCE(prev_rank_jp, ?),
                            prev_record_raw = COALESCE(prev_record_raw, ?),
                            rank_movement = COALESCE(rank_movement, ?),
                            rank_delta = COALESCE(rank_delta, ?)
                        WHERE basho_id = ? AND rikishi_id = ?
                        """.trimIndent(),
                        arrayOf<Any?>(
                            divCode, side,
                            rankName, item.fullRankName, rankShort, curOrder, rv,
                            finalShikona, item.kana, item.prefId, item.prefName, item.heyaName,
                            pRankDisp, prev?.recordRaw, mv, delta,
                            jsaBashoId, rid
                        )
                    )

                    if (isLatestBasho) {
                        d.execSQL(
                            """
                            UPDATE rikishi SET
                                current_rank = ?,
                                heya_id = COALESCE(?, heya_id),
                                heya_name = COALESCE(?, heya_name),
                                is_retired = 0
                            WHERE id = ?
                            """.trimIndent(),
                            arrayOf<Any?>(item.fullRankName, heyaId, item.heyaName, rid)
                        )
                    }
                }
            }

            // 3b. Self-compute is_new_highest_rank & is_division_debut from historical banzuke
            // so JSA official banzuke immediately displays career-high red borders & 新 badges without waiting for SumoDB
            val histPriorMap = HashMap<Int, Pair<Int?, Int?>>(totalRows)
            d.rawQuery(
                """
                WITH cur AS (
                    SELECT rikishi_id FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6
                ),
                hist AS (
                    SELECT
                        b.rikishi_id,
                        b.division_code,
                        b.rank_name,
                        b.rank_value,
                        CASE
                            WHEN b.rank_name = '番付外' OR b.rank_value >= 1200 THEN 12
                            WHEN b.division_code = 1 AND (b.rank_value < 200 OR b.rank_name LIKE '%横%') THEN 1
                            WHEN b.division_code = 1 AND (b.rank_value < 300 OR b.rank_name LIKE '%大関%') THEN 2
                            WHEN b.division_code = 1 AND (b.rank_value < 400 OR b.rank_name LIKE '%関脇%') THEN 3
                            WHEN b.division_code = 1 AND (b.rank_value < 500 OR b.rank_name LIKE '%小結%') THEN 4
                            WHEN b.division_code = 1 THEN 5
                            WHEN b.division_code BETWEEN 2 AND 6 THEN b.division_code + 4
                            ELSE 12
                        END AS tier
                    FROM banzuke b
                    JOIN cur ON cur.rikishi_id = b.rikishi_id
                    WHERE b.basho_id < ? AND b.division_code BETWEEN 1 AND 6
                ),
                hist_norm AS (
                    SELECT
                        rikishi_id,
                        tier,
                        CASE
                            WHEN division_code > 6 OR rank_value IS NULL OR tier > 10 THEN 99999
                            WHEN tier BETWEEN 1 AND 4 THEN tier * 1000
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
                            WHEN division_code BETWEEN 2 AND 6 AND rank_name LIKE '%筆頭%' THEN
                                tier * 1000 + 1
                            WHEN division_code BETWEEN 2 AND 6 THEN
                                tier * 1000 + COALESCE(NULLIF(CAST(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(rank_name, '十両', ''), '幕下', ''), '三段目', ''), '序二段', ''), '序ノ口', ''), '枚目', '') AS INTEGER), 0), 99)
                            ELSE 99999
                        END AS norm_rv
                    FROM hist
                )
                SELECT rikishi_id, MIN(CASE WHEN tier <= 10 THEN norm_rv END), MIN(CASE WHEN tier <= 10 THEN tier END) FROM hist_norm GROUP BY rikishi_id
                """.trimIndent(),
                arrayOf(jsaBashoId, jsaBashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    val minRv = if (c.isNull(1)) null else c.getInt(1)
                    val minT = if (c.isNull(2)) null else c.getInt(2)
                    histPriorMap[c.getInt(0)] = minRv to minT
                }
            }
            d.rawQuery(
                "SELECT rikishi_id, division_code, rank_value, rank_name FROM banzuke WHERE basho_id = ? AND division_code BETWEEN 1 AND 6",
                arrayOf(jsaBashoId)
            ).use { c ->
                while (c.moveToNext()) {
                    val rid = c.getInt(0)
                    val divC = c.getInt(1)
                    val rv = if (c.isNull(2)) 9999 else c.getInt(2)
                    val rName = c.getString(3) ?: ""
                    if (SumoDatabase.isTsukedashiRank(rName)) continue
                    val curNorm = SumoDatabase.banzukeNormCareerRankValue(divC, rv, rName)
                    val curTier = SumoDatabase.banzukeRankTier(divC, rv, rName)
                    val prev = histPriorMap[rid]
                    val isNewHi = if (prev?.first != null && curNorm < prev.first!!) 1 else 0
                    val isDivDeb = if (prev?.second == null || curTier < prev.second!!) 1 else 0
                    if (isNewHi == 1 || isDivDeb == 1) {
                        d.execSQL(
                            """
                            UPDATE banzuke
                            SET is_new_highest_rank = MAX(is_new_highest_rank, ?),
                                is_division_debut = MAX(is_division_debut, ?)
                            WHERE basho_id = ? AND rikishi_id = ?
                            """.trimIndent(),
                            arrayOf<Any>(isNewHi, isDivDeb, jsaBashoId, rid)
                        )
                        if (isLatestBasho && rName.isNotBlank() && (isNewHi == 1 || prev?.first == null)) {
                            val sdbHr = SumoDatabase.formatSumodbHighestRank(divC, rName, rv)
                            if (isNewHi == 1) {
                                d.execSQL(
                                    """
                                    UPDATE rikishi
                                    SET highest_rank = ?,
                                        highest_rank_sumodb = CASE WHEN highest_rank_sumodb IS NOT NULL THEN ? ELSE NULL END
                                    WHERE id = ?
                                    """.trimIndent(),
                                    arrayOf<Any>(rName, sdbHr, rid)
                                )
                            } else {
                                // First ranked banzuke appearance after Maezumo/Banzukegai: upgrade blank/Maezumo highest_rank
                                d.execSQL(
                                    """
                                    UPDATE rikishi
                                    SET highest_rank = ?,
                                        highest_rank_sumodb = CASE WHEN highest_rank_sumodb IS NOT NULL THEN ? ELSE NULL END
                                    WHERE id = ?
                                      AND (highest_rank IS NULL OR highest_rank = '' OR highest_rank LIKE '%前相%' OR highest_rank = '番付外')
                                    """.trimIndent(),
                                    arrayOf<Any>(rName, sdbHr, rid)
                                )
                            }
                        }
                    }
                }
            }

            // 4. Upsert official Kaimei (改名) — only replace when incoming list does not shrink existing rows
            if (kaimeiList.isNotEmpty()) {
                val exKmCnt = d.rawQuery(
                    "SELECT COUNT(*) FROM basho_kaimei WHERE basho_id = ?",
                    arrayOf(jsaBashoId)
                ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
                if (kaimeiList.size >= exKmCnt) {
                    d.execSQL("DELETE FROM basho_kaimei WHERE basho_id = ?", arrayOf(jsaBashoId))
                    kaimeiList.forEachIndexed { idx, km ->
                        val rid = nameToRid[km.newShikona]
                        val rawRk = km.rankRaw.trim()
                        val rkDisp = if (rawRk.contains("番付外") || rawRk.contains("前相") || rawRk.contains("新弟子")) {
                            rawRk
                        } else {
                            val inferredDiv = when {
                                rawRk.contains("序ノ口") || rawRk.contains("序の口") -> 6
                                rawRk.contains("序二段") -> 5
                                rawRk.contains("三段目") -> 4
                                rawRk.contains("幕下") -> 3
                                rawRk.contains("十両") -> 2
                                else -> 1
                            }
                            val (side, _, rShort, _) = parseJsaRank(rawRk, inferredDiv)
                            "${if (side == "east") "東" else "西"}$rShort"
                        }
                        val kcv = ContentValues().apply {
                            put("basho_id", jsaBashoId)
                            put("sort_order", idx + 1)
                            put("rank_jp", rkDisp)
                            if (rid != null) put("rikishi_id", rid)
                            put("new_shikona", km.newShikona)
                            if (km.kana != null) put("kana", km.kana)
                            put("old_shikona", km.oldShikona)
                        }
                        d.insertWithOnConflict("basho_kaimei", null, kcv, SQLiteDatabase.CONFLICT_REPLACE)
                        if (rid != null) {
                            appendShikonaHistoryIfChanged(rid, km.oldShikona, km.newShikona, km.kana)
                        }
                    }
                }
            }

            // 5. Reconcile highest_rank_sumodb, division-debut promo milestones, and heya_rikishi_roster
            SumoDatabase.reconcileBashoDerivedFields(d, jsaBashoId)

            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }

        val label = jsaNameJp.ifBlank { sumodbLabel }
        return jsaBashoId to "${label}の新番付を取得しました（${totalRows}名）"
    }

    private data class ParsedAwardEntry(
        val isSansho: Boolean,
        val awardName: String,
        val divisionCode: Int,
        val nskId: Int?,
        val sumodbId: Int?,
        val rankJp: String?,
        val shikona: String,
        val recordRaw: String?,
        val countNote: String?,
        val hasPlayoffHint: Boolean = false
    )

    private fun parseJsaChampionsHtml(html: String): Pair<List<ParsedAwardEntry>, List<ParsedAwardEntry>> {
        val doc = Jsoup.parse(html)
        val main = doc.selectFirst("#mainContent") ?: doc.body()
        val yushoList = ArrayList<ParsedAwardEntry>()
        val sanshoList = ArrayList<ParsedAwardEntry>()
        val divNameMap = mapOf(
            "幕内優勝" to 1,
            "十両優勝" to 2,
            "幕下優勝" to 3,
            "三段目優勝" to 4,
            "序二段優勝" to 5,
            "序ノ口優勝" to 6
        )
        val recRegex = Regex("[（(]([^）)]*勝[^）)]*)[）)]")
        val sanshoRoot = main.selectFirst("#sansho")
        for (h3 in main.select("h3.mdTtl6")) {
            val awardName = h3.text().trim()
            val tbl = h3.nextElementSibling()?.takeIf { it.tagName().equals("table", ignoreCase = true) } ?: continue
            val inSansho = sanshoRoot != null && h3.parents().any { it === sanshoRoot }
            for (th in tbl.select("th")) {
                val profLink = th.selectFirst("a[href*=/ResultRikishiData/profile/]")
                val nskId = profLink?.attr("href")?.let { JSA_PROFILE_ID_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
                val shikona = (profLink?.text() ?: th.text().substringBefore("（").substringBefore("("))
                    .replace('\u3000', ' ').trim()
                if (shikona.isBlank() || shikona.contains("該当者") || shikona.contains("決定次第") ||
                    shikona == "なし" || shikona == "無し" || shikona == "-" || shikona == "－"
                ) continue
                val fullThText = th.text().replace('\u3000', ' ').trim()
                val rankRaw = fullThText.substringBefore(shikona).trim().ifBlank { null }
                val recRaw = recRegex.find(fullThText)?.groupValues?.get(1)?.trim()

                if (inSansho || awardName in setOf("殊勲賞", "敢闘賞", "技能賞")) {
                    if (awardName in setOf("殊勲賞", "敢闘賞", "技能賞")) {
                        sanshoList.add(
                            ParsedAwardEntry(
                                isSansho = true,
                                awardName = awardName,
                                divisionCode = 1,
                                nskId = nskId,
                                sumodbId = null,
                                rankJp = rankRaw,
                                shikona = shikona,
                                recordRaw = recRaw,
                                countNote = null
                            )
                        )
                    }
                } else {
                    val divCode = divNameMap[awardName] ?: continue
                    yushoList.add(
                        ParsedAwardEntry(
                            isSansho = false,
                            awardName = awardName,
                            divisionCode = divCode,
                            nskId = nskId,
                            sumodbId = null,
                            rankJp = rankRaw,
                            shikona = shikona,
                            recordRaw = recRaw,
                            countNote = null
                        )
                    )
                }
            }
        }
        return yushoList to sanshoList
    }

    private fun parseSumodbYushoForBasho(html: String, targetBashoId: String): List<ParsedAwardEntry> {
        val doc = Jsoup.parse(html)
        val table = doc.selectFirst("table.yusho") ?: return emptyList()
        val out = ArrayList<ParsedAwardEntry>()
        for (tr in table.select("tr").drop(1)) {
            val tds = tr.select("td")
            if (tds.isEmpty()) continue
            val bHref = tds[0].selectFirst("a[href]")?.attr("href") ?: continue
            val bid = BASHO_PARAM_REGEX.find(bHref)?.groupValues?.get(1) ?: continue
            if (bid != targetBashoId) continue

            val expanded = ArrayList<org.jsoup.nodes.Element?>()
            for (td in tds.drop(1)) {
                val cs = td.attr("colspan").toIntOrNull()?.coerceAtLeast(1) ?: 1
                expanded.add(td)
                for (k in 1 until cs) expanded.add(null)
            }
            for (divIdx in 0 until 6) {
                val cw = divIdx * 2
                val cr = cw + 1
                val winTd = expanded.getOrNull(cw) ?: continue
                val recTd = expanded.getOrNull(cr)
                val winTxt = winTd.text().trim()
                if (winTxt.isBlank() || winTxt == "該当者無し") continue
                val recTxt = recTd?.text()?.trim()?.ifBlank { null }
                val hasPo = recTd?.html()?.contains("d=16") == true
                for (a in winTd.select("a[href*=r=]")) {
                    val sdbId = RIKISHI_ID_PARAM_REGEX.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
                    val linkTxt = a.text().trim()
                    if (linkTxt.isBlank()) continue
                    val parts = linkTxt.split(WHITESPACE_REGEX, limit = 2)
                    val rankJp = if (parts.size == 2) parts[0] else null
                    val shikona = if (parts.size == 2) parts[1] else linkTxt
                    val note = COUNT_NOTE_REGEX.find(a.nextSibling()?.toString()?.trim().orEmpty())?.groupValues?.get(1)
                    out.add(
                        ParsedAwardEntry(
                            isSansho = false,
                            awardName = DivisionNames.nameOf(divIdx + 1) + "優勝",
                            divisionCode = divIdx + 1,
                            nskId = null,
                            sumodbId = sdbId,
                            rankJp = rankJp,
                            shikona = shikona,
                            recordRaw = recTxt,
                            countNote = note,
                            hasPlayoffHint = hasPo
                        )
                    )
                }
            }
            break
        }
        return out
    }

    private fun parseSumodbSanshoForBasho(html: String, targetBashoId: String): List<ParsedAwardEntry> {
        val doc = Jsoup.parse(html)
        val table = doc.select("table").firstOrNull {
            val t = it.text()
            t.contains("技能賞") && t.contains("殊勲賞")
        } ?: return emptyList()
        val awardNames = listOf("技能賞", "殊勲賞", "敢闘賞")
        val out = ArrayList<ParsedAwardEntry>()
        for (tr in table.select("tr").drop(1)) {
            val tds = tr.select("td")
            if (tds.size < 4) continue
            val bHref = tds[0].selectFirst("a[href]")?.attr("href") ?: continue
            val bid = BASHO_PARAM_REGEX.find(bHref)?.groupValues?.get(1) ?: continue
            if (bid != targetBashoId) continue
            for (idx in 0 until 3) {
                val cell = tds[idx + 1]
                val cellTxt = cell.text().trim()
                if (cellTxt.isBlank() || cellTxt == "該当者無し") continue
                for (a in cell.select("a[href*=r=]")) {
                    val sdbId = RIKISHI_ID_PARAM_REGEX.find(a.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
                    val linkTxt = a.text().trim()
                    if (linkTxt.isBlank()) continue
                    val parts = linkTxt.split(WHITESPACE_REGEX, limit = 2)
                    val rankJp = if (parts.size == 2) parts[0] else null
                    val shikona = if (parts.size == 2) parts[1] else linkTxt
                    val note = COUNT_NOTE_REGEX.find(a.nextSibling()?.toString()?.trim().orEmpty())?.groupValues?.get(1)
                    out.add(
                        ParsedAwardEntry(
                            isSansho = true,
                            awardName = awardNames[idx],
                            divisionCode = 1,
                            nskId = null,
                            sumodbId = sdbId,
                            rankJp = rankJp,
                            shikona = shikona,
                            recordRaw = null,
                            countNote = note
                        )
                    )
                }
            }
            break
        }
        return out
    }

    /**
     * Checks JSA official first (fastest on Senshuraku), falling back to SumoDB when needed,
     * to populate all_time_yusho, all_time_sansho, and banzuke.award_marks (殊/敢/技).
     * Instant (<1 ms, 0 HTTP calls) whenever the latest finished basho already has both tables populated.
     */
    private suspend fun checkAndSyncChampionsAndSanshoLocked(
        d: SQLiteDatabase,
        onProgress: (SyncProgress) -> Unit
    ): Pair<String, String>? {
        val finishedBashoId = d.rawQuery(
            """
            SELECT MAX(basho_id) FROM torikumi
            WHERE division_code = 1 AND day = 15 AND is_playoff = 0
              AND winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none'
            """,
            null
        ).use { c -> if (c.moveToFirst()) c.getString(0)?.trim()?.ifBlank { null } else null } ?: return null

        // Ensure Makuuchi day 15 has finished (no undecided regulation bouts left)
        val day15Undecided = d.rawQuery(
            """
            SELECT COUNT(*) FROM torikumi
            WHERE basho_id = ? AND division_code = 1 AND day = 15 AND is_playoff = 0
              AND (winner_side IS NULL OR winner_side = '' OR winner_side = 'none')
            """,
            arrayOf(finishedBashoId)
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        if (day15Undecided > 0) return null

        val existingYushoDivs = HashSet<Int>(6)
        d.rawQuery("SELECT DISTINCT division_code FROM all_time_yusho WHERE basho_id = ?", arrayOf(finishedBashoId)).use { c ->
            while (c.moveToNext()) existingYushoDivs.add(c.getInt(0))
        }
        val needYusho = existingYushoDivs.size < 6
        val sanshoVerifiedEmpty = d.rawQuery(
            "SELECT 1 FROM scrape_meta WHERE key = ? LIMIT 1",
            arrayOf("sansho_verified_empty:$finishedBashoId")
        ).use { c -> c.moveToFirst() }
        val needSansho = !sanshoVerifiedEmpty && d.rawQuery(
            "SELECT COUNT(*) FROM all_time_sansho WHERE basho_id = ?",
            arrayOf(finishedBashoId)
        ).use { c -> if (c.moveToFirst()) c.getInt(0) == 0 else true }
        if (!needYusho && !needSansho) return null

        onProgress(SyncProgress(true, "優勝・三賞を確認中..."))

        var yushoEntries = emptyList<ParsedAwardEntry>()
        var sanshoEntries = emptyList<ParsedAwardEntry>()
        var jsaPublishedChampionsPage = false

        // 1. Check JSA Official FIRST (published immediately on Senshuraku)
        suspendCancellableCatching {
            val liveHtml = fetchText(JSA_CHAMPIONS_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
            val mdDateText = Jsoup.parse(liveHtml).selectFirst("p.mdDate")?.text().orEmpty()
            val liveBid = parseJsaBashoLabelToId(mdDateText)
            val htmlToParse = if (liveBid == finishedBashoId) {
                liveHtml
            } else {
                val yr = finishedBashoId.substring(0, 4)
                val mo = finishedBashoId.substring(4, 6).toIntOrNull()?.toString() ?: finishedBashoId.substring(4, 6)
                val daichoHtml = postFormText(
                    JSA_DAICHO_CHAMPIONS_URL,
                    "year=$yr&basho_month=$mo&contents=champions",
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 8_000,
                    referer = JSA_DAICHO_REFERER
                )
                val daichoDateText = Jsoup.parse(daichoHtml).selectFirst("p.mdDate")?.text().orEmpty()
                val daichoBid = parseJsaBashoLabelToId(daichoDateText)
                if (daichoBid == finishedBashoId) daichoHtml else ""
            }
            if (htmlToParse.isBlank()) {
                Triple(emptyList(), emptyList(), true)
            } else {
                val parsedChampions = parseJsaChampionsHtml(htmlToParse)
                val sanshoPending = htmlToParse.contains("決定次第")
                Triple(parsedChampions.first, parsedChampions.second, sanshoPending)
            }
        }.onSuccess { (jYusho, jSansho, sanshoPending) ->
            // Only treat the champions page as authoritative for Sansho once Makuuchi Yusho is live and Sansho is not marked pending
            if (jYusho.any { it.divisionCode == 1 } && !sanshoPending) {
                jsaPublishedChampionsPage = true
            }
            if (needYusho && jYusho.isNotEmpty()) yushoEntries = jYusho
            if (needSansho && jSansho.isNotEmpty()) sanshoEntries = jSansho
        }

        // 2. Fallback to SumoDB in parallel whenever JSA hasn't published all 6 Yusho divisions or Sansho yet
        val jsaYushoDivs = yushoEntries.map { it.divisionCode }.filter { it in 1..6 }.toSet()
        val fetchSumodbYusho = needYusho && jsaYushoDivs.size < 6
        val fetchSumodbSansho = needSansho && sanshoEntries.isEmpty()
        fun mergeSumodbYusho(sdbList: List<ParsedAwardEntry>) {
            if (sdbList.isEmpty()) return
            if (yushoEntries.isEmpty()) {
                yushoEntries = sdbList
            } else {
                val missingFromJsa = sdbList.filter { it.divisionCode !in jsaYushoDivs }
                if (missingFromJsa.isNotEmpty()) {
                    yushoEntries = yushoEntries + missingFromJsa
                }
            }
        }
        if (fetchSumodbYusho && fetchSumodbSansho) {
            coroutineScope {
                val yJob = async(Dispatchers.IO) {
                    suspendCancellableCatching {
                        val yHtml = fetchText(SUMODB_YUSHO_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
                        parseSumodbYushoForBasho(yHtml, finishedBashoId)
                    }.getOrNull()
                }
                val sJob = async(Dispatchers.IO) {
                    suspendCancellableCatching {
                        val sHtml = fetchText(SUMODB_SANSHO_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
                        parseSumodbSanshoForBasho(sHtml, finishedBashoId)
                    }.getOrNull()
                }
                yJob.await()?.let { mergeSumodbYusho(it) }
                sJob.await()?.let { if (it.isNotEmpty()) sanshoEntries = it }
            }
        } else if (fetchSumodbYusho) {
            suspendCancellableCatching {
                val yHtml = fetchText(SUMODB_YUSHO_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
                parseSumodbYushoForBasho(yHtml, finishedBashoId)
            }.onSuccess { mergeSumodbYusho(it) }
        } else if (fetchSumodbSansho) {
            suspendCancellableCatching {
                val sHtml = fetchText(SUMODB_SANSHO_URL, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
                parseSumodbSanshoForBasho(sHtml, finishedBashoId)
            }.onSuccess { if (it.isNotEmpty()) sanshoEntries = it }
        }

        // Only proceed with DB write + update toast if we actually have NEW divisions or Sansho entries to add
        val newYushoDivs = yushoEntries.map { it.divisionCode }.filter { it in 1..6 && it !in existingYushoDivs }
        if (newYushoDivs.isEmpty() && sanshoEntries.isEmpty()) {
            if (needSansho && jsaPublishedChampionsPage) {
                val mcv = ContentValues().apply {
                    put("key", "sansho_verified_empty:$finishedBashoId")
                    put("value", "1")
                    put("updated_at", Instant.now().toString())
                }
                d.insertWithOnConflict("scrape_meta", null, mcv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            return null
        }

        // Resolve rikishi_id / sumodb_id / short rank_jp from local DB
        val nskToRid = HashMap<Int, Pair<Int, Int?>>(64)
        val sdbToRid = HashMap<Int, Int>(64)
        val bzInfoByRid = HashMap<Int, Triple<String?, String, String?>>(700) // (rankJp, shortShikona, existingAward)
        val shortNameToRid = HashMap<String, Int>(700)
        d.rawQuery(
            """
            SELECT b.rikishi_id, b.side, COALESCE(b.rank_short_jp, b.rank_name), b.shikona,
                   b.award_marks, r.nsk_id, r.sumodb_id
            FROM banzuke b
            LEFT JOIN rikishi r ON r.id = b.rikishi_id
            WHERE b.basho_id = ? AND b.division_code BETWEEN 1 AND 6
            """,
            arrayOf(finishedBashoId)
        ).use { c ->
            while (c.moveToNext()) {
                val rid = c.getInt(0)
                val side = c.getString(1)
                val rs = c.getString(2)?.trim().orEmpty()
                val rankDisp = when (side) {
                    "east" -> "東$rs"
                    "west" -> "西$rs"
                    else -> rs.ifBlank { null }
                }
                val sh = (c.getString(3) ?: "").substringBefore(" ").trim()
                val aw = if (c.isNull(4)) null else c.getString(4)
                val nsk = if (c.isNull(5)) null else c.getInt(5)
                val sdb = if (c.isNull(6)) null else c.getInt(6)
                bzInfoByRid[rid] = Triple(rankDisp, sh, aw)
                if (sh.isNotBlank() && sh !in shortNameToRid) shortNameToRid[sh] = rid
                if (nsk != null) nskToRid[nsk] = rid to sdb
                if (sdb != null) sdbToRid[sdb] = rid
            }
        }

        val yrInt = finishedBashoId.substring(0, 4).toIntOrNull() ?: 2026
        val moInt = finishedBashoId.substring(4, 6).toIntOrNull() ?: 1
        val eraLabel = when {
            yrInt >= 2019 -> "令和${yrInt - 2018}年${moInt}月"
            yrInt >= 1989 -> "平成${yrInt - 1988}年${moInt}月"
            else -> "${yrInt}年${moInt}月"
        }

        val sanshoMarksByRid = HashMap<Int, MutableSet<Char>>()
        d.beginTransactionNonExclusive()
        try {
            if (yushoEntries.isNotEmpty()) {
                val fetchedDivs = yushoEntries.map { it.divisionCode }.filter { it in 1..6 }.distinct()
                for (div in fetchedDivs) {
                    d.execSQL(
                        "DELETE FROM all_time_yusho WHERE basho_id = ? AND division_code = ?",
                        arrayOf<Any>(finishedBashoId, div)
                    )
                }
                val divOrder = IntArray(7)
                for (e in yushoEntries) {
                    val div = e.divisionCode
                    if (div !in 1..6) continue
                    divOrder[div]++
                    val rid = e.nskId?.let { nskToRid[it]?.first }
                        ?: e.sumodbId?.let { sdbToRid[it] }
                        ?: shortNameToRid[e.shikona.substringBefore(" ").trim()]
                    val sdbId = e.sumodbId ?: e.nskId?.let { nskToRid[it]?.second }
                    val bzInfo = rid?.let { bzInfoByRid[it] }
                    val rankJp = bzInfo?.first ?: e.rankJp
                    val dispShikona = bzInfo?.second?.ifBlank { null } ?: e.shikona
                    val hasPo = if (e.hasPlayoffHint) 1 else d.rawQuery(
                        "SELECT 1 FROM torikumi WHERE basho_id = ? AND division_code = ? AND is_playoff = 1 LIMIT 1",
                        arrayOf(finishedBashoId, div.toString())
                    ).use { c -> if (c.moveToFirst()) 1 else 0 }
                    val countNote = e.countNote ?: if (rid != null && div <= 2) {
                        val prevCnt = d.rawQuery(
                            "SELECT COUNT(*) FROM all_time_yusho WHERE rikishi_id = ? AND division_code = ? AND basho_id < ?",
                            arrayOf(rid.toString(), div.toString(), finishedBashoId)
                        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
                        "${prevCnt + 1}回目"
                    } else null

                    val cv = ContentValues().apply {
                        put("basho_id", finishedBashoId)
                        put("basho_label", eraLabel)
                        put("division_code", div)
                        put("division_name", DivisionNames.nameOf(div))
                        put("sort_order", divOrder[div])
                        if (sdbId != null) put("sumodb_id", sdbId)
                        if (rid != null) put("rikishi_id", rid)
                        if (!rankJp.isNullOrBlank()) put("rank_jp", rankJp)
                        put("shikona", dispShikona)
                        if (!countNote.isNullOrBlank()) put("yusho_count_note", countNote)
                        if (!e.recordRaw.isNullOrBlank()) put("record_raw", e.recordRaw)
                        put("has_playoff", hasPo)
                    }
                    d.insertWithOnConflict("all_time_yusho", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

                    if (rid != null) {
                        val existingAw = bzInfo?.third.orEmpty()
                        val sanshoPart = existingAw.filter { it !in "優同準" }
                        d.execSQL(
                            "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>("優$sanshoPart", finishedBashoId, rid)
                        )
                        bzInfoByRid[rid] = Triple(bzInfo?.first, dispShikona, "優$sanshoPart")
                        val yushoCol = when (div) {
                            1 -> "yusho_makuuchi"
                            2 -> "yusho_juryo"
                            3 -> "yusho_makushita"
                            4 -> "yusho_sandanme"
                            5 -> "yusho_jonidan"
                            6 -> "yusho_jonokuchi"
                            else -> null
                        }
                        if (yushoCol != null) {
                            d.execSQL(
                                "UPDATE rikishi SET $yushoCol = (SELECT COUNT(*) FROM all_time_yusho WHERE rikishi_id = ? AND division_code = ?) WHERE id = ?",
                                arrayOf<Any>(rid, div, rid)
                            )
                        }
                    }
                }
            }

            if (sanshoEntries.isNotEmpty()) {
                val exSanshoCnt = d.rawQuery(
                    "SELECT COUNT(*) FROM all_time_sansho WHERE basho_id = ?",
                    arrayOf(finishedBashoId)
                ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
                if (sanshoEntries.size >= exSanshoCnt) {
                    d.execSQL("DELETE FROM all_time_sansho WHERE basho_id = ?", arrayOf(finishedBashoId))
                    val awardOrder = HashMap<String, Int>()
                    for (e in sanshoEntries) {
                        val ord = (awardOrder[e.awardName] ?: 0) + 1
                        awardOrder[e.awardName] = ord
                        val rid = e.nskId?.let { nskToRid[it]?.first }
                            ?: e.sumodbId?.let { sdbToRid[it] }
                            ?: shortNameToRid[e.shikona.substringBefore(" ").trim()]
                        val sdbId = e.sumodbId ?: e.nskId?.let { nskToRid[it]?.second }
                        val bzInfo = rid?.let { bzInfoByRid[it] }
                        val rankJp = bzInfo?.first ?: e.rankJp
                        val dispShikona = bzInfo?.second?.ifBlank { null } ?: e.shikona
                        val countNote = e.countNote ?: if (rid != null) {
                            val prevCnt = d.rawQuery(
                                "SELECT COUNT(*) FROM all_time_sansho WHERE rikishi_id = ? AND award_name = ? AND basho_id < ?",
                                arrayOf(rid.toString(), e.awardName, finishedBashoId)
                            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
                            "${prevCnt + 1}回目"
                        } else null
                        val dispTxt = buildString {
                            if (!rankJp.isNullOrBlank()) append(rankJp).append(' ')
                            append(dispShikona)
                            if (!countNote.isNullOrBlank()) append(" (").append(countNote).append(')')
                        }

                        val cv = ContentValues().apply {
                            put("basho_id", finishedBashoId)
                            put("basho_label", eraLabel)
                            put("award_name", e.awardName)
                            put("sort_order", ord)
                            if (sdbId != null) put("sumodb_id", sdbId)
                            if (rid != null) put("rikishi_id", rid)
                            if (!rankJp.isNullOrBlank()) put("rank_jp", rankJp)
                            put("shikona", dispShikona)
                            if (!countNote.isNullOrBlank()) put("award_count_note", countNote)
                            put("display_text", dispTxt)
                        }
                        d.insertWithOnConflict("all_time_sansho", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

                        if (rid != null) {
                            val ch = when (e.awardName) {
                                "技能賞" -> '技'
                                "殊勲賞" -> '殊'
                                "敢闘賞" -> '敢'
                                else -> null
                            }
                            if (ch != null) sanshoMarksByRid.getOrPut(rid) { LinkedHashSet() }.add(ch)
                        }
                    }
                }

                for ((rid, marks) in sanshoMarksByRid) {
                    val existingAw = bzInfoByRid[rid]?.third.orEmpty()
                    val yushoPrefix = existingAw.filter { it in "優同準" }
                    val orderedSansho = buildString {
                        if ('技' in marks || '技' in existingAw) append('技')
                        if ('殊' in marks || '殊' in existingAw) append('殊')
                        if ('敢' in marks || '敢' in existingAw) append('敢')
                    }
                    val merged = "$yushoPrefix$orderedSansho"
                    d.execSQL(
                        "UPDATE banzuke SET award_marks = ? WHERE basho_id = ? AND rikishi_id = ?",
                        arrayOf<Any>(merged, finishedBashoId, rid)
                    )
                    d.execSQL(
                        """
                        UPDATE rikishi SET
                            shukun_count = (SELECT COUNT(*) FROM all_time_sansho WHERE rikishi_id = ? AND award_name = '殊勲賞'),
                            kanto_count = (SELECT COUNT(*) FROM all_time_sansho WHERE rikishi_id = ? AND award_name = '敢闘賞'),
                            gino_count = (SELECT COUNT(*) FROM all_time_sansho WHERE rikishi_id = ? AND award_name = '技能賞')
                        WHERE id = ?
                        """.trimIndent(),
                        arrayOf<Any>(rid, rid, rid, rid)
                    )
                }
            } else if (needSansho && jsaPublishedChampionsPage) {
                val mcv = ContentValues().apply {
                    put("key", "sansho_verified_empty:$finishedBashoId")
                    put("value", "1")
                    put("updated_at", Instant.now().toString())
                }
                d.insertWithOnConflict("scrape_meta", null, mcv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            // Recompute runner-up marks (同/準) from torikumi + newly synced all_time_yusho and refresh rikishi aggregates
            SumoDatabase.recomputeBanzukeFromTorikumi(d, finishedBashoId)
            SumoDatabase.recomputeRikishiAggregatesForBasho(d, finishedBashoId)

            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }

        return finishedBashoId to "${eraLabel}の優勝・三賞を更新しました"
    }

    private fun postFormText(
        urlStr: String,
        formBody: String,
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 12_000,
        referer: String? = null
    ): String {
        val bytes = formBody.toByteArray(Charsets.UTF_8)
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", MOBILE_BROWSER_UA)
            setRequestProperty("Accept-Language", "ja,en;q=0.8")
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
            setFixedLengthStreamingMode(bytes.size)
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}: $urlStr")
            }
            val isGzip = conn.contentEncoding?.equals("gzip", ignoreCase = true) == true
            val stream = if (isGzip) GZIPInputStream(BufferedInputStream(conn.inputStream)) else BufferedInputStream(conn.inputStream)
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchText(
        urlStr: String,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 20_000
    ): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Pragma", "no-cache")
            setRequestProperty("User-Agent", if (urlStr.contains("sumo.or.jp")) MOBILE_BROWSER_UA else "GrandSumoAndroid/1.0")
            setRequestProperty("Accept-Language", "ja,en;q=0.8")
            setRequestProperty("Accept-Encoding", "gzip")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}: $urlStr")
            }
            val isGzip = conn.contentEncoding?.equals("gzip", ignoreCase = true) == true
            val stream = if (isGzip) GZIPInputStream(BufferedInputStream(conn.inputStream)) else BufferedInputStream(conn.inputStream)
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun clearResumablePart(partFile: File) {
        val meta = File(partFile.parentFile, "${partFile.name}.meta")
        if (partFile.exists()) partFile.delete()
        if (meta.exists()) meta.delete()
    }

    private suspend fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file), 128 * 1024).use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * HTTP Range (206 Partial Content) resumable downloader with version-matched sidecar metadata.
     * Preserves `.part` on network drop / cancellation so the next attempt continues from exact byte.
     */
    private suspend fun downloadFileResumable(
        urlStr: String,
        partFile: File,
        expectedSha: String?,
        expectedTotalBytes: Long,
        strictExpectedSize: Boolean = true,
        expectedMagic: ByteArray? = null,
        onDownloading: (done: Long, total: Long, speedBps: Long, resumedFrom: Long) -> Unit,
        onVerifying: (total: Long) -> Unit
    ): String {
        partFile.parentFile?.mkdirs()
        val metaFile = File(partFile.parentFile, "${partFile.name}.meta")
        val targetMeta = "${expectedSha.orEmpty()}|$expectedTotalBytes"

        var existingBytes = 0L
        if (partFile.exists()) {
            val savedMeta = runCatching { metaFile.takeIf { it.exists() }?.readText()?.trim() }.getOrNull()
            val len = partFile.length()
            val metaMatches = expectedSha == null || savedMeta == targetMeta
            val sizeValid = len > 0L && (expectedTotalBytes <= 0L || len <= expectedTotalBytes)
            val magicValid = if (expectedMagic != null && len >= expectedMagic.size) {
                runCatching {
                    val hdr = ByteArray(expectedMagic.size)
                    FileInputStream(partFile).use { it.read(hdr) == expectedMagic.size && hdr.contentEquals(expectedMagic) }
                }.getOrDefault(false)
            } else true
            if (metaMatches && sizeValid && magicValid) {
                existingBytes = len
            } else {
                clearResumablePart(partFile)
            }
        }

        // Already 100% downloaded in a previous attempt -> skip network & verify SHA-256 directly!
        if (expectedTotalBytes > 0L && existingBytes == expectedTotalBytes) {
            onVerifying(expectedTotalBytes)
            return sha256File(partFile)
        }

        metaFile.writeText(targetMeta)

        var attempt = 0
        while (attempt < 2) {
            attempt++
            currentCoroutineContext().ensureActive()
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 45_000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("User-Agent", "GrandSumoAndroid/1.0")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    CoroutineScope(Dispatchers.IO).launch { runCatching { conn.disconnect() } }
                }
            }
            try {
                val code = conn.responseCode
                if (code == 416 && existingBytes > 0L && attempt == 1) {
                    // Range out of bounds (file changed remotely) -> restart cleanly from 0
                    clearResumablePart(partFile)
                    existingBytes = 0L
                    metaFile.writeText(targetMeta)
                    continue
                }
                if (code != 200 && code != 206) {
                    throw HttpStatusException(code, urlStr)
                }

                if (code == 206 && existingBytes > 0L) {
                    val cr = conn.getHeaderField("Content-Range")?.trim().orEmpty()
                    if (cr.isNotBlank() && !cr.startsWith("bytes $existingBytes-", ignoreCase = true)) {
                        clearResumablePart(partFile)
                        existingBytes = 0L
                        metaFile.writeText(targetMeta)
                        if (attempt == 1) continue
                        error("Content-Range不一致: $cr")
                    }
                }

                val isResuming = (code == 206 && existingBytes > 0L)
                val startOffset = if (isResuming) existingBytes else 0L
                val contentLen = conn.contentLengthLong
                val totalBytes = when {
                    isResuming && contentLen > 0L -> startOffset + contentLen
                    !isResuming && contentLen > 0L -> contentLen
                    else -> expectedTotalBytes
                }

                // Compute streaming SHA-256 directly when starting at byte 0; otherwise hash full file after finish
                val streamMd = if (!isResuming) MessageDigest.getInstance("SHA-256") else null
                var done = startOffset
                onDownloading(done, totalBytes, 0L, startOffset)

                var lastEmitTimeNs = System.nanoTime()
                var lastEmitBytes = done
                var smoothSpeed = 0.0
                var checkedMagic = isResuming || expectedMagic == null

                BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                    BufferedOutputStream(FileOutputStream(partFile, isResuming), 64 * 1024).use { out ->
                        val buf = ByteArray(64 * 1024)
                        val hdrBuf = if (!checkedMagic) ByteArray(expectedMagic!!.size) else null
                        var hdrFilled = 0
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
                            if (!checkedMagic && hdrBuf != null && expectedMagic != null) {
                                val take = minOf(n, hdrBuf.size - hdrFilled)
                                System.arraycopy(buf, 0, hdrBuf, hdrFilled, take)
                                hdrFilled += take
                                if (hdrFilled >= expectedMagic.size) {
                                    checkedMagic = true
                                    if (!hdrBuf.contentEquals(expectedMagic)) {
                                        out.close()
                                        clearResumablePart(partFile)
                                        error("受信データ形式が不正です（プロキシまたは認証画面の応答）: $urlStr")
                                    }
                                }
                            }
                            out.write(buf, 0, n)
                            streamMd?.update(buf, 0, n)
                            done += n

                            val nowNs = System.nanoTime()
                            val dtNs = nowNs - lastEmitTimeNs
                            if (dtNs >= 300_000_000L || (totalBytes > 0L && done >= totalBytes)) {
                                val deltaBytes = (done - lastEmitBytes).coerceAtLeast(0L)
                                val instBps = if (dtNs > 0L) deltaBytes * 1_000_000_000.0 / dtNs else 0.0
                                smoothSpeed = if (smoothSpeed <= 0.0) instBps else smoothSpeed * 0.65 + instBps * 0.35
                                onDownloading(done, totalBytes, smoothSpeed.toLong(), startOffset)
                                lastEmitTimeNs = nowNs
                                lastEmitBytes = done
                            }
                        }
                        out.flush()
                    }
                }

                // Detect real mid-stream truncation against HTTP Content-Length first.
                // Only reject mismatch against manifest expectedTotalBytes when strictExpectedSize is true
                // (or Content-Length was absent), so a stale CDN manifest during weekly rebuild can still
                // reach the caller's authoritative manifest re-fetch & SHA-256 verification without wasting 80 MB x 6!
                if (contentLen > 0L && done != totalBytes) {
                    error("ダウンロードが途中で中断されました（${String.format(Locale.US, "%.1f", done / 1048576.0)} / ${String.format(Locale.US, "%.1f", totalBytes / 1048576.0)} MB）。続きから再試行できます。")
                }
                if ((strictExpectedSize || contentLen <= 0L) && expectedTotalBytes > 0L && done != expectedTotalBytes) {
                    error("ダウンロードが途中で中断されました（${String.format(Locale.US, "%.1f", done / 1048576.0)} / ${String.format(Locale.US, "%.1f", expectedTotalBytes / 1048576.0)} MB）。続きから再試行できます。")
                }

                onVerifying(if (totalBytes > 0L) totalBytes else done)
                return if (streamMd != null) {
                    streamMd.digest().joinToString("") { "%02x".format(it) }
                } else {
                    sha256File(partFile)
                }
            } finally {
                cancelHandle?.dispose()
                conn.disconnect()
            }
        }
        error("ダウンロードに失敗しました")
    }

    /** Streams remote file to disk while computing SHA-256 on the fly (used for small incremental patches & portraits). */
    private suspend fun downloadFile(
        urlStr: String,
        dest: File,
        verifyImage: Boolean = false,
        verifyGzip: Boolean = false,
        readTimeoutMs: Int = 60_000,
        onBytes: (Long, Long) -> Unit
    ): String {
        val tmp = File(dest.parentFile, "${dest.name}.part")
        val md = MessageDigest.getInstance("SHA-256")
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = if (verifyImage) 5_000 else 6_000
            readTimeout = readTimeoutMs
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", MOBILE_BROWSER_UA)
        }
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                CoroutineScope(Dispatchers.IO).launch { runCatching { conn.disconnect() } }
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            val code = conn.responseCode
            if (code !in 200..299) {
                throw HttpStatusException(code, urlStr)
            }
            val total = conn.contentLengthLong
            var done = 0L
            val headerBytes = ByteArray(12)
            var headerLen = 0
            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var lastEmit = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        if (headerLen < headerBytes.size) {
                            val copyLen = minOf(n, headerBytes.size - headerLen)
                            System.arraycopy(buf, 0, headerBytes, headerLen, copyLen)
                            headerLen += copyLen
                        }
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (done - lastEmit >= 256 * 1024L || (total > 0 && done == total)) {
                            onBytes(done, total)
                            lastEmit = done
                        }
                    }
                }
            }
            if (done <= 0L || (total > 0L && done != total)) {
                error("不完全なダウンロードです ($done / $total bytes): $urlStr")
            }
            if (verifyImage && !hasValidImageSignature(headerBytes, headerLen)) {
                error("画像形式が不正です: $urlStr")
            }
            if (verifyGzip && (headerLen < 2 || (headerBytes[0].toInt() and 0xFF) != 0x1F || (headerBytes[1].toInt() and 0xFF) != 0x8B)) {
                error("GZIP形式が不正です: $urlStr")
            }
            // Atomic POSIX replace on Android; only fallback to copyTo if cross-filesystem rename fails
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        } finally {
            cancelHandle?.dispose()
            if (tmp.exists()) tmp.delete()
            conn.disconnect()
        }
    }

    private fun hasValidImageSignature(b: ByteArray, len: Int): Boolean {
        if (len < 4) return false
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        val b2 = b[2].toInt() and 0xFF
        val b3 = b[3].toInt() and 0xFF
        // JPEG: FF D8 FF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true
        // PNG: 89 50 4E 47
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return true
        // GIF: 47 49 46 38 ("GIF8")
        if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return true
        // WebP: 52 49 46 46 .... 57 45 42 50 ("RIFF....WEBP")
        if (len >= 12 && b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            (b[8].toInt() and 0xFF) == 0x57 && (b[9].toInt() and 0xFF) == 0x45 &&
            (b[10].toInt() and 0xFF) == 0x42 && (b[11].toInt() and 0xFF) == 0x50
        ) return true
        return false
    }

    private fun normalizeSearchText(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (cp == ' '.code || cp == '\u3000'.code) continue
            sb.appendCodePoint(KANJI_VARIANT_CODEPOINTS[cp] ?: cp)
        }
        return sb.toString()
    }
}
