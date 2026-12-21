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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.grandsumo.app.data.HeyaStaffItem
import com.grandsumo.app.data.SumoDatabase
import com.grandsumo.app.ui.components.ChevronGlyph
import com.grandsumo.app.ui.components.FullscreenLocalImageDialog
import com.grandsumo.app.ui.components.InfoKeyValueRow
import com.grandsumo.app.ui.components.LocalSumoNavigator
import com.grandsumo.app.ui.components.ScrollToTopFab
import com.grandsumo.app.ui.components.SectionBanner
import com.grandsumo.app.ui.components.SumoTopBar
import com.grandsumo.app.ui.components.TopBarActionButton
import com.grandsumo.app.ui.components.extractBirthplaceFilterKey
import com.grandsumo.app.ui.components.formatBirthDateJp
import com.grandsumo.app.ui.components.parseJapaneseBashoId
import com.grandsumo.app.ui.theme.AdaptiveGridRow
import com.grandsumo.app.ui.theme.LocalDataRevision
import com.grandsumo.app.ui.theme.LocalSumoImage
import com.grandsumo.app.ui.theme.LocalSumoWindowLayout
import com.grandsumo.app.ui.capture.captureViewport
import com.grandsumo.app.ui.capture.rememberLazyCaptureTarget
import com.grandsumo.app.ui.theme.SumoColors

