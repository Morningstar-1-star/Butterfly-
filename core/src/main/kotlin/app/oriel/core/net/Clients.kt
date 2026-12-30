package app.oriel.core.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/** For pages and player requests, over [base]'s connections. */
internal fun pageClient(base: OkHttpClient) = HttpClient(OkHttp) {
    engine { preconfigured = base }
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
    }
    install(HttpTimeout) {
        requestTimeoutMillis = 30_000
        connectTimeoutMillis = 15_000
        socketTimeoutMillis = 20_000
    }
    expectSuccess = false
}

/**
 * For SABR media, which streams segments while its response is still open
 * and stops reading for as long as the player's buffer is full: a total
 * request timeout would cut every long read off mid-video. Only a silent
 * socket (no byte for 15 s while reading) counts as a dead connection.
 */
internal fun streamingClient(base: OkHttpClient) = HttpClient(OkHttp) {
    engine { preconfigured = base }
    install(HttpTimeout) {
        requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
        connectTimeoutMillis = 15_000
        socketTimeoutMillis = 15_000
    }
    expectSuccess = false
}
