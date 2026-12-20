package com.grandsumo.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grandsumo.app.data.AllTimeSanshoRow
import com.grandsumo.app.data.AllTimeYushoRow
import com.grandsumo.app.data.DivisionNames
import com.grandsumo.app.data.KimariteItem
import com.grandsumo.app.data.KimariteLeaderItem
import com.grandsumo.app.data.KimariteRareItem
import com.grandsumo.app.data.RekidaiItem
import com.grandsumo.app.data.RikishiRankTierEntry
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.data.TorikumiBout
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.CloseIconGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SegmentedTabGrid
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatBashoIdJp
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.formatBirthplace
import com.grandsumo.app.ui.components.formatHeyaName
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.ResultMarkGlyph
import com.grandsumo.app.ui.theme.SumoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KimariteListScreen(
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenKimariteDetail: (Int) -> Unit
) {
    var all by remember { mutableStateOf(db.peekAllKimarite()) }
    var selectedCat by remember { mutableIntStateOf(-1) }
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) { if (all.isEmpty()) all = db.getAllKimarite() }

    val categories = remember(all) { all.map { it.categoryCode to it.categoryJp }.distinct().sortedBy { it.first } }
    val filtered = remember(all, selectedCat, query) {
        val q = query.trim()
        all.filter { k ->
            (selectedCat == -1 || k.categoryCode == selectedCat) &&
                (q.isEmpty() || k.name.contains(q, ignoreCase = true) || k.kana.contains(q, ignoreCase = true) || (k.romaji?.contains(q, ignoreCase = true) == true))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "決まり手図鑑", onBack = onBack)

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("技名・かなで検索（例: 寄り切り / うっちゃり）", fontSize = 12.sp) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { query = "" },
                        contentAlignment = Alignment.Center
                    ) {
                        CloseIconGlyph(color = SumoColors.MutedText, size = 12.dp)
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )

        val catOptions = remember(categories) {
            listOf(-1 to "すべて") + categories.map { (code, name) ->
                code to name.replace("（反則）", "")
            }
        }
        SegmentedTabGrid(
            items = catOptions,
            selected = selectedCat,
            columnsPerRow = 5,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            onSelect = { selectedCat = it }
        )

        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                items(filtered, key = { it.sekitorikunIdx }) { k ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .defaultMinSize(minHeight = 74.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(SumoColors.CardBg)
                            .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                            .clickable { onOpenKimariteDetail(k.sekitorikunIdx) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LocalSumoImage(
                            db = db,
                            localPath = k.thumbLocalPath ?: k.illustActionLocalPath,
                            contentDescription = k.name,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop,
                            placeholderText = k.name
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(k.name, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = SumoColors.Heading)
                                    Text(k.kana, fontSize = 10.5.sp, color = SumoColors.MutedText)
                                }
                                k.rankPosition?.let { pos ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (pos <= 10) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                    ) {
                                        Text(
                                            text = "出現${pos}位",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (pos <= 10) SumoColors.AwardGold else SumoColors.Indigo,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFFEEF2F8))
                                        .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                ) {
                                    Text(k.categoryJp, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, color = SumoColors.Indigo, softWrap = false)
                                }
                                val rateText = when {
                                    k.officialRatioPct != null -> "出現率 ${k.officialRatioPct}%"
                                    k.officialCount != null -> "公式 ${k.officialCount}回"
                                    else -> null
                                }
                                if (rateText != null) {
                                    Text(rateText, fontSize = 11.sp, color = SumoColors.MutedText)
                                }
                            }
                        }
                        ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 12.dp)
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
            ScrollToTopFab(listState)
        }
    }
}

