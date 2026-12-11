package dev.ossavemu.backlog.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/** Platform HTTP engine: OkHttp on Android and JVM, Darwin on iOS. */
expect val platformEngine: HttpClientEngineFactory<HttpClientEngineConfig>

fun newHttpClient(): HttpClient = HttpClient(platformEngine) {
    expectSuccess = false
    install(ContentNegotiation) { json(AppJson) }
    install(HttpTimeout) {
        requestTimeoutMillis = 20_000
        connectTimeoutMillis = 10_000
    }
}

internal suspend fun HttpResponse.ensureOk(what: String): HttpResponse {
    if (!status.isSuccess()) {
        val body = runCatching { bodyAsText() }.getOrDefault("").take(300)
        throw TaskSourceException("$what falló: HTTP ${status.value} $body")
    }
    return this
}
