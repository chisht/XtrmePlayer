package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Test

class EpgTitleTest {
    @Test fun aRaisedLiveMarkerIsDropped() {
        assertEquals("State of Play with Peter Alexander", EpgTitle.clean("State of Play with Peter Alexander ᴸᶦᵛᵉ"))
        assertEquals("News at Ten", EpgTitle.clean("News at Tenᴸᶦᵛᵉ"))
    }

    @Test fun aBracketedLiveTagIsDropped() {
        assertEquals("Match of the Day", EpgTitle.clean("Match of the Day (Live)"))
        assertEquals("Match of the Day", EpgTitle.clean("Match of the Day [LIVE]"))
    }

    @Test fun otherTitlesAreLeftAlone() {
        assertEquals("Live from Abbey Road", EpgTitle.clean("Live from Abbey Road"))
        assertEquals("Live", EpgTitle.clean("Live"))
        assertEquals("ᴸᶦᵛᵉ", EpgTitle.clean("ᴸᶦᵛᵉ")) // nothing left: keep it
    }
}
