package app.xtrmeplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XmlTvTimeTest {
    @Test fun parsesUtcAndOffsets() {
        assertEquals(1704103200000L, XmlTvTime.parse("20240101110000 +0100"))
        assertEquals(1704110400000L, XmlTvTime.parse("20240101110000 -0100"))
        assertEquals(1704110400000L, XmlTvTime.parse("20240101120000 +0000"))
    }
    @Test fun acceptsMinutePrecisionAndRejectsInvalidDates() {
        assertEquals(1704110400000L, XmlTvTime.parse("202401011200"))
        assertNull(XmlTvTime.parse("20241301120000 +0000"))
        assertNull(XmlTvTime.parse("not-a-date"))
        assertNull(XmlTvTime.parse(""))
    }
}
