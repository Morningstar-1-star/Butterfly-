package app.oriel.core

import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException

/**
 * Whether YouTube answers now, asked with its own empty page: opens the connection the next
 * request will use, or finds the kept ones dead and lets them go.
 */
suspend fun YouTube.reach(host: String = "www.youtube.com"): Boolean {
    return try {
        http.get("https://$host/generate_204") {
            timeout { requestTimeoutMillis = REACH_MS }
            header(HttpHeaders.UserAgent, YouTube.USER_AGENT)
        }
        link.answered()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        dropConnections()
        link.failed()
        false
    }
}

private const val REACH_MS = 5_000L
