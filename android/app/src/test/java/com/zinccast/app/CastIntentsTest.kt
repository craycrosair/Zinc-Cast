package com.zinccast.app

import com.zinccast.app.core.CastIntents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** DL-20: only the in-app player can hand a cast to the exported MainActivity. */
class CastIntentsTest {

    @Test fun acceptsOnlyThisProcessNonce() {
        val n = CastIntents.nonce()
        assertEquals(32, n.length)
        assertTrue(n.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue(CastIntents.accepts(n))
        assertFalse(CastIntents.accepts(null))
        assertFalse(CastIntents.accepts(""))
        assertFalse(CastIntents.accepts(n.dropLast(1)))
        assertFalse(CastIntents.accepts(n + "0"))
        val flipped = (if (n[0] == '0') '1' else '0') + n.drop(1)
        assertFalse(CastIntents.accepts(flipped))
    }

    @Test fun noncesAreRandom() {
        val r = SecureRandom()
        assertNotEquals(CastIntents.newNonce(r), CastIntents.newNonce(r))
    }

    @Test fun comparisonNeedsAnExactMatch() {
        assertTrue(CastIntents.matches("abc", "abc"))
        assertFalse(CastIntents.matches("abc", "abd"))
        assertFalse(CastIntents.matches("abc", "ab"))
        assertFalse(CastIntents.matches("abc", null))
    }
}
