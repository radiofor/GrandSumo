package com.grandsumo.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import kotlinx.coroutines.Dispatchers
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
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Dual-Engine Data Sync Manager (Layer A + Layer B):
 *  - Bootstrap: Download base release pack from configurable URL OR import local .db/.db.gz/.zip
 *  - Layer A: On-launch check of manifest.json -> download & apply lightweight grandsumo_patch_v1
 *  - Layer B: On-demand / match-day live refresh of active basho daily bouts from SumoDB into local SQLite
 */
class SyncEngine(
    private val context: Context,
    private val database: SumoDatabase
) {
    private val prefs = context.getSharedPreferences("grandsumo_sync", Context.MODE_PRIVATE)

    companion object {
        const val DEFAULT_RELEASE_BASE_URL =
            "https://github.com/radiofor/GrandSumo/releases/download/data-latest"
    }

    var baseUrl: String
        get() = prefs.getString("release_base_url", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_RELEASE_BASE_URL
        set(value) {
            val clean = value.trim().trimEnd('/')
            prefs.edit().putString("release_base_url", clean.ifBlank { DEFAULT_RELEASE_BASE_URL }).apply()
        }

    var autoCheckOnLaunch: Boolean
        get() = prefs.getBoolean("auto_check_on_launch", true)
        set(value) {
            prefs.edit().putBoolean("auto_check_on_launch", value).apply()
        }

    // =========================================================================
    // 0. Zero-Config First-Launch Auto-Unpack from APK assets/
    // =========================================================================

    fun hasBundledAssets(): Boolean {
        return try {
            val list = context.assets.list("") ?: emptyArray()
            "sumo_release.db.bin" in list || "sumo_release.db" in list
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Unpacks bundled sumo_release.db.bin (gzipped SQLite) into filesDir/data/sumo_release.db
     * on first launch (~1.5s) so the user enters the app immediately with zero setup UI!
     */
    suspend fun unpackBundledDatabase(onProgress: (SyncProgress) -> Unit): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (database.isReady()) return@runCatching
                onProgress(SyncProgress(true, "データを準備しています...", 0.15f))
                database.dataRootDir.mkdirs()
                val tmpFile = File(database.dataRootDir, "sumo_release.db.tmp")
                if (tmpFile.exists()) tmpFile.delete()

                val assetList = context.assets.list("") ?: emptyArray()
                val assetName = when {
                    "sumo_release.db.bin" in assetList -> "sumo_release.db.bin"
                    "sumo_release.db" in assetList -> "sumo_release.db"
                    else -> error("同梱データが見つかりません")
                }

                context.assets.open(assetName).use { raw ->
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
                                val estTotal = 285L * 1024 * 1024
                                while (true) {
                                    val n = stream.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                    written += n
                                    if (written % (16L * 1024 * 1024) < buf.size) {
                                        val frac = (0.15f + 0.80f * (written.toFloat() / estTotal)).coerceAtMost(0.95f)
                                        onProgress(SyncProgress(true, "データを準備しています...", frac))
                                    }
                                }
                            }
                        }
                    }
                }

                database.close()
                if (database.dbFile.exists()) database.dbFile.delete()
                if (!tmpFile.renameTo(database.dbFile)) {
                    tmpFile.copyTo(database.dbFile, overwrite = true)
                    tmpFile.delete()
                }
                database.open()
                onProgress(SyncProgress(false, "", 1f))
            }
        }

    /** Silently unpacks bundled images_pack.zip in the background without blocking app browsing! */
    suspend fun unpackBundledImagesInBackground(): Boolean = withContext(Dispatchers.IO) {
        val marker = File(database.imagesDir, ".unpacked_v2")
        if (marker.exists()) return@withContext false
        try {
            val list = context.assets.list("") ?: emptyArray()
            if ("images_pack.zip" !in list) return@withContext false
            // Clean legacy v1 unpack that may have contained Windows-backslash filenames on Linux
            if (database.imagesDir.exists()) {
                database.imagesDir.deleteRecursively()
            }
            database.imagesDir.mkdirs()
            context.assets.open("images_pack.zip").use { raw ->
                unzipIntoImages(raw) { }
            }
            marker.writeText("ok")
            true
        } catch (_: Exception) {
            false
        }
    }

    // =========================================================================
    // 1. Local SAF File Import (.db / .db.gz and images_pack.zip)
    // =========================================================================

    suspend fun importLocalDatabase(
        uri: Uri,
        onProgress: (SyncProgress) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            onProgress(SyncProgress(true, "データベースを読み込み中..."))
            database.dataRootDir.mkdirs()
            val tmpFile = File(database.dataRootDir, "sumo_release.db.tmp")
            if (tmpFile.exists()) tmpFile.delete()

            val rawIn = context.contentResolver.openInputStream(uri)
                ?: error("ファイルを開けませんでした")
            BufferedInputStream(rawIn).use { bis ->
                bis.mark(4)
                val b0 = bis.read()
                val b1 = bis.read()
                bis.reset()
                val isGzip = (b0 == 0x1F && b1 == 0x8B)
                val stream: InputStream = if (isGzip) GZIPInputStream(bis) else bis
                stream.use { src ->
                    BufferedOutputStream(FileOutputStream(tmpFile)).use { out ->
                        val buf = ByteArray(128 * 1024)
                        var copied = 0L
                        while (true) {
                            val n = src.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            copied += n
                            if (copied % (4 * 1024 * 1024L) < buf.size) {
                                val mb = copied / (1024.0 * 1024.0)
                                onProgress(SyncProgress(true, String.format("データベース展開中... %.1f MB", mb)))
                            }
                        }
                    }
                }
            }

            // Validate SQLite schema before swapping
            onProgress(SyncProgress(true, "データベース整合性を検証中..."))
            val testDb = SQLiteDatabase.openDatabase(tmpFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            val bashoCount = try {
                testDb.rawQuery("SELECT COUNT(*) FROM basho", null).use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                }
            } finally {
                testDb.close()
            }
            if (bashoCount <= 0) {
                tmpFile.delete()
                error("有効な大相撲データベースではありません")
            }

            database.close()
            if (database.dbFile.exists()) database.dbFile.delete()
            if (!tmpFile.renameTo(database.dbFile)) {
                tmpFile.copyTo(database.dbFile, overwrite = true)
                tmpFile.delete()
            }
            database.open()
            "データベースを取込完了（全${bashoCount}場所）"
        }
    }

    suspend fun importLocalImagesZip(
        uri: Uri,
        onProgress: (SyncProgress) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            onProgress(SyncProgress(true, "画像パックを展開中..."))
            val rawIn = context.contentResolver.openInputStream(uri)
                ?: error("ZIPファイルを開けませんでした")
            val count = unzipIntoImages(rawIn, onProgress)
            "画像パックを取込完了（${count}ファイル）"
        }
    }

    private fun unzipIntoImages(input: InputStream, onProgress: (SyncProgress) -> Unit): Int {
        database.imagesDir.mkdirs()
        val canonicalRoot = database.imagesDir.canonicalPath
        var extracted = 0
        ZipInputStream(BufferedInputStream(input)).use { zis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
                val cleanName = entry.name.replace('\\', '/').removePrefix("images/").removePrefix("/")
                if (cleanName.isBlank()) continue
                val dest = File(database.imagesDir, cleanName)
                if (!dest.canonicalPath.startsWith(canonicalRoot)) {
                    throw SecurityException("Invalid zip path: ${entry.name}")
                }
                if (entry.isDirectory) {
                    dest.mkdirs()
                } else {
                    dest.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(dest)).use { out ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    extracted++
                    if (extracted % 250 == 0) {
                        onProgress(SyncProgress(true, "画像展開中... ${extracted}ファイル"))
                    }
                }
                zis.closeEntry()
            }
        }
        return extracted
    }

    // =========================================================================
    // 2. Remote Base Package Download (sumo_release.db.gz + images_pack.zip)
    // =========================================================================

    suspend fun downloadBasePackage(
        includeImages: Boolean = true,
        onProgress: (SyncProgress) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val root = baseUrl
            if (root.isBlank()) error("配信URLが設定されていません")

            onProgress(SyncProgress(true, "マニフェストを確認中..."))
            val manifestJson = fetchText("$root/manifest.json")
            val mf = JSONObject(manifestJson)
            val artifacts = mf.optJSONObject("artifacts")

            // 1. Download sumo_release.db.gz
            val gzMeta = artifacts?.optJSONObject("sumo_release.db.gz")
            val expectedGzSha = gzMeta?.optString("sha256", "")?.ifBlank { null }
            val gzFile = File(database.dataRootDir, "sumo_release.db.gz.dl")
            database.dataRootDir.mkdirs()
            downloadFile("$root/sumo_release.db.gz", gzFile) { done, tot ->
                val frac = if (tot > 0) done.toFloat() / tot else null
                onProgress(
                    SyncProgress(
                        true,
                        String.format("DBダウンロード中... %.1f / %.1f MB", done / 1048576.0, tot / 1048576.0),
                        frac
                    )
                )
            }
            if (expectedGzSha != null) {
                onProgress(SyncProgress(true, "SHA-256検証中..."))
                val actual = sha256File(gzFile)
                if (!actual.equals(expectedGzSha, ignoreCase = true)) {
                    gzFile.delete()
                    error("DBのSHA-256検証に失敗しました")
                }
            }

            // Decompress atomically
            val tmpDb = File(database.dataRootDir, "sumo_release.db.tmp")
            onProgress(SyncProgress(true, "データベースを展開中..."))
            GZIPInputStream(BufferedInputStream(FileInputStream(gzFile))).use { gis ->
                BufferedOutputStream(FileOutputStream(tmpDb)).use { out ->
                    gis.copyTo(out, 128 * 1024)
                }
            }
            gzFile.delete()
            database.close()
            if (database.dbFile.exists()) database.dbFile.delete()
            if (!tmpDb.renameTo(database.dbFile)) {
                tmpDb.copyTo(database.dbFile, overwrite = true)
                tmpDb.delete()
            }
            database.open()

            // 2. Optionally download images_pack.zip
            var imgCount = 0
            if (includeImages && artifacts?.has("images_pack.zip") == true) {
                val zipMeta = artifacts.optJSONObject("images_pack.zip")
                val expectedZipSha = zipMeta?.optString("sha256", "")?.ifBlank { null }
                val zipFile = File(database.dataRootDir, "images_pack.zip.dl")
                downloadFile("$root/images_pack.zip", zipFile) { done, tot ->
                    val frac = if (tot > 0) done.toFloat() / tot else null
                    onProgress(
                        SyncProgress(
                            true,
                            String.format("画像パック取得中... %.1f / %.1f MB", done / 1048576.0, tot / 1048576.0),
                            frac
                        )
                    )
                }
                if (expectedZipSha != null) {
                    val actual = sha256File(zipFile)
                    if (!actual.equals(expectedZipSha, ignoreCase = true)) {
                        zipFile.delete()
                        error("画像パックのSHA-256検証に失敗しました")
                    }
                }
                FileInputStream(zipFile).use { fis ->
                    imgCount = unzipIntoImages(fis, onProgress)
                }
                zipFile.delete()
            }

            // Mark patches already bundled in manifest as applied if present
            val latestPatch = mf.optString("latest_patch_id", "")
            if (latestPatch.isNotBlank()) {
                val d = database.open()
                val cv = ContentValues().apply {
                    put("key", "patch_applied:$latestPatch")
                    put("value", mf.optString("latest_basho_id", ""))
                    put("updated_at", Instant.now().toString())
                }
                d.insertWithOnConflict("scrape_meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            "初回データ構築完了（画像${imgCount}件）"
        }
    }

    // =========================================================================
    // 3. Layer A: Check manifest.json & Apply Lightweight Incremental Patches
    // =========================================================================

    suspend fun checkAndApplyCloudPatches(
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val root = baseUrl
            if (root.isBlank()) return@runCatching "配信URL未設定（スキップ）"
            if (!database.isReady()) return@runCatching "ローカルDB未構築"

            onProgress(SyncProgress(true, "更新パッチを確認中..."))
            val mf = JSONObject(fetchText("$root/manifest.json"))
            val patches = mf.optJSONArray("patches") ?: JSONArray()
            if (patches.length() == 0) return@runCatching "最新の状態です"

            val d = database.open()
            val applied = HashSet<String>()
            d.rawQuery("SELECT key FROM scrape_meta WHERE key LIKE 'patch_applied:%'", null).use { c ->
                while (c.moveToNext()) {
                    applied.add(c.getString(0).removePrefix("patch_applied:"))
                }
            }

            var appliedCount = 0
            for (i in 0 until patches.length()) {
                val p = patches.getJSONObject(i)
                val patchId = p.getString("patch_id")
                if (patchId in applied) continue
                val relFile = p.getString("file").trimStart('/')
                val expectedSha = p.optString("sha256", "").ifBlank { null }

                onProgress(SyncProgress(true, "増分パッチ取得中: $patchId ..."))
                val tmpPatch = File(database.dataRootDir, "patch_$patchId.json.gz.dl")
                downloadFile("$root/$relFile", tmpPatch) { _, _ -> }
                if (expectedSha != null) {
                    val actual = sha256File(tmpPatch)
                    if (!actual.equals(expectedSha, ignoreCase = true)) {
                        tmpPatch.delete()
                        error("パッチ $patchId のSHA-256検証に失敗しました")
                    }
                }
                onProgress(SyncProgress(true, "パッチ適用中: $patchId ..."))
                val jsonText = GZIPInputStream(BufferedInputStream(FileInputStream(tmpPatch))).use {
                    it.readBytes().toString(Charsets.UTF_8)
                }
                tmpPatch.delete()
                applyPatchJson(d, JSONObject(jsonText))
                appliedCount++
            }

            if (appliedCount > 0) {
                database.invalidateCaches()
            }
            if (appliedCount == 0) "すでに最新の状態です" else "増分パッチを${appliedCount}件適用しました"
        }
    }

    private fun applyPatchJson(d: SQLiteDatabase, patch: JSONObject) {
        if (patch.optString("format") != "grandsumo_patch_v1") {
            error("未対応のパッチ形式です: ${patch.optString("format")}")
        }
        val patchId = patch.getString("patch_id")
        val bashoId = patch.optString("basho_id", "")
        val tablesObj = patch.optJSONObject("tables") ?: JSONObject()

        val bashoScopedReplaceTables = setOf(
            "banzuke", "basho_awards", "basho_kaimei", "basho_shindeshi",
            "basho_intai", "all_time_yusho", "all_time_sansho"
        )

        d.beginTransaction()
        try {
            val tableNames = tablesObj.keys()
            while (tableNames.hasNext()) {
                val tbl = tableNames.next()
                val rows = tablesObj.optJSONArray(tbl) ?: continue
                if (rows.length() == 0) continue

                val validCols = HashSet<String>()
                d.rawQuery("PRAGMA table_info($tbl)", null).use { c ->
                    while (c.moveToNext()) validCols.add(c.getString(1))
                }
                if (validCols.isEmpty()) continue

                // Prevent duplicate auto-increment rows when both phone live pull & GitHub patch touch the same day,
                // while preserving any NEWER match day that the phone already pulled ahead of the cloud patch!
                if (tbl == "torikumi") {
                    val slices = HashSet<Triple<String, Int, Int>>()
                    for (i in 0 until rows.length()) {
                        val r = rows.getJSONObject(i)
                        val bid = r.optString("basho_id", "")
                        if (bid.isNotBlank() && r.has("day")) {
                            slices.add(Triple(bid, r.optInt("day", 0), r.optInt("is_playoff", 0)))
                        }
                    }
                    slices.forEach { (bid, dayVal, poVal) ->
                        d.execSQL(
                            "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                            arrayOf<Any>(bid, dayVal, poVal)
                        )
                    }
                } else if (tbl in bashoScopedReplaceTables) {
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
                    val cv = ContentValues()
                    val keys = row.keys()
                    while (keys.hasNext()) {
                        val col = keys.next()
                        if (col !in validCols) continue
                        if (row.isNull(col)) {
                            cv.putNull(col)
                        } else {
                            when (val v = row.get(col)) {
                                is Int -> cv.put(col, v)
                                is Long -> cv.put(col, v)
                                is Double -> cv.put(col, v)
                                is Boolean -> cv.put(col, if (v) 1 else 0)
                                else -> cv.put(col, v.toString())
                            }
                        }
                    }
                    d.insertWithOnConflict(tbl, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }

            // Refresh FTS5 rows for touched rikishi IDs
            val ftsIds = patch.optJSONArray("fts_rebuild_rikishi_ids")
            if (ftsIds != null && ftsIds.length() > 0) {
                try {
                    for (i in 0 until ftsIds.length()) {
                        val rid = ftsIds.getInt(i)
                        d.execSQL("DELETE FROM rikishi_fts WHERE rikishi_id = ?", arrayOf(rid))
                        d.rawQuery(
                            """
                            SELECT shikona, shikona_search, shikona_kana, shikona_en,
                                   real_name, real_name_sumodb, shikona_history, shikona_history_sumodb,
                                   toshiyori_history, heya_name, heya_en, shusshin, university
                            FROM rikishi WHERE id = ?
                            """,
                            arrayOf(rid.toString())
                        ).use { c ->
                            if (c.moveToFirst()) {
                                val parts = (0 until c.columnCount).mapNotNull { idx ->
                                    if (c.isNull(idx)) null else c.getString(idx)
                                }
                                val tokens = buildFtsTokens(parts)
                                d.execSQL("INSERT INTO rikishi_fts(rikishi_id, tokens) VALUES (?, ?)", arrayOf<Any>(rid, tokens))
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Ignore FTS rebuild failure on rare devices without FTS5
                }
            }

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

        // Download any missing new_images in background (non-fatal)
        val newImages = patch.optJSONArray("new_images") ?: return
        for (i in 0 until newImages.length()) {
            val im = newImages.getJSONObject(i)
            val lp = im.optString("local_path", "").removePrefix("images/").removePrefix("/")
            val url = im.optString("url", "")
            if (lp.isBlank() || url.isBlank()) continue
            val dest = File(database.imagesDir, lp)
            if (dest.exists() && dest.length() > 0L) continue
            try {
                dest.parentFile?.mkdirs()
                downloadFile(url, dest) { _, _ -> }
            } catch (_: Exception) {
            }
        }
    }

    // =========================================================================
    // 4. Layer B: Live Match-Day Direct Refresh from SumoDB into Local SQLite
    // =========================================================================

    /**
     * Unified 1-tap refresh for the Home screen:
     *  1. Checks & applies any new Layer A cloud incremental patches (non-torikumi + banzuke + portraits)
     *  2. Fetches the absolute latest live match day from SumoDB (Layer B)
     *  3. Invalidates caches and returns the latest (bashoId, dayParam) for optional instant jump
     */
    suspend fun syncAllLatest(
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<LiveRefreshResult> = withContext(Dispatchers.IO) {
        runCatching {
            var patchNote: String? = null
            if (baseUrl.isNotBlank()) {
                val patchRes = checkAndApplyCloudPatches(onProgress)
                patchRes.onSuccess { msg ->
                    if (msg.contains("適用しました")) patchNote = msg
                }
            }
            val liveRes = refreshLatestLive(onProgress).getOrThrow()
            database.invalidateCaches()
            val combined = if (patchNote != null) {
                "${patchNote} ／ ${liveRes.message}"
            } else {
                liveRes.message
            }
            liveRes.copy(message = combined)
        }
    }

    /**
     * Fetches the absolute latest published match day from SumoDB (`Results.aspx?l=j`),
     * discovers `(bashoId, dayParam)` automatically, upserts all 6 divisions into local SQLite,
     * and returns [LiveRefreshResult] so TorikumiScreen can jump straight to the latest bouts.
     */
    suspend fun refreshLatestLive(
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<LiveRefreshResult> = withContext(Dispatchers.IO) {
        runCatching {
            val d = database.open()
            onProgress(SyncProgress(true, "最新の取組ページを確認中..."))

            val url = "https://sumodb.sumogames.de/Results.aspx?l=j"
            val doc = Jsoup.connect(url)
                .userAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
                .timeout(20_000)
                .get()

            val latestBashoId = doc.selectFirst("select#xbasho option[selected]")?.attr("value")?.trim()
                ?.takeIf { Regex("^\\d{6}$").matches(it) }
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

            val (upserted, insertedNewBasho) = upsertResultsDocument(
                d = d,
                doc = doc,
                bashoId = latestBashoId,
                dayParam = latestDayParam,
                sumodbLabel = latestSumodbLabel
            )

            // If day 15 is live and SumoDB also lists a playoff option (d=16), sync playoff bouts too
            val hasPlayoffOption = doc.selectFirst("select#xday option[value=16]") != null
            var playoffCount = 0
            if (latestDayParam == 15 && hasPlayoffOption) {
                runCatching {
                    val pDoc = Jsoup.connect("https://sumodb.sumogames.de/Results.aspx?b=$latestBashoId&d=16&l=j")
                        .userAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
                        .timeout(15_000)
                        .get()
                    playoffCount = upsertResultsDocument(d, pDoc, latestBashoId, 16, latestSumodbLabel).first
                }
            }

            if (insertedNewBasho) {
                database.invalidateCaches()
            }

            val displayBasho = latestSumodbLabel ?: latestBashoId
            val msg = when {
                upserted == 0 -> "$displayBasho $label の取組データはまだ公開されていません"
                playoffCount > 0 -> "$displayBasho $label（${upserted}番）＋決定戦（${playoffCount}番）を取得しました"
                else -> "$displayBasho $label の最新取組（${upserted}番）を取得しました"
            }
            LiveRefreshResult(
                bashoId = latestBashoId,
                dayParam = latestDayParam,
                upsertedCount = upserted + playoffCount,
                message = msg
            )
        }
    }

    /**
     * Directly fetches live daily torikumi from SumoDB Results.aspx for `(bashoId, day)`
     * and upserts all 6 divisions straight into local SQLite so offline views & 優勝争い
     * reflect real-time bouts immediately!
     */
    suspend fun refreshDayLive(
        bashoId: String,
        dayParam: Int,
        onProgress: (SyncProgress) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val d = database.open()
            val label = if (dayParam == 16) "決定戦" else "${dayParam}日目"
            onProgress(SyncProgress(true, "$bashoId $label の最新取組を取得中..."))

            val url = "https://sumodb.sumogames.de/Results.aspx?b=$bashoId&d=$dayParam&l=j"
            val doc = Jsoup.connect(url)
                .userAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
                .timeout(20_000)
                .get()

            val sumodbLabel = doc.selectFirst("select#xbasho option[selected]")?.text()?.trim()?.ifBlank { null }
            val (upserted, insertedNewBasho) = upsertResultsDocument(d, doc, bashoId, dayParam, sumodbLabel)
            if (insertedNewBasho) {
                database.invalidateCaches()
            }

            if (upserted == 0) "$bashoId $label の取組データはまだ公開されていません"
            else "$bashoId $label の取組 ${upserted}番をリアルタイム更新しました"
        }
    }

    private fun upsertResultsDocument(
        d: SQLiteDatabase,
        doc: org.jsoup.nodes.Document,
        bashoId: String,
        dayParam: Int,
        sumodbLabel: String?
    ): Pair<Int, Boolean> {
        val sdbToRid = HashMap<Int, Int>()
        d.rawQuery("SELECT sumodb_id, id FROM rikishi WHERE sumodb_id IS NOT NULL", null).use { c ->
            while (c.moveToNext()) sdbToRid[c.getInt(0)] = c.getInt(1)
        }
        val kimNameToId = HashMap<String, Int>()
        d.rawQuery("SELECT name, torikumi_kimarite_id FROM kimarite WHERE torikumi_kimarite_id IS NOT NULL", null).use { c ->
            while (c.moveToNext()) kimNameToId[c.getString(0)] = c.getInt(1)
        }
        kimNameToId["浴せ倒し"] = 3
        kimNameToId["たすき反り"] = 50

        val isPlayoff = if (dayParam == 16) 1 else 0
        val storeDay = if (dayParam == 16) 15 else dayParam
        val divMap = mapOf("幕内" to 1, "十両" to 2, "幕下" to 3, "三段目" to 4, "序二段" to 5, "序ノ口" to 6)

        var upserted = 0
        var insertedNewBasho = false
        d.beginTransaction()
        try {
            val bExists = d.rawQuery("SELECT 1 FROM basho WHERE basho_id = ?", arrayOf(bashoId)).use { it.moveToFirst() }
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

            // Determine bout_date (preserve existing or compute from basho.start_date / end_date)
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

            val tables = doc.select("table.tk_table")
            if (tables.isNotEmpty()) {
                d.execSQL(
                    "DELETE FROM torikumi WHERE basho_id = ? AND day = ? AND is_playoff = ?",
                    arrayOf<Any>(bashoId, storeDay, isPlayoff)
                )
            }

            for (tbl in tables) {
                val rows = tbl.select("tr")
                if (rows.size <= 1) continue
                val header = rows[0].text()
                val divCode = divMap.entries.firstOrNull { header.contains(it.key) }?.value ?: continue

                var boutOrder = 0
                for (rIdx in 1 until rows.size) {
                    val tds = rows[rIdx].select("td")
                    if (tds.size < 5) continue

                    val eGif = tds[0].selectFirst("img")?.attr("src")?.lowercase() ?: ""
                    val wGif = tds[4].selectFirst("img")?.attr("src")?.lowercase() ?: ""

                    val eLink = tds[1].selectFirst("a[href*=Rikishi.aspx?r=]") ?: continue
                    val wLink = tds[3].selectFirst("a[href*=Rikishi.aspx?r=]") ?: continue

                    val eSdb = Regex("r=(\\d+)").find(eLink.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: continue
                    val wSdb = Regex("r=(\\d+)").find(wLink.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: continue

                    val eShikona = eLink.text().trim()
                    val wShikona = wLink.text().trim()
                    val eRank = tds[1].selectFirst("font")?.text()?.trim()
                    val wRank = tds[3].selectFirst("font")?.text()?.trim()
                    val eRec = tds[1].selectFirst("a[href*=Rikishi_basho.aspx]")?.text()?.trim()
                    val wRec = tds[3].selectFirst("a[href*=Rikishi_basho.aspx]")?.text()?.trim()

                    val eRid = ensureRikishiId(d, sdbToRid, eSdb, eShikona)
                    val wRid = ensureRikishiId(d, sdbToRid, wSdb, wShikona)

                    val ytUrl = tds[2].selectFirst("a[href*=youtube.com/embed/]")?.attr("href")
                    val kimClone = tds[2].clone()
                    kimClone.select("a").remove()
                    val kimName = kimClone.text().trim().ifBlank { null }
                    val kimId = kimName?.let { kimNameToId[it] }

                    var winnerSide = "none"
                    var isFusen = 0
                    var winnerRid: Int? = null
                    when {
                        "fusensho" in eGif -> { winnerSide = "east"; isFusen = 1; winnerRid = eRid }
                        "fusensho" in wGif -> { winnerSide = "west"; isFusen = 1; winnerRid = wRid }
                        "shiro" in eGif || "hansokugachi" in eGif -> { winnerSide = "east"; winnerRid = eRid }
                        "shiro" in wGif || "hansokugachi" in wGif -> { winnerSide = "west"; winnerRid = wRid }
                        "hikiwake" in eGif -> { winnerSide = "draw" }
                    }

                    boutOrder++
                    val cv = ContentValues().apply {
                        put("basho_id", bashoId)
                        put("division_code", divCode)
                        put("day", storeDay)
                        if (!liveBoutDate.isNullOrBlank()) put("bout_date", liveBoutDate)
                        put("is_playoff", isPlayoff)
                        put("bout_order", boutOrder)
                        put("east_rikishi_id", eRid)
                        put("east_rank", eRank)
                        put("east_shikona", eShikona)
                        put("east_record_raw", eRec)
                        put("west_rikishi_id", wRid)
                        put("west_rank", wRank)
                        put("west_shikona", wShikona)
                        put("west_record_raw", wRec)
                        put("winner_side", winnerSide)
                        if (winnerRid != null) put("winner_rikishi_id", winnerRid) else putNull("winner_rikishi_id")
                        put("is_fusensho", isFusen)
                        if (kimId != null) put("kimarite_id", kimId) else putNull("kimarite_id")
                        put("kimarite_name", kimName)
                        put("youtube_url", ytUrl)
                    }
                    d.insert("torikumi", null, cv)
                    upserted++

                    if (!eRec.isNullOrBlank()) {
                        d.execSQL(
                            "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(eRec, bashoId, eRid)
                        )
                    }
                    if (!wRec.isNullOrBlank()) {
                        d.execSQL(
                            "UPDATE banzuke SET record_raw = ? WHERE basho_id = ? AND rikishi_id = ?",
                            arrayOf<Any>(wRec, bashoId, wRid)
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
        return upserted to insertedNewBasho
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
            put("shikona_search", shikona.replace(" ", ""))
        }
        val newId = d.insert("rikishi", null, cv).toInt()
        cache[sumodbId] = newId
        return newId
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun fetchText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "GrandSumoAndroid/1.0")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}: $urlStr")
            }
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFile(urlStr: String, dest: File, onBytes: (Long, Long) -> Unit) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "GrandSumoAndroid/1.0")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}: $urlStr")
            }
            val total = conn.contentLengthLong
            BufferedInputStream(conn.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(dest)).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastEmit = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - lastEmit >= 256 * 1024L || done == total) {
                            onBytes(done, total)
                            lastEmit = done
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        BufferedInputStream(FileInputStream(file)).use { bis ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = bis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun buildFtsTokens(parts: List<String>): String {
        val seen = LinkedHashSet<String>()
        for (raw in parts) {
            for (ch in raw.split(Regex("[\\s　→・、,，/()（）\\-]+"))) {
                val w = ch.trim().lowercase()
                if (w.isEmpty()) continue
                seen.add(w)
                if (w.any { it.code > 127 }) {
                    val n = w.length
                    for (i in 0 until n - 1) seen.add(w.substring(i, i + 2))
                    for (i in 0 until n - 2) seen.add(w.substring(i, i + 3))
                }
            }
        }
        return seen.joinToString(" ")
    }
}