/** Dedicated full-page Kimarite Detail Screen (SumoDB KimariteDetailScreen parity + recent offline bouts!). */
@Composable
fun KimariteDetailScreen(
    db: SumoDatabase,
    sekitorikunIdx: Int,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit,
    onOpenTorikumi: (String, Int, Int) -> Unit
) {
    var kim by remember(sekitorikunIdx) { mutableStateOf<KimariteItem?>(null) }
    var leaders by remember(sekitorikunIdx) { mutableStateOf<List<KimariteLeaderItem>>(emptyList()) }
    var rares by remember(sekitorikunIdx) { mutableStateOf<List<KimariteRareItem>>(emptyList()) }
    var recentBouts by remember(sekitorikunIdx) { mutableStateOf<List<TorikumiBout>>(emptyList()) }
    var fullscreenPhoto by remember { mutableStateOf<Pair<String, String>?>(null) }
    val listState = rememberLazyListState()
    val nav = LocalSumoNavigator.current

    LaunchedEffect(sekitorikunIdx) {
        val found = db.getAllKimarite().firstOrNull { it.sekitorikunIdx == sekitorikunIdx }
        kim = found
        if (found != null) {
            if (found.detailId != null) {
                val (l, r) = db.getKimariteExtras(found.detailId)
                leaders = l
                rares = r
            }
            recentBouts = db.getRecentBoutsByKimarite(found.name, 25)
        }
    }

    val k = kim
    Column(modifier = Modifier.fillMaxSize().background(SumoColors.Page)) {
        SumoTopBar(
            title = k?.name ?: "決まり手詳細",
            subtitle = k?.let { "${it.kana} ／ ${it.categoryJp}" },
            onBack = onBack
        )
        if (k == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("読み込み中...", color = SumoColors.MutedText)
            }
            return
        }

        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Visual showcase (photo + animated GIF, both fullscreen tappable!)
                if (!k.photoLocalPath.isNullOrBlank() || !k.illustActionLocalPath.isNullOrBlank()) {
                    item {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            if (!k.photoLocalPath.isNullOrBlank()) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(SumoColors.CardBg)
                                        .border(1.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                        .clickable { fullscreenPhoto = k.photoLocalPath to "${k.name}（写真）" }
                                        .padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    LocalSumoImage(
                                        db = db,
                                        localPath = k.photoLocalPath,
                                        contentDescription = k.name,
                                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Fit
                                    )
                                    Text("公式写真（タップで拡大）", fontSize = 10.sp, color = SumoColors.MutedText, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                            if (!k.illustActionLocalPath.isNullOrBlank()) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(SumoColors.CardBg)
                                        .border(1.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                        .clickable { fullscreenPhoto = k.illustActionLocalPath to "${k.name}（関取くん図解）" }
                                        .padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    LocalSumoImage(
                                        db = db,
                                        localPath = k.illustActionLocalPath,
                                        contentDescription = "関取くん図解",
                                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Fit
                                    )
                                    Text("図解アニメ（タップで拡大）", fontSize = 10.sp, color = SumoColors.MutedText, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                        }
                    }
                }

                // Official ranking stats strip
                if (k.rankPosition != null || k.officialCount != null || k.officialRatioPct != null) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.Indigo)
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            KimariteStatBadge("出現順位", k.rankPosition?.let { "${it}位" } ?: "—")
                            KimariteStatBadge("公式回数", k.officialCount?.let { "${it}回" } ?: "—")
                            KimariteStatBadge("出現割合", k.officialRatioPct?.let { "${it}%" } ?: "—")
                        }
                    }
                }

                if (!k.descriptionJp.isNullOrBlank()) {
                    item {
                        SectionBanner("解説")
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(14.dp)
                        ) {
                            Text(k.descriptionJp, fontSize = 14.sp, lineHeight = 22.sp, color = SumoColors.Heading)
                        }
                    }
                }

                if (leaders.isNotEmpty()) {
                    item { SectionBanner("${k.name}の多い力士（公式集計）", "${leaders.size}名") }
                    items(leaders) { ld ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 68.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .let { m -> if (ld.rikishiId != null) m.clickable { onOpenRikishi(ld.rikishiId) } else m }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = ld.thumbLocalPath,
                                contentDescription = ld.shikona,
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(50.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(7.dp)),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = ld.shikona
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${ld.sortOrder}. ${ld.rankLabel ?: ""} ${ld.shikona}".trim(),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Link,
                                        modifier = Modifier.weight(1f).padding(end = 6.dp)
                                    )
                                    Text(
                                        "${ld.winCount}回",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Crimson,
                                        softWrap = false
                                    )
                                }
                                EncyclopediaClickableMeta(
                                    heyaName = ld.heyaName,
                                    shusshin = ld.shusshin,
                                    extra = ld.intaiNote,
                                    withHeyaSuffix = false
                                )
                            }
                        }
                    }
                }

                if (rares.isNotEmpty()) {
                    item { SectionBanner("${k.name}で勝った力士（珍手記録）", "${rares.size}件") }
                    items(rares) { rw ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 46.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                rw.boutDateRaw,
                                fontSize = 11.sp,
                                color = if (rw.bashoId != null && rw.day != null) SumoColors.Link else SumoColors.MutedText,
                                modifier = Modifier
                                    .width(126.dp)
                                    .let { m ->
                                        if (rw.bashoId != null && rw.day != null) m.clickable { onOpenTorikumi(rw.bashoId, rw.day, 1) } else m
                                    }
                            )
                            Text(
                                "${rw.rankAtBout ?: ""} ${rw.shikonaAtBout}".trim(),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (rw.rikishiId != null) SumoColors.Link else SumoColors.Heading,
                                modifier = Modifier
                                    .weight(1f)
                                    .let { m -> if (rw.rikishiId != null) m.clickable { onOpenRikishi(rw.rikishiId) } else m }
                            )
                        }
                    }
                }

                if (recentBouts.isNotEmpty()) {
                    item { SectionBanner("最近の幕内・十両取組例（オフライン検索）", "${recentBouts.size}番") }
                    items(recentBouts, key = { it.id }) { b ->
                        val winnerName = if (b.winnerSide == "east") b.eastShikona else b.westShikona
                        val loserName = if (b.winnerSide == "east") b.westShikona else b.eastShikona
                        val winnerId = if (b.winnerSide == "east") b.eastRikishiId else b.westRikishiId
                        val loserId = if (b.winnerSide == "east") b.westRikishiId else b.eastRikishiId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 52.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(SumoColors.CardBg)
                                .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(86.dp)
                                    .clickable {
                                        onOpenTorikumi(b.bashoId, if (b.isPlayoff) 16 else b.day, b.divisionCode)
                                    }
                            ) {
                                Text(formatBashoIdJp(b.bashoId), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = SumoColors.Link)
                                Text(
                                    "${DivisionNames.nameOf(b.divisionCode)} ${if (b.isPlayoff) "決定戦" else "${b.day}日目"}",
                                    fontSize = 10.sp,
                                    color = SumoColors.MutedText
                                )
                            }
                            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                ResultMarkGlyph('○', size = 11.dp)
                                Text(
                                    winnerName.substringBefore(" "),
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SumoColors.Heading,
                                    modifier = Modifier.clickable { if (winnerId > 0) onOpenRikishi(winnerId) }
                                )
                                Text("vs", fontSize = 11.sp, color = SumoColors.MutedText)
                                ResultMarkGlyph('●', size = 11.dp)
                                Text(
                                    loserName.substringBefore(" "),
                                    fontSize = 13.5.sp,
                                    color = SumoColors.Link,
                                    modifier = Modifier.clickable { if (loserId > 0) onOpenRikishi(loserId) }
                                )
                            }
                            if (winnerId > 0 && loserId > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(SumoColors.IndigoSoft)
                                        .clickable { nav.openOpponent(winnerId, loserId) }
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                ) {
                                    Text("対戦", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
                                }
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(24.dp)) }
            }
            ScrollToTopFab(listState)
        }
    }

    fullscreenPhoto?.let { (path, title) ->
        FullscreenLocalImageDialog(db = db, localPath = path, title = title) {
            fullscreenPhoto = null
        }
    }
}

