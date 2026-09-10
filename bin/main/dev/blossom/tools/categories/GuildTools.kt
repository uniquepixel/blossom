package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import dev.blossom.util.DiscordRestClient
import kotlinx.serialization.json.*

private const val CAT = "guild"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object GuildTools {
    val all: List<Tool> = listOf(

        Tool("get_guild_info", "Get general info about this server.", schema(), false, CAT, "get") { _, ctx ->
            val g = guild(ctx)
            buildString {
                appendLine("Name: ${g.name}")
                appendLine("ID: ${g.id}")
                appendLine("Owner: ${g.owner?.user?.name ?: "unknown"} [${g.ownerId}]")
                appendLine("Members: ${g.memberCount}")
                appendLine("Region: ${g.locale}")
                appendLine("Boost tier: ${g.boostTier} (${g.boostCount} boosts)")
                appendLine("Verification: ${g.verificationLevel}")
                appendLine("Content filter: ${g.explicitContentLevel}")
                appendLine("MFA level: ${g.requiredMFALevel}")
                appendLine("Default notifications: ${g.defaultNotificationLevel}")
                appendLine("Rules channel: ${g.rulesChannel?.name ?: "none"}")
                appendLine("System channel: ${g.systemChannel?.name ?: "none"}")
                appendLine("AFK channel: ${g.afkChannel?.name ?: "none"} (${g.afkTimeout}s)")
                appendLine("Features: ${g.features.joinToString()}")
            }
        },

        Tool("edit_guild", "Edit server settings (name, system channel, AFK, etc.).", schema(
            "name" to strProp("New server name"),
            "afk_channel_id" to strProp("Voice channel ID for AFK (null to clear)"),
            "afk_timeout" to intProp("AFK timeout in seconds (60, 300, 900, 1800, 3600)"),
            "system_channel_id" to strProp("Channel for system messages"),
            "rules_channel_id" to strProp("Rules channel ID"),
            required = listOf()), true, CAT, "manage") { args, ctx ->
            val mgr = guild(ctx).manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["system_channel_id"]?.jsonPrimitive?.contentOrNull?.let { id ->
                ctx.jda.getTextChannelById(id)?.let { mgr.setSystemChannel(it) }
            }
            args["rules_channel_id"]?.jsonPrimitive?.contentOrNull?.let { id ->
                ctx.jda.getTextChannelById(id)?.let { mgr.setRulesChannel(it) }
            }
            args["afk_channel_id"]?.jsonPrimitive?.contentOrNull?.let { id ->
                ctx.jda.getVoiceChannelById(id)?.let { mgr.setAfkChannel(it) }
            }
            args["afk_timeout"]?.jsonPrimitive?.intOrNull?.let {
                mgr.setAfkTimeout(net.dv8tion.jda.api.entities.Guild.Timeout.fromKey(it)
                    ?: return@Tool "Invalid afk_timeout. Use 60, 300, 900, 1800, or 3600")
            }
            mgr.complete()
            "Guild settings updated"
        },

        Tool("set_default_role_permissions", "Set permissions on the @everyone role.", schema(
            "permissions" to strProp("Comma-separated permission names to ALLOW on @everyone (replaces current)"),
            required = listOf("permissions")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val permsStr = args["permissions"]!!.jsonPrimitive.content
            val perms = permsStr.split(",").mapNotNull { runCatching { net.dv8tion.jda.api.Permission.valueOf(it.trim()) }.getOrNull() }
            g.publicRole.manager.setPermissions(perms).complete()
            "Updated @everyone permissions"
        },

        Tool("get_guild_stats", "Get member/channel/role counts and boost info.", schema(), false, CAT, "get") { _, ctx ->
            val g = guild(ctx)
            buildString {
                appendLine("Members: ${g.memberCount}")
                appendLine("Text channels: ${g.textChannels.size}")
                appendLine("Voice channels: ${g.voiceChannels.size}")
                appendLine("Categories: ${g.categories.size}")
                appendLine("Roles: ${g.roles.size}")
                appendLine("Emojis: ${g.emojis.size}")
                appendLine("Stickers: ${g.stickers.size}")
                appendLine("Boost tier: ${g.boostTier}")
                appendLine("Boost count: ${g.boostCount}")
            }
        },

        Tool("transfer_ownership", "Transfer server ownership to another member.", schema("member_id" to strProp("Member ID of the new owner"), required = listOf("member_id")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            g.transferOwnership(m).complete()
            "Ownership transferred to ${m.user.name}"
        },

        Tool("set_guild_icon", "Set the server icon from an image URL (PNG/JPG/GIF).", schema(
            "image_url" to strProp("URL of the image to use as icon"),
            required = listOf("image_url")), true, CAT, "manage") { args, ctx ->
            val url = args["image_url"]!!.jsonPrimitive.content
            val iconType = if (url.endsWith(".gif", ignoreCase = true))
                net.dv8tion.jda.api.entities.Icon.IconType.GIF else net.dv8tion.jda.api.entities.Icon.IconType.PNG
            val icon = net.dv8tion.jda.api.entities.Icon.from(java.net.URI(url).toURL().openStream(), iconType)
            guild(ctx).manager.setIcon(icon).complete()
            "Server icon updated"
        },

        Tool("set_guild_banner", "Set the server banner from an image URL (requires Boost level 2+, PNG recommended 960x540).", schema(
            "image_url" to strProp("URL of the banner image"),
            required = listOf("image_url")), true, CAT, "manage") { args, ctx ->
            val url = args["image_url"]!!.jsonPrimitive.content
            val icon = net.dv8tion.jda.api.entities.Icon.from(java.net.URI(url).toURL().openStream(), net.dv8tion.jda.api.entities.Icon.IconType.PNG)
            guild(ctx).manager.setBanner(icon).complete()
            "Server banner updated"
        },

        Tool("set_guild_splash", "Set the server invite splash image (requires Boost level 1+).", schema(
            "image_url" to strProp("URL of the splash image"),
            required = listOf("image_url")), true, CAT, "manage") { args, ctx ->
            val url = args["image_url"]!!.jsonPrimitive.content
            val icon = net.dv8tion.jda.api.entities.Icon.from(java.net.URI(url).toURL().openStream(), net.dv8tion.jda.api.entities.Icon.IconType.PNG)
            guild(ctx).manager.setSplash(icon).complete()
            "Server splash updated"
        },

        Tool("set_guild_description", "Set the server description (Community servers only).", schema(
            "description" to strProp("Server description (max 120 chars)"),
            required = listOf("description")), true, CAT, "manage") { args, ctx ->
            guild(ctx).manager.setDescription(args["description"]!!.jsonPrimitive.content).complete()
            "Server description updated"
        },

        Tool("get_widget_settings", "Get the server widget settings (enabled state and channel).", schema(), false, CAT, "get") { _, ctx ->
            val w = DiscordRestClient.get("/guilds/${ctx.guildId}/widget").jsonObject
            val enabled = w["enabled"]?.jsonPrimitive?.booleanOrNull ?: false
            val channelId = w["channel_id"]?.jsonPrimitive?.contentOrNull
            "Widget enabled: $enabled\nWidget channel ID: ${channelId ?: "none"}"
        },

        Tool("set_widget", "Enable or disable the server widget and set its invite channel.", schema(
            "enabled" to strProp("'true' to enable, 'false' to disable"),
            "channel_id" to strProp("Channel ID to link the widget to (optional)"),
            required = listOf("enabled")), true, CAT, "manage") { args, ctx ->
            DiscordRestClient.patch("/guilds/${ctx.guildId}/widget", buildJsonObject {
                put("enabled", args["enabled"]!!.jsonPrimitive.content == "true")
                args["channel_id"]?.jsonPrimitive?.contentOrNull?.let { put("channel_id", it) }
            })
            "Widget settings updated"
        },

        Tool("get_vanity_url", "Get the server's vanity invite URL and usage count (requires Community + partnered/verified).", schema(), false, CAT, "get") { _, ctx ->
            val data = DiscordRestClient.get("/guilds/${ctx.guildId}/vanity-url").jsonObject
            val code = data["code"]?.jsonPrimitive?.contentOrNull
            if (code.isNullOrBlank()) "No vanity URL set"
            else "https://discord.gg/$code (uses: ${data["uses"]?.jsonPrimitive?.intOrNull ?: 0})"
        },

        Tool("list_integrations", "List all integrations on the server (Twitch, YouTube, bots, etc.).", schema(), false, CAT, "get") { _, ctx ->
            val list = DiscordRestClient.get("/guilds/${ctx.guildId}/integrations").jsonArray
            if (list.isEmpty()) "No integrations"
            else list.joinToString("\n") { item ->
                val o = item.jsonObject
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: "?"
                val id   = o["id"]?.jsonPrimitive?.contentOrNull ?: "?"
                val type = o["type"]?.jsonPrimitive?.contentOrNull ?: "?"
                val enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull ?: false
                "$name [$id] type=$type enabled=$enabled"
            }
        },

        Tool("create_guild_invite", "Create a global server invite (to the rules/system channel, or a given channel).", schema(
            "channel_id" to strProp("Channel to invite to"),
            "max_uses" to intProp("Max uses (0 = unlimited)"),
            "max_age_hours" to intProp("Expiry in hours (0 = never)"),
            "temporary" to strProp("'true' for temporary membership"),
            required = listOf("channel_id")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val action = ch.createInvite()
            args["max_uses"]?.jsonPrimitive?.intOrNull?.let { action.setMaxUses(it) }
            args["max_age_hours"]?.jsonPrimitive?.intOrNull?.let { action.setMaxAge(it.toLong(), java.util.concurrent.TimeUnit.HOURS) }
            if (args["temporary"]?.jsonPrimitive?.contentOrNull == "true") action.setTemporary(true)
            val invite = action.complete()
            "Invite: https://discord.gg/${invite.code}"
        },
    )
}
