package com.example.platform

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout

internal actual fun createPlatformHttpClient(followRedirects: Boolean): HttpClient =
  HttpClient(OkHttp) {
    this.followRedirects = followRedirects
    install(HttpTimeout)
    engine {
      config {
        followRedirects(followRedirects)
        followSslRedirects(followRedirects)
      }
    }
  }
