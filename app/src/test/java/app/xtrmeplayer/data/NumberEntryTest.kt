package app.xtrmeplayer.data

import app.xtrmeplayer.ui.NumberEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class NumberEntryTest {
    private var pending: Runnable? = null
    private val shown = mutableListOf<String>()
    private val tuned = mutableListOf<Int>()
    private var recalls = 0
    private val entry = NumberEntry(
        schedule = { r, _ -> pending = r },
        cancel = { if (pending === it) pending = null },
        onShow = { shown += it }, onCommit = { tuned += it }, onRecall = { recalls++ },
    )

    @Test fun digitsWaitThenTune() {
        entry.digit(1); entry.digit(2)
        assertEquals(listOf("1", "12"), shown)
        assertEquals(emptyList<Int>(), tuned)
        pending!!.run() // the timeout
        assertEquals(listOf(12), tuned)
    }

    @Test fun zeroAloneIsRecallButZeroInsideANumberIsADigit() {
        entry.digit(0)
        assertEquals(1, recalls)
        entry.digit(1); entry.digit(0)
        pending!!.run()
        assertEquals(listOf(10), tuned)
        assertEquals(1, recalls)
    }

    @Test fun fourDigitsTuneAtOnce() {
        for (d in listOf(1, 0, 0, 5)) entry.digit(d)
        assertEquals(listOf(1005), tuned)
        assertEquals(null, pending)
    }
}
