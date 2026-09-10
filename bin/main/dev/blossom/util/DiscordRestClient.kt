package dev.blossom.util

import dev.blossom.config.Config
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Thin wrapper around Discord's REST API v10 for endpoints JDA doesn't expose.
 * Auth is always the bot token from Config.
 */
object DiscordRestClient {
    private val http = OkHttpClient()
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }
    private const val BASE = "https://discord.com/api/v10"

    private fun auth() = "Bot ${Config.bot.discordToken}"

    fun get(path: String): JsonElement {
        val req = Request.Builder()
            .url("$BASE$path")
            .header("Authorization", auth())
            .get().build()
        return http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("Discord ${resp.code}: $body")
            if (body.isBlank()) JsonNull else json.parseToJsonElement(body)
        }
    }

    fun patch(path: String, body: JsonElement): JsonElement {
        val req = Request.Builder()
            .url("$BASE$path")
            .header("Authorization", auth())
            .method("PATCH", body.toString().toRequestBody(JSON_MEDIA))
            .build()
        return http.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string() ?: ""
            if (!resp.isSuccessful) error("Discord ${resp.code}: $bodyStr")
            if (bodyStr.isBlank()) JsonNull else json.parseToJsonElement(bodyStr)
        }
    }

    fun delete(path: String) {
        val req = Request.Builder()
            .url("$BASE$path")
            .header("Authorization", auth())
            .delete().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.body?.string() ?: ""
                error("Discord ${resp.code}: $body")
            }
        }
    }
}