@Composable
private fun KimariteStatBadge(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 10.sp, color = Color.White.copy(alpha = 0.72f))
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = SumoColors.Gold)
    }
}

@Composable
fun RekidaiScreen(
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit
) {
    var mainMode by remember { mutableIntStateOf(0) }
    var roleType by remember { mutableStateOf("yokozuna") }
    var officialList by remember { mutableStateOf<List<RekidaiItem>>(emptyList()) }
    var selected by remember { mutableStateOf<RekidaiItem?>(null) }
    var fullscreenPhoto by remember { mutableStateOf<Pair<String, String>?>(null) }

    val rankTiers = remember {
        listOf(
            1 to "横綱", 2 to "大関", 3 to "関脇", 4 to "小結", 5 to "前頭",
            6 to "十両", 7 to "幕下", 8 to "三段目", 9 to "序二段", 10 to "序ノ口"
        )
    }
    var selectedTier by remember { mutableIntStateOf(1) }
    var tierList by remember { mutableStateOf<List<RikishiRankTierEntry>>(db.peekRikishiByHighestRankTier(1) ?: emptyList()) }
    var tierLoading by remember { mutableStateOf(false) }
    var tierQuery by remember { mutableStateOf("") }
    val officialListState = rememberLazyListState()
    val tierListState = rememberLazyListState()
    val nav = LocalSumoNavigator.current

    LaunchedEffect(roleType) { officialList = db.getRekidaiList(roleType) }
    LaunchedEffect(mainMode, selectedTier) {
        if (mainMode == 1) {
            val cached = db.peekRikishiByHighestRankTier(selectedTier)
            if (cached != null) {
                tierList = cached
                tierLoading = false
            } else {
                tierLoading = true
                tierList = db.getRikishiByHighestRankTier(selectedTier)
                tierLoading = false
            }
        }
    }

    val filteredTierList = remember(tierList, tierQuery) {
        val q = tierQuery.trim()
        if (q.isEmpty()) tierList else tierList.filter {
            it.summary.shikona.contains(q, ignoreCase = true) ||
                (it.summary.heyaName?.contains(q, ignoreCase = true) == true) ||
                (it.summary.shusshin?.contains(q, ignoreCase = true) == true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = "歴代力士・横綱大関",
            onBack = onBack
        )

        SegmentedTabGrid(
            items = listOf(0 to "公式 横綱・大関図鑑", 1 to "最高位別 全歴代力士"),
            selected = mainMode,
            columnsPerRow = 2,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 4.dp),
            onSelect = { mainMode = it }
        )

        if (mainMode == 0) {
            SegmentedTabGrid(
                items = listOf("yokozuna" to "歴代横綱（75代）", "ozeki" to "歴代大関（昭和以降）"),
                selected = roleType,
                columnsPerRow = 2,
                useGoldActive = true,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 5.dp),
                onSelect = { roleType = it }
            )
            Box(modifier = Modifier.weight(1f)) {
                LazyColumn(state = officialListState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(officialList, key = { it.profileId }) { item ->
                        val isYokozuna = item.roleType == "yokozuna"
                        val accentBg = if (isYokozuna) Color(0xFF1D2434) else Color(0xFF4A2E5C)
                        val accentText = if (isYokozuna) Color(0xFFF3D78B) else Color(0xFFF5EEFA)
                        val portraitBorder = if (isYokozuna) Color(0xFFC89B3C) else Color(0xFF7B5796)
                        val cardBorder = if (isYokozuna) Color(0xFFD8BE82) else Color(0xFFD8CEE2)
                        val compactTenure = remember(item.tenureRaw) { formatCompactTenureJp(item.tenureRaw) }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 82.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, cardBorder, RoundedCornerShape(11.dp))
                                .clickable { selected = item }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = item.thumbLocalPath ?: item.photoLocalPath,
                                contentDescription = item.shikona,
                                modifier = Modifier
                                    .width(46.dp)
                                    .height(58.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(1.dp, portraitBorder, RoundedCornerShape(7.dp)),
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = item.shikona
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                // Row 1: Rank/Generation badge + Shikona on left, Yusho pill on top-right
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (!item.generationLabel.isNullOrBlank()) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(accentBg)
                                                    .padding(horizontal = 5.dp, vertical = 1.5.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = item.generationLabel,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = accentText,
                                                    softWrap = false
                                                )
                                            }
                                        }
                                        Text(
                                            text = item.shikona,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Link
                                        )
                                    }
                                    val yusho = item.yushoMakuuchi ?: 0
                                    if (yusho > 0) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .background(Color(0xFFFDF2F2))
                                                .border(0.6.dp, Color(0xFFE6C2C2), RoundedCornerShape(5.dp))
                                                .padding(horizontal = 6.dp, vertical = 1.5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "優勝${yusho}回",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SumoColors.Crimson,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                                // Row 2: Stable + Birthplace (full width, no dangling slash)
                                EncyclopediaClickableMeta(
                                    heyaName = item.heyaName,
                                    shusshin = item.shusshin,
                                    extra = null,
                                    withHeyaSuffix = false
                                )
                                // Row 3: Dedicated Tenure line (unified concise era format so heights stay uniform)
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "在位",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SumoColors.MutedText,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(Color(0xFFEEF2F7))
                                            .padding(horizontal = 4.dp, vertical = 0.5.dp),
                                        softWrap = false
                                    )
                                    Text(
                                        text = compactTenure ?: "—",
                                        fontSize = 11.sp,
                                        color = SumoColors.MutedText,
                                        lineHeight = 14.sp
                                    )
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
                ScrollToTopFab(officialListState)
            }
        } else {
            SegmentedTabGrid(
                items = rankTiers,
                selected = selectedTier,
                columnsPerRow = 5,
                useGoldActive = true,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 4.dp),
                onSelect = { selectedTier = it }
            )
            OutlinedTextField(
                value = tierQuery,
                onValueChange = { tierQuery = it },
                placeholder = { Text("四股名・部屋・出身地で絞り込み", fontSize = 12.sp) },
                trailingIcon = if (tierQuery.isNotEmpty()) {
                    {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { tierQuery = "" },
                            contentAlignment = Alignment.Center
                        ) {
                            CloseIconGlyph(color = SumoColors.MutedText, size = 12.dp)
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            )
            if (tierLoading) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = SumoColors.Indigo)
                }
            } else {
                val tierLabel = rankTiers.firstOrNull { it.first == selectedTier }?.second ?: ""
                Box(modifier = Modifier.weight(1f)) {
                    LazyColumn(state = tierListState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        item { SectionBanner("最高位「$tierLabel」歴代力士", "${filteredTierList.size}名") }
                        items(filteredTierList, key = { it.summary.id }) { entry ->
                            val r = entry.summary
                            val stat = buildString {
                                r.makuuchiWins?.let { if (it > 0) append("幕内${it}勝") }
                                if (isEmpty()) r.careerWins?.let { if (it > 0) append("通算${it}勝") }
                                if (isEmpty()) entry.bestRankLabel?.let { append(it) }
                            }
                            RikishiSummaryRow(db = db, r = r, trailingStat = stat) { onOpenRikishi(r.id) }
                        }
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                    ScrollToTopFab(tierListState)
                }
            }
        }
    }

    val sel = selected
    if (sel != null) {
        AlertDialog(
            onDismissRequest = { selected = null },
            containerColor = SumoColors.Page,
            title = { Text("${sel.generationLabel ?: ""} ${sel.shikona}", fontWeight = FontWeight.Bold, color = SumoColors.Heading) },
            text = {
                LazyColumn(modifier = Modifier.height(380.dp)) {
                    if (!sel.photoLocalPath.isNullOrBlank()) {
                        item {
                            LocalSumoImage(
                                db = db,
                                localPath = sel.photoLocalPath,
                                contentDescription = sel.shikona,
                                modifier = Modifier
                                    .width(120.dp)
                                    .height(160.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { fullscreenPhoto = sel.photoLocalPath to sel.shikona },
                                contentScale = ContentScale.Crop
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    item {
                        InfoKeyValueRow("かな", sel.shikonaKana)
                        InfoKeyValueRow("本名", sel.realName)
                        InfoKeyValueRow(
                            "部屋",
                            formatHeyaName(sel.heyaName),
                            onClick = sel.heyaName?.ifBlank { null }?.let { h ->
                                {
                                    selected = null
                                    nav.openHeyaByName(h)
                                }
                            }
                        )
                        InfoKeyValueRow("在位", sel.tenureRaw)
                        val selBpKey = extractBirthplaceFilterKey(sel.shusshin)
                        InfoKeyValueRow(
                            "出身地",
                            sel.shusshin,
                            onClick = selBpKey?.let { key ->
                                {
                                    selected = null
                                    nav.openSearchFiltered(null, key, null, null)
                                }
                            }
                        )
                        InfoKeyValueRow("生年月日", formatBirthDateJp(sel.birthDateRaw, null))
                        InfoKeyValueRow("得意技", sel.tokuiwaza)
                        InfoKeyValueRow("生涯戦歴", sel.careerRecordRaw)
                        InfoKeyValueRow("幕内戦歴", sel.makuuchiRecordRaw)
                        InfoKeyValueRow(
                            "初土俵",
                            sel.debutRaw,
                            onClick = parseJapaneseBashoId(sel.debutRaw)?.let { bid ->
                                {
                                    selected = null
                                    nav.openBanzuke(bid)
                                }
                            }
                        )
                        InfoKeyValueRow(
                            "引退",
                            sel.intaiRaw,
                            onClick = parseJapaneseBashoId(sel.intaiRaw)?.let { bid ->
                                {
                                    selected = null
                                    nav.openBanzuke(bid)
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                Row {
                    if (sel.linkedRikishiId != null) {
                        TextButton(onClick = {
                            val rid = sel.linkedRikishiId
                            selected = null
                            onOpenRikishi(rid)
                        }) { Text("三源詳細・星取へ") }
                    }
                    TextButton(onClick = { selected = null }) { Text("閉じる") }
                }
            }
        )
    }

    fullscreenPhoto?.let { (path, title) ->
        FullscreenLocalImageDialog(db = db, localPath = path, title = title) {
            fullscreenPhoto = null
        }
    }
}

@Composable
fun YushoSanshoScreen(
    db: SumoDatabase,
    initialTab: Int = 0,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit,
    onOpenRikishiBasho: (Int, String) -> Unit,
    onOpenBanzuke: (String) -> Unit
) {
    var tab by remember(initialTab) { mutableIntStateOf(initialTab) } // 0=優勝, 1=三賞
    var divCode by remember { mutableIntStateOf(0) } // 0=全段一覧, 1..6=単段
    var sanshoFilter by remember { mutableStateOf("すべて") }
    var searchQuery by remember { mutableStateOf("") }
    var allDivYusho by remember { mutableStateOf<List<AllTimeYushoRow>>(emptyList()) }
    var singleDivYusho by remember { mutableStateOf<List<AllTimeYushoRow>>(emptyList()) }
    var sanshoList by remember { mutableStateOf<List<AllTimeSanshoRow>>(emptyList()) }
    var yushoAllLoaded by remember { mutableStateOf(false) }
    var singleLoaded by remember { mutableStateOf(false) }
    var sanshoLoaded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(tab, divCode) {
        if (tab == 0) {
            if (divCode == 0) {
                if (!yushoAllLoaded) {
                    allDivYusho = db.getAllTimeYushoAllDivisions()
                    yushoAllLoaded = true
                }
            } else {
                singleDivYusho = db.getAllTimeYusho(divCode)
                singleLoaded = true
            }
        } else if (!sanshoLoaded) {
            sanshoList = db.getAllTimeSansho()
            sanshoLoaded = true
        }
    }

    val groupedYushoByBasho = remember(allDivYusho, searchQuery) {
        val q = searchQuery.trim()
        val filtered = if (q.isEmpty()) allDivYusho else allDivYusho.filter {
            it.shikona.contains(q, ignoreCase = true) || it.bashoLabel.contains(q, ignoreCase = true) || it.bashoId.contains(q)
        }
        filtered.groupBy { it.bashoId }.entries.toList()
    }

    val filteredSingleYusho = remember(singleDivYusho, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) singleDivYusho else singleDivYusho.filter {
            it.shikona.contains(q, ignoreCase = true) || it.bashoLabel.contains(q, ignoreCase = true) || it.bashoId.contains(q)
        }
    }

    val groupedSanshoByBasho = remember(sanshoList, sanshoFilter, searchQuery) {
        val q = searchQuery.trim()
        val filtered = sanshoList.filter { s ->
            (sanshoFilter == "すべて" || s.awardName.contains(sanshoFilter)) &&
                (q.isEmpty() || s.shikona.contains(q, ignoreCase = true) || s.bashoLabel.contains(q, ignoreCase = true) || s.bashoId.contains(q))
        }
        filtered.groupBy { it.bashoId }.entries.toList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "歴代優勝・三賞一覧", onBack = onBack)

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("力士名・場所名で絞り込み（例: 白鵬 / 令和8）", fontSize = 12.sp) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { searchQuery = "" },
                        contentAlignment = Alignment.Center
                    ) {
                        CloseIconGlyph(color = SumoColors.MutedText, size = 12.dp)
                    }
                }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )

        SegmentedTabGrid(
            items = listOf(0 to "歴代優勝", 1 to "歴代三賞"),
            selected = tab,
            columnsPerRow = 2,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 4.dp),
            onSelect = { tab = it }
        )
        if (tab == 0) {
            val yushoDivTabs = remember { listOf(0 to "全段") + DivisionNames.TORIKUMI_DIVS }
            SegmentedTabGrid(
                items = yushoDivTabs,
                selected = divCode,
                columnsPerRow = 7,
                useGoldActive = true,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 4.dp),
                onSelect = { divCode = it }
            )
        } else {
            val sanshoTabs = remember {
                listOf("すべて" to "すべて", "殊勲" to "殊勲賞", "敢闘" to "敢闘賞", "技能" to "技能賞")
            }
            SegmentedTabGrid(
                items = sanshoTabs,
                selected = sanshoFilter,
                columnsPerRow = 4,
                useGoldActive = true,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 4.dp),
                onSelect = { sanshoFilter = it }
            )
        }

        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (tab == 0 && divCode == 0) {
                    item {
                        SectionBanner(
                            if (yushoAllLoaded) "各段優勝一覧（全${groupedYushoByBasho.size}場所）" else "各段優勝一覧",
                            "成績タップ→取組"
                        )
                    }
                    items(groupedYushoByBasho, key = { it.key }) { (bashoId, rows) ->
                        val label = rows.firstOrNull()?.bashoLabel ?: formatBashoIdJp(bashoId)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenBanzuke(bashoId) },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("番付", fontSize = 11.sp, color = SumoColors.MutedText)
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 10.dp)
                                }
                            }
                            rows.forEach { y ->
                                val divBg = when (y.divisionCode) {
                                    1 -> SumoColors.GoldSoft
                                    2 -> SumoColors.IndigoSoft
                                    else -> Color(0xFFF2F4F7)
                                }
                                val divFg = when (y.divisionCode) {
                                    1 -> SumoColors.AwardGold
                                    2 -> SumoColors.Indigo
                                    else -> SumoColors.MutedText
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(44.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(divBg)
                                            .padding(vertical = 1.5.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            y.divisionName,
                                            fontSize = 10.5.sp,
                                            fontWeight = if (y.divisionCode <= 2) FontWeight.Bold else FontWeight.Medium,
                                            color = divFg,
                                            softWrap = false
                                        )
                                    }
                                    Text(
                                        "${y.rankJp ?: ""} ${y.shikona}${y.countNote?.let { "（$it）" } ?: ""}".trim(),
                                        fontSize = 12.5.sp,
                                        fontWeight = if (y.divisionCode == 1) FontWeight.Bold else FontWeight.Medium,
                                        color = SumoColors.Link,
                                        modifier = Modifier
                                            .weight(1f)
                                            .let { m -> if (y.rikishiId != null) m.clickable { onOpenRikishi(y.rikishiId) } else m }
                                    )
                                    if (!y.recordRaw.isNullOrBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(if (y.hasPlayoff) SumoColors.GoldSoft else Color(0xFFEEF2F8))
                                                .let { m ->
                                                    if (y.rikishiId != null) m.clickable { onOpenRikishiBasho(y.rikishiId, y.bashoId) } else m
                                                }
                                                .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                        ) {
                                            Text(
                                                (y.recordRaw) + if (y.hasPlayoff) " 決" else "",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (y.hasPlayoff) SumoColors.AwardGold else SumoColors.Indigo,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (tab == 0) {
                    item {
                        SectionBanner(
                            if (singleLoaded) "${DivisionNames.nameOf(divCode)} 歴代優勝（${filteredSingleYusho.size}件）" else "${DivisionNames.nameOf(divCode)} 歴代優勝",
                            "成績タップ→取組"
                        )
                    }
                    items(filteredSingleYusho) { y ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .defaultMinSize(minHeight = 76.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.6.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = y.thumbLocalPath,
                                contentDescription = y.shikona,
                                modifier = Modifier
                                    .width(46.dp)
                                    .height(58.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(8.dp))
                                    .let { m -> if (y.rikishiId != null) m.clickable { onOpenRikishi(y.rikishiId) } else m },
                                contentScale = ContentScale.Crop,
                                alignment = Alignment.TopCenter,
                                placeholderText = y.shikona
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                // Line 1: Basho + Rank on left, Record on right (no ellipsis)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = y.bashoLabel,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SumoColors.Indigo,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(SumoColors.IndigoSoft)
                                                .clickable { onOpenBanzuke(y.bashoId) }
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                        if (!y.rankJp.isNullOrBlank()) {
                                            Text(
                                                text = y.rankJp,
                                                fontSize = 11.sp,
                                                color = SumoColors.MutedText
                                            )
                                        }
                                    }
                                    if (!y.recordRaw.isNullOrBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(5.dp))
                                                .background(if (y.hasPlayoff) SumoColors.GoldSoft else SumoColors.IndigoSoft)
                                                .border(
                                                    0.6.dp,
                                                    if (y.hasPlayoff) SumoColors.Gold.copy(alpha = 0.6f) else SumoColors.TableBorder,
                                                    RoundedCornerShape(5.dp)
                                                )
                                                .let { m ->
                                                    if (y.rikishiId != null) m.clickable { onOpenRikishiBasho(y.rikishiId, y.bashoId) } else m
                                                }
                                                .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                        ) {
                                            Text(
                                                text = y.recordRaw + if (y.hasPlayoff) " 決" else "",
                                                fontSize = 11.5.sp,
                                                color = if (y.hasPlayoff) SumoColors.AwardGold else SumoColors.Indigo,
                                                fontWeight = FontWeight.Bold,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                                // Line 2: Champion Shikona + Count badge (full width, never truncates)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .let { m -> if (y.rikishiId != null) m.clickable { onOpenRikishi(y.rikishiId) } else m },
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = y.shikona,
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SumoColors.Link
                                    )
                                    if (!y.countNote.isNullOrBlank()) {
                                        Text(
                                            text = "（${y.countNote}）",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = SumoColors.AwardGold
                                        )
                                    }
                                }
                                // Line 3: Clickable Stable + Clickable Full Official Birthplace
                                EncyclopediaClickableMeta(
                                    heyaName = y.heyaName,
                                    shusshin = y.shusshin,
                                    extra = null,
                                    withHeyaSuffix = true
                                )
                            }
                        }
                    }
                } else {
                    // 三賞 grouped cleanly per basho showing 殊勲 / 敢闘 / 技能 (matching SumoDB SanshoScreen!)
                    item {
                        SectionBanner(
                            if (sanshoLoaded) "三賞力士一覧（全${groupedSanshoByBasho.size}場所・1947年〜）" else "三賞力士一覧（1947年〜）"
                        )
                    }
                    items(groupedSanshoByBasho, key = { it.key }) { (bashoId, rows) ->
                        val label = rows.firstOrNull()?.bashoLabel ?: formatBashoIdJp(bashoId)
                        val shukun = rows.filter { it.awardName.contains("殊勲") }
                        val kanto = rows.filter { it.awardName.contains("敢闘") }
                        val gino = rows.filter { it.awardName.contains("技能") }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SumoColors.CardBg)
                                .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenBanzuke(bashoId) },
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = SumoColors.Indigo)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("番付", fontSize = 11.sp, color = SumoColors.MutedText)
                                    ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 10.dp)
                                }
                            }
                            if (shukun.isNotEmpty()) SanshoGroupRow("殊勲賞", SumoColors.Crimson, shukun, onOpenRikishi)
                            if (kanto.isNotEmpty()) SanshoGroupRow("敢闘賞", SumoColors.Indigo, kanto, onOpenRikishi)
                            if (gino.isNotEmpty()) SanshoGroupRow("技能賞", SumoColors.AwardGold, gino, onOpenRikishi)
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
            ScrollToTopFab(listState)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EncyclopediaClickableMeta(
    heyaName: String?,
    shusshin: String?,
    extra: String?,
    withHeyaSuffix: Boolean
) {
    val nav = LocalSumoNavigator.current
    val heyaDisplay = formatHeyaName(heyaName, withSuffix = withHeyaSuffix)
    val bpDisplay = formatBirthplace(shusshin)
    val bpKey = extractBirthplaceFilterKey(bpDisplay)
    val parts = buildList<Pair<String, (() -> Unit)?>> {
        if (!heyaDisplay.isNullOrBlank() && !heyaName.isNullOrBlank()) {
            add(heyaDisplay to { nav.openHeyaByName(heyaName) })
        }
        if (!bpDisplay.isNullOrBlank()) {
            add(bpDisplay to bpKey?.let { key -> { nav.openSearchFiltered(null, key, null, null) } })
        }
        if (!extra.isNullOrBlank()) add(extra to null)
    }
    if (parts.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        parts.forEachIndexed { idx, (txt, action) ->
            val isPill = idx == 0 && !heyaDisplay.isNullOrBlank()
            if (isPill) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xFFF0F5FD))
                        .let { m -> if (action != null) m.clickable(onClick = action) else m }
                        .padding(horizontal = 5.dp, vertical = 1.5.dp)
                ) {
                    Text(
                        text = txt,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (action != null) SumoColors.Link else SumoColors.MutedText
                    )
                }
            } else {
                Text(
                    text = txt,
                    fontSize = 11.sp,
                    color = if (action != null) SumoColors.Link else SumoColors.MutedText,
                    modifier = Modifier
                        .padding(vertical = 1.5.dp)
                        .let { m -> if (action != null) m.clickable(onClick = action) else m }
                )
            }
        }
    }
}

