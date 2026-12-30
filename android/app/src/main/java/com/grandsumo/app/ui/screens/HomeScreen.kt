package com.grandsumo.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.GrandSumoApp
import com.grandsumo.app.SyncFeedbackKind
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.ArchiveDbIconGlyph
import com.grandsumo.app.ui.components.AwardMarkBadge
import com.grandsumo.app.ui.components.BindTabReselectScrollToTop
import com.grandsumo.app.ui.components.CheckIconGlyph
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.HeyaDojoIconGlyph
import com.grandsumo.app.ui.components.KimariteGunbaiIconGlyph
import com.grandsumo.app.ui.components.RecordsIconGlyph
import com.grandsumo.app.ui.components.RekidaiRikishiIconGlyph
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SumoTabularTextStyle
import com.grandsumo.app.ui.components.SumoTightTextStyle
import com.grandsumo.app.ui.components.YushoCupIconGlyph
import com.grandsumo.app.ui.components.cleanRecordRaw
import com.grandsumo.app.ui.components.denseFontDamp
import com.grandsumo.app.ui.components.sumoOpaqueCrossfade
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.RankOrnamentOverlay
import com.grandsumo.app.data.HomeSanyakuItem
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberScrollCaptureTarget
import com.grandsumo.app.ui.theme.LocalIsCapturing
import com.grandsumo.app.ui.theme.SumoBorders
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.SumoShapes
import com.grandsumo.app.ui.theme.resolveSumoRankTier
import com.grandsumo.app.ui.theme.styleForRankTier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val HOME_HERO_BRUSH = Brush.verticalGradient(listOf(SumoColors.Indigo, SumoColors.HeroGradientEnd))
private val HOME_SYNC_TIME_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.JAPAN)
private val HOME_SYNC_TIME_SHORT_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM/dd HH:mm", Locale.JAPAN)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    app: GrandSumoApp,
    db: SumoDatabase,
    onOpenLatestBanzukeTab: (String) -> Unit,
    onOpenLatestTorikumiTab: (String, Int) -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenHeyaList: () -> Unit,
    onOpenKimariteList: () -> Unit,
    onOpenRekidai: () -> Unit,
    onOpenYushoSansho: (Int) -> Unit,
    onOpenRecords: () -> Unit,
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
    val useTwoPaneDashboard = layout.contentWidthDp >= 740.dp && layout.widthDp > layout.heightDp
    val hPad = layout.horizontalPadding

    // Reusable Latest Basho Live Digest Card (opaque root + key-only AnimatedContent -> zero washout & zero same-basho flash)
    val bashoDigestCard: @Composable (Boolean) -> Unit = { darkSurface ->
        val opaqueTranslucentBg = SumoColors.HeroCardBg
        val digestFontScale = LocalDensity.current.fontScale
        val digestDamp = denseFontDamp(digestFontScale, targetMaxScale = 1.25f, minFloor = 0.60f)
        val narrowDigest = layout.contentWidthDp < 380.dp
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
                    .border(SumoBorders.Standard, SumoColors.Gold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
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
                    .border(SumoBorders.Standard, SumoColors.Gold.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(SumoColors.Gold)
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val badgeLabel = when {
                            d.makuuchiChampion != null -> "最新本場所"
                            d.latestTorikumiDay > 0 -> "開催中・${d.latestTorikumiDay}日目"
                            else -> "新番付発表"
                        }
                        Text(
                            badgeLabel,
                            style = SumoTightTextStyle,
                            color = SumoColors.Indigo,
                            fontSize = (10f * digestDamp).sp,
                            lineHeight = (11.5f * digestDamp).sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    val metaRightText = remember(lb.dateRangeJp, lb.venueJp, narrowDigest) {
                        if (narrowDigest && !lb.venueJp.isNullOrBlank()) {
                            listOfNotNull(lb.dateRangeJp?.takeIf { it.isNotBlank() }, lb.venueJp).joinToString(" · ")
                        } else {
                            lb.dateRangeJp.orEmpty()
                        }
                    }
                    if (metaRightText.isNotBlank()) {
                        Text(
                            metaRightText,
                            style = SumoTabularTextStyle,
                            color = Color.White.copy(alpha = 0.80f),
                            fontSize = (10.5f * digestDamp).sp,
                            lineHeight = (12.5f * digestDamp).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.End,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onOpenLatestBanzukeTab(lb.bashoId) },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val baseNameSp = if (layout.isTabletOrWide) 19f else 18f
                    Text(
                        lb.nameJp,
                        style = SumoTightTextStyle,
                        color = Color.White,
                        fontSize = (baseNameSp * digestDamp).sp,
                        lineHeight = ((baseNameSp + 3f) * digestDamp).sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (!narrowDigest && !lb.venueJp.isNullOrBlank()) {
                        Text(
                            lb.venueJp,
                            style = SumoTightTextStyle,
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = (10.5f * digestDamp).sp,
                            lineHeight = (13f * digestDamp).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 160.dp)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            "番付",
                            style = SumoTightTextStyle,
                            color = SumoColors.GoldSubtleText,
                            fontSize = (10.5f * digestDamp).sp,
                            lineHeight = (13f * digestDamp).sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                        ChevronGlyph(isLeft = false, color = SumoColors.GoldSubtleText, size = 8.5.dp)
                    }
                }

                val champ = d.makuuchiChampion
                if (champ != null) {
                    val ch = champ
                    val cleanChampRec = remember(ch.recordRaw) { cleanRecordRaw(ch.recordRaw) }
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
                                .clip(SumoShapes.Sm)
                                .border(1.2.dp, SumoColors.Gold, SumoShapes.Sm),
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = ch.shikona,
                            maxDecodePx = 180
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "幕内最高優勝${ch.countNote?.let { "（$it）" } ?: ""}",
                                style = SumoTightTextStyle,
                                fontSize = (10f * digestDamp).sp,
                                lineHeight = (12.5f * digestDamp).sp,
                                color = SumoColors.GoldSubtleText,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${ch.rankJp ?: ""} ${ch.shikona}".trim(),
                                style = SumoTightTextStyle,
                                fontSize = (15.5f * digestDamp).sp,
                                lineHeight = (18.5f * digestDamp).sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!cleanChampRec.isNullOrBlank()) {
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
                                            .heightIn(min = 24.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(SumoColors.Crimson)
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "決",
                                            style = SumoTightTextStyle,
                                            fontSize = (10.5f * digestDamp).sp,
                                            lineHeight = (11.5f * digestDamp).sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color.White,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = 24.dp)
                                        .clip(SumoShapes.Sm)
                                        .background(SumoColors.Gold)
                                        .padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        cleanChampRec,
                                        style = SumoTabularTextStyle,
                                        fontSize = (12f * digestDamp).sp,
                                        lineHeight = (13.5f * digestDamp).sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SumoColors.Indigo,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    if (ch.rikishiId != null) {
                                        ChevronGlyph(isLeft = false, color = SumoColors.Indigo.copy(alpha = 0.78f), size = 8.dp)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Pre-basho (new banzuke published before Day 1) or mid-basho (champion not yet decided)
                    val isLiveBasho = d.latestTorikumiDay > 0
                    val ctaAction = {
                        if (isLiveBasho) onOpenLatestTorikumiTab(lb.bashoId, d.latestTorikumiDay)
                        else onOpenLatestBanzukeTab(lb.bashoId)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(onClick = ctaAction)
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            val prev = d.prevChampion
                            if (prev != null) {
                                val cleanPrevRec = remember(prev.recordRaw) { cleanRecordRaw(prev.recordRaw) }
                                val rec = cleanPrevRec?.let { "（$it）" } ?: ""
                                Text(
                                    text = "先場所優勝：${prev.shikona}$rec",
                                    style = SumoTabularTextStyle,
                                    fontSize = (12f * digestDamp).sp,
                                    lineHeight = (15f * digestDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isLiveBasho) "${d.latestTorikumiDay}日目まで取組収録済" else "初日前の最新番付を公開中",
                                    style = SumoTightTextStyle,
                                    fontSize = (10.5f * digestDamp).sp,
                                    lineHeight = (13f * digestDamp).sp,
                                    color = Color.White.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Text(
                                    text = if (isLiveBasho) "${d.latestTorikumiDay}日目まで取組収録済" else "初日前の最新番付を公開中",
                                    style = SumoTightTextStyle,
                                    fontSize = (12f * digestDamp).sp,
                                    lineHeight = (15f * digestDamp).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(SumoColors.Gold)
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = if (isLiveBasho) "${d.latestTorikumiDay}日目取組" else "番付表",
                                style = SumoTightTextStyle,
                                fontSize = (11f * digestDamp).sp,
                                lineHeight = (12.5f * digestDamp).sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SumoColors.Indigo,
                                maxLines = 1,
                                softWrap = false
                            )
                            ChevronGlyph(isLeft = false, color = SumoColors.Indigo, size = 9.dp)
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
                            val tagChar = when {
                                s.awardName.contains("殊勲") -> '殊'
                                s.awardName.contains("敢闘") -> '敢'
                                s.awardName.contains("技能") -> '技'
                                else -> '賞'
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .let { m -> if (s.rikishiId != null) m.clickable { onOpenRikishi(s.rikishiId) } else m }
                                    .padding(horizontal = 6.dp, vertical = 3.5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                AwardMarkBadge(mark = tagChar, size = 15.dp, fontSize = 8.5.sp)
                                Text(
                                    s.shikona,
                                    style = SumoTightTextStyle,
                                    fontSize = (11f * digestDamp).sp,
                                    lineHeight = (12.5f * digestDamp).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    maxLines = 1,
                                    softWrap = false
                                )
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
        val rawSanyakuFontScale = LocalDensity.current.fontScale
        val sanyakuFontScale = rawSanyakuFontScale.coerceIn(1f, 1.16f)
        val sanyakuTextDamp = denseFontDamp(rawSanyakuFontScale, targetMaxScale = 1.16f, minFloor = 0.58f)
        if (d == null) {
            HomeSectionTitle("今場所の三役")
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(((if (layout.isTabletOrWide) 134f else 128f) * sanyakuFontScale).dp)
            )
        } else if (!sanyaku.isNullOrEmpty()) {
            val bashoId = d.basho.bashoId
            val anySanyakuRecord = remember(sanyaku) { sanyaku.any { !it.recordRaw.isNullOrBlank() } }
            HomeSectionTitle("今場所の三役", "${sanyaku.size}名")
            val sanyakuCard: @Composable (HomeSanyakuItem, Modifier) -> Unit = { r, cardMod ->
                val rankStyle = remember(r.rankShortJp) {
                    styleForRankTier(resolveSumoRankTier(1, r.rankShortJp))
                }
                val cardShape = SumoShapes.Md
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
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LocalSumoImage(
                            db = db,
                            localPath = r.thumbLocalPath,
                            contentDescription = r.shikona,
                            modifier = Modifier
                                .width(if (layout.isTabletOrWide) 48.dp else 44.dp)
                                .height(if (layout.isTabletOrWide) 60.dp else 55.dp)
                                .clip(SumoShapes.Sm)
                                .border(rankStyle.portraitBorderWidth, rankStyle.portraitBorderColor, SumoShapes.Sm),
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                            placeholderText = r.shikona,
                            maxDecodePx = 180
                        )
                        val rankFont = ((if (r.rankShortJp.length >= 5) 9f else 10f) * sanyakuTextDamp).sp
                        Box(modifier = Modifier.heightIn(min = 12.dp), contentAlignment = Alignment.Center) {
                            Text(
                                r.rankShortJp,
                                style = SumoTightTextStyle,
                                fontSize = rankFont,
                                lineHeight = (rankFont.value + 2f).sp,
                                color = rankStyle.rankLabelColor,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val shortSanyaku = remember(r.shikona) { r.shikona.substringBefore(" ") }
                        val sanyakuBaseSp = when {
                            shortSanyaku.length >= 6 -> 10.5f
                            shortSanyaku.length == 5 -> 11.5f
                            else -> 12.5f
                        }
                        val sanyakuFont = (sanyakuBaseSp * sanyakuTextDamp).sp
                        Box(modifier = Modifier.heightIn(min = 15.dp), contentAlignment = Alignment.Center) {
                            Text(
                                shortSanyaku,
                                style = SumoTightTextStyle,
                                fontSize = sanyakuFont,
                                lineHeight = (sanyakuFont.value + 2.5f).sp,
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Heading,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (anySanyakuRecord) {
                            val cleanRec = remember(r.recordRaw) { cleanRecordRaw(r.recordRaw) }
                            val recFont = (10.5f * sanyakuTextDamp).sp
                            if (!cleanRec.isNullOrBlank()) {
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 18.dp)
                                        .clip(SumoShapes.Xs)
                                        .clickable { onOpenRikishiBasho(r.rikishiId, bashoId) }
                                        .padding(horizontal = 5.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        cleanRec,
                                        style = SumoTabularTextStyle,
                                        fontSize = recFont,
                                        lineHeight = (recFont.value + 2f).sp,
                                        color = SumoColors.Link,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 18.dp)
                                        .padding(vertical = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        " ",
                                        style = SumoTightTextStyle,
                                        fontSize = recFont,
                                        lineHeight = (recFont.value + 2f).sp,
                                        color = Color.Transparent,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isCapturing) {
                // During screenshot capture: expand Sanyaku into a balanced multi-row grid so every wrestler is visible
                val sanyakuCols = when {
                    layout.contentWidthDp >= 720.dp -> 6
                    layout.contentWidthDp >= 560.dp -> 5
                    layout.contentWidthDp < 400.dp || rawSanyakuFontScale > 1.15f -> 3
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
                val sanyakuScroll = rememberScrollState()
                val sanyakuScope = rememberCoroutineScope()
                val cardWidthDp = ((if (layout.isTabletOrWide) 94f else 86f) * sanyakuFontScale).dp
                val scrollStepPx = with(LocalDensity.current) { ((cardWidthDp + 8.dp) * 2).roundToPx() }
                val canScrollLeft by remember(sanyakuScroll) {
                    derivedStateOf { sanyakuScroll.value > 4 }
                }
                val canScrollRight by remember(sanyakuScroll) {
                    derivedStateOf {
                        sanyakuScroll.maxValue in 5 until Int.MAX_VALUE &&
                            sanyakuScroll.value < sanyakuScroll.maxValue - 4
                    }
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawWithContent {
                                drawContent()
                                val fadeW = 28.dp.toPx()
                                if (canScrollLeft) {
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = listOf(SumoColors.Page, SumoColors.Page.copy(alpha = 0f)),
                                            startX = 0f,
                                            endX = fadeW
                                        ),
                                        topLeft = Offset.Zero,
                                        size = Size(fadeW, size.height)
                                    )
                                }
                                if (canScrollRight) {
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            colors = listOf(SumoColors.Page.copy(alpha = 0f), SumoColors.Page),
                                            startX = size.width - fadeW,
                                            endX = size.width
                                        ),
                                        topLeft = Offset(size.width - fadeW, 0f),
                                        size = Size(fadeW, size.height)
                                    )
                                }
                            }
                            .horizontalScroll(sanyakuScroll),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        sanyaku.forEach { r ->
                            sanyakuCard(r, Modifier.width(cardWidthDp))
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = canScrollLeft,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(150)),
                        modifier = Modifier.align(Alignment.CenterStart)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 38.dp, height = 44.dp)
                                .clickable(
                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                    indication = null
                                ) {
                                    sanyakuScope.launch {
                                        sanyakuScroll.animateScrollTo(
                                            (sanyakuScroll.value - scrollStepPx).coerceAtLeast(0)
                                        )
                                    }
                                }
                                .padding(start = 2.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .shadow(3.dp, CircleShape, clip = false)
                                    .clip(CircleShape)
                                    .background(SumoColors.CardBg.copy(alpha = 0.94f))
                                    .border(SumoBorders.Thin, SumoColors.TableBorder, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                ChevronGlyph(isLeft = true, color = SumoColors.Indigo, size = 10.dp)
                            }
                        }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = canScrollRight,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(150)),
                        modifier = Modifier.align(Alignment.CenterEnd)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 38.dp, height = 44.dp)
                                .clickable(
                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                    indication = null
                                ) {
                                    sanyakuScope.launch {
                                        sanyakuScroll.animateScrollTo(
                                            (sanyakuScroll.value + scrollStepPx).coerceAtMost(sanyakuScroll.maxValue)
                                        )
                                    }
                                }
                                .padding(end = 2.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .shadow(3.dp, CircleShape, clip = false)
                                    .clip(CircleShape)
                                    .background(SumoColors.CardBg.copy(alpha = 0.94f))
                                    .border(SumoBorders.Thin, SumoColors.TableBorder, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                ChevronGlyph(isLeft = false, color = SumoColors.Indigo, size = 10.dp)
                            }
                        }
                    }
                }
            }
        }
        }
        }
    }

    // Reusable 6-card Archive Grid (2x3 bento layout filling the remaining viewport cleanly
    // with zero dead bottom gap on phones, portrait tablets, and landscape two-pane dashboards)
    val archiveGrid: @Composable (Boolean, Boolean) -> Unit = { fillVertically, compactTwoPane ->
        val cardFill = if (fillVertically) Modifier.fillMaxHeight() else Modifier.heightIn(min = 72.dp)
        val gridGap = if (layout.isTabletOrWide && !compactTwoPane) 10.dp else 9.dp
        val capTallTabletRow = fillVertically && layout.isTabletOrWide && !compactTwoPane && layout.heightDp >= 1000.dp
        Column(
            modifier = if (fillVertically) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(gridGap)
        ) {
            val rowModifier = when {
                capTallTabletRow -> Modifier.weight(1f).heightIn(max = 124.dp).fillMaxWidth()
                fillVertically -> Modifier.weight(1f).fillMaxWidth()
                else -> Modifier.fillMaxWidth().heightIn(min = 72.dp)
            }
            Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(gridGap)) {
                ModernMenuCard({ c, m -> YushoCupIconGlyph(c, m) }, "優勝・三賞", "各段優勝・三賞", SumoColors.Gold, Modifier.weight(1f).then(cardFill), compactTwoPane) { onOpenYushoSansho(0) }
                ModernMenuCard({ c, m -> RecordsIconGlyph(c, m) }, "歴代記録", "12部門通算ランク", SumoColors.Bronze, Modifier.weight(1f).then(cardFill), compactTwoPane, onOpenRecords)
            }
            Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(gridGap)) {
                ModernMenuCard({ c, m -> RekidaiRikishiIconGlyph(c, m) }, "横綱・大関", "公式図鑑・在位歴", SumoColors.IndigoMid, Modifier.weight(1f).then(cardFill), compactTwoPane, onOpenRekidai)
                ModernMenuCard({ c, m -> HeyaDojoIconGlyph(c, m) }, "相撲部屋", "全部屋・協会員", SumoColors.Info, Modifier.weight(1f).then(cardFill), compactTwoPane, onOpenHeyaList)
            }
            Row(modifier = rowModifier, horizontalArrangement = Arrangement.spacedBy(gridGap)) {
                ModernMenuCard({ c, m -> KimariteGunbaiIconGlyph(c, m) }, "決まり手", "公式82手・解説", SumoColors.Purple, Modifier.weight(1f).then(cardFill), compactTwoPane, onOpenKimariteList)
                ModernMenuCard({ c, m -> ArchiveDbIconGlyph(c, m) }, "収録データ", "収録規模・更新履歴", SumoColors.RefreshGreen, Modifier.weight(1f).then(cardFill), compactTwoPane, onOpenDataSync)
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
                    val compactTitle = layout.contentWidthDp < 380.dp
                    val hdrFontScale = LocalDensity.current.fontScale
                    val hdrDamp = denseFontDamp(hdrFontScale, targetMaxScale = 1.25f, minFloor = 0.60f)
                    val baseTitleSp = when {
                        layout.isShortHeight -> 19f
                        compactTitle -> 19.5f
                        else -> 21f
                    }
                    Text(
                        "大相撲大鑑",
                        style = SumoTightTextStyle,
                        color = Color.White,
                        fontSize = (baseTitleSp * hdrDamp).sp,
                        lineHeight = (24f * hdrDamp).sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = if (compactTitle || hdrFontScale > 1.2f) 0.4.sp else 1.2.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    HomeSyncControls(
                        app = app,
                        onOpenLatestTorikumi = onOpenLatestTorikumiTab,
                        onOpenLatestBanzuke = onOpenLatestBanzukeTab,
                        onOpenDataSync = onOpenDataSync
                    )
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
                        HomeSectionTitle("図鑑・記録")
                        Box(modifier = if (tightHeight) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
                            archiveGrid(!tightHeight, layout.contentWidthDp < 980.dp)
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
                val portraitFontScale = LocalDensity.current.fontScale
                val minPortraitBodyH = when {
                    portraitFontScale > 1.45f -> 580.dp
                    portraitFontScale > 1.12f -> 520.dp
                    else -> 468.dp
                }
                val needsScroll = maxHeight < minPortraitBodyH || isCapturing
                Column(
                    modifier = Modifier
                        .widthIn(max = if (useTwoPaneDashboard) 1180.dp else 780.dp)
                        .fillMaxSize()
                        .captureViewport(homeCaptureTarget)
                        .let { if (needsScroll) it.verticalScroll(captureScrollState) else it }
                        .padding(horizontal = hPad, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(if (layout.isTabletOrWide) 12.dp else 10.dp)
                ) {
                    sanyakuSection()
                    HomeSectionTitle("図鑑・記録")
                    Box(modifier = if (needsScroll) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
                        archiveGrid(!needsScroll, false)
                    }
                    if (isCapturing) {
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
    }
}

private val HOME_PILL_SHAPE_18 = RoundedCornerShape(18.dp)

private class RefHolder<T>(var value: T)

private enum class HomeSyncBarMode { IDLE, BUSY, FEEDBACK }

@Composable
private fun HomeSyncControls(
    app: GrandSumoApp,
    onOpenLatestTorikumi: (String, Int) -> Unit,
    onOpenLatestBanzuke: (String) -> Unit,
    onOpenDataSync: () -> Unit
) {
    val layout = LocalSumoWindowLayout.current
    val isCapturing = LocalIsCapturing.current
    val compactTime = layout.contentWidthDp < 400.dp
    val syncFontScale = LocalDensity.current.fontScale
    val syncDamp = denseFontDamp(syncFontScale, targetMaxScale = 1.25f, minFloor = 0.60f)
    val syncState by app.syncState.collectAsState()
    val progress = syncState.progress
    val toast = syncState.statusToast
    val lastBusyProgress = remember { RefHolder(progress) }
    if (progress.busy) lastBusyProgress.value = progress
    val lastFeedbackToast = remember { RefHolder(toast) }
    if (toast != null) lastFeedbackToast.value = toast
    val mode = when {
        !isCapturing && progress.busy -> HomeSyncBarMode.BUSY
        !isCapturing && toast != null -> HomeSyncBarMode.FEEDBACK
        else -> HomeSyncBarMode.IDLE
    }
    val lastSyncLabel = remember(syncState.lastSyncEpochMs, syncState.lastCheckHadChanges, compactTime) {
        if (syncState.lastSyncEpochMs > 0L) {
            runCatching {
                val fmt = if (compactTime) HOME_SYNC_TIME_SHORT_FMT else HOME_SYNC_TIME_FMT
                val prefix = if (syncState.lastCheckHadChanges == true) "更新済 " else "確認済 "
                prefix + Instant.ofEpochMilli(syncState.lastSyncEpochMs)
                    .atZone(ZoneId.systemDefault())
                    .format(fmt)
            }.getOrNull()
        } else null
    }

    AnimatedContent(
        targetState = mode,
        transitionSpec = {
            fadeIn(tween(160)) togetherWith fadeOut(tween(140))
        },
        contentAlignment = Alignment.CenterEnd,
        label = "homeSyncControls"
    ) { curMode ->
        when (curMode) {
            HomeSyncBarMode.BUSY -> {
                val activeProg = if (progress.busy) progress else lastBusyProgress.value
                val frac = activeProg.fraction?.coerceIn(0f, 1f)
                val animatedFrac by animateFloatAsState(
                    targetValue = frac ?: 0f,
                    animationSpec = tween(180),
                    label = "syncPillProgress"
                )
                val labelText = activeProg.message
                    .removeSuffix("...")
                    .ifBlank { "確認中" }
                Row(
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(HOME_PILL_SHAPE_18)
                        .background(Color.White.copy(alpha = 0.14f))
                        .drawBehind {
                            if (frac != null && animatedFrac > 0.005f) {
                                drawRect(
                                    color = SumoColors.RefreshGreen.copy(alpha = 0.55f),
                                    size = Size(size.width * animatedFrac, size.height)
                                )
                            }
                        }
                        .border(SumoBorders.Thin, Color.White.copy(alpha = 0.28f), HOME_PILL_SHAPE_18)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (frac != null) {
                        CircularProgressIndicator(
                            progress = { animatedFrac },
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.8.dp,
                            color = SumoColors.Gold,
                            trackColor = Color.White.copy(alpha = 0.22f)
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.7.dp,
                            color = SumoColors.Gold
                        )
                    }
                    Text(
                        text = labelText,
                        style = SumoTightTextStyle,
                        color = Color.White,
                        fontSize = (11f * syncDamp).sp,
                        lineHeight = (12.5f * syncDamp).sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                        modifier = Modifier.widthIn(max = if (compactTime) 114.dp else 188.dp)
                    )
                    if (frac != null) {
                        Text(
                            text = "${(animatedFrac * 100f).toInt()}%",
                            style = SumoTabularTextStyle,
                            color = SumoColors.Gold,
                            fontSize = (10f * syncDamp).sp,
                            lineHeight = (11.5f * syncDamp).sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            HomeSyncBarMode.FEEDBACK -> {
                val t = toast ?: lastFeedbackToast.value
                if (t != null) {
                    val isWarnOrErr = t.kind == SyncFeedbackKind.WARNING || t.kind == SyncFeedbackKind.ERROR
                    val bgColor = when (t.kind) {
                        SyncFeedbackKind.UPDATED -> SumoColors.RefreshGreen
                        SyncFeedbackKind.UP_TO_DATE -> SumoColors.DarkSuccessBg
                        SyncFeedbackKind.WARNING -> SumoColors.Warning
                        SyncFeedbackKind.ERROR -> SumoColors.Crimson
                    }
                    val borderColor = when (t.kind) {
                        SyncFeedbackKind.UPDATED -> SumoColors.Gold.copy(alpha = 0.55f)
                        SyncFeedbackKind.UP_TO_DATE -> Color.White.copy(alpha = 0.28f)
                        SyncFeedbackKind.WARNING, SyncFeedbackKind.ERROR -> Color.White.copy(alpha = 0.32f)
                    }
                    Row(
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(HOME_PILL_SHAPE_18)
                            .background(bgColor)
                            .border(SumoBorders.Thin, borderColor, HOME_PILL_SHAPE_18)
                            .clickable(enabled = (curMode == mode && toast != null)) {
                                app.dismissStatusToast()
                                val jump = t.jumpTarget
                                val jumpBz = t.jumpBanzukeBashoId
                                when {
                                    jump != null -> onOpenLatestTorikumi(jump.first, jump.second)
                                    jumpBz != null -> onOpenLatestBanzuke(jumpBz)
                                    isWarnOrErr -> app.startUnifiedRefresh()
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isWarnOrErr) {
                                val exclaimDamp = denseFontDamp(syncFontScale, targetMaxScale = 1.05f, minFloor = 0.50f)
                                Text(
                                    "!",
                                    style = SumoTightTextStyle,
                                    color = Color.White,
                                    fontSize = (9.5f * exclaimDamp).sp,
                                    lineHeight = (9.5f * exclaimDamp).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            } else {
                                CheckIconGlyph(color = Color.White, size = 8.5.dp)
                            }
                        }
                        Text(
                            text = t.shortMessage,
                            style = SumoTightTextStyle,
                            color = Color.White,
                            fontSize = (11f * syncDamp).sp,
                            lineHeight = (12.5f * syncDamp).sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                            modifier = Modifier.widthIn(max = if (compactTime) 152.dp else 210.dp)
                        )
                    }
                }
            }

            HomeSyncBarMode.IDLE -> {
                val hideTightSyncLabel = (compactTime && syncFontScale > 1.25f) ||
                    (layout.contentWidthDp < 430.dp && syncFontScale > 1.45f)
                val lastFailed = syncState.lastOutcomeKind == SyncFeedbackKind.ERROR ||
                    syncState.lastOutcomeKind == SyncFeedbackKind.WARNING
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (!hideTightSyncLabel && (lastFailed || !lastSyncLabel.isNullOrBlank())) {
                        val statusHintText = when (syncState.lastOutcomeKind) {
                            SyncFeedbackKind.ERROR -> {
                                val msgHead = syncState.lastOutcomeMessage.orEmpty().substringBefore(':').substringBefore('：')
                                if (msgHead.isBlank() || msgHead.contains("ネットワーク") || msgHead.contains("通信")) {
                                    "通信失敗"
                                } else {
                                    "更新失敗"
                                }
                            }
                            SyncFeedbackKind.WARNING -> "クラウド失敗"
                            else -> lastSyncLabel.orEmpty()
                        }
                        val statusHintColor = when (syncState.lastOutcomeKind) {
                            SyncFeedbackKind.ERROR -> SumoColors.DarkErrorText
                            SyncFeedbackKind.WARNING -> SumoColors.DarkWarningText
                            else -> Color.White.copy(alpha = 0.78f)
                        }
                        Text(
                            text = statusHintText,
                            style = SumoTabularTextStyle,
                            color = statusHintColor,
                            fontSize = (10f * syncDamp).sp,
                            lineHeight = (12f * syncDamp).sp,
                            fontWeight = if (lastFailed) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onOpenDataSync)
                                .padding(horizontal = 3.dp, vertical = 4.dp)
                                .widthIn(max = if (compactTime) 106.dp else 138.dp)
                        )
                    }
                    val btnBg = when (syncState.lastOutcomeKind) {
                        SyncFeedbackKind.ERROR -> SumoColors.Crimson
                        SyncFeedbackKind.WARNING -> SumoColors.Warning
                        else -> SumoColors.RefreshGreen
                    }
                    val btnLabel = if (lastFailed) "再試行" else "最新取得"
                    Row(
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(HOME_PILL_SHAPE_18)
                            .background(btnBg)
                            .border(SumoBorders.Thin, Color.White.copy(alpha = 0.28f), HOME_PILL_SHAPE_18)
                            .clickable { app.startUnifiedRefresh() }
                            .padding(horizontal = 11.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            btnLabel,
                            style = SumoTightTextStyle,
                            color = Color.White,
                            fontSize = (11.5f * syncDamp).sp,
                            lineHeight = (12.5f * syncDamp).sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSectionTitle(title: String, trailing: String? = null) {
    SectionBanner(
        title = title,
        trailing = trailing,
        horizontalPadding = 0.dp,
        topPadding = 2.dp,
        bottomPadding = 0.dp
    )
}

@Composable
private fun ModernMenuCard(
    icon: @Composable (Color, Modifier) -> Unit,
    title: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier,
    compactTwoPane: Boolean = false,
    onClick: () -> Unit
) {
    val layout = LocalSumoWindowLayout.current
    val fontScale = LocalDensity.current.fontScale
    val compact = compactTwoPane || layout.contentWidthDp < 405.dp
    val wide = layout.isTabletOrWide && !compactTwoPane
    val showChevron = !compact && fontScale <= 1.2f
    val cardTextDamp = denseFontDamp(
        fontScale = fontScale,
        targetMaxScale = if (wide) 1.35f else 1.10f,
        minFloor = if (wide) 0.70f else 0.58f
    )
    val titleSp = ((if (compact) 14f else if (wide) 15.5f else 14.5f) * cardTextDamp).sp
    val subSp = ((if (compact) 10.5f else 11f) * cardTextDamp).sp
    Row(
        modifier = modifier
            .clip(SumoShapes.Md)
            .background(SumoColors.CardBg)
            .border(SumoBorders.Thin, SumoColors.TableBorder, SumoShapes.Md)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) 38.dp else if (wide) 46.dp else 40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(accent.copy(alpha = 0.13f)),
            contentAlignment = Alignment.Center
        ) {
            icon(accent, Modifier.size(if (compact) 20.dp else if (wide) 24.dp else 21.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title,
                style = SumoTightTextStyle,
                fontSize = titleSp,
                lineHeight = (titleSp.value + 3f).sp,
                fontWeight = FontWeight.Bold,
                color = SumoColors.Heading,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                style = SumoTightTextStyle,
                fontSize = subSp,
                lineHeight = (subSp.value + 2.5f).sp,
                color = SumoColors.MutedText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (showChevron) {
            ChevronGlyph(isLeft = false, color = SumoColors.MutedText.copy(alpha = 0.45f), size = 9.dp)
        }
    }
}
