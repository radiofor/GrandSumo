package com.grandsumo.app.ui.screens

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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.GrandSumoApp
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.theme.RankOrnamentOverlay
import com.grandsumo.app.ui.theme.SumoColors
import com.grandsumo.app.ui.theme.resolveSumoRankTier
import com.grandsumo.app.ui.theme.styleForRankTier

private val HOME_HERO_BRUSH = Brush.verticalGradient(listOf(SumoColors.Indigo, Color(0xFF1F335C)))
private val AWARD_STRIP_REGEX = Regex("[優同準技殊敢\\s]+")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    app: GrandSumoApp,
    db: SumoDatabase,
    onOpenLatestTorikumi: (String, Int) -> Unit,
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
    val syncState by app.syncState.collectAsState()
    val syncProgress = syncState.progress
    var digest by remember { mutableStateOf(db.peekHomeDigest()) }
    val nav = LocalSumoNavigator.current

    LaunchedEffect(dataRevision) {
        val latest = db.getLatestBashoId()
        if (!latest.isNullOrBlank()) {
            digest = db.getHomeBashoDigest(latest)
        }
    }

    val useTwoPaneDashboard = layout.contentWidthDp >= 740.dp
    val hPad = layout.horizontalPadding

    // Reusable Sync Banner composable
    val syncBannerContent: @Composable () -> Unit = {
        val activeBanner = when {
            syncProgress.busy -> syncProgress.message.ifBlank { "最新データを取得中..." }
            !syncState.bannerMessage.isNullOrBlank() -> syncState.bannerMessage
            else -> null
        }
        if (!activeBanner.isNullOrBlank()) {
            val isErr = syncState.bannerError && !syncProgress.busy
            val jumpTarget = syncState.latestJumpTarget
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isErr) SumoColors.CrimsonSoft else SumoColors.RankUpSoft)
                    .border(
                        1.dp,
                        (if (isErr) SumoColors.Crimson else SumoColors.RefreshGreen).copy(alpha = 0.35f),
                        RoundedCornerShape(8.dp)
                    )
                    .let { m ->
                        if (jumpTarget != null && !isErr && !syncProgress.busy) {
                            m.clickable { onOpenLatestTorikumi(jumpTarget.first, jumpTarget.second) }
                        } else m
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    activeBanner,
                    fontSize = 11.sp,
                    color = if (isErr) SumoColors.Crimson else SumoColors.RefreshGreen,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (jumpTarget != null && !isErr && !syncProgress.busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.padding(start = 6.dp)
                    ) {
                        Text("最新取組へ", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo, softWrap = false)
                        ChevronGlyph(isLeft = false, color = SumoColors.Indigo, size = 10.dp)
                    }
                }
            }
        }
    }

    // Reusable Latest Basho Live Digest Card
    val bashoDigestCard: @Composable (Boolean) -> Unit = { darkSurface ->
        digest?.let { d ->
            val lb = d.basho
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .then(
                        if (darkSurface) {
                            Modifier.background(HOME_HERO_BRUSH)
                        } else {
                            Modifier.background(Color.White.copy(alpha = 0.09f))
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
                        Text("最新本場所", color = SumoColors.Indigo, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    if (!lb.dateRangeJp.isNullOrBlank()) {
                        Text(lb.dateRangeJp, color = Color.White.copy(alpha = 0.78f), fontSize = 10.5.sp)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { nav.openBanzuke(lb.bashoId) },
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

                d.makuuchiChampion?.let { ch ->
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
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(SumoColors.Gold)
                                    .let { m ->
                                        if (ch.rikishiId != null) m.clickable { onOpenRikishiBasho(ch.rikishiId, lb.bashoId) } else m
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    ch.recordRaw + if (ch.hasPlayoff) " 決" else "",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.Indigo
                                )
                            }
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

    // Reusable Sanyaku Strip
    val sanyakuSection: @Composable () -> Unit = {
        digest?.sanyakuList?.takeIf { it.isNotEmpty() }?.let { sanyaku ->
            val bashoId = digest!!.basho.bashoId
            HomeSectionTitle("今場所の三役", "${sanyaku.size}名")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                sanyaku.forEach { r ->
                    val rankStyle = remember(r.rankShortJp) {
                        styleForRankTier(resolveSumoRankTier(1, r.rankShortJp))
                    }
                    val cardShape = RoundedCornerShape(12.dp)
                    Box(
                        modifier = Modifier
                            .width(if (layout.isTabletOrWide) 94.dp else 86.dp)
                            .clip(cardShape)
                            .background(Brush.verticalGradient(listOf(rankStyle.cardBgTop, rankStyle.cardBgBottom)))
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
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(rankStyle.portraitBorderWidth, rankStyle.portraitBorderColor, RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = r.shikona
                            )
                            Text(r.rankShortJp, fontSize = 10.sp, color = rankStyle.rankLabelColor, fontWeight = FontWeight.ExtraBold, softWrap = false)
                            val shortSanyaku = r.shikona.substringBefore(" ")
                            Text(
                                shortSanyaku,
                                fontSize = when {
                                    shortSanyaku.length >= 6 -> 10.5.sp
                                    shortSanyaku.length == 5 -> 11.5.sp
                                    else -> 12.5.sp
                                },
                                fontWeight = FontWeight.Bold,
                                color = SumoColors.Heading,
                                softWrap = false
                            )
                            if (!r.recordRaw.isNullOrBlank()) {
                                Text(
                                    r.recordRaw.replace(AWARD_STRIP_REGEX, ""),
                                    fontSize = 10.5.sp,
                                    color = SumoColors.Link,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable { onOpenRikishiBasho(r.rikishiId, bashoId) }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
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
                    .fillMaxWidth()
                    .widthIn(max = if (useTwoPaneDashboard) 1180.dp else 780.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "大相撲大鑑",
                        color = Color.White,
                        fontSize = if (layout.isShortHeight) 19.sp else 21.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (syncProgress.busy) Color.White.copy(alpha = 0.16f) else SumoColors.RefreshGreen)
                            .border(0.8.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
                            .clickable(enabled = !syncProgress.busy) {
                                app.startUnifiedRefresh()
                            }
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (syncProgress.busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.6.dp,
                                color = SumoColors.Gold
                            )
                            Text("更新中...", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        } else {
                            Text("最新取得", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (!useTwoPaneDashboard) {
                    bashoDigestCard(false)
                }
            }
        }

        if (useTwoPaneDashboard) {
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
                        .fillMaxSize()
                        .widthIn(max = 1180.dp)
                        .padding(horizontal = hPad, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.47f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        syncBannerContent()
                        bashoDigestCard(true)
                        sanyakuSection()
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.53f)
                            .fillMaxHeight()
                            .let { if (tightHeight) it.verticalScroll(rememberScrollState()) else it },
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
                val needsScroll = maxHeight < 390.dp
                val useThreeColPortrait = layout.contentWidthDp >= 600.dp
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 780.dp)
                        .let { if (needsScroll) it.verticalScroll(rememberScrollState()) else it }
                        .padding(horizontal = hPad, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(if (useThreeColPortrait) 12.dp else 8.dp)
                ) {
                    syncBannerContent()
                    sanyakuSection()
                    HomeSectionTitle("図鑑・アーカイブ")
                    Box(modifier = if (needsScroll) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
                        archiveGrid(!needsScroll, useThreeColPortrait)
                    }
                }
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
                softWrap = false
            )
            Text(
                subtitle,
                fontSize = 11.sp,
                color = SumoColors.MutedText,
                softWrap = false
            )
        }
    }
}
