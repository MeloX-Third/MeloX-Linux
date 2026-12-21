package melox.playback

import kotlin.test.*
import org.json.JSONArray
import org.json.JSONObject
import melox.platform.getPreferences
import melox.settings.MeloXSettingsPreferences

class QueueResumeAnchorTest {
    private val prefs=getPreferences("melox_playback_queue")
    private fun row(id:Long,title:String,entry:String,duration:Long=180000)=JSONObject()
        .put("id",id.toString()).put("title",title).put("durationMs",duration).put("entryId",entry)
    private fun invalid()=JSONObject().put("id","bad-source").put("entryId","missing-row")
    private fun seed(array:JSONArray,slot:Int,current:String?,pos:Long=73000L) {
        MeloXPlaybackQueueStore.clear()
        prefs.putValues(mapOf("queue" to array.toString(),"index" to slot.toString(),"position" to pos.toString(),
            "playWhenReady" to "true","current_entry_id" to current))
    }
    @AfterTest fun clear()=MeloXPlaybackQueueStore.clear()

    @Test fun anchorsOneOccurrenceOfADuplicateAfterFilteringAndWrongNumericIndex(){
        seed(JSONArray().put(row(11,"Duplicate (first)","first")).put(invalid())
            .put(row(11,"Duplicate (second)","second")).put(row(12,"Neighbor","other")),3,"second")
        val out=assertNotNull(MeloXPlaybackQueueStore.read())
        assertEquals(listOf(11L,11L,12L),out.items.map{it.song.id})
        assertEquals("second",out.items[out.index].entryId)
        assertEquals(73000L,out.positionMs)
    }

    @Test fun legacyUsesOriginalRawSlotsAndMissingTargetNeverReceivesOldPosition() {
        val rows=JSONArray().put(row(11,"Earlier","earlier")).put(invalid()).put(row(12,"Later","later"))
        seed(rows,2,null)
        assertEquals(73000L,MeloXPlaybackQueueStore.read()?.positionMs)
        assertEquals("later",MeloXPlaybackQueueStore.read()?.let{it.items[it.index].entryId})
        seed(rows,1,null)
        assertEquals("later",MeloXPlaybackQueueStore.read()?.let{it.items[it.index].entryId})
        assertEquals(0L,MeloXPlaybackQueueStore.read()?.positionMs)
        seed(rows,2,"missing-selected")
        assertEquals("later",MeloXPlaybackQueueStore.read()?.let{it.items[it.index].entryId})
        assertEquals(0L,MeloXPlaybackQueueStore.read()?.positionMs)
    }

    @Test fun progressCannotCrossOccurrencesAndCanBeClampedWithoutChangingOldRows() {
        val old=MeloXSettingsPreferences.boolean("playback_save_queue",true)
        MeloXSettingsPreferences.setBoolean("playback_save_queue",true)
        try {
            val rows=JSONArray().put(row(11,"Earlier","earlier")).put(invalid()).put(row(11,"Later","later",50000))
            seed(rows,2,"later")
            assertEquals(50000L,MeloXPlaybackQueueStore.read()?.positionMs)
            MeloXPlaybackQueueStore.savePosition(0,40201,"later")
            MeloXPlaybackQueueStore.savePosition(1,15000,"earlier")
            assertEquals(73000L,prefs.getLong("position",0))
            MeloXPlaybackQueueStore.savePosition(2,17400,"later")
            assertEquals(17400L,MeloXPlaybackQueueStore.read()?.positionMs)
            assertEquals(rows.toString(),prefs.getString("queue",null))
            MeloXPlaybackQueueStore.clear()
            MeloXPlaybackQueueStore.savePosition(0,13200,"earlier")
            assertNull(prefs.getString("position",null))
        } finally {MeloXSettingsPreferences.setBoolean("playback_save_queue",old)}
    }

    @Test fun duplicatedEntryIdsFromCorruptDataDoNotKeepTheCheckpoint(){
        val rows=JSONArray().put(row(11,"Earlier","collision")).put(row(12,"Later","collision"))
        seed(rows,1,"collision")
        assertEquals(0L,MeloXPlaybackQueueStore.read()?.positionMs)
    }

    @Test fun nullSentinelsAreNotOccurrenceIdsAndStaleUpdatesCannotClaimThem() {
        for (sentinel in listOf<Any>("null", JSONObject.NULL, "")) {
            val rows=JSONArray().put(row(11,"First","unused").put("entryId",sentinel)).put(row(11,"Second","second"))
            seed(rows,1,"null")
            val restored=assertNotNull(MeloXPlaybackQueueStore.read())
            assertEquals("second",restored.items[restored.index].entryId)
            assertTrue(restored.items.first().entryId.isNotBlank() && restored.items.first().entryId != "null")
            assertEquals(73000L,restored.positionMs)
            MeloXPlaybackQueueStore.savePosition(0,8000,"null")
            assertEquals(1,prefs.getInt("index",-1))
            assertEquals(73000L,prefs.getLong("position",-1))
        }
    }

    @Test fun removedCurrentBeyondAllSurvivorsRestartsAtTheHeadWithoutOldProgress() {
        val rows=JSONArray().put(row(11,"First","first")).put(invalid()).put(row(11,"Second","second"))
        seed(rows,8,"gone")
        val restored=assertNotNull(MeloXPlaybackQueueStore.read())
        assertEquals(0,restored.index)
        assertEquals("first",restored.items[restored.index].entryId)
        assertEquals(0L,restored.positionMs)
    }
}
