package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.GrandSumoApp
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.BindTabReselectScrollToTop
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.RankOrnamentOverlay
import com.grandsumo.app.data.HomeSanyakuItem
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberScrollCaptureTarget
import com.grandsumo.app.ui.theme.LocalIsCapturing
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.resolveSumoRankTier
import com.grandsumo.app.ui.theme.styleForRankTier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val HOME_HERO_BRUSH = Brush.verticalGradient(listOf(SumoColors.Indigo, Color(0xFF1F335C)))
private val AWARD_STRIP_REGEX = Regex("[優同準技殊敢\\s]+")
private val HOME_SYNC_TIME_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.JAPAN)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    app: GrandSumoApp,
    db: SumoDatabase,
    onOpenLatestBanzukeTab: (String) -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenHeyaList: () -> Unit,
    onOpenKimariteList: () -> Unit,
    onOpenRekidai: () -> Unit,
    onOpenYushoSansho: (Int) -> Unit,
    onOpenDataSync: () -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val layout = LocalSumoWindowLayout.current
    val initDigest = remember { db.peekHomeDigest() }
    var digestsByKey by remember {
        mutableStateOf<Map<String, com.grandsumo.app.data.HomeBashoDigest>>(if (initDigest != null) mapOf(initDigest.basho.bashoId to initDigest) else emptyMap())
    }
    var digestKey by remember { mutableStateOf(initDigest?.basho?.bashoId ?: "loading") }

    LaunchedEffect(dataRevision) {
        val latest = db.getLatestBashoId()
        if (!latest.isNullOrBlank()) {
            val loaded = db.peekHomeDigest(latest) ?: db.getHomeBashoDigest(latest)
            if (loaded != null) {
                val keepPrev = digestKey.takeIf { it != "loading" && it != latest }
                digestsByKey = buildMap(2) {
                    if (keepPrev != null) digestsByKey[keepPrev]?.let { put(keepPrev, it) }
                    put(latest, loaded)
                }
                digestKey = latest
            }
        }
    }

    val isCapturing = LocalIsCapturing.current
    val captureScrollState = rememberScrollState()
    val leftPaneScrollState = rememberScrollState()
    val rightPaneScrollState = rememberScrollState()
    BindTabReselectScrollToTop(captureScrollState)
    BindTabReselectScrollToTop(leftPaneScrollState)
    BindTabReselectScrollToTop(rightPaneScrollState)
    val homeCaptureTarget = rememberScrollCaptureTarget(captureScrollState, "ホーム")
    val useTwoPaneDashboard = layout.contentWidthDp >= 740.dp
    val hPad = layout.horizontalPadding

    // Reusable Latest Basho Live Digest Card (opaque root + key-only AnimatedContent -> zero washout & zero same-basho flash)
    val bashoDigestCard: @Composable (Boolean) -> Unit = { darkSurface ->
        val opaqueTranslucentBg = Color(0xFF283A61)
        AnimatedContent(
            targetState = digestKey,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            label = "homeDigestCard"
        ) { key ->
        val d = digestsByKey[key]
        if (d == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .then(
                        if (darkSurface) {
                            Modifier.background(HOME_HERO_BRUSH)
                        } else {
                            Modifier.background(opaqueTranslucentBg)
                        }
                    )
                    .border(1.dp, SumoColors.Gold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            )
        } else {
            val lb = d.basho
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .then(
                        if (darkSurface) {
                            Modifier.background(HOME_HERO_BRUSH)
                        } else {
                            Modifier.background(opaqueTranslucentBg)
                        }
                    )
                    .border(1.dp, SumoColors.Gold.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(SumoColors.Gold)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        val badgeLabel = when {
                            d.makuuchiChampion != null -> "最新本場所"
                            d.latestTorikumiDay > 0 -> "開催中・${d.latestTorikumiDay}日目"
                            else -> "新番付発表"
                        }
                        Text(badgeLabel, color = SumoColors.Indigo, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    if (!lb.dateRangeJp.isNullOrBlank()) {
                        Text(lb.dateRangeJp, color = Color.White.copy(alpha = 0.78f), fontSize = 10.5.sp)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onOpenLatestBanzukeTab(lb.bashoId) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(
                        lb.nameJp,
                        color = Color.White,
                        fontSize = if (layout.isTabletOrWide) 19.sp else 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (!lb.venueJp.isNullOrBlank()) {
                        Text(
                            lb.venueJp,
                            color = Color.White.copy(alpha = 0.76f),
                            fontSize = 10.5.sp,
                            modifier = Modifier.padding(start = 8.dp, bottom = 1.dp)
                        )
                    }
                }

                val champ = d.makuuchiChampion
                if (champ != null) {
                    val ch = champ
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .let { m -> if (ch.rikishiId != null) m.clickable { onOpenRikishi(ch.rikishiId) } else m }
                            .padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        LocalSumoImage(
                            db = db,
                            localPath = d.championThumbPath,
                            contentDescription = ch.shikona,
                            modifier = Modifier
                                .width(40.dp)
                                .height(50.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.2.dp, SumoColors.Gold, RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = ch.shikona
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                "幕内最高優勝${ch.countNote?.let { "（$it）" } ?: ""}",
                                fontSize = 10.sp,
                                color = SumoColors.Gold,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "${ch.rankJp ?: ""} ${ch.shikona}".trim(),
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                        if (!ch.recordRaw.isNullOrBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.let { m ->
                                    if (ch.rikishiId != null) m.clickable { onOpenRikishiBasho(ch.rikishiId, lb.bashoId) } else m
                                }
                            ) {
                                if (ch.hasPlayoff) {
                                    Box(
                                        modifier = Modifier
                                            .height(26.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(SumoColors.Crimson)
                                            .padding(horizontal = 6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "決",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color.White,
                                            softWrap = false
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .height(26.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(SumoColors.Gold)
                                        .padding(horizontal = 9.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        ch.recordRaw,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SumoColors.Indigo,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Pre-basho (new banzuke published before Day 1) or mid-basho (champion not yet decided)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable { onOpenLatestBanzukeTab(lb.bashoId) }
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (d.latestTorikumiDay > 0) {
                                    "本場所開催中（${d.latestTorikumiDay}日目まで収録）"
                                } else {
                                    "新番付公開中・初日前の最新番付"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            d.prevChampion?.let { prev ->
                                val rec = prev.recordRaw?.let { "（$it）" } ?: ""
                                Text(
                                    text = "先場所優勝：${prev.shikona}$rec",
                                    fontSize = 10.5.sp,
                                    color = Color.White.copy(alpha = 0.78f)
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(SumoColors.Gold)
                                .padding(horizontal = 9.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "番付表 ›",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SumoColors.Indigo,
                                softWrap = false
                            )
                        }
                    }
                }

                if (d.sanshoWinners.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        d.sanshoWinners.forEach { s ->
                            val tag = when {
                                s.awardName.contains("殊勲") -> "殊"
                                s.awardName.contains("敢闘") -> "敢"
                                s.awardName.contains("技能") -> "技"
                                else -> "賞"
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .let { m -> if (s.rikishiId != null) m.clickable { onOpenRikishi(s.rikishiId) } else m }
                                    .padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(tag, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = SumoColors.Gold)
                                Text(s.shikona, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                    }
                }
            }
        }
        }
    }

    // Reusable Sanyaku Strip (opaque SumoColors.Page root + key-only AnimatedContent)
    val sanyakuSection: @Composable () -> Unit = {
        AnimatedContent(
            targetState = digestKey,
            transitionSpec = { sumoOpaqueCrossfade(185) },
            label = "homeSanyaku"
        ) { key ->
        val d = digestsByKey[key]
        Column(
            modifier = Modifier.fillMaxWidth().background(SumoColors.Page),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
        val sanyaku = d?.sanyakuList
        if (d == null) {
            HomeSectionTitle("今場所の三役")
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (layout.isTabletOrWide) 134.dp else 128.dp)
            )
        } else if (!sanyaku.isNullOrEmpty()) {
            val bashoId = d.basho.bashoId
            HomeSectionTitle("今場所の三役", "${sanyaku.size}名")
            val sanyakuCard: @Composable (HomeSanyakuItem, Modifier) -> Unit = { r, cardMod ->
                val rankStyle = remember(r.rankShortJp) {
                    styleForRankTier(resolveSumoRankTier(1, r.rankShortJp))
                }
                val cardShape = HOME_CARD_SHAPE_12
                Box(
                    modifier = cardMod
                        .clip(cardShape)
                        .background(rankStyle.cardBgBrush)
                        .border(rankStyle.cardBorderWidth, rankStyle.cardBorderColor, cardShape)
                        .clickable { onOpenRikishi(r.rikishiId) }
                ) {
                    RankOrnamentOverlay(
                        style = rankStyle,
                        modifier = Modifier.matchParentSize(),
                        compact = true
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp, horizontal = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        LocalSumoImage(
                            db = db,
                            localPath = r.thumbLocalPath,
                            contentDescription = r.shikona,
                            modifier = Modifier
                                .width(if (layout.isTabletOrWide) 48.dp else 44.dp)
                                .height(if (layout.isTabletOrWide) 60.dp else 55.dp)
                                .clip(HOME_CARD_SHAPE_8)
                                .border(rankStyle.portraitBorderWidth, rankStyle.portraitBorderColor, HOME_CARD_SHAPE_8),
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = r.shikona
                        )
                        Text(
                            r.rankShortJp,
                            fontSize = if (r.rankShortJp.length >= 5) 9.sp else 10.sp,
                            color = rankStyle.rankLabelColor,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        val shortSanyaku = remember(r.shikona) { r.shikona.substringBefore(" ") }
                        Text(
                            shortSanyaku,
                            fontSize = when {
                                shortSanyaku.length >= 6 -> 10.5.sp
                                shortSanyaku.length == 5 -> 11.5.sp
                                else -> 12.5.sp
                            },
                            fontWeight = FontWeight.Bold,
                            color = SumoColors.Heading,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!r.recordRaw.isNullOrBlank()) {
                            val cleanRec = remember(r.recordRaw) { r.recordRaw.replace(AWARD_STRIP_REGEX, "") }
                            Text(
                                cleanRec,
                                fontSize = 10.5.sp,
                                color = SumoColors.Link,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(HOME_CARD_SHAPE_4)
                                    .clickable { onOpenRikishiBasho(r.rikishiId, bashoId) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            if (isCapturing) {
                // During screenshot capture: expand Sanyaku into a balanced multi-row grid so every wrestler is visible
                val sanyakuCols = when {
                    layout.contentWidthDp >= 720.dp -> 6
                    layout.contentWidthDp >= 560.dp -> 5
                    else -> 4
                }
                val sanyakuRows = remember(sanyaku, sanyakuCols) { sanyaku.chunked(sanyakuCols) }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    sanyakuRows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowItems.forEach { r ->
                                sanyakuCard(r, Modifier.weight(1f))
                            }
                            repeat(sanyakuCols - rowItems.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    sanyaku.forEach { r ->
                        sanyakuCard(r, Modifier.width(if (layout.isTabletOrWide) 94.dp else 86.dp))
                    }
                }
            }
        }
        }
        }
    }

    // Reusable 6-card Archive Grid (2x3 on phone & two-pane landscape; 3x2 on portrait tablet)
    val archiveGrid: @Composable (Boolean, Boolean) -> Unit = { fillVertically, threeColumns ->
        val cardFill = if (fillVertically) Modifier.fillMaxHeight() else Modifier.heightIn(min = 66.dp)
        Column(
            modifier = if (fillVertically) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val rowModifier = if (fillVertically) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth().heightIn(min = 66.dp)
            if (threeColumns) {
                Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModernMenuCard("優", "歴代優勝", "1757年〜・全6段", SumoColors.Gold, Modifier.weight(1f).then(cardFill)) { onOpenYushoSansho(0) }
                    ModernMenuCard("賞", "歴代三賞", "殊勲・敢闘・技能", Color(0xFF8B5E3C), Modifier.weight(1f).then(cardFill)) { onOpenYushoSansho(1) }
                    ModernMenuCard("横", "歴代力士", "横綱大関・10段位", SumoColors.IndigoMid, Modifier.weight(1f).then(cardFill), onOpenRekidai)
                }
                Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModernMenuCard("屋", "相撲部屋", "部屋一覧・協会員", Color(0xFF2B6CB0), Modifier.weight(1f).then(cardFill), onOpenHeyaList)
                    ModernMenuCard("技", "決まり手", "公式図鑑・解説", Color(0xFF6B46C1), Modifier.weight(1f).then(cardFill), onOpenKimariteList)
                    ModernMenuCard("庫", "収録データ", "件数・更新履歴", SumoColors.RefreshGreen, Modifier.weight(1f).then(cardFill), onOpenDataSync)
                }
            } else {
                Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModernMenuCard("優", "歴代優勝", "1757年〜・全6段", SumoColors.Gold, Modifier.weight(1f).then(cardFill)) { onOpenYushoSansho(0) }
                    ModernMenuCard("賞", "歴代三賞", "殊勲・敢闘・技能", Color(0xFF8B5E3C), Modifier.weight(1f).then(cardFill)) { onOpenYushoSansho(1) }
                }
                Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModernMenuCard("横", "歴代力士", "横綱大関・10段位", SumoColors.IndigoMid, Modifier.weight(1f).then(cardFill), onOpenRekidai)
                    ModernMenuCard("屋", "相撲部屋", "部屋一覧・協会員", Color(0xFF2B6CB0), Modifier.weight(1f).then(cardFill), onOpenHeyaList)
                }
                Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModernMenuCard("技", "決まり手", "公式図鑑・解説", Color(0xFF6B46C1), Modifier.weight(1f).then(cardFill), onOpenKimariteList)
                    ModernMenuCard("庫", "収録データ", "件数・更新履歴", SumoColors.RefreshGreen, Modifier.weight(1f).then(cardFill), onOpenDataSync)
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        // Editorial Deep-Indigo Header Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(HOME_HERO_BRUSH)
                .statusBarsPadding()
                .then(
                    if (!layout.useNavigationRail) {
                        Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    } else Modifier
                )
                .padding(
                    start = hPad,
                    end = hPad,
                    top = if (layout.isShortHeight) 6.dp else 8.dp,
                    bottom = if (useTwoPaneDashboard) 10.dp else 12.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = if (useTwoPaneDashboard) 1180.dp else 780.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "大相撲大鑑",
                        color = Color.White,
                        fontSize = if (layout.isShortHeight) 19.sp else 21.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    HomeSyncControls(app = app)
                }
                if (!useTwoPaneDashboard || isCapturing) {
                    bashoDigestCard(false)
                }
            }
        }

        if (useTwoPaneDashboard && !isCapturing) {
            // Wide Tablet Landscape (Redmi K Pad landscape / 11"-13" tablets) & Landscape Phone Dashboard
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.TopCenter
            ) {
                val tightHeight = maxHeight < 420.dp
                Row(
                    modifier = Modifier
                        .widthIn(max = 1180.dp)
                        .fillMaxSize()
                        .padding(horizontal = hPad, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.47f)
                            .fillMaxHeight()
                            .verticalScroll(leftPaneScrollState),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        bashoDigestCard(true)
                        sanyakuSection()
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.53f)
                            .fillMaxHeight()
                            .let { if (tightHeight) it.verticalScroll(rightPaneScrollState) else it },
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HomeSectionTitle("図鑑・アーカイブ")
                        Box(modifier = if (tightHeight) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
                            archiveGrid(!tightHeight, false)
                        }
                    }
                }
            }
        } else {
            // Portrait Phone (Xiaomi 14) & Portrait 8.8" Tablet (Redmi K Pad portrait)
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.TopCenter
            ) {
                val needsScroll = maxHeight < 390.dp || isCapturing
                val useThreeColPortrait = layout.contentWidthDp >= 600.dp
                Column(
                    modifier = Modifier
                        .widthIn(max = if (useTwoPaneDashboard) 1180.dp else 780.dp)
                        .fillMaxSize()
                        .captureViewport(homeCaptureTarget)
                        .let { if (needsScroll) it.verticalScroll(captureScrollState) else it }
                        .padding(horizontal = hPad, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(if (useThreeColPortrait) 12.dp else 8.dp)
                ) {
                    sanyakuSection()
                    HomeSectionTitle("図鑑・アーカイブ")
                    Box(modifier = if (needsScroll) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
                        archiveGrid(!needsScroll, useThreeColPortrait)
                    }
                    if (isCapturing) {
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
    }
}

private val HOME_CARD_SHAPE_12 = RoundedCornerShape(12.dp)
private val HOME_CARD_SHAPE_8 = RoundedCornerShape(8.dp)
private val HOME_CARD_SHAPE_4 = RoundedCornerShape(4.dp)
private val HOME_PILL_SHAPE_18 = RoundedCornerShape(18.dp)

@Composable
private fun HomeSyncControls(app: GrandSumoApp) {
    val syncState by app.syncState.collectAsState()
    val busy = syncState.progress.busy
    val lastSyncLabel = remember(syncState.lastSyncEpochMs) {
        if (syncState.lastSyncEpochMs > 0L) {
            runCatching {
                "更新 " + Instant.ofEpochMilli(syncState.lastSyncEpochMs)
                    .atZone(ZoneId.systemDefault())
                    .format(HOME_SYNC_TIME_FMT)
            }.getOrNull()
        } else null
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (!lastSyncLabel.isNullOrBlank()) {
            Text(
                text = lastSyncLabel,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
                modifier = Modifier.widthIn(max = 128.dp)
            )
        }
        Row(
            modifier = Modifier
                .clip(HOME_PILL_SHAPE_18)
                .background(if (busy) Color.White.copy(alpha = 0.16f) else SumoColors.RefreshGreen)
                .border(0.8.dp, Color.White.copy(alpha = 0.25f), HOME_PILL_SHAPE_18)
                .clickable(enabled = !busy) { app.startUnifiedRefresh() }
                .padding(horizontal = 11.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.6.dp,
                    color = SumoColors.Gold
                )
                Text("更新中...", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, softWrap = false)
            } else {
                Text("最新取得", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, softWrap = false)
            }
        }
    }
}

@Composable
private fun HomeSectionTitle(title: String, trailing: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(SumoColors.Gold)
            )
            Text(title, color = SumoColors.Heading, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        if (!trailing.isNullOrBlank()) {
            Text(trailing, color = SumoColors.MutedText, fontSize = 11.sp)
        }
    }
}

@Composable
private fun ModernMenuCard(
    badgeKanji: String,
    title: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(SumoColors.CardBg)
            .border(1.dp, SumoColors.TableBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Text(badgeKanji, color = accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                fontSize = 11.sp,
                color = SumoColors.MutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
