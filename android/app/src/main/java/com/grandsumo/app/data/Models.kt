package com.grandsumo.app.data

import androidx.compose.runtime.Immutable

private val SANYAKU_SEQ_REGEX = Regex("""^(東|西)?(横綱|大関|関脇|小結)(\d+)(.*)$""")

/**
 * Strips SumoDB's internal sequence digits from Sanyaku ranks (横綱・大関・関脇・小結),
 * matching official Japanese Banzuke notation where Sanyaku never carry 1/2/3 suffixes:
 * - 東横綱1 -> 東横綱, 東大関2 -> 東大関, 西関脇1 -> 西関脇, 東小結2 -> 東小結
 * - 東横綱2張出 -> 東張出横綱, 東大関2張出 -> 東張出大関
 * - 東横綱1横綱大関 -> 東横綱大関
 */
fun cleanSanyakuRankJp(raw: String?): String? {
    if (raw.isNullOrBlank()) return raw
    val trimmed = raw.trim()
    var hasDigit = false
    for (i in trimmed.indices) {
        if (trimmed[i] in '0'..'9') {
            hasDigit = true
            break
        }
    }
    if (!hasDigit) return trimmed
    val m = SANYAKU_SEQ_REGEX.matchEntire(trimmed) ?: return trimmed
    val side = m.groupValues[1]
    val rank = m.groupValues[2]
    val suffix = m.groupValues[4]
    return when (suffix) {
        "" -> "$side$rank"
        "張出" -> "${side}張出$rank"
        "横綱大関" -> "${side}横綱大関"
        else -> "$side$rank$suffix"
    }
}

@Immutable
data class BashoItem(
    val bashoId: String,
    val year: Int,
    val month: Int,
    val nameJp: String,
    val sumodbLabel: String?,
    val venueJp: String?,
    val venueEn: String?,
    val dateRangeJp: String?,
    val startDate: String?,
    val endDate: String?
)

@Immutable
data class BanzukeRow(
    val bashoId: String,
    val rikishiId: Int,
    val divisionCode: Int,
    val side: String,
    val rankName: String,
    val fullRankName: String,
    val rankShortJp: String?,
    val rankOrder: Int,
    val rankValue: Int,
    val shikona: String,
    val shikonaKana: String?,
    val prefName: String?,
    val shusshin: String? = null,
    val heyaNameAtBasho: String?,
    val heightCm: Double?,
    val weightKg: Double?,
    val recordRaw: String?,
    val wins: Int?,
    val losses: Int?,
    val absences: Int?,
    val hoshiStr: String?,
    val isNewHighestRank: Boolean,
    val isDivisionDebut: Boolean,
    val isRePromotion: Boolean = false,
    val isRetiredAtBasho: Boolean,
    val awardMarks: String?,
    val prevRankJp: String?,
    val prevRecordRaw: String?,
    val rankMovement: String?,
    val rankDelta: Int?,
    val thumbLocalPath: String? = null
)

@Immutable
data class BanzukePair(
    val rankOrder: Int,
    val rankLabel: String,
    val east: BanzukeRow?,
    val west: BanzukeRow?,
    val eastIsYokozunaOzeki: Boolean = false,
    val westIsYokozunaOzeki: Boolean = false
)

@Immutable
data class BashoKaimeiItem(
    val rankJp: String?,
    val rikishiId: Int?,
    val newShikona: String,
    val kana: String?,
    val oldShikona: String?,
    val heyaName: String? = null,
    val shusshin: String? = null,
    val highestRank: String? = null,
    val thumbLocalPath: String? = null
)

@Immutable
data class BashoShindeshiItem(
    val rikishiId: Int?,
    val shikona: String,
    val kana: String?,
    val heyaName: String?,
    val shusshin: String?,
    val birthDateRaw: String?,
    val highestRank: String? = null,
    val thumbLocalPath: String? = null
)

@Immutable
data class BashoIntaiItem(
    val rankJp: String?,
    val rikishiId: Int?,
    val shikona: String,
    val kana: String?,
    val heyaName: String?,
    val shusshin: String?,
    val highestRank: String?,
    val debutRaw: String? = null,
    val careerWins: Int? = null,
    val careerLosses: Int? = null,
    val thumbLocalPath: String? = null
)

