package melox.ui.desktop
import melox.library.LocalCatalogSortText
import melox.music.model.*
import kotlin.test.*
class DesktopSonifyGroupBrowseTest {
    private fun make(name:String, credit:String="", count:Int=0):SonifyLocalGroup {
        val song=MusicTrack(MusicResourceId(MusicSource.Local,"opaque"),"test",emptyList())
        return SonifyLocalGroup(SonifyLocalGroupKey(null,name,listOf(credit)),name,credit,List(count){song})
    }
    @Test fun hanAndAccentsAreSearchableWithoutChangingDisplayNames(){
        val rows=deviceGroupEntries(listOf(make("周杰伦"),make("Beyoncé"),make("１２３"),make("!")))
        assertEquals("周杰伦",deviceGroupView(rows,"zhoujielun",false,false).single().group.title)
        assertEquals("周杰伦",deviceGroupView(rows,"杰伦",false,false).single().group.title)
        assertEquals("Beyoncé",deviceGroupView(rows,"BEYONCE",false,false).single().group.title)
        assertEquals(setOf("Z","B","0–9","#"),rows.map { it.heading }.toSet())
    }
    @Test fun filteredSameTitleDoesNotAliasTheOtherRelease(){
        val rows=deviceGroupEntries(listOf(make("Home","North"),make("Home","South"),make("Harbor","East")))
        assertEquals(3,rows.map{it.key}.toSet().size)
        assertEquals("North",deviceGroupView(rows,"north",false,false).single().group.subtitle)
        assertEquals(2,deviceGroupView(rows,"Home",false,false).size)
        assertTrue(deviceGroupView(rows,"absent",false,false).isEmpty())
    }
    @Test fun countSortDoesNotLoseRowsAndAnchorsAreActualVisiblePositions(){
        val rows=deviceGroupEntries(listOf(make("Alpha",count=2),make("Delta",count=1),make("Axel",count=3)))
        val sorted=deviceGroupView(rows,"",false,false)
        assertEquals(mapOf("A" to 0,"D" to 2),deviceGroupAnchors(sorted))
        assertEquals(listOf("Delta","Alpha","Axel"),deviceGroupView(rows,"",true,false).map{it.group.title})
        assertEquals(listOf("Axel","Alpha","Delta"),deviceGroupView(rows,"",true,true).map{it.group.title})
        assertEquals(mapOf("D" to 0,"A" to 1),deviceGroupAnchors(deviceGroupView(rows,"",false,true)))
    }
    @Test fun stableIdentityPartsCannotCollide(){
        val items=listOf(make("12:a","b"),make("12","a:b"),make("12:a","b:"))
        assertEquals(3,deviceGroupEntries(items).map{it.key}.toSet().size)
    }
}
