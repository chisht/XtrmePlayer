package app.xtrmeplayer.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountInfoTest {
    private val now = 1_700_000_000_000L
    private fun parse(text: String) = AccountInfo.from(Json.parseToJsonElement(text).jsonObject)

    @Test fun readsStatusExpiryAndConnections() {
        val info = parse("""{"user_info":{"status":"Active","exp_date":"1710000000","is_trial":"0","active_cons":"1","max_connections":"2"}}""")!!
        assertEquals("Active", info.status)
        assertEquals(1_710_000_000L, info.expires)
        val text = info.describe(now) { "DATE" }
        assertEquals("Status: Active\nExpires DATE (in 115 days)\nConnections: 1 of 2 in use", text)
    }

    @Test fun expiredAndTrial() {
        val info = parse("""{"user_info":{"status":"Expired","exp_date":1699000000,"is_trial":"1"}}""")!!
        assertEquals("Status: Expired  ·  trial account\nExpired DATE (11 days ago)", info.describe(now) { "DATE" })
    }

    @Test fun noEndDateAndNoUserInfo() {
        val info = parse("""{"user_info":{"status":"Active","exp_date":null}}""")!!
        assertNull(info.expires)
        assertEquals("Status: Active\nExpires: no end date given", info.describe(now) { "DATE" })
        assertNull(parse("""{"server_info":{}}"""))
    }
}
