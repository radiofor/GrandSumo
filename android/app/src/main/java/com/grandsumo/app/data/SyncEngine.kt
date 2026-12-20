package com.grandsumo.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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

        private const val SYNC_PREFS_NAME = "grandsumo_sync_prefs"
        private const val KEY_LAST_LIVE_CHECK_MS = "last_live_check_epoch_ms"
        private const val KEY_LAST_SYNC_COMPLETED_MS = "last_sync_completed_epoch_ms"
        private const val KEY_LAST_GITHUB_CHECK_MS = "last_github_check_epoch_ms"
        private const val KEY_RESULTS_ETAG = "results_latest_etag"
        private const val KEY_RESULTS_LAST_MODIFIED = "results_latest_last_modified"
        private const val SUMODB_LATEST_RESULTS_URL = "https://sumodb.sumogames.de/Results.aspx?l=j"
        private const val SUMO_API_BASE = "https://sumo-api.com/api"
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
        private const val OFF_SEASON_COOLDOWN_MS = 6L * 3_600_000L    // 6 hours during off-season
        private const val MAX_GAP_BACKFILL_DAYS = 2
        private val TOKYO_ZONE: ZoneId = ZoneId.of("Asia/Tokyo")

        private val SAFE_PATCH_ID_REGEX = Regex("^[A-Za-z0-9._-]+$")
        private val BASHO_ID_REGEX = Regex("^\\d{6}$")
        private val RIKISHI_ID_PARAM_REGEX = Regex("[?&]r=(\\d+)")
        private val H2_JP_DATE_REGEX = Regex("(\\d{4})年\\s*(\\d{1,2})月\\s*(\\d{1,2})日")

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
            "basho_intai", "all_time_yusho", "all_time_sansho"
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

    /**
     * Prepares BOTH the complete SQLite database AND the 3,759-image portrait/kimarite pack
     * before entering the main app so Frame 0 has 100% complete data & portraits:
     *  - Both downloads support HTTP Range (206 Partial Content) resumable download + Pause/Resume.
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
                        database.refreshImageInventory()
                        onProgress(BootstrapProgress(BootstrapStage.Ready, "準備完了", 1f))
                        return@withLock Result.success(Unit)
                    }

                    database.dataRootDir.mkdirs()
                    val assetList = context.assets.list("") ?: emptyArray()
                    var cachedManifest: JSONObject? = null
                    suspend fun fetchManifestOnce(): JSONObject {
                        cachedManifest?.let { return it }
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
                        val loaded = JSONObject(fetchText("$baseUrl/manifest.json"))
                        currentCoroutineContext().ensureActive()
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
                                val mf = fetchManifestOnce()
                                val remoteSchemaVer = mf.optInt("schema_version", SumoDatabase.REQUIRED_DB_SCHEMA_VERSION)
                                if (remoteSchemaVer > SumoDatabase.REQUIRED_DB_SCHEMA_VERSION) {
                                    error("新しいアプリバージョンが必要です（DBスキーマ v$remoteSchemaVer）")
                                }
                                val artifacts = mf.optJSONObject("artifacts")
                                val gzMeta = artifacts?.optJSONObject("sumo_release.db.gz")
                                val dbMeta = artifacts?.optJSONObject("sumo_release.db")
                                val expectedGzSha = gzMeta?.optString("sha256", "")?.ifBlank { null }
                                val manifestGzBytes = gzMeta?.optLong("size_bytes", 0L) ?: 0L
                                val estUncompressedBytes = (dbMeta?.optLong("size_bytes", 0L) ?: 0L)
                                    .takeIf { it > 0L } ?: (320L * 1024 * 1024)

                                val partFile = dbPartFile
                                val actualGzSha = downloadFileResumable(
                                    urlStr = "$baseUrl/sumo_release.db.gz",
                                    partFile = partFile,
                                    expectedSha = expectedGzSha,
                                    expectedTotalBytes = manifestGzBytes,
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
                                markBakedPatchesApplied(mf)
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
                            val mf = fetchManifestOnce()
                            val zipMeta = mf.optJSONObject("artifacts")?.optJSONObject("images_pack.zip")
                            val imgCountExpected = mf.optJSONObject("images")?.optInt("file_count", 3759)
                                ?.takeIf { it > 0 } ?: 3759
                            val expectedZipSha = zipMeta?.optString("sha256", "")?.ifBlank { null }
                            val expectedZipBytes = zipMeta?.optLong("size_bytes", 0L) ?: 0L

                            val partFile = imagesPartFile
                            val actualZipSha = downloadFileResumable(
                                urlStr = "$baseUrl/images_pack.zip",
                                partFile = partFile,
                                expectedSha = expectedZipSha,
                                expectedTotalBytes = expectedZipBytes,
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
                            clearResumablePart(partFile)
                        }
                    }

                    database.refreshImageInventory()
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
        val d = database.open()
        val nowIso = Instant.now().toString()
        d.beginTransactionNonExclusive()
        try {
            for (i in 0 until patches.length()) {
                val p = patches.getJSONObject(i)
                val pid = p.optString("patch_id", "")
                if (pid.isBlank()) continue
                val cv = ContentValues().apply {
                    put("key", "patch_applied:$pid")
                    put("value", p.optString("basho_id", ""))
                    put("updated_at", nowIso)
                }
                d.insertWithOnConflict("scrape_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                if (pid == baseDbPatchId) break
            }
            val baseCv = ContentValues().apply {
                put("key", "patch_applied:$baseDbPatchId")
                put("value", mf.optString("latest_basho_id", ""))
                put("updated_at", nowIso)
            }
            d.insertWithOnConflict("scrape_meta", null, baseCv, SQLiteDatabase.CONFLICT_REPLACE)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun swapDatabaseFileAndMarkComplete(
        tmpFile: File,
        sha256: String,
        schemaVersion: Int = SumoDatabase.REQUIRED_DB_SCHEMA_VERSION
    ) {
        if (database.dbCompleteMarker.exists()) database.dbCompleteMarker.delete()
        database.close()
        database.deleteDbCompanionFiles()
        if (database.dbFile.exists()) database.dbFile.delete()
        if (!tmpFile.renameTo(database.dbFile)) {
            tmpFile.copyTo(database.dbFile, overwrite = true)
            tmpFile.delete()
        }
        database.open()
        database.writeDbCompleteMarker(sha256 = sha256, schemaVersion = schemaVersion)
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
                val cleanName = entry.name.replace('\\', '/').removePrefix("images/").removePrefix("/")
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

    // =========================================================================
    // 1. Layer A: Check manifest.json & Apply Lightweight Incremental Patches
    // =========================================================================

    suspend fun checkAndApplyCloudPatches(
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<CloudPatchResult> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            runCatching {
                checkAndApplyCloudPatchesLocked(onProgress)
            }
        }
    }

    private suspend fun checkAndApplyCloudPatchesLocked(
        onProgress: (SyncProgress) -> Unit,
        prefetchedManifestJson: String? = null
    ): CloudPatchResult {
        val root = baseUrl
        if (root.isBlank()) return CloudPatchResult(0, "配信URL未設定（スキップ）")
        if (!database.isReady()) return CloudPatchResult(0, "ローカルDB未構築")

        onProgress(SyncProgress(true, "更新パッチを確認中..."))
        val mfText = prefetchedManifestJson ?: fetchText(
            "$root/manifest.json",
            connectTimeoutMs = 5_000,
            readTimeoutMs = 8_000
        )
        val mf = JSONObject(mfText)
        recordGitHubCheckNow()
        val remoteSchemaVer = mf.optInt("schema_version", SumoDatabase.REQUIRED_DB_SCHEMA_VERSION)
        if (remoteSchemaVer > SumoDatabase.REQUIRED_DB_SCHEMA_VERSION) {
            return CloudPatchResult(0, "新しいアプリバージョンが必要です（DBスキーマ v$remoteSchemaVer）")
        }

        val patches = mf.optJSONArray("patches") ?: JSONArray()
        val remoteLatestBasho = mf.optString("latest_basho_id", "").trim().ifBlank { null }

        // Detect whether local DB is too old to be bridged by retained incremental patches alone
        var d = database.open()
        val localLatestBasho = d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim()?.ifBlank { null } else null
        }
        var replacedBase = false
        if (needsFullBaseRefresh(localLatestBasho, remoteLatestBasho, patches)) {
            refreshBaseDatabaseFromManifestLocked(mf, remoteSchemaVer, onProgress)
            replacedBase = true
            d = database.open()
        }

        if (patches.length() == 0) {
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

        var appliedCount = if (replacedBase) 1 else 0
        for (i in 0 until patches.length()) {
            val p = patches.getJSONObject(i)
            val patchId = p.getString("patch_id").trim()
            if (patchId in applied) continue
            if (!SAFE_PATCH_ID_REGEX.matches(patchId)) {
                error("不正なパッチIDです: $patchId")
            }
            val relFile = p.getString("file").trimStart('/')
            val expectedSha = p.optString("sha256", "").ifBlank { null }

            onProgress(SyncProgress(true, "増分パッチ取得中: $patchId ..."))
            val tmpPatch = File(database.dataRootDir, "patch_$patchId.json.gz.dl")
            try {
                val actualPatchSha = try {
                    downloadFile("$root/$relFile", tmpPatch) { _, _ -> }
                } catch (e: Exception) {
                    // Fallback for custom static servers hosting data/release/patches/...
                    if (!relFile.contains("/")) {
                        downloadFile("$root/patches/$relFile", tmpPatch) { _, _ -> }
                    } else {
                        throw e
                    }
                }
                if (expectedSha != null && !actualPatchSha.equals(expectedSha, ignoreCase = true)) {
                    error("パッチ $patchId のSHA-256検証に失敗しました")
                }
                onProgress(SyncProgress(true, "パッチ適用中: $patchId ..."))
                val jsonText = GZIPInputStream(BufferedInputStream(FileInputStream(tmpPatch))).use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
                applyPatchJson(d, JSONObject(jsonText))
                appliedCount++
            } finally {
                if (tmpPatch.exists()) tmpPatch.delete()
            }
        }

        if (appliedCount > 0) {
            database.invalidateCaches()
        }
        val patchOnlyCount = if (replacedBase) appliedCount - 1 else appliedCount
        val msg = when {
            replacedBase && patchOnlyCount > 0 ->
                "最新ベースDB（${remoteLatestBasho ?: ""}）へ更新し、増分パッチ${patchOnlyCount}件を適用しました"
            replacedBase ->
                "古いデータベースを最新ベース（${remoteLatestBasho ?: ""}）へ自動更新しました"
            appliedCount == 0 ->
                "すでに最新の状態です"
            else ->
                "増分パッチを${appliedCount}件適用しました"
        }
        return CloudPatchResult(appliedCount, msg)
    }

    /**
     * Checks whether the local DB is too old to be brought up to date by the retained incremental
     * patches in manifest.json alone (i.e. one or more intermediate honbasho are no longer in patches[]).
     */
    private fun needsFullBaseRefresh(
        localLatestBasho: String?,
        remoteLatestBasho: String?,
        patches: JSONArray
    ): Boolean {
        if (remoteLatestBasho.isNullOrBlank() || !BASHO_ID_REGEX.matches(remoteLatestBasho)) return false
        if (localLatestBasho.isNullOrBlank() || !BASHO_ID_REGEX.matches(localLatestBasho)) return true
        if (localLatestBasho >= remoteLatestBasho) return false

        val patchBashos = HashSet<String>()
        for (i in 0 until patches.length()) {
            val bid = patches.optJSONObject(i)?.optString("basho_id", "")?.trim().orEmpty()
            if (BASHO_ID_REGEX.matches(bid)) patchBashos.add(bid)
        }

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
        mf: JSONObject,
        remoteSchemaVer: Int,
        onProgress: (SyncProgress) -> Unit
    ) {
        val artifacts = mf.optJSONObject("artifacts")
        val gzMeta = artifacts?.optJSONObject("sumo_release.db.gz")
        val dbMeta = artifacts?.optJSONObject("sumo_release.db")
        val expectedGzSha = gzMeta?.optString("sha256", "")?.ifBlank { null }
        val manifestGzBytes = gzMeta?.optLong("size_bytes", 0L) ?: 0L
        val estUncompressedBytes = (dbMeta?.optLong("size_bytes", 0L) ?: 0L)
            .takeIf { it > 0L } ?: (320L * 1024 * 1024)

        val partFile = dbPartFile
        val tmpFile = File(database.dataRootDir, "sumo_release.db.tmp")
        try {
            if (tmpFile.exists()) tmpFile.delete()
            val actualGzSha = downloadFileResumable(
                urlStr = "$baseUrl/sumo_release.db.gz",
                partFile = partFile,
                expectedSha = expectedGzSha,
                expectedTotalBytes = manifestGzBytes,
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
            markBakedPatchesApplied(mf)
            clearResumablePart(partFile)
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private fun applyPatchJson(d: SQLiteDatabase, patch: JSONObject) {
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

            for (tbl in orderedTables) {
                if (tbl !in ALLOWED_PATCH_TABLES) continue
                val rows = tablesObj.optJSONArray(tbl) ?: continue
                if (rows.length() == 0) continue

                val validCols = HashSet<String>()
                d.rawQuery("PRAGMA table_info($tbl)", null).use { c ->
                    while (c.moveToNext()) validCols.add(c.getString(1))
                }
                if (validCols.isEmpty()) continue

                val skippedTorikumiSlices = HashSet<Triple<String, Int, Int>>()
                if (tbl == "rikishi") {
                    reconcilePatchedRikishiIds(d, rows)
                } else if (tbl == "torikumi") {
                    // Replace only the exact (basho_id, day, is_playoff) slices present in this patch,
                    // preserving any newer match day OR already-decided live results pulled on the phone!
                    val sliceDecidedCount = HashMap<Triple<String, Int, Int>, Int>()
                    for (i in 0 until rows.length()) {
                        val r = rows.getJSONObject(i)
                        val bid = r.optString("basho_id", "")
                        if (bid.isNotBlank() && r.has("day")) {
                            val key = Triple(bid, r.optInt("day", 0), r.optInt("is_playoff", 0))
                            val ws = r.optString("winner_side", "").trim().lowercase(Locale.US)
                            val decidedInc = if (ws.isNotEmpty() && ws != "none") 1 else 0
                            sliceDecidedCount[key] = (sliceDecidedCount[key] ?: 0) + decidedInc
                        }
                    }
                    sliceDecidedCount.forEach { (slice, patchDecided) ->
                        val (bid, dayVal, poVal) = slice
                        val localDecided = d.rawQuery(
                            "SELECT SUM(CASE WHEN winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none' THEN 1 ELSE 0 END) " +
                                "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                            arrayOf(bid, dayVal.toString(), poVal.toString())
                        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
                        if (localDecided > patchDecided) {
                            skippedTorikumiSlices.add(slice)
                        } else {
                            d.execSQL(
                                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                                arrayOf<Any>(bid, dayVal, poVal)
                            )
                        }
                    }
                } else if (tbl in BASHO_SCOPED_REPLACE_TABLES) {
                    val bids = HashSet<String>()
                    for (i in 0 until rows.length()) {
                        val bid = rows.getJSONObject(i).optString("basho_id", "")
                        if (bid.isNotBlank()) bids.add(bid)
                    }
                    bids.forEach { bid ->
                        d.execSQL("DELETE FROM $tbl WHERE basho_id = ?", arrayOf<Any>(bid))
                    }
                } else if ((tbl == "heya_rikishi_roster" || tbl == "heya_staff") && rows.length() >= 100) {
                    d.execSQL("DELETE FROM $tbl")
                }

                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    if (tbl == "torikumi" && skippedTorikumiSlices.isNotEmpty()) {
                        val slice = Triple(
                            row.optString("basho_id", ""),
                            row.optInt("day", 0),
                            row.optInt("is_playoff", 0)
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
                    } else {
                        d.insertWithOnConflict(tbl, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    }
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

        // Download any missing new_images only if initial images_pack unpack is complete (cap to keep sync snappy)
        val unpackMarker = File(database.imagesDir, ".unpacked_v2")
        if (!unpackMarker.exists()) return
        val newImages = patch.optJSONArray("new_images") ?: return
        val canonicalRootPrefix = database.imagesDir.canonicalPath.trimEnd(File.separatorChar) + File.separator
        var downloaded = 0
        for (i in 0 until newImages.length()) {
            if (downloaded >= 40) break
            val im = newImages.getJSONObject(i)
            val lp = im.optString("local_path", "").replace('\\', '/').removePrefix("images/").removePrefix("/")
            val url = im.optString("url", "")
            if (lp.isBlank() || url.isBlank()) continue
            val dest = File(database.imagesDir, lp)
            if (!dest.canonicalPath.startsWith(canonicalRootPrefix)) continue
            if (dest.exists() && dest.length() > 0L) continue
            try {
                dest.parentFile?.mkdirs()
                downloadFile(url, dest) { _, _ -> }
                downloaded++
            } catch (_: Exception) {
            }
        }
        if (downloaded > 0) {
            database.refreshImageInventory()
        }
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
        for (i in 0 until rikishiRows.length()) {
            val row = rikishiRows.getJSONObject(i)
            if (!row.isNull("sumodb_id")) row.optInt("sumodb_id", 0).takeIf { it > 0 }?.let { sdbLookup.add(it) }
            if (!row.isNull("nsk_id")) row.optInt("nsk_id", 0).takeIf { it > 0 }?.let { nskLookup.add(it) }
        }
        val localBySumodb = HashMap<Int, Int>(sdbLookup.size)
        val localByNsk = HashMap<Int, Int>(nskLookup.size)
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
        for (i in 0 until rikishiRows.length()) {
            val row = rikishiRows.getJSONObject(i)
            val patchId = row.optInt("id", 0)
            if (patchId <= 0) continue
            val sdb = if (row.isNull("sumodb_id")) null else row.optInt("sumodb_id", 0).takeIf { it > 0 }
            val nsk = if (row.isNull("nsk_id")) null else row.optInt("nsk_id", 0).takeIf { it > 0 }
            val existingLocalId = (sdb?.let { localBySumodb[it] } ?: nsk?.let { localByNsk[it] }) ?: continue
            if (existingLocalId != patchId) {
                d.execSQL("UPDATE torikumi SET east_rikishi_id = ? WHERE east_rikishi_id = ?", arrayOf<Any>(patchId, existingLocalId))
                d.execSQL("UPDATE torikumi SET west_rikishi_id = ? WHERE west_rikishi_id = ?", arrayOf<Any>(patchId, existingLocalId))
                // Scoped to indexed east/west columns (<1ms vs 629ms full torikumi scan!)
                d.execSQL(
                    "UPDATE torikumi SET winner_rikishi_id = ? WHERE winner_rikishi_id = ? AND (east_rikishi_id = ? OR west_rikishi_id = ?)",
                    arrayOf<Any>(patchId, existingLocalId, patchId, patchId)
                )
                d.execSQL("UPDATE OR IGNORE banzuke SET rikishi_id = ? WHERE rikishi_id = ?", arrayOf<Any>(patchId, existingLocalId))
                d.execSQL("DELETE FROM banzuke WHERE rikishi_id = ?", arrayOf<Any>(existingLocalId))
                d.execSQL("DELETE FROM rikishi WHERE id = ?", arrayOf<Any>(existingLocalId))
            }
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
        val isOddMonthWindow = (nowJp.monthValue % 2 == 1) &&
            (latestBasho == null || latestBasho < currentYm || nowJp.dayOfMonth <= 28)
        val isActiveWindow = (maxDecidedDay < 15) || isOddMonthWindow
        val cooldownMs = if (isActiveWindow) ACTIVE_WINDOW_COOLDOWN_MS else OFF_SEASON_COOLDOWN_MS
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

    private fun recordSyncCompletedNow(): Long {
        val now = System.currentTimeMillis()
        syncPrefs.edit().putLong(KEY_LAST_SYNC_COMPLETED_MS, now).apply()
        return now
    }

    private fun getLocalLatestBashoAndDay(d: SQLiteDatabase): Pair<String, Int> {
        val bid = d.rawQuery("SELECT MAX(basho_id) FROM basho", null).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim().orEmpty() else ""
        }
        if (bid.isBlank()) return "" to 15
        val day = d.rawQuery(
            "SELECT MAX(day) FROM torikumi WHERE basho_id = ? AND is_playoff = 0",
            arrayOf(bid)
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 15 }
        return bid to day.coerceIn(1, 15)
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
            runCatching {
                val shouldCheckGitHub = baseUrl.isNotBlank() &&
                    (!allowGitHubCooldown || shouldCheckGitHubNow())
                val shouldCheckSite = forceLiveCheck || shouldAutoCheckWebsite(database.open())

                // Run GitHub manifest & SumoDB Results HTTP requests in parallel when both are needed
                var prefetchedManifest: Result<String>? = null
                var prefetchedLive: Result<ConditionalHtmlResult>? = null
                if (shouldCheckGitHub && shouldCheckSite) {
                    onProgress(SyncProgress(true, "最新データを確認中..."))
                    coroutineScope {
                        val mfJob = async(Dispatchers.IO) {
                            runCatching {
                                fetchText("$baseUrl/manifest.json", connectTimeoutMs = 5_000, readTimeoutMs = 8_000)
                            }
                        }
                        val siteJob = async(Dispatchers.IO) {
                            runCatching {
                                fetchResultsHtmlConditional(SUMODB_LATEST_RESULTS_URL, useCache = true)
                            }
                        }
                        prefetchedManifest = mfJob.await()
                        prefetchedLive = siteJob.await()
                    }
                }

                var patchApplied = 0
                var patchNote: String? = null
                var patchFailure: Throwable? = null
                if (shouldCheckGitHub) {
                    val mfRes = prefetchedManifest
                    if (mfRes != null && mfRes.isFailure) {
                        patchFailure = mfRes.exceptionOrNull()
                    } else {
                        runCatching {
                            checkAndApplyCloudPatchesLocked(
                                onProgress = onProgress,
                                prefetchedManifestJson = mfRes?.getOrNull()
                            )
                        }.onSuccess { res ->
                            patchApplied = res.appliedCount
                            if (res.changed) {
                                patchNote = res.message
                                clearResultsHttpCache()
                            }
                        }.onFailure { err ->
                            patchFailure = err
                        }
                    }
                }

                if (!shouldCheckSite) {
                    val (localBid, localDay) = getLocalLatestBashoAndDay(database.open())
                    if (patchApplied == 0 && patchFailure != null) {
                        throw patchFailure!!
                    }
                    recordSyncCompletedNow()
                    return@runCatching LiveRefreshResult(
                        bashoId = localBid,
                        dayParam = localDay,
                        upsertedCount = 0,
                        message = patchNote ?: "データはすでに最新状態です",
                        patchAppliedCount = patchApplied,
                        liveChecked = false,
                        liveChanged = false
                    )
                }

                // If a cloud patch was just applied and our parallel site fetch got 304, re-fetch cleanly without cache
                val usablePrefetchedLive = if (patchApplied > 0 && prefetchedLive?.getOrNull()?.notModified == true) {
                    null
                } else {
                    prefetchedLive
                }

                val liveAttempt = runCatching {
                    refreshLatestLiveLocked(
                        onProgress = onProgress,
                        prefetchedResponse = usablePrefetchedLive,
                        allowConditionalCache = (patchApplied == 0),
                        onInterimLiveUpdated = onInterimLiveUpdated
                    )
                }.recoverCatching { sumodbErr ->
                    // Automatic fast fallback to public sumo-api.com when SumoDB is slow/unreachable
                    runCatching {
                        refreshLatestFromSumoApiLocked(
                            onProgress = onProgress,
                            onInterimLiveUpdated = onInterimLiveUpdated
                        )
                    }.getOrElse {
                        throw sumodbErr
                    }
                }
                if (liveAttempt.isFailure) {
                    if (patchApplied > 0) {
                        recordSyncCompletedNow()
                        val (localBid, localDay) = getLocalLatestBashoAndDay(database.open())
                        return@runCatching LiveRefreshResult(
                            bashoId = localBid,
                            dayParam = localDay,
                            upsertedCount = 0,
                            message = patchNote ?: "増分パッチを適用しました",
                            patchAppliedCount = patchApplied,
                            liveChecked = false,
                            liveChanged = false
                        )
                    }
                    throw liveAttempt.exceptionOrNull()!!
                }

                val liveRes = liveAttempt.getOrThrow()
                recordSyncCompletedNow()
                if (patchApplied > 0) {
                    database.invalidateCaches()
                } else if (liveRes.liveChanged) {
                    database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = liveRes.insertedNewBasho)
                }
                val combined = when {
                    patchNote != null && liveRes.liveChanged -> "$patchNote ／ ${liveRes.message}"
                    patchNote != null -> "$patchNote（最新取組も確認済み）"
                    else -> liveRes.message
                }
                liveRes.copy(
                    message = combined,
                    patchAppliedCount = patchApplied
                )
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
            recordLiveCheckNow()
            val (localBid, localDay) = getLocalLatestBashoAndDay(d)
            return LiveRefreshResult(
                bashoId = localBid,
                dayParam = localDay,
                upsertedCount = 0,
                message = "データはすでに最新状態です",
                liveChecked = true,
                liveChanged = false
            )
        }

        val doc = Jsoup.parse(httpRes.html.orEmpty(), SUMODB_LATEST_RESULTS_URL)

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
        if (playoffNeedsFetch) {
            runCatching {
                val pRes = fetchResultsHtmlConditional(
                    "https://sumodb.sumogames.de/Results.aspx?b=$latestBashoId&d=16&l=j",
                    useCache = false
                )
                if (!pRes.html.isNullOrBlank()) {
                    val pDoc = Jsoup.parse(pRes.html, "https://sumodb.sumogames.de/Results.aspx?b=$latestBashoId&d=16&l=j")
                    playoffOut = upsertResultsDocument(d, pDoc, latestBashoId, 16, latestSumodbLabel)
                }
            }
        }

        // Politely backfill up to MAX_GAP_BACKFILL_DAYS recent earlier days if missing or still undecided
        var backfillBouts = 0
        var backfillDays = 0
        val maxCheckDay = minOf(latestDayParam, 15) - 1
        if (maxCheckDay >= 1) {
            val gapDays = ArrayList<Int>(MAX_GAP_BACKFILL_DAYS)
            for (candDay in maxCheckDay downTo 1) {
                if (gapDays.size >= MAX_GAP_BACKFILL_DAYS) break
                val needsFetch = d.rawQuery(
                    "SELECT COUNT(*), SUM(CASE WHEN winner_side IS NULL OR winner_side = '' OR winner_side = 'none' THEN 1 ELSE 0 END) " +
                        "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0",
                    arrayOf(latestBashoId, candDay.toString())
                ).use { c ->
                    if (c.moveToFirst()) {
                        val cnt = c.getInt(0)
                        val undecided = if (c.isNull(1)) 0 else c.getInt(1)
                        cnt == 0 || undecided > 0
                    } else true
                }
                if (needsFetch) gapDays.add(candDay)
            }
            for ((idx, gapDay) in gapDays.reversed().withIndex()) {
                runCatching {
                    if (idx > 0) delay(100)
                    onProgress(SyncProgress(true, "${latestSumodbLabel ?: latestBashoId} ${gapDay}日目の未反映分を補完中..."))
                    val gUrl = "https://sumodb.sumogames.de/Results.aspx?b=$latestBashoId&d=$gapDay&l=j"
                    val gRes = fetchResultsHtmlConditional(gUrl, useCache = false)
                    if (!gRes.html.isNullOrBlank()) {
                        val gDoc = Jsoup.parse(gRes.html, gUrl)
                        val gOut = upsertResultsDocument(d, gDoc, latestBashoId, gapDay, latestSumodbLabel)
                        if (gOut.changed) {
                            backfillBouts += gOut.writtenCount
                            backfillDays++
                        }
                    }
                }
            }
        }

        saveResultsHttpCache(httpRes.etag, httpRes.lastModified)
        recordLiveCheckNow()

        val anyChanged = mainOut.changed || playoffOut.changed || backfillDays > 0
        val insertedNewBasho = mainOut.insertedNewBasho || playoffOut.insertedNewBasho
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
            insertedNewBasho = insertedNewBasho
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
        val (localLatestBid, localLatestDay) = getLocalLatestBashoAndDay(d)
        val currentYm = String.format(Locale.US, "%04d%02d", nowJp.year, nowJp.monthValue)
        val candidateBids = buildList {
            if (nowJp.monthValue % 2 == 1 && (localLatestBid.isBlank() || currentYm >= localLatestBid)) {
                add(currentYm)
            }
            if (localLatestBid.isNotBlank() && localLatestBid !in this) {
                add(localLatestBid)
            }
        }
        if (candidateBids.isEmpty()) error("最新場所を特定できませんでした")

        var targetBid: String? = null
        var startDate: LocalDate? = null
        for (bid in candidateBids) {
            val meta = runCatching {
                JSONObject(fetchText("$SUMO_API_BASE/basho/$bid", connectTimeoutMs = 5_000, readTimeoutMs = 8_000))
            }.getOrNull() ?: continue
            val stStr = meta.optString("startDate", "").take(10)
            val parsedSt = runCatching { LocalDate.parse(stStr) }.getOrNull()
            if (parsedSt != null && !nowJp.isBefore(parsedSt)) {
                targetBid = bid
                startDate = parsedSt
                break
            } else if (bid == localLatestBid && parsedSt != null) {
                targetBid = bid
                startDate = parsedSt
                break
            }
        }
        val bashoId = targetBid ?: localLatestBid.ifBlank { error("予備ソースから最新場所を取得できませんでした") }
        var targetDay = if (startDate != null) {
            (ChronoUnit.DAYS.between(startDate, nowJp).toInt() + 1).coerceIn(1, 15)
        } else {
            localLatestDay.coerceIn(1, 15)
        }

        // Fetch Makuuchi first to confirm targetDay has published bouts (step back 1 day if morning pre-publish)
        var makuuchiJson = runCatching {
            JSONObject(fetchText("$SUMO_API_BASE/basho/$bashoId/torikumi/Makuuchi/$targetDay", connectTimeoutMs = 5_000, readTimeoutMs = 8_000))
        }.getOrNull()
        if ((makuuchiJson?.optJSONArray("torikumi")?.length() ?: 0) == 0 && targetDay > 1) {
            targetDay -= 1
            makuuchiJson = runCatching {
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
                    runCatching {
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
                "SELECT rikishi_id, rank_short_jp, record_raw FROM banzuke WHERE basho_id = ? AND rikishi_id IN ($ph)",
                (listOf(bashoId) + sub.map { it.toString() }).toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val rid = c.getInt(0)
                    c.getString(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { ridToRank[rid] = it }
                    c.getString(2)?.trim()?.takeIf { it.isNotEmpty() }?.let { ridToExistingRec[rid] = it }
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
        var incomingDecided = 0
        for ((divCode, _) in SUMO_API_DIVISIONS) {
            val arr = divPayloads[divCode] ?: continue
            var order = 0
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val eApi = obj.optInt("eastId", 0)
                val wApi = obj.optInt("westId", 0)
                val eRid = apiToRid[eApi] ?: continue
                val wRid = apiToRid[wApi] ?: continue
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
                if (winnerSide != "none") incomingDecided++

                val eW = (priorWins[eRid] ?: 0) + if (winnerSide == "east") 1 else 0
                val eL = (priorLosses[eRid] ?: 0) + if (winnerSide == "west") 1 else 0
                val wW = (priorWins[wRid] ?: 0) + if (winnerSide == "west") 1 else 0
                val wL = (priorLosses[wRid] ?: 0) + if (winnerSide == "east") 1 else 0
                val eRec = if (eW + eL > 0) "$eW-$eL" else ridToExistingRec[eRid]
                val wRec = if (wW + wL > 0) "$wW-$wL" else ridToExistingRec[wRid]

                order++
                rowsToWrite.add(
                    ApiBoutRow(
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
                        kimName = mappedKim?.first
                    )
                )
            }
        }

        if (rowsToWrite.isEmpty()) error("予備ソースから有効な取組をマッピングできませんでした")

        // Preserve richer SumoDB local slice if local already has >= decided bouts & matching outcomes
        val localStats = d.rawQuery(
            "SELECT COUNT(*), SUM(CASE WHEN winner_side IS NOT NULL AND winner_side != '' AND winner_side != 'none' THEN 1 ELSE 0 END) " +
                "FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0",
            arrayOf(bashoId, targetDay.toString())
        ).use { c -> if (c.moveToFirst()) c.getInt(0) to (if (c.isNull(1)) 0 else c.getInt(1)) else 0 to 0 }

        val bashoLabel = d.rawQuery("SELECT COALESCE(sumodb_label, name_jp, basho_id) FROM basho WHERE basho_id = ?", arrayOf(bashoId)).use { c ->
            if (c.moveToFirst()) c.getString(0)?.trim()?.ifBlank { bashoId } ?: bashoId else bashoId
        }
        if (localStats.first >= rowsToWrite.size && localStats.second >= incomingDecided) {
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

        d.beginTransactionNonExclusive()
        try {
            d.execSQL(
                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = 0",
                arrayOf<Any>(bashoId, targetDay)
            )
            for (r in rowsToWrite) {
                val cv = ContentValues().apply {
                    put("basho_id", bashoId)
                    put("division_code", r.divCode)
                    put("day", targetDay)
                    if (!boutDateStr.isNullOrBlank()) put("bout_date", boutDateStr)
                    put("is_playoff", 0)
                    put("bout_order", r.boutOrder)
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

                if (shouldUpdateBanzukeRec) {
                    if (!r.eRec.isNullOrBlank()) {
                        d.execSQL("UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ?", arrayOf<Any>(r.eRec, bashoId, r.eRid))
                    }
                    if (!r.wRec.isNullOrBlank()) {
                        d.execSQL("UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ?", arrayOf<Any>(r.wRec, bashoId, r.wRid))
                    }
                }
            }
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

        database.invalidateLiveTorikumiCaches(alsoInvalidateBashos = false)
        onInterimLiveUpdated(false)
        recordLiveCheckNow()

        return LiveRefreshResult(
            bashoId = bashoId,
            dayParam = targetDay,
            upsertedCount = rowsToWrite.size,
            message = "$bashoLabel ${targetDay}日目の最新取組（${rowsToWrite.size}番）を更新しました",
            liveChecked = true,
            liveChanged = true,
            insertedNewBasho = false
        )
    }

    private data class SliceUpsertOutcome(
        val writtenCount: Int,
        val changed: Boolean,
        val insertedNewBasho: Boolean,
        val parsedCount: Int = writtenCount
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

    private fun upsertResultsDocument(
        d: SQLiteDatabase,
        doc: org.jsoup.nodes.Document,
        bashoId: String,
        dayParam: Int,
        sumodbLabel: String?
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
        d.beginTransactionNonExclusive()
        try {
            if (!bExists) {
                val h1 = doc.selectFirst("h1")?.text()?.replace(Regex("\\d+日目|決定戦"), "")?.trim()
                    ?: "${bashoId.take(4)}年${bashoId.drop(4).toIntOrNull() ?: 1}月場所"
                val bcv = ContentValues().apply {
                    put("basho_id", bashoId)
                    put("year", bashoId.take(4).toIntOrNull() ?: 2026)
                    put("month", bashoId.drop(4).toIntOrNull() ?: 1)
                    put("name_jp", h1)
                    if (!sumodbLabel.isNullOrBlank()) put("sumodb_label", sumodbLabel)
                }
                d.insertWithOnConflict("basho", null, bcv, SQLiteDatabase.CONFLICT_IGNORE)
                insertedNewBasho = true
            }

            d.execSQL(
                "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                arrayOf<Any>(bashoId, storeDay, isPlayoff)
            )

            for (pb in parsed) {
                val eRid = ensureRikishiId(d, sdbToRid, pb.eSdb, pb.eShikona)
                val wRid = ensureRikishiId(d, sdbToRid, pb.wSdb, pb.wShikona)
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
                            "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(pb.eRec, bashoId, eRid)
                        )
                    }
                    if (!pb.wRec.isNullOrBlank()) {
                        d.execSQL(
                            "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(pb.wRec, bashoId, wRid)
                        )
                    }
                }
            }

            val metaCv = ContentValues().apply {
                put("key", "last_live_sync_at")
                put("value", "${bashoId}_d${dayParam} (${Instant.now()})")
                put("updated_at", Instant.now().toString())
            }
            d.insertWithOnConflict("scrape_meta", null, metaCv, SQLiteDatabase.CONFLICT_REPLACE)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
        return SliceUpsertOutcome(writtenCount = upserted, changed = true, insertedNewBasho = insertedNewBasho, parsedCount = parsed.size)
    }

    private fun ensureRikishiId(
        d: SQLiteDatabase,
        cache: MutableMap<Int, Int>,
        sumodbId: Int,
        shikona: String
    ): Int {
        cache[sumodbId]?.let { return it }
        val cv = ContentValues().apply {
            put("sumodb_id", sumodbId)
            put("data_source", "live_sumodb")
            put("is_retired", 0)
            put("shikona", shikona)
            put("shikona_search", normalizeSearchText(shikona))
        }
        val inserted = d.insertWithOnConflict("rikishi", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        val rid = if (inserted > 0L) {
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
        else -> name.trim()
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
            setRequestProperty("User-Agent", "GrandSumoAndroid/1.0")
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
            if (metaMatches && sizeValid) {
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
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "GrandSumoAndroid/1.0")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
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
                    error("HTTP $code: $urlStr")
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

                BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                    BufferedOutputStream(FileOutputStream(partFile, isResuming), 64 * 1024).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n <= 0) break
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

                if (expectedTotalBytes > 0L && done != expectedTotalBytes) {
                    error("ダウンロードが途中で中断されました（${String.format(Locale.US, "%.1f", done / 1048576.0)} / ${String.format(Locale.US, "%.1f", expectedTotalBytes / 1048576.0)} MB）。続きから再試行できます。")
                }

                onVerifying(if (totalBytes > 0L) totalBytes else done)
                return if (streamMd != null) {
                    streamMd.digest().joinToString("") { "%02x".format(it) }
                } else {
                    sha256File(partFile)
                }
            } finally {
                conn.disconnect()
            }
        }
        error("ダウンロードに失敗しました")
    }

    /** Streams remote file to disk while computing SHA-256 on the fly (used for small incremental patches). */
    private fun downloadFile(urlStr: String, dest: File, onBytes: (Long, Long) -> Unit): String {
        val tmp = File(dest.parentFile, "${dest.name}.part")
        val md = MessageDigest.getInstance("SHA-256")
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "GrandSumoAndroid/1.0")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}: $urlStr")
            }
            val total = conn.contentLengthLong
            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastEmit = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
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
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        } finally {
            if (tmp.exists()) tmp.delete()
            conn.disconnect()
        }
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
