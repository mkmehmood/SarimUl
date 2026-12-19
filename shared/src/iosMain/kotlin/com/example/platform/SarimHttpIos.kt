package com.example.platform

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout

internal actual fun createPlatformHttpClient(followRedirects: Boolean): HttpClient =
  HttpClient(Darwin) {
    this.followRedirects = followRedirects
    install(HttpTimeout)
  }
