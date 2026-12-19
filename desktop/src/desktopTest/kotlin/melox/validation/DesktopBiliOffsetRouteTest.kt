package melox.validation
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.*
import java.io.File
import kotlin.test.*
import kotlinx.coroutines.*
import melox.model.SearchSong
import melox.music.model.*
import melox.ui.screens.MeloXSongActionsOverlay
import melox.provider.bilibili.BilibiliLyricOffsetStore
import org.jetbrains.skia.EncodedImageFormat

class DesktopBiliOffsetRouteTest {
 @OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
 @Test fun realSongMenuIsScopedToTwoOfflineTrackDescriptors() = runBlocking {
  withContext(Dispatchers.Main) {
   // Isolated local synthetic descriptors and prefs ONLY. No audio source calls or stream.
   melox.settings.MeloXSettingsPreferences.initialize()
   val previousLayout = melox.settings.MeloXSettingsRuntime.desktopLayoutEnabled
   melox.settings.MeloXSettingsPreferences.setBoolean("general_desktop_layout",true)
   val prefix = "melox-optics-local-" + java.util.UUID.randomUUID()
   val a=prefix+"-A";val b=prefix+"-B"
   val p=BilibiliLyricOffsetStore;assertEquals(0,p.read(a));assertEquals(0,p.read(b))
   var selected by mutableStateOf(a);var source by mutableStateOf(MusicSource.Bilibili);var visible by mutableStateOf(true)
   val scene=ImageComposeScene(800,680,Density(1f),coroutineContext=coroutineContext){
    MaterialTheme {
     val id=MusicResourceId(source,selected)
     val t=MusicTrack(id,"Fixture Timing",listOf(MusicArtistRef(name="Fixture")))
     val s=SearchSong(if(selected==a)101L else 102L,t.title,"Fixture","",null,3000L,t)
     Box(Modifier.fillMaxSize()){MeloXSongActionsOverlay(s,listOf(s),visible,{visible=false})}
    }
   }
   val out=System.getProperty("melox.opticsEvidence")?.let(::File);out?.mkdirs()
   val start=System.nanoTime();suspend fun settle(ms:Long=420){val until=System.nanoTime()+ms*1000000
    do {scene.render(System.nanoTime()-start).close();delay(16)}while(System.nanoTime()<until)}
   fun n()=scene.captureSemantics().tagged("bilibili-lyric-offset")
   fun shown()=checkNotNull(n()).config[SemanticsProperties.ProgressBarRangeInfo].current
   fun see(label:String){val dir=out?:return;scene.render(System.nanoTime()-start).use{im->im.encodeToData(EncodedImageFormat.PNG)!!.use{File(dir,label+".png").writeBytes(it.bytes)}}}
   fun adjust(v:Float)=checkNotNull(n()).config[SemanticsActions.SetProgress].action?.invoke(v)
   try{
    val openTag="desktop-song-lyric-offset"
    suspend fun openEditor() {
     val node=checkNotNull(scene.captureSemantics().tagged(openTag)) { "eligible desktop menu action not present" }
     run {
      val pt=node.boundsInWindow.center;check(pt.x>0 && pt.y>0)
      scene.sendPointerEvent(PointerEventType.Move,pt);scene.sendPointerEvent(PointerEventType.Press,pt,button=PointerButton.Primary)
      settle(36);scene.sendPointerEvent(PointerEventType.Release,pt,button=PointerButton.Primary)
     }
     settle(500);assertNotNull(n());assertNotNull(scene.captureSemantics().tagged("desktop-song-lyric-offset-back"))
    }
    settle(900);assertNull(n());assertNotNull(scene.captureSemantics().tagged(openTag));see("01-eligible-menu")
    openEditor();assertEquals(0f,shown());see("02-slider-before")
    scene.sendKeyEvent(KeyEvent(Key.DirectionRight,KeyEventType.KeyDown))
    scene.sendKeyEvent(KeyEvent(Key.DirectionRight,KeyEventType.KeyUp));settle()
    assertEquals(100,p.read(a),"opening by mouse must already focus a one-step adjustment")
    assertEquals(0,p.read(b))

    assertTrue(adjust(1234f)==true);settle();assertEquals(1200f,shown());assertEquals(1200,p.read(a));assertEquals(0,p.read(b));see("03-positive")
    scene.sendKeyEvent(KeyEvent(Key.Escape,KeyEventType.KeyDown));scene.sendKeyEvent(KeyEvent(Key.Escape,KeyEventType.KeyUp));settle()
    assertNull(n());assertNotNull(scene.captureSemantics().tagged(openTag));assertTrue(visible)
    openEditor();selected=b;settle();assertNull(n());openEditor();assertEquals(0f,shown());assertTrue(adjust(-276f)==true);settle()
    assertEquals(-300f,shown());assertEquals(-300,p.read(b));assertEquals(1200,p.read(a));see("04-negative-second-track")
    source=MusicSource.Local;settle();assertNull(n());assertNull(scene.captureSemantics().tagged(openTag));assertEquals(-300,p.read(b));see("05-local-hidden")
    source=MusicSource.Bilibili;selected=a;settle();openEditor();assertEquals(1200f,shown());assertTrue(adjust(0f)==true);settle()
    assertEquals(0,p.read(a));assertEquals(-300,p.read(b));see("06-reset-only-first")
   }finally{
    scene.close()
    p.write(a,0);p.write(b,0)
    melox.settings.MeloXSettingsPreferences.setBoolean("general_desktop_layout",previousLayout)
   }
  }
 }
}
