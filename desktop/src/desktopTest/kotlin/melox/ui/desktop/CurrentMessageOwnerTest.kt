package melox.ui.desktop

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class CurrentMessageOwnerTest {
    @Test fun onlyARealOwnerCanLoadConversationsAndRefreshReusesIt() = runBlocking {
        var lookups=0
        val reader=CurrentMessageOwner({}) { lookups++; 811L }
        repeat(2) { assertEquals(811L to "peer", reader.withOwner { owner -> check(owner==811L); "peer" }) }
        assertEquals(1,lookups)
    }
    @Test fun missingIdentityCannotReadInboxAndMayBeRetried() = runBlocking {
        var calls=0; var id=0L
        val reader=CurrentMessageOwner({}) { id }
        assertFailsWith<IllegalStateException>{reader.withOwner { calls++ }}
        assertEquals(0,calls); id=812; assertEquals(812L to 0, reader.withOwner { calls++ }); assertEquals(1,calls)
    }
    @Test fun obsoleteResponsesAreNotPublished(): Unit = runBlocking {
        var live=true
        val reader=CurrentMessageOwner({check(live)}) { 813L }
        assertFailsWith<IllegalStateException> { reader.withOwner { live=false; "obsolete" } }
    }
}
