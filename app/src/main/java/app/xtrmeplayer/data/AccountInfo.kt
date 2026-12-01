package app.xtrmeplayer.data

import kotlinx.serialization.json.JsonObject

/** What the provider says about the subscription (the `user_info` part of the Xtream login reply). */
data class AccountInfo(
    val status: String,
    /** Unix seconds; null when the provider gives no end date. */
    val expires: Long?,
    val trial: Boolean,
    val activeConnections: Int?,
    val maxConnections: Int?,
) {
    /** Plain-language lines for Settings. [formatDate] turns unix milliseconds into a date. */
    fun describe(now: Long, formatDate: (Long) -> String): String = buildList {
        add("Status: " + status.ifBlank { "unknown" } + if (trial) "  ·  trial account" else "")
        add(when {
            expires == null -> "Expires: no end date given"
            else -> {
                val left = expires * 1000 - now
                val date = formatDate(expires * 1000)
                when {
                    left < 0 -> "Expired $date" + if (-left >= DAY_MS) " (${-left / DAY_MS} days ago)" else " (today)"
                    left < DAY_MS -> "Expires today ($date)"
                    else -> "Expires $date (in ${left / DAY_MS} days)"
                }
            }
        })
        if (maxConnections != null) add("Connections: ${activeConnections ?: "?"} of $maxConnections in use")
    }.joinToString("\n")

    companion object {
        private const val DAY_MS = 86_400_000L

        fun from(account: JsonObject): AccountInfo? {
            val user = account["user_info"] as? JsonObject ?: return null
            return AccountInfo(
                status = user.value("status"),
                expires = user.value("exp_date").toLongOrNull()?.takeIf { it > 0 },
                trial = user.value("is_trial") == "1",
                activeConnections = user.value("active_cons").toIntOrNull(),
                maxConnections = user.value("max_connections").toIntOrNull(),
            )
        }
    }
}
