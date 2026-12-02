package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupTicksTest {
    @Test fun readsTheTagBeforeASeparator() {
        assertEquals("FR", GroupTicks.prefixOf("FR | Movies"))
        assertEquals("US", GroupTicks.prefixOf("US: News"))
        assertEquals("UK", GroupTicks.prefixOf("[UK] Sports"))
        assertEquals("AR", GroupTicks.prefixOf("AR \u00BB Sport"))
    }

    @Test fun aCountryCodeAtTheStartCounts() {
        assertEquals("FR", GroupTicks.prefixOf("FR Movies"))
        assertEquals("UK", GroupTicks.prefixOf("UK-Sports"))
        assertEquals("AR", GroupTicks.prefixOf("ar 4K"))
    }

    @Test fun plainWordsHaveNoPrefix() {
        assertNull(GroupTicks.prefixOf("Sports"))
        assertNull(GroupTicks.prefixOf("Sports - Live"))
        assertNull(GroupTicks.prefixOf("Kids"))
    }

    @Test fun countsPrefixesBiggestFirst() {
        val result = GroupTicks.prefixes(listOf("FR | A", "FR | B", "UK | C", "Plain", "FR | D"))
        assertEquals(listOf("FR" to 3, "UK" to 1), result)
    }

    @Test fun spotsOtherAlphabets() {
        assertTrue(GroupTicks.otherAlphabet("\u0627\u0644\u0639\u0631\u0628\u064A\u0629"))
        assertTrue(GroupTicks.otherAlphabet("\u0420\u043E\u0441\u0441\u0438\u044F HD"))
        assertFalse(GroupTicks.otherAlphabet("Caf\u00E9 Fran\u00E7ais 24"))
        assertFalse(GroupTicks.otherAlphabet("UK | Sports 4K"))
    }
}
