package melox.account

import kotlinx.coroutines.CancellationException
import kotlin.test.*

class NeteaseMessageSessionTest {
    @Test fun originalBindingCanReadOnlyItsOwnSnapshot() {
        var generation = 6L; var token = "test-fixture-A"
        val scope = NeteaseMessageSession.bound(generation, {token}, {generation})
        assertEquals("test-fixture-A",scope.credentialForRequest())
        token = "test-fixture-B"
        assertFalse(scope.current())
        assertFailsWith<CancellationException>{ scope.credentialForRequest() }
        generation++; token = "test-fixture-A"
        assertFailsWith<CancellationException>{ scope.requireCurrent() }
        val newBinding = NeteaseMessageSession.bound(generation,{token},{generation})
        assertTrue(newBinding.current());assertEquals(token,newBinding.credentialForRequest())
    }
    @Test fun signedOutAndChangedDuringCaptureCannotSupplyCredentials() {
        val empty = NeteaseMessageSession.bound(8,{""},{8L})
        assertFailsWith<CancellationException>{empty.credentialForRequest()}
        val stale = NeteaseMessageSession.bound(8,{"test-fixture"},{9L})
        assertFailsWith<CancellationException>{stale.credentialForRequest()}
    }
    @Test fun noSecondGenerationMeansNoCommitOfInFlightViewResults() {
        var g = 1L; val scope = NeteaseMessageSession.bound(g,{"fixture"},{g});var rendered = "empty"
        val detachedRead = { scope.requireCurrent(); rendered="synthetic-contact" }
        g++;assertFailsWith<CancellationException>{detachedRead()};assertEquals("empty",rendered)
    }
}
