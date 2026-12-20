package melox.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import melox.library.LocalCatalogSortText

internal data class DeviceGroupEntry(val group:SonifyLocalGroup,val key:String,val heading:String,val nameOrder:String,val searchable:List<String>)
internal fun deviceGroupEntries(groups:List<SonifyLocalGroup>):List<DeviceGroupEntry> {
    val roman=mutableMapOf<String,String>()
    fun part(text:String) = "${text.length}:$text"
    return groups.map { group ->
        val name=roman.getOrPut(group.title){LocalCatalogSortText.roman(group.title)}
        val first=name.firstOrNull() ?: '\u0000'
        val heading=when(first){in 'a'..'z'->first.uppercaseChar().toString();in '0'..'9'->"0–9";else->"#"}
        val key=group.key.resource?.let { "id"+part(it.value) } ?: "tag"+part(group.key.name)+group.key.credits.joinToString(""){part(it)}
        val subtitle=roman.getOrPut(group.subtitle){LocalCatalogSortText.roman(group.subtitle)}
        val terms=listOf(LocalCatalogSortText.fold(group.title),LocalCatalogSortText.fold(group.subtitle),name,subtitle)
        DeviceGroupEntry(group,key,heading,name,(terms+terms.map{it.replace(" ","")}).distinct())
    }
}
internal fun deviceGroupView(input:List<DeviceGroupEntry>,query:String,byCount:Boolean,descending:Boolean):List<DeviceGroupEntry> {
    val needle=LocalCatalogSortText.fold(query)
    val byName=compareBy<DeviceGroupEntry>({ when(it.heading){"0–9"->0;"#"->2;else->1} },{it.nameOrder},{it.group.subtitle},{it.key})
    val order=if(byCount) compareBy<DeviceGroupEntry>{it.group.tracks.size}.then(byName) else byName
    return input.filter { needle.isEmpty() || it.searchable.any { term -> term.contains(needle) } }
        .sortedWith(if(descending)order.reversed() else order)
}
internal fun deviceGroupAnchors(rows:List<DeviceGroupEntry>):Map<String,Int> =
    buildMap { rows.forEachIndexed { n,row-> if(row.heading !in this)put(row.heading,n) } }

@Composable
internal fun DesktopSonifyGroupBrowse(title:String,kind:SonifyLocalGroupKind,groups:List<SonifyLocalGroup>,
    onRefresh:()->Unit, render: @Composable (Int, SonifyLocalGroup) -> Unit) {
    var query by rememberSaveable(kind.name){mutableStateOf("")}
    var byCount by rememberSaveable(kind.name){mutableStateOf(false)}
    var reversed by rememberSaveable(kind.name){mutableStateOf(false)}
    var showIndex by remember {mutableStateOf(false)}
    var indexed by remember(groups) { mutableStateOf<List<DeviceGroupEntry>?>(null) }
    LaunchedEffect(groups){indexed=withContext(Dispatchers.Default){deviceGroupEntries(groups)}}
    val available=indexed
    val rows=remember(available,query,byCount,reversed){deviceGroupView(available.orEmpty(),query,byCount,reversed)}
    val anchors=remember(rows){deviceGroupAnchors(rows)}
    val scroll=rememberLazyListState();val actions=rememberCoroutineScope()
    LaunchedEffect(query,byCount,reversed){scroll.scrollToItem(0)}
    val orderLabel=sonifyText(if(byCount)"group_count" else "group_name")
    Column(Modifier.fillMaxSize().padding(horizontal=20.dp)) {
        SonifyLibraryTitle(title,onRefresh=onRefresh)
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().testTag("sonify-group-query"),singleLine=true,
            label={Text(sonifyText(if(kind==SonifyLocalGroupKind.Album)"find_album" else "find_artist"))},
            trailingIcon=if(query.isEmpty())null else ({TextButton({query=""}){Text(sonifyText("clear_search"))}}))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            TextButton({byCount=!byCount},Modifier.testTag("sonify-group-sort").semantics{stateDescription=orderLabel}){
                Text(sonifyText(if(byCount)"group_count" else "group_name"))
            }
            TextButton({reversed=!reversed},Modifier.testTag("sonify-group-direction")){
                Text(sonifyText(if(reversed)"group_desc" else "group_asc"))
            }
            Box {
                TextButton({showIndex=true},enabled=!byCount && anchors.isNotEmpty(),modifier=Modifier.testTag("sonify-group-jump")){
                    Text(sonifyText("group_jump"))
                }
                DropdownMenu(showIndex,{showIndex=false}) {
                    anchors.forEach { (label,n)->
                        DropdownMenuItem(text={Text(label)},onClick={showIndex=false;actions.launch{scroll.scrollToItem(n)}},
                            modifier=Modifier.testTag("sonify-group-anchor:$label"))
                    }
                }
            }
        }
        if(available==null) CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp))
        else if(rows.isEmpty()) Text(sonifyText(if(query.isBlank())"no_tags" else "group_no_matches"),Modifier.padding(18.dp))
        else LazyColumn(Modifier.fillMaxSize(),state=scroll, contentPadding=PaddingValues(bottom=150.dp)) {
            itemsIndexed(rows,key={_,e->e.key}) { index,e -> render(index,e.group) }
        }
    }
}