@Immutable
data class BashoEvents(
    val kaimei: List<BashoKaimeiItem>,
    val shindeshi: List<BashoShindeshiItem>,
    val intai: List<BashoIntaiItem>
)

@Immutable
data class TorikumiBout(
    val id: Long,
    val bashoId: String,
    val divisionCode: Int,
    val day: Int,
    val boutDate: String?,
    val isPlayoff: Boolean,
    val boutOrder: Int,
    val eastRikishiId: Int,
    val eastRank: String?,
    val eastShikona: String,
    val eastRecordRaw: String?,
    val westRikishiId: Int,
    val westRank: String?,
    val westShikona: String,
    val westRecordRaw: String?,
    val winnerSide: String?,
    val winnerRikishiId: Int?,
    val isFusensho: Boolean,
    val kimariteId: Int?,
    val kimariteName: String?,
    val youtubeUrl: String?,
    val eastThumbPath: String? = null,
    val westThumbPath: String? = null
)

@Immutable
data class YushoRaceEntry(
    val rikishiId: Int,
    val side: String,
    val rankShortJp: String,
    val shikona: String,
    val wins: Int,
    val losses: Int,
    val hoshiUntilDay: String
)

@Immutable
data class RikishiSummary(
    val id: Int,
    val nskId: Int?,
    val sumodbId: Int?,
    val shikona: String,
    val shikonaKana: String?,
    val shikonaEn: String?,
    val isRetired: Boolean,
    val currentRank: String?,
    val highestRank: String?,
    val heyaName: String?,
    val shusshin: String?,
    val university: String?,
    val thumbLocalPath: String?,
    val photoLocalPath: String?,
    val sumodbPhotoLocalPath: String?,
    val careerWins: Int?,
    val makuuchiWins: Int?,
    val yushoMakuuchi: Int?
)

@Immutable
data class SearchFilterOptions(
    val heyas: List<String>,
    val birthplaces: List<String>,
    val universities: List<String>
)

@Immutable
data class SearchRikishiPage(
    val items: List<RikishiSummary>,
    val totalCount: Int
)

@Immutable
data class RankedRecordItem(
    val rank: Int,
    val entry: RikishiRankTierEntry
)

@Immutable
data class RecordsLeaderboardPage(
    val items: List<RankedRecordItem>,
    val totalCount: Int
)

@Immutable
data class RikishiProfile(
    val id: Int,
    val nskId: Int?,
    val sumodbId: Int?,
    val sumoApiId: Int?,
    val isRetired: Boolean,
    val shikona: String,
    val shikonaKana: String?,
    val shikonaEn: String?,
    val currentRank: String?,
    val currentRankEn: String?,
    val realName: String?,
    val realNameSumodb: String?,
    val shikonaHistory: String?,
    val shikonaHistorySumodb: String?,
    val toshiyoriHistory: String?,
    val university: String?,
    val heyaId: Int?,
    val heyaName: String?,
    val heyaEn: String?,
    val birthDateRaw: String?,
    val birthDate: String?,
    val shusshin: String?,
    val shusshinEn: String?,
    val heightCm: Double?,
    val weightKg: Double?,
    val tokuiwaza: String?,
    val debutRaw: String?,
    val debutBasho: String?,
    val shinJuryoRaw: String?,
    val shinNyumakuRaw: String?,
    val shinSanyakuRaw: String?,
    val ozekiPromoRaw: String?,
    val yokozunaPromoRaw: String?,
    val highestRank: String?,
    val highestRankSumodb: String?,
    val intaiRaw: String?,
    val intaiBasho: String?,
    val photoLocalPath: String?,
    val thumbLocalPath: String?,
    val sumodbPhotoLocalPath: String?,
    val tegataLocalPath: String?,
    val careerRecordRaw: String?,
    val careerWins: Int?,
    val careerLosses: Int?,
    val careerAbsences: Int?,
    val careerBashoCount: Int?,
    val makuuchiRecordRaw: String?,
    val makuuchiWins: Int?,
    val makuuchiLosses: Int?,
    val makuuchiAbsences: Int?,
    val makuuchiBashoCount: Int?,
    val yushoMakuuchi: Int?,
    val yushoJuryo: Int?,
    val yushoMakushita: Int?,
    val yushoSandanme: Int?,
    val yushoJonidan: Int?,
    val yushoJonokuchi: Int?,
    val junYushoMakuuchi: Int?,
    val shukunCount: Int?,
    val kantoCount: Int?,
    val ginoCount: Int?,
    val kinboshiCount: Int?,
    val sumodbCareerBreakdownJson: String?,
    val sumodbExtraFieldsJson: String?,
    val careerWinRate: Double? = null,
    val makuuchiWinRate: Double? = null,
    val maxConsecutiveBouts: Int? = null,
    val maxMakuuchiConsecutiveBouts: Int? = null
)

