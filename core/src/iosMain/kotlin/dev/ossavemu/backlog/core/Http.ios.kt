package dev.ossavemu.backlog.core

import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.darwin.Darwin

actual val platformEngine: HttpClientEngineFactory<HttpClientEngineConfig> = Darwin
