package melox.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import melox.library.NeteasePlaylistSummary
import melox.settings.MeloXSettingsRuntime
import melox.ui.desktop.desktopString
import melox.ui.navigation.MeloXBackHandler

private sealed interface ExploreSectionResult {
    data object Loading : ExploreSectionResult
    data class Ready(val values: List<NeteasePlaylistSummary>) : ExploreSectionResult
    data object Failed : ExploreSectionResult
}

/** Sonify's category rails and two-column drill-down. The caller owns source/account lifetime. */
@Composable
internal fun DesktopSonifyExplore(
    categories: List<String>,
    load: suspend (String) -> List<NeteasePlaylistSummary>,
    onOpenPlaylist: (NeteasePlaylistSummary) -> Unit,
) {
    val sections = remember { mutableStateMapOf<String, ExploreSectionResult>() }
    val latestLoad by rememberUpdatedState(load)
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val current = selected?.takeIf { it in categories }
    LaunchedEffect(categories) { if (selected !in categories) selected = null }
    val feedScroll = rememberLazyListState()
    fun request(category: String, retry: Boolean = false) {
        val prior = sections[category]
        if (prior != null && !(retry && prior == ExploreSectionResult.Failed)) return
        sections[category] = ExploreSectionResult.Loading
        scope.launch {
            try {
                val values = latestLoad(category).distinctBy { it.id }
                sections[category] = ExploreSectionResult.Ready(values)
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { sections[category] = ExploreSectionResult.Failed }
        }
    }
    MeloXBackHandler(current != null, priority = 1) { selected = null }
    AnimatedContent(targetState = current, modifier = Modifier.fillMaxSize().testTag("sonify-explore"),
        transitionSpec = {
            if (MeloXSettingsRuntime.reduceMotion) EnterTransition.None togetherWith ExitTransition.None
            else if (targetState != null) slideInHorizontally(tween(220)) { it } togetherWith slideOutHorizontally(tween(220)) { -it / 3 }
            else slideInHorizontally(tween(220)) { -it / 3 } togetherWith slideOutHorizontally(tween(220)) { it }
        }, label = "sonify-discovery-category") { page ->
        if (page == null) {
            LazyColumn(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), state=feedScroll,
                verticalArrangement = Arrangement.spacedBy(22.dp), contentPadding = PaddingValues(bottom=100.dp)) {
                item("title") { Text(desktopString("ui.navigation.explore"), Modifier.padding(horizontal=20.dp, vertical=8.dp),
                    fontSize=38.sp, lineHeight=43.sp, fontWeight=FontWeight.Bold) }
                categories.forEach { category ->
                    item("section:$category") {
                        LaunchedEffect(category) { request(category) }
                        Column(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth().clickable(role=Role.Button) { selected = category }
                                .testTag("sonify-explore-more:$category").padding(horizontal=20.dp,vertical=8.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                Text(category.removeSuffix("歌单"), Modifier.weight(1f), fontSize=22.sp, fontWeight=FontWeight.Bold)
                                Text(desktopString("ui.common.view_all"), color=MaterialTheme.colorScheme.primary)
                            }
                            val rows = sections[category]
                            if (rows is ExploreSectionResult.Ready && rows.values.isNotEmpty()) {
                                BoxWithConstraints(Modifier.fillMaxWidth()) {
                                    val hero = category == categories.firstOrNull()
                                    val width=((maxWidth-40.dp)*(if (hero) .90f else 1f/3f)).coerceIn(60.dp,if(hero) 460.dp else 220.dp)
                                    val pager=rememberPagerState { rows.values.size }
                                    HorizontalPager(state=pager, pageSize=PageSize.Fixed(width),
                                        contentPadding=PaddingValues(horizontal=20.dp), pageSpacing=12.dp,
                                        key={ rows.values[it].id }) { ix ->
                                        SonifyExploreRailCard(rows.values[ix], category, Modifier.width(width), hero, onOpenPlaylist)
                                    }
                                }
                            } else SonifyExploreStatus(rows) { request(category,true) }
                        }
                    }
                }
            }
        } else Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            LaunchedEffect(page) { request(page) }
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp), verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={selected=null}, modifier=Modifier.testTag("sonify-explore-back")) { Text(desktopString("ui.common.back")) }
                Text(page.removeSuffix("歌单"), Modifier.weight(1f).padding(start=8.dp), fontSize=25.sp,fontWeight=FontWeight.Bold)
            }
            val rows=sections[page]
            if(rows is ExploreSectionResult.Ready && rows.values.isNotEmpty()) {
                LazyVerticalGrid(columns=GridCells.Fixed(2), contentPadding=PaddingValues(16.dp,8.dp,16.dp,100.dp),
                    horizontalArrangement=Arrangement.spacedBy(14.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
                    items(rows.values,key={it.id}) { SonifyExploreGridItem(it,Modifier.fillMaxWidth(),onOpenPlaylist) }
                }
            } else SonifyExploreStatus(rows) { request(page,true) }
        }
    }
}

@Composable
private fun SonifyExploreStatus(state: ExploreSectionResult?,retry:()->Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min=76.dp).padding(12.dp),contentAlignment=Alignment.Center) {
        when(state) {
            null, ExploreSectionResult.Loading -> CircularProgressIndicator(Modifier.size(26.dp))
            ExploreSectionResult.Failed -> TextButton(onClick=retry,modifier=Modifier.testTag("sonify-explore-retry")) { Text(desktopString("ui.common.retry")) }
            is ExploreSectionResult.Ready -> Text(desktopString("ui.desktop.library.empty"),color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SonifyExploreGridItem(item:NeteasePlaylistSummary, modifier:Modifier,open:(NeteasePlaylistSummary)->Unit) {
    Column(modifier.clickable(role=Role.Button){open(item)}.testTag("sonify-explore-collection:"+item.id)) {
        MeloXBrowseArtworkImage(item.coverUrl,MaterialTheme.colorScheme.surfaceVariant,
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)),
            contentDescription=item.name)
        Text(item.name,Modifier.padding(top=5.dp),fontSize=15.sp,
            fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
        if(item.creatorName.isNotBlank()) Text(item.creatorName,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}

@Composable
private fun SonifyExploreRailCard(item: NeteasePlaylistSummary, category: String, modifier: Modifier, hero: Boolean, open: (NeteasePlaylistSummary) -> Unit) {
    Box(modifier.aspectRatio(300f/356f).clip(RoundedCornerShape(16.dp)).clickable(role=Role.Button){open(item)}
        .testTag("sonify-explore-collection:"+item.id)) {
        MeloXBrowseArtworkImage(item.coverUrl, MaterialTheme.colorScheme.surfaceVariant,Modifier.fillMaxSize(), item.name)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent,1f to Color.Black.copy(alpha=.92f))))
        Column(Modifier.align(Alignment.BottomStart).padding(if(hero) 14.dp else 8.dp)) {
            Text(category.removeSuffix("歌单"),color=Color.White.copy(alpha=.9f),fontSize=if(hero) 12.sp else 10.sp,maxLines=1)
            Text(item.name,color=Color.White,fontWeight=FontWeight.Bold,fontSize=if(hero) 21.sp else 12.sp,
                lineHeight=if(hero) 25.sp else 14.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
    }
}