@Immutable
data class MeasurementPoint(
    val bashoId: String,
    val heightCm: Double?,
    val weightKg: Double?
)

@Immutable
data class QuestionnaireItem(
    val sortOrder: Int,
    val question: String,
    val answer: String
)

@Immutable
data class RelatedRikishiItem(
    val relationType: String,
    val sectionTitle: String,
    val targetNskId: Int,
    val targetRikishiId: Int?,
    val targetRank: String?,
    val targetShikona: String,
    val targetInfo: String?,
    val targetThumbPath: String? = null,
    val targetBirthplace: String? = null
)

@Immutable
data class H2HOpponentSummary(
    val opponentId: Int,
    val opponentShikona: String,
    val opponentKana: String? = null,
    val opponentHighestRank: String?,
    val opponentHeyaName: String? = null,
    val opponentThumbPath: String? = null,
    val wins: Int,
    val losses: Int,
    val totalBouts: Int,
    val lastBashoId: String
)

@Immutable
data class H2HRecord(
    val winsFirst: Int,
    val winsSecond: Int
) {
    val total: Int get() = winsFirst + winsSecond
}

@Immutable
data class TorikumiPageData(
    val bouts: List<TorikumiBout>,
    val h2hMap: Map<Pair<Int, Int>, H2HRecord>,
    val hasPlayoffs: Boolean
)

@Immutable
data class RikishiBashoBoutRow(
    val id: Long,
    val bashoId: String,
    val divisionCode: Int,
    val day: Int,
    val boutDate: String?,
    val isPlayoff: Boolean,
    val mySide: String,
    val myRank: String?,
    val myResultMark: Char,
    val didWin: Boolean?,
    val isFusensho: Boolean,
    val kimariteName: String?,
    val opponentId: Int,
    val opponentRank: String?,
    val opponentShikona: String,
    val opponentRecordRaw: String?,
    val youtubeUrl: String?,
    val h2hWins: Int,
    val h2hLosses: Int,
    val opponentThumbPath: String? = null
)

@Immutable
data class RikishiKimariteBoutRow(
    val id: Long,
    val bashoId: String,
    val divisionCode: Int,
    val day: Int,
    val boutDate: String?,
    val isPlayoff: Boolean,
    val myRank: String?,
    val myShikona: String,
    val myResultMark: Char,
    val opponentId: Int,
    val opponentRank: String?,
    val opponentShikona: String,
    val kimariteName: String,
    val youtubeUrl: String?,
    val opponentThumbPath: String? = null
)

@Immutable
data class RikishiRankTierEntry(
    val summary: RikishiSummary,
    val bestRankLabel: String?,
    val debutBasho: String?,
    val intaiBasho: String?,
    val careerBashoCount: Int?,
    val makuuchiBashoCount: Int?,
    val sanshoTotal: Int?,
    val shukunCount: Int = 0,
    val kantoCount: Int = 0,
    val ginoCount: Int = 0,
    val kinboshiCount: Int?,
    val junYushoMakuuchi: Int?,
    val junYushoDoCount: Int = 0,
    val junYushoJunCount: Int = 0,
    val careerLosses: Int? = null,
    val makuuchiLosses: Int? = null,
    val careerWinRate: Double? = null,
    val makuuchiWinRate: Double? = null,
    val maxConsecutiveBouts: Int? = null,
    val maxMakuuchiConsecutiveBouts: Int? = null
)

@Immutable
data class MakuuchiRunnerUp(
    val bashoId: String,
    val rikishiId: Int,
    val rankShortJp: String,
    val shikona: String,
    val wins: Int?,
    val losses: Int?,
    val recordRaw: String?,
    val isPlayoffTie: Boolean
)

@Immutable
data class KimariteCountStat(
    val kimariteName: String,
    val kimariteId: Int?,
    val count: Int
)