private val KANJI_ERA_DATE_REGEX = Regex(
    "(令和|平成|昭和|大正|明治|慶応|文久|元治|弘化|嘉永|天保|文政|寛政)(元|[一二三四五六七八九十]+)年([一二三四五六七八九十]+)月(?:場所)?"
)
private val ERA_REPEATED_REGEX = Regex("(令和|平成|昭和|大正|明治)(\\d+|元)年")

private fun parseKanjiNumSmall(s: String): Int? {
    if (s == "元") return 1
    val digitMap = mapOf(
        '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9
    )
    if (!s.contains('十')) return digitMap[s.firstOrNull()]
    val parts = s.split('十')
    if (parts.size != 2) return null
    val tens = if (parts[0].isEmpty()) 1 else (digitMap[parts[0].first()] ?: return null)
    val ones = if (parts[1].isEmpty()) 0 else (digitMap[parts[1].first()] ?: return null)
    return tens * 10 + ones
}

/**
 * Normalizes verbose JSA kanji tenure strings like
 * "令和八年一月場所～令和八年五月場所 令和八年九月場所～"
 * into concise Yokozuna-style era notation "令和8年1月～8年5月・8年9月～" so cards fit on 1 uniform line.
 */
private fun formatCompactTenureJp(raw: String?): String? {
    val clean = raw?.trim()?.ifBlank { null } ?: return null
    val normalized = KANJI_ERA_DATE_REGEX.replace(clean) { m ->
        val era = m.groupValues[1]
        val yRaw = m.groupValues[2]
        val mRaw = m.groupValues[3]
        val yStr = if (yRaw == "元") "元" else (parseKanjiNumSmall(yRaw)?.toString() ?: yRaw)
        val mStr = parseKanjiNumSmall(mRaw)?.toString() ?: mRaw
        "${era}${yStr}年${mStr}月"
    }.replace("場所", "")
    val stints = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
    val joined = stints.joinToString("・")
    if (stints.size < 2 && joined.length <= 24) return joined
    // For multi-stint Ozeki tenures, omit repeated era prefix after the first occurrence of the same era
    var lastEra: String? = null
    return ERA_REPEATED_REGEX.replace(joined) { m ->
        val era = m.groupValues[1]
        val y = m.groupValues[2]
        if (era == lastEra) {
            "${y}年"
        } else {
            lastEra = era
            "${era}${y}年"
        }
    }
}

