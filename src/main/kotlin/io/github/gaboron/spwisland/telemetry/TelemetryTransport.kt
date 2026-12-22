// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.telemetry

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

internal sealed interface TelemetrySendResult {
    data object Accepted : TelemetrySendResult
    data class RateLimited(val retryAfterSeconds: Long) : TelemetrySendResult
    data class BudgetStopped(val retryAfterSeconds: Long) : TelemetrySendResult
    data class ClientRejected(val status: Int) : TelemetrySendResult
    data class TransientFailure(val status: Int) : TelemetrySendResult
}

internal fun interface TelemetryTransport {
    fun send(path: String, jsonBody: String): TelemetrySendResult
}

/** Lazy HTTP transport; only constructed when a valid HTTPS telemetry endpoint is configured. */
internal class HttpTelemetryTransport(private val baseUrl: String) : TelemetryTransport {
    private val client: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    }

    override fun send(path: String, jsonBody: String): TelemetrySendResult = try {
        val request = HttpRequest.newBuilder(URI.create("$baseUrl$path"))
            .timeout(Duration.ofSeconds(8))
            .header("Content-Type", "application/json; charset=utf-8")
            .header("X-Telemetry-Schema", TelemetryDailyReport.SCHEMA_VERSION.toString())
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.discarding())
        val code = response.statusCode()
        val retryAfter = response.headers().firstValue("Retry-After")
            .map { it.trim().toLongOrNull() ?: DEFAULT_RETRY_AFTER_S }
            .orElse(DEFAULT_RETRY_AFTER_S)
            .coerceIn(60L, 86_400L)
        when {
            code in 200..299 -> TelemetrySendResult.Accepted
            code == 429 -> TelemetrySendResult.RateLimited(retryAfter)
            code == 503 -> TelemetrySendResult.BudgetStopped(retryAfter)
            code in 400..499 -> TelemetrySendResult.ClientRejected(code)
            else -> TelemetrySendResult.TransientFailure(code)
        }
    } catch (_: Exception) {
        TelemetrySendResult.TransientFailure(0)
    }

    companion object {
        const val DEFAULT_RETRY_AFTER_S = 3600L
    }
}