@Immutable
data class HeyaItem(
    val heyaId: Int,
    val name: String,
    val shortName: String,
    val postalCode: String?,
    val address: String?,
    val areaGroup: String?,
    val activeRikishiCount: Int,
    val staffCount: Int,
    val sekitoriCount: Int = 0
)

@Immutable
data class HeyaStaffItem(
    val id: Int,
    val role: String,
    val roleJp: String,
    val name: String,
    val nameKana: String?,
    val titleGrade: String?,
    val realName: String?,
    val birthDateRaw: String?,
    val shusshin: String?,
    val debutRaw: String?,
    val hiredDateRaw: String?,
    val nameHistory: String?,
    val photoLocalPath: String?,
    val formerShikona: String?,
    val formerHighestRank: String?,
    val careerRecordRaw: String?,
    val linkedRikishiId: Int?
)

@Immutable
data class HeyaRosterItem(
    val nskId: Int,
    val rikishiId: Int?,
    val division: String,
    val rankName: String,
    val shikona: String,
    val shikonaKana: String?,
    val thumbLocalPath: String?,
    val shusshin: String? = null,
    val university: String? = null,
    val careerWins: Int? = null,
    val careerLosses: Int? = null,
    val makuuchiWins: Int? = null,
    val yushoMakuuchi: Int? = null
)

@Immutable
data class KimariteItem(
    val sekitorikunIdx: Int,
    val detailId: Int?,
    val torikumiKimariteId: Int?,
    val entryType: String,
    val categoryCode: Int,
    val categoryJp: String,
    val name: String,
    val kana: String,
    val romaji: String?,
    val descriptionJp: String?,
    val rankPosition: Int?,
    val officialCount: Int?,
    val officialRatioPct: Double?,
    val photoLocalPath: String?,
    val thumbLocalPath: String?,
    val illustTextLocalPath: String?,
    val illustActionLocalPath: String?
)

@Immutable
data class KimariteLeaderItem(
    val sortOrder: Int,
    val rankLabel: String?,
    val shikona: String,
    val intaiNote: String?,
    val winCount: Int,
    val rikishiId: Int?,
    val heyaName: String? = null,
    val shusshin: String? = null,
    val thumbLocalPath: String? = null
)

@Immutable
data class KimariteRareItem(
    val boutDateRaw: String,
    val bashoId: String?,
    val day: Int?,
    val rankAtBout: String?,
    val shikonaAtBout: String,
    val currentShikona: String?,
    val rikishiId: Int?
)

@Immutable
data class RekidaiItem(
    val profileId: Int,
    val roleType: String,
    val listOrder: Int,
    val generation: Int?,
    val generationLabel: String?,
    val eraGroup: String?,
    val shikona: String,
    val shikonaKana: String?,
    val realName: String?,
    val heyaName: String?,
    val tenureRaw: String?,
    val birthDateRaw: String?,
    val shusshin: String?,
    val heightCm: Double?,
    val weightKg: Double?,
    val tokuiwaza: String?,
    val thumbLocalPath: String?,
    val photoLocalPath: String?,
    val yushoMakuuchi: Int?,
    val careerRecordRaw: String?,
    val makuuchiRecordRaw: String?,
    val debutRaw: String?,
    val intaiRaw: String?,
    val linkedRikishiId: Int?
)

@Immutable
data class AllTimeYushoRow(
    val bashoId: String,
    val bashoLabel: String,
    val divisionCode: Int,
    val divisionName: String,
    val rikishiId: Int?,
    val rankJp: String?,
    val shikona: String,
    val countNote: String?,
    val recordRaw: String?,
    val hasPlayoff: Boolean,
    val heyaName: String? = null,
    val shusshin: String? = null,
    val thumbLocalPath: String? = null
)

@Immutable
data class AllTimeSanshoRow(
    val bashoId: String,
    val bashoLabel: String,
    val awardName: String,
    val rikishiId: Int?,
    val rankJp: String?,
    val shikona: String,
    val countNote: String?,
    val heyaName: String? = null,
    val recordRaw: String? = null
)

@Immutable
data class HomeSanyakuItem(
    val rikishiId: Int,
    val rankShortJp: String,
    val shikona: String,
    val recordRaw: String?,
    val thumbLocalPath: String?
)