@Composable
private fun SanshoGroupRow(
    awardLabel: String,
    accent: Color,
    items: List<AllTimeSanshoRow>,
    onOpenRikishi: (Int) -> Unit
) {
    val nav = LocalSumoNavigator.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .width(50.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(accent.copy(alpha = 0.14f))
                .padding(vertical = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(awardLabel, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items.forEach { s ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "${s.rankJp ?: ""} ${s.shikona} ${s.countNote?.let { "($it)" } ?: ""}".trim(),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SumoColors.Link,
                        modifier = Modifier.let { m -> if (s.rikishiId != null) m.clickable { onOpenRikishi(s.rikishiId) } else m }
                    )
                    if (!s.heyaName.isNullOrBlank()) {
                        Text(
                            formatHeyaName(s.heyaName, withSuffix = false) ?: s.heyaName,
                            fontSize = 10.5.sp,
                            color = SumoColors.Link,
                            modifier = Modifier.clickable { nav.openHeyaByName(s.heyaName) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun RecordsScreen(
    db: SumoDatabase,
    onBack: (() -> Unit)?,
    onOpenRikishi: (Int) -> Unit
) {
    val modes = remember {
        listOf(
            "makuuchi" to "幕内勝利",
            "career" to "通算勝利",
            "yusho" to "幕内優勝",
            "jun_yusho" to "幕内準優勝",
            "sansho" to "三賞合計",
            "kinboshi" to "金星獲得",
            "makuuchi_basho" to "幕内出場",
            "career_basho" to "生涯出場"
        )
    }
    var mode by remember { mutableStateOf("makuuchi") }
    var list by remember { mutableStateOf(db.peekRecordsLeaderboard("makuuchi")) }
    val listState = rememberLazyListState()
    LaunchedEffect(mode) { list = db.getRecordsLeaderboard(mode) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(title = "歴代通算記録ランキング", onBack = onBack)
        SegmentedTabGrid(
            items = modes,
            selected = mode,
            columnsPerRow = 4,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 7.dp, bottom = 6.dp),
            onSelect = { mode = it }
        )
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(list.withIndex().toList(), key = { it.value.summary.id }) { (idx, entry) ->
                    val r = entry.summary
                    val stat = when (mode) {
                        "makuuchi" -> "${idx + 1}位  ${r.makuuchiWins ?: 0}勝"
                        "yusho" -> "${idx + 1}位  ${r.yushoMakuuchi ?: 0}回"
                        "jun_yusho" -> "${idx + 1}位  ${entry.junYushoMakuuchi ?: 0}回"
                        "sansho" -> "${idx + 1}位  ${entry.sanshoTotal ?: 0}回"
                        "kinboshi" -> "${idx + 1}位  ${entry.kinboshiCount ?: 0}個"
                        "makuuchi_basho" -> "${idx + 1}位  ${entry.makuuchiBashoCount ?: 0}場所"
                        "career_basho" -> "${idx + 1}位  ${entry.careerBashoCount ?: 0}場所"
                        else -> "${idx + 1}位  ${r.careerWins ?: 0}勝"
                    }
                    RikishiSummaryRow(db = db, r = r, trailingStat = stat) { onOpenRikishi(r.id) }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
            ScrollToTopFab(listState)
        }
    }
}
