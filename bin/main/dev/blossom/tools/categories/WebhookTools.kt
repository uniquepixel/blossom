package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private const val CAT = "webhooks"
private val http = OkHttpClient()
private val JSON_MEDIA = "application/json".toMediaType()

private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object WebhookTools {
    val all: List<Tool> = listOf(

        Tool("list_webhooks", "List all webhooks in the server.", schema(), false, CAT, "get") { _, ctx ->
            val hooks = guild(ctx).retrieveWebhooks().complete()
            if (hooks.isEmpty()) "No webhooks"
            else hooks.joinToString("\n") { "#${it.channel?.name ?: "?"} — ${it.name} [${it.id}] by ${it.owner?.user?.name ?: "?"}" }
        },

        Tool("list_channel_webhooks", "List webhooks in a specific channel.", schema(
            "channel_id" to strProp("Channel ID"), required = listOf("channel_id")), false, CAT, "get") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val hooks = ch.retrieveWebhooks().complete()
            if (hooks.isEmpty()) "No webhooks in this channel"
            else hooks.joinToString("\n") { "${it.name} [${it.id}] url=${it.url}" }
        },

        Tool("create_webhook", "Create a webhook in a channel.", schema(
            "channel_id" to strProp("Channel ID"),
            "name" to strProp("Webhook name"),
            required = listOf("channel_id", "name")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val hook = ch.createWebhook(args["name"]!!.jsonPrimitive.content).complete()
            "Created webhook '${hook.name}' [${hook.id}]\nURL: ${hook.url}"
        },

        Tool("delete_webhook", "Delete a webhook by ID.", schema(
            "webhook_id" to strProp("Webhook ID"), required = listOf("webhook_id")), true, CAT, "manage") { args, ctx ->
            val hook = guild(ctx).retrieveWebhooks().complete()
                .find { it.id == args["webhook_id"]!!.jsonPrimitive.content }
                ?: return@Tool "Webhook not found"
            hook.delete().complete()
            "Webhook deleted"
        },

        Tool("edit_webhook", "Edit a webhook's name or move it to a different channel.", schema(
            "webhook_id" to strProp("Webhook ID"),
            "name" to strProp("New webhook name"),
            "channel_id" to strProp("New channel ID to move the webhook to"),
            required = listOf("webhook_id")), true, CAT, "manage") { args, ctx ->
            val hook = guild(ctx).retrieveWebhooks().complete()
                .find { it.id == args["webhook_id"]!!.jsonPrimitive.content }
                ?: return@Tool "Webhook not found"
            val mgr = hook.manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["channel_id"]?.jsonPrimitive?.contentOrNull?.let { id ->
                ctx.jda.getTextChannelById(id)?.let { mgr.setChannel(it) }
            }
            mgr.complete()
            "Webhook updated"
        },

        Tool("edit_webhook_message", "Edit a message previously sent via a webhook.", schema(
            "webhook_url" to strProp("Full webhook URL (including token)"),
            "message_id" to strProp("ID of the message to edit"),
            "content" to strProp("New message content"),
            required = listOf("webhook_url", "message_id", "content")), true, CAT, "manage") { args, ctx ->
            val url = "${args["webhook_url"]!!.jsonPrimitive.content}/messages/${args["message_id"]!!.jsonPrimitive.content}"
            val body = buildJsonObject { put("content", args["content"]!!.jsonPrimitive.content) }
            val request = Request.Builder().url(url)
                .method("PATCH", body.toString().toRequestBody(JSON_MEDIA))
                .build()
            http.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) "Webhook message edited" else "Failed: HTTP ${resp.code}"
            }
        },

        Tool("delete_webhook_message", "Delete a message previously sent via a webhook.", schema(
            "webhook_url" to strProp("Full webhook URL (including token)"),
            "message_id" to strProp("ID of the message to delete"),
            required = listOf("webhook_url", "message_id")), true, CAT, "manage") { args, ctx ->
            val url = "${args["webhook_url"]!!.jsonPrimitive.content}/messages/${args["message_id"]!!.jsonPrimitive.content}"
            val request = Request.Builder().url(url).delete().build()
            http.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) "Webhook message deleted" else "Failed: HTTP ${resp.code}"
            }
        },

        Tool("send_webhook_message", "Send a message via a webhook URL.", schema(
            "webhook_url" to strProp("Full webhook URL (from create_webhook or Discord settings)"),
            "content" to strProp("Message content"),
            "username" to strProp("Override display name"),
            required = listOf("webhook_url", "content")), true, CAT, "send") { args, ctx ->
            val url = args["webhook_url"]!!.jsonPrimitive.content
            val body = buildJsonObject {
                put("content", args["content"]!!.jsonPrimitive.content)
                args["username"]?.jsonPrimitive?.contentOrNull?.let { put("username", it) }
            }
            val request = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            http.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) "Webhook message sent" else "Failed: HTTP ${resp.code}"
            }
        },
    )
}