@Immutable
data class HomeBashoDigest(
    val basho: BashoItem,
    val makuuchiChampion: AllTimeYushoRow?,
    val championThumbPath: String?,
    val sanshoWinners: List<AllTimeSanshoRow>,
    val sanyakuList: List<HomeSanyakuItem>,
    val latestTorikumiDay: Int = 0,
    val prevChampion: AllTimeYushoRow? = null
)

@Immutable
data class SyncHistoryEntry(
    val id: String,
    val timestampMs: Long,
    val kind: String, // "patch" | "live" | "banzuke" | "awards" | "images" | "base_db"
    val bashoId: String? = null,
    val title: String,
    val details: List<String> = emptyList()
)

@Immutable
data class LastSyncCheckSummary(
    val checkedAtMs: Long = 0L,
    val hadChanges: Boolean = false,
    val statusMessage: String = "",
    val outcomeKind: String = ""
)

@Immutable
data class DbOverviewStats(
    val dbSizeMb: Double,
    val imagesSizeMb: Double = 0.0,
    val imageFileCount: Int,
    val earliestBashoId: String? = null,
    val latestBashoId: String?,
    val earliestTorikumiBashoId: String? = null,
    val latestTorikumiBashoId: String? = null,
    val latestTorikumiDay: Int = 0,
    val totalBasho: Int,
    val totalRikishi: Int,
    val activeRikishiCount: Int = 0,
    val photoRikishiCount: Int = 0,
    val tegataCount: Int = 0,
    val totalBanzuke: Int,
    val totalTorikumi: Int,
    val totalHeya: Int = 0,
    val totalHeyaStaff: Int = 0,
    val totalYusho: Int = 0,
    val totalSansho: Int = 0,
    val totalKimarite: Int = 0,
    val totalYokozuna: Int = 0,
    val totalOzeki: Int = 0,
    val totalMeasurements: Int = 0,
    val totalShikonaHistory: Int = 0,
    val appliedPatchCount: Int = 0,
    val lastPatchId: String?,
    val lastPatchUpdatedAt: String? = null,
    val lastLiveSyncAt: String?,
    val dbBuiltAt: String? = null,
    val fallbackHistory: List<SyncHistoryEntry> = emptyList()
)

@Immutable
data class SyncProgress(
    val busy: Boolean = false,
    val message: String = "",
    val fraction: Float? = null
)

enum class BootstrapStage {
    Checking,
    DownloadingDb,
    VerifyingDb,
    ExtractingDb,
    ValidatingDb,
    DownloadingImages,
    VerifyingImages,
    ExtractingImages,
    Paused,
    Ready
}

@Immutable
data class BootstrapProgress(
    val stage: BootstrapStage = BootstrapStage.Checking,
    val message: String = "データ情報を確認中...",
    val fraction: Float? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val detailCount: Int = 0,
    val detailTotal: Int = 0
)

@Immutable
data class CloudPatchResult(
    val appliedCount: Int,
    val message: String
) {
    val changed: Boolean get() = appliedCount > 0
}

@Immutable
data class LiveRefreshResult(
    val bashoId: String,
    val dayParam: Int,
    val upsertedCount: Int,
    val message: String,
    val patchAppliedCount: Int = 0,
    val liveChecked: Boolean = true,
    val liveChanged: Boolean = false,
    val insertedNewBasho: Boolean = false,
    val banzukeUpdatedBashoId: String? = null,
    val awardsUpdated: Boolean = false,
    val rikishiInserted: Boolean = false,
    val healedImagesCount: Int = 0,
    val cloudWarning: String? = null,
    val cloudChecked: Boolean = true
) {
    val changed: Boolean get() =
        liveChanged || patchAppliedCount > 0 || !banzukeUpdatedBashoId.isNullOrBlank() || awardsUpdated || healedImagesCount > 0
}

object DivisionNames {
    val ALL = listOf(
        1 to "幕内",
        2 to "十両",
        3 to "幕下",
        4 to "三段目",
        5 to "序二段",
        6 to "序ノ口",
        7 to "前相撲",
        8 to "番付外"
    )
    val TORIKUMI_DIVS = ALL.take(6)

    fun nameOf(code: Int): String = ALL.firstOrNull { it.first == code }?.second ?: "その他"
}