@Composable
fun HeyaListScreen(
    db: SumoDatabase,
    onBack: () -> Unit,
    onOpenHeya: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val initialList = remember { db.peekAllHeya() }
    var list by remember { mutableStateOf(initialList) }
    var hasLoaded by remember { mutableStateOf(initialList.isNotEmpty()) }
    val listState = rememberLazyListState()

    LaunchedEffect(dataRevision) {
        list = db.getAllHeya()
        hasLoaded = true
    }

    val layout = LocalSumoWindowLayout.current
    val cols = layout.compactGridColumns
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = "相撲部屋一覧",
            subtitle = if (hasLoaded) "日本相撲協会 全${list.size}部屋" else null,
            onBack = onBack
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(modifier = Modifier.fillMaxSize().widthIn(max = 1160.dp)) {
                val heyaRows = remember(list, cols) { list.chunked(cols) }
                val heyaListCaptureTarget = rememberLazyCaptureTarget(
                    listState = listState,
                    title = "相撲部屋一覧",
                    itemCount = list.size,
                    alwaysFull = true
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().captureViewport(heyaListCaptureTarget),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "heya_top", contentType = "spacer") { Spacer(Modifier.height(6.dp)) }
                    if (hasLoaded && list.isEmpty()) {
                        item(key = "heya_empty", contentType = "empty") {
                            Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                                Text("部屋データがありません", fontSize = 13.sp, color = SumoColors.MutedText)
                            }
                        }
                    }
                    items(
                        items = heyaRows,
                        key = { row -> row.first().heyaId },
                        contentType = { "heya_row_$cols" }
                    ) { rowItems ->
                        AdaptiveGridRow(
                            rowItems = rowItems,
                            columns = cols,
                            horizontalSpacing = 8.dp,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) { h, itemMod ->
                            val location = h.address?.ifBlank { null } ?: h.areaGroup?.ifBlank { null }
                            Row(
                                modifier = itemMod
                                    .defaultMinSize(minHeight = 64.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SumoColors.CardBg)
                                    .border(0.8.dp, SumoColors.TableBorder, RoundedCornerShape(12.dp))
                                    .clickable { onOpenHeya(h.heyaId) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(h.name, fontSize = 15.5.sp, fontWeight = FontWeight.ExtraBold, color = SumoColors.Heading)
                                    if (location != null) {
                                        Text(location, fontSize = 11.sp, color = SumoColors.MutedText)
                                    }
                                }
                                Column(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(SumoColors.IndigoSoft)
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(1.dp)
                                ) {
                                    Text("力士 ${h.activeRikishiCount}名", fontSize = 11.sp, color = SumoColors.Indigo, fontWeight = FontWeight.Bold, softWrap = false)
                                    Text("協会員 ${h.staffCount}名", fontSize = 10.sp, color = SumoColors.MutedText, softWrap = false)
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
                ScrollToTopFab(listState)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HeyaDetailScreen(
    db: SumoDatabase,
    heyaId: Int,
    onBack: () -> Unit,
    onOpenRikishi: (Int) -> Unit
) {
    val dataRevision = LocalDataRevision.current
    val initialDetail = remember(heyaId) { db.peekHeyaDetail(heyaId) }
    val initialMeta = remember(heyaId, initialDetail) {
        initialDetail?.first ?: db.peekAllHeya().firstOrNull { it.heyaId == heyaId }
    }
    var heya by remember(heyaId) { mutableStateOf(initialMeta) }
    var staff by remember(heyaId) { mutableStateOf(initialDetail?.second ?: emptyList()) }
    var roster by remember(heyaId) { mutableStateOf(initialDetail?.third ?: emptyList()) }
    var hasLoaded by remember(heyaId) { mutableStateOf(initialDetail != null) }
    var selectedStaff by remember { mutableStateOf<HeyaStaffItem?>(null) }
    var fullscreenPhoto by remember { mutableStateOf<Pair<String, String>?>(null) }
    val listState = rememberLazyListState()
    val nav = LocalSumoNavigator.current

    LaunchedEffect(heyaId, dataRevision) {
        val detail = db.peekHeyaDetail(heyaId) ?: db.getHeyaDetail(heyaId)
        heya = detail.first
        staff = detail.second
        roster = detail.third
        hasLoaded = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SumoColors.Page)
    ) {
        SumoTopBar(
            title = heya?.name ?: "部屋詳細",
            onBack = onBack,
            actions = {
                val filterKey = heya?.shortName?.ifBlank { null } ?: heya?.name?.ifBlank { null }
                filterKey?.let { sn ->
                    TopBarActionButton("歴代力士") {
                        nav.openSearchFiltered(sn.removeSuffix("部屋"), null, null, null)
                    }
                }
            }
        )
        val heyaDetailCaptureTarget = rememberLazyCaptureTarget(
            listState = listState,
            title = heya?.name ?: "部屋詳細",
            itemCount = roster.size + staff.size,
            alwaysFull = true
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.fillMaxSize().widthIn(max = 900.dp)) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().captureViewport(heyaDetailCaptureTarget)) {
                if (hasLoaded && heya == null) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                            Text("部屋データが見つかりません", fontSize = 13.sp, color = SumoColors.MutedText)
                        }
                    }
                }
                heya?.let { h ->
                    item {
                        SectionBanner("部屋情報")
                        InfoKeyValueRow("部屋名", h.name)
                        InfoKeyValueRow("郵便番号", h.postalCode)
                        InfoKeyValueRow("所在地", h.address)
                        InfoKeyValueRow("エリア", h.areaGroup)
                    }
                }

                if (staff.isNotEmpty()) {
                    item { SectionBanner("師匠・年寄・行司・呼出・床山（${staff.size}名）") }
                    items(staff, key = { "st_${it.id}" }) { s ->
                        val isOyakata = s.role == "shisho" || s.role == "toshiyori"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 3.dp)
                                .defaultMinSize(minHeight = 76.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(SumoColors.CardBg)
                                .border(0.7.dp, SumoColors.TableBorder, RoundedCornerShape(11.dp))
                                .clickable { selectedStaff = s }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = s.photoLocalPath,
                                contentDescription = s.name,
                                modifier = Modifier
                                    .width(44.dp)
                                    .height(55.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(7.dp)),
                                alignment = Alignment.TopCenter,
                                placeholderText = s.roleJp
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (isOyakata) SumoColors.Indigo else SumoColors.ChipBg)
                                            .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                    ) {
                                        Text(
                                            text = s.roleJp,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isOyakata) SumoColors.Gold else SumoColors.Indigo,
                                            softWrap = false
                                        )
                                    }
                                    Text(s.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = SumoColors.Heading)
                                    if (!s.nameKana.isNullOrBlank()) {
                                        Text(s.nameKana, fontSize = 10.5.sp, color = SumoColors.MutedText)
                                    }
                                }
                                if (!s.titleGrade.isNullOrBlank() || !s.formerShikona.isNullOrBlank()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        s.titleGrade?.ifBlank { null }?.let { g ->
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(Color(0xFFF2F4F7))
                                                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                            ) {
                                                Text(g, fontSize = 10.5.sp, color = SumoColors.MutedText, softWrap = false)
                                            }
                                        }
                                        s.formerShikona?.ifBlank { null }?.let { fs ->
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(SumoColors.GoldSoft)
                                                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                            ) {
                                                Text("元$fs", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = SumoColors.AwardGold, softWrap = false)
                                            }
                                        }
                                    }
                                }
                                if (!s.shusshin.isNullOrBlank()) {
                                    Text(s.shusshin, fontSize = 11.sp, color = SumoColors.MutedText)
                                }
                            }
                            ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
                        }
                    }
                }

                if (roster.isNotEmpty()) {
                    item { SectionBanner("所属現役力士（${roster.size}名）") }
                    items(roster, key = { "rk_${it.nskId}" }) { r ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 3.dp)
                                .defaultMinSize(minHeight = 68.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(SumoColors.CardBg)
                                .border(0.7.dp, SumoColors.TableBorder, RoundedCornerShape(11.dp))
                                .let { m -> if (r.rikishiId != null) m.clickable { onOpenRikishi(r.rikishiId) } else m }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LocalSumoImage(
                                db = db,
                                localPath = r.thumbLocalPath,
                                contentDescription = r.shikona,
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(50.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .border(0.5.dp, SumoColors.TableBorder, RoundedCornerShape(7.dp)),
                                alignment = Alignment.TopCenter,
                                placeholderText = r.shikona
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(1.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(r.shikona, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = SumoColors.Heading)
                                    if (!r.shikonaKana.isNullOrBlank()) {
                                        Text(r.shikonaKana, fontSize = 10.5.sp, color = SumoColors.MutedText)
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (r.division.isNotBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(SumoColors.ChipBg)
                                                .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                        ) {
                                            Text(r.division, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = SumoColors.Indigo, softWrap = false)
                                        }
                                    }
                                    Text(r.rankName, fontSize = 11.5.sp, color = SumoColors.MutedText, fontWeight = FontWeight.Medium)
                                }
                            }
                            if (r.rikishiId != null) {
                                ChevronGlyph(isLeft = false, color = SumoColors.MutedText, size = 11.dp)
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
            ScrollToTopFab(listState)
        }
        }
    }

    val st = selectedStaff
    if (st != null) {
        AlertDialog(
            onDismissRequest = { selectedStaff = null },
            containerColor = SumoColors.Page,
            title = { Text("${st.roleJp} ${st.name}", fontWeight = FontWeight.Bold, color = SumoColors.Heading) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (!st.photoLocalPath.isNullOrBlank()) {
                        LocalSumoImage(
                            db = db,
                            localPath = st.photoLocalPath,
                            contentDescription = st.name,
                            modifier = Modifier
                                .width(120.dp)
                                .height(150.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { fullscreenPhoto = st.photoLocalPath to "${st.roleJp} ${st.name}" },
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    InfoKeyValueRow("かな", st.nameKana)
                    InfoKeyValueRow("階級・職務", st.titleGrade)
                    InfoKeyValueRow("本名", st.realName)
                    InfoKeyValueRow("生年月日", formatBirthDateJp(st.birthDateRaw, null))
                    val stBpKey = extractBirthplaceFilterKey(st.shusshin)
                    InfoKeyValueRow(
                        "出身地",
                        st.shusshin,
                        onClick = stBpKey?.let { key ->
                            {
                                selectedStaff = null
                                nav.openSearchFiltered(null, key, null, null)
                            }
                        }
                    )
                    val cleanDebut = st.debutRaw?.trim()?.ifBlank { null }
                    val cleanHired = st.hiredDateRaw?.trim()?.ifBlank { null }
                    val debutOrHire = cleanDebut ?: cleanHired
                    // Only link genuine rikishi debut bashos (not non-basho staff hire months)
                    val debutBashoId = if (cleanDebut != null) parseJapaneseBashoId(cleanDebut) else null
                    InfoKeyValueRow(
                        "初土俵・採用",
                        debutOrHire,
                        onClick = debutBashoId?.let { bid ->
                            {
                                selectedStaff = null
                                nav.openBanzuke(bid)
                            }
                        }
                    )
                    InfoKeyValueRow(
                        "元四股名",
                        st.formerShikona,
                        onClick = st.linkedRikishiId?.let { rid ->
                            {
                                selectedStaff = null
                                onOpenRikishi(rid)
                            }
                        }
                    )
                    InfoKeyValueRow("元最高位", st.formerHighestRank)
                    InfoKeyValueRow("生涯戦歴", st.careerRecordRaw)
                    InfoKeyValueRow("名跡履歴", st.nameHistory)
                }
            },
            confirmButton = {
                Row {
                    if (st.linkedRikishiId != null) {
                        TextButton(onClick = {
                            val rid = st.linkedRikishiId
                            selectedStaff = null
                            onOpenRikishi(rid)
                        }) { Text("力士情報へ") }
                    }
                    TextButton(onClick = { selectedStaff = null }) { Text("閉じる") }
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
