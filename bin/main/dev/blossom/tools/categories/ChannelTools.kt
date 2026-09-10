package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import dev.blossom.util.DiscordRestClient
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.attribute.ICategorizableChannel
import net.dv8tion.jda.api.entities.channel.attribute.IPermissionContainer
import net.dv8tion.jda.api.entities.channel.attribute.IPositionableChannel
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel

private const val CAT = "channels"

private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }

private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun boolProp(desc: String) = buildJsonObject { put("type", "boolean"); put("description", desc) }

private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)
    ?: error("Guild ${ctx.guildId} not found")

private fun visibleTo(ctx: ToolContext, channel: net.dv8tion.jda.api.entities.channel.middleman.GuildChannel): Boolean {
    val rid = ctx.requesterId ?: return true   // no requester scoping (dedicated agent) → all visible
    val member = guild(ctx).getMemberById(rid) ?: return false
    // Administrators and the guild owner can see every channel in Discord, regardless of overrides.
    if (member.isOwner || member.hasPermission(Permission.ADMINISTRATOR)) return true
    return member.hasPermission(channel, Permission.VIEW_CHANNEL)
}

object ChannelTools {
    val all: List<Tool> = listOf(

        // ── GET ──────────────────────────────────────────────────────────────

        Tool("get_channel_by_id", "Get a channel by its ID.", schema(
            "channel_id" to strProp("Channel ID"), required = listOf("channel_id")),
            false, CAT, "get") { args, ctx ->
            val id = args["channel_id"]!!.jsonPrimitive.content
            guild(ctx).getGuildChannelById(id)
                ?.let { "Channel: ${it.name} (${it.type}) [${it.id}]" }
                ?: "Channel not found"
        },

        Tool("list_text_channels", "List all text channels in the server.", schema(),
            false, CAT, "get") { _, ctx ->
            guild(ctx).textChannels
                .filter { visibleTo(ctx, it) }
                .joinToString("\n") { "#${it.name} [${it.id}] pos=${it.position}" }
                .ifEmpty { "No text channels" }
        },

        Tool("list_all_channels", "List every channel in the server grouped by category.", schema(),
            false, CAT, "get") { _, ctx ->
            val g = guild(ctx)
            buildString {
                g.categories.forEach { cat ->
                    if (visibleTo(ctx, cat)) {
                        appendLine("📁 ${cat.name} [${cat.id}]")
                        cat.channels.forEach { ch ->
                            if (visibleTo(ctx, ch)) appendLine("   ${ch.name} [${ch.id}] (${ch.type})")
                        }
                    }
                }
                val uncategorized = g.channels.filter { ch ->
                    ch.type != ChannelType.CATEGORY && (ch as? ICategorizableChannel)?.parentCategory == null
                    && visibleTo(ctx, ch)
                }
                if (uncategorized.isNotEmpty()) {
                    appendLine("📁 (no category)")
                    uncategorized.forEach { appendLine("   ${it.name} [${it.id}]") }
                }
            }
        },

        Tool("find_channels_by_name", "Find channels whose name contains the given query.", schema(
            "query" to strProp("Search string"), required = listOf("query")),
            false, CAT, "get") { args, ctx ->
            val q = args["query"]!!.jsonPrimitive.content.lowercase()
            guild(ctx).channels.filter { q in it.name.lowercase() && visibleTo(ctx, it) }
                .joinToString("\n") { "${it.name} [${it.id}] (${it.type})" }
                .ifEmpty { "No channels matching '$q'" }
        },

        Tool("get_channel_info", "Get detailed info about a channel (topic, slowmode, NSFW, permissions, etc.)", schema(
            "channel_id" to strProp("Channel ID"), required = listOf("channel_id")),
            false, CAT, "get") { args, ctx ->
            val id = args["channel_id"]!!.jsonPrimitive.content
            val ch = guild(ctx).getGuildChannelById(id) ?: return@Tool "Channel not found"
            buildString {
                appendLine("Name: ${ch.name}")
                appendLine("ID: ${ch.id}")
                appendLine("Type: ${ch.type}")
                if (ch is TextChannel) {
                    appendLine("Topic: ${ch.topic ?: "(none)"}")
                    appendLine("NSFW: ${ch.isNSFW}")
                    appendLine("Slowmode: ${ch.slowmode}s")
                }
                val catCh = ch as? ICategorizableChannel
                appendLine("Category: ${catCh?.parentCategory?.name ?: "(none)"}")
                val posCh = ch as? IPositionableChannel
                appendLine("Position: ${posCh?.position ?: "?"}")
            }
        },

        // ── MANAGE ───────────────────────────────────────────────────────────

        Tool("create_text_channel", "Create a new text channel.", schema(
            "name" to strProp("Channel name"),
            "category_id" to strProp("Optional category ID to place it in"),
            "topic" to strProp("Optional channel topic"),
            required = listOf("name")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val name = args["name"]!!.jsonPrimitive.content
            val action = g.createTextChannel(name)
            args["category_id"]?.jsonPrimitive?.contentOrNull?.let { catId ->
                g.getCategoryById(catId)?.let { action.setParent(it) }
            }
            args["topic"]?.jsonPrimitive?.contentOrNull?.let { action.setTopic(it) }
            val ch = action.complete()
            "Created text channel #${ch.name} [${ch.id}]"
        },

        Tool("create_category", "Create a new channel category.", schema(
            "name" to strProp("Category name"), required = listOf("name")),
            true, CAT, "manage") { args, ctx ->
            val cat = guild(ctx).createCategory(args["name"]!!.jsonPrimitive.content).complete()
            "Created category '${cat.name}' [${cat.id}]"
        },

        Tool("create_news_channel", "Create a new announcement (news) channel. Requires the server to be a Community server with the NEWS feature enabled.", schema(
            "name" to strProp("Channel name"),
            "category_id" to strProp("Optional category ID"),
            "topic" to strProp("Optional channel topic"),
            required = listOf("name")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val action = g.createNewsChannel(args["name"]!!.jsonPrimitive.content)
            args["category_id"]?.jsonPrimitive?.contentOrNull?.let { catId ->
                g.getCategoryById(catId)?.let { action.setParent(it) }
            }
            args["topic"]?.jsonPrimitive?.contentOrNull?.let { action.setTopic(it) }
            val ch = action.complete()
            "Created announcement channel #${ch.name} [${ch.id}]"
        },

        Tool("create_voice_channel", "Create a new voice channel.", schema(
            "name" to strProp("Channel name"),
            "category_id" to strProp("Optional category ID"),
            "user_limit" to intProp("Optional user limit (0 = unlimited)"),
            required = listOf("name")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val action = g.createVoiceChannel(args["name"]!!.jsonPrimitive.content)
            args["category_id"]?.jsonPrimitive?.contentOrNull?.let { catId ->
                g.getCategoryById(catId)?.let { action.setParent(it) }
            }
            val ch = action.complete()
            "Created voice channel '${ch.name}' [${ch.id}]"
        },

Tool("create_stage_channel", "Create a new stage channel.", schema(
            "name" to strProp("Channel name"),
            "category_id" to strProp("Optional category ID"),
            required = listOf("name")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val action = g.createStageChannel(args["name"]!!.jsonPrimitive.content)
            args["category_id"]?.jsonPrimitive?.contentOrNull?.let { catId ->
                g.getCategoryById(catId)?.let { action.setParent(it) }
            }
            val ch = action.complete()
            "Created stage channel '${ch.name}' [${ch.id}]"
        },

        Tool("create_forum_channel", "Create a new forum channel.", schema(
            "name" to strProp("Channel name"),
            "category_id" to strProp("Optional category ID"),
            "topic" to strProp("Optional channel topic"),
            required = listOf("name")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val action = g.createForumChannel(args["name"]!!.jsonPrimitive.content)
            args["category_id"]?.jsonPrimitive?.contentOrNull?.let { catId ->
                g.getCategoryById(catId)?.let { action.setParent(it) }
            }
            args["topic"]?.jsonPrimitive?.contentOrNull?.let { action.setTopic(it) }
            val ch = action.complete()
            "Created forum channel '${ch.name}' [${ch.id}]"
        },

        Tool("edit_channel", "Edit a channel's name, topic, slowmode, or NSFW flag.", schema(
            "channel_id" to strProp("Channel ID"),
            "name" to strProp("New name"),
            "topic" to strProp("New topic"),
            "slowmode" to intProp("Slowmode in seconds (0 = off)"),
            "nsfw" to boolProp("NSFW flag"),
            required = listOf("channel_id")), true, CAT, "manage") { args, ctx ->
            val ch = guild(ctx).getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Text channel not found"
            val mgr = ch.manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["topic"]?.jsonPrimitive?.contentOrNull?.let { mgr.setTopic(it) }
            args["slowmode"]?.jsonPrimitive?.intOrNull?.let { mgr.setSlowmode(it) }
            args["nsfw"]?.jsonPrimitive?.booleanOrNull?.let { mgr.setNSFW(it) }
            mgr.complete()
            "Channel updated"
        },

        Tool("delete_channel", "Delete a channel permanently.", schema(
            "channel_id" to strProp("Channel ID"), required = listOf("channel_id")),
            true, CAT, "manage") { args, ctx ->
            val ch = guild(ctx).getGuildChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val name = ch.name
            ch.delete().complete()
            "Deleted channel '#$name'"
        },

        Tool("move_channel_to_category", "Move a channel into a different category (works for text, announcement, voice, stage, and forum channels).", schema(
            "channel_id" to strProp("Channel ID"),
            "category_id" to strProp("Target category ID"),
            required = listOf("channel_id", "category_id")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val cat = g.getCategoryById(args["category_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Category not found"
            val ch = g.getGuildChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            if (ch !is ICategorizableChannel) return@Tool "This channel type can't be placed in a category"
            if (ch.parentCategory?.idLong == cat.idLong) return@Tool "Channel '${ch.name}' is already in category '${cat.name}'"
            when (ch) {
                is TextChannel -> ch.manager.setParent(cat).complete()
                is net.dv8tion.jda.api.entities.channel.concrete.NewsChannel -> ch.manager.setParent(cat).complete()
                is net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel -> ch.manager.setParent(cat).complete()
                is net.dv8tion.jda.api.entities.channel.concrete.StageChannel -> ch.manager.setParent(cat).complete()
                is net.dv8tion.jda.api.entities.channel.concrete.ForumChannel -> ch.manager.setParent(cat).complete()
                else -> return@Tool "This channel type can't be moved to a category"
            }
            "Channel '${ch.name}' moved to category '${cat.name}'"
        },

        Tool("set_channel_permission", "Set a permission override on a channel for a role or member.", schema(
            "channel_id" to strProp("Channel ID"),
            "target_id" to strProp("Role or member ID"),
            "target_type" to strProp("'role' or 'member'"),
            "allow" to strProp("Comma-separated permission names to allow (e.g. VIEW_CHANNEL,SEND_MESSAGES)"),
            "deny" to strProp("Comma-separated permission names to deny"),
            required = listOf("channel_id", "target_id", "target_type")), true, CAT, "permissions") { args, ctx ->
            val g = guild(ctx)
            val ch = g.getGuildChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val permCh = ch as? IPermissionContainer
                ?: return@Tool "This channel type doesn't support permission overrides"
            val parsePerms = { s: String ->
                s.split(",").mapNotNull { runCatching { Permission.valueOf(it.trim()) }.getOrNull() }
            }
            val allow = args["allow"]?.jsonPrimitive?.contentOrNull?.let { parsePerms(it) } ?: emptyList()
            val deny = args["deny"]?.jsonPrimitive?.contentOrNull?.let { parsePerms(it) } ?: emptyList()
            val targetId = args["target_id"]!!.jsonPrimitive.content
            when (args["target_type"]!!.jsonPrimitive.content) {
                "role" -> {
                    val role = g.getRoleById(targetId) ?: return@Tool "Role not found"
                    permCh.upsertPermissionOverride(role).grant(allow).deny(deny).complete()
                }
                "member" -> {
                    val member = g.getMemberById(targetId) ?: return@Tool "Member not found"
                    permCh.upsertPermissionOverride(member).grant(allow).deny(deny).complete()
                }
                else -> return@Tool "target_type must be 'role' or 'member'"
            }
            "Permission override set"
        },

        Tool("set_channel_position", "Move a text or voice channel to a specific position within its category (or globally if uncategorized). Position is 0-based.", schema(
            "channel_id" to strProp("ID of the channel to reorder"),
            "position" to intProp("Target 0-based position within its category, or globally if uncategorized"),
            required = listOf("channel_id", "position")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val ch = g.getGuildChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val position = args["position"]!!.jsonPrimitive.int
            val category = (ch as? ICategorizableChannel)?.parentCategory
            when (ch) {
                is TextChannel -> {
                    if (category != null) category.modifyTextChannelPositions().selectPosition(ch).moveTo(position).complete()
                    else g.modifyTextChannelPositions().selectPosition(ch).moveTo(position).complete()
                }
                is net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel -> {
                    if (category != null) category.modifyVoiceChannelPositions().selectPosition(ch).moveTo(position).complete()
                    else g.modifyVoiceChannelPositions().selectPosition(ch).moveTo(position).complete()
                }
                else -> return@Tool "Can only reorder text or voice channels this way"
            }
            "Channel moved to position $position"
        },

        Tool("set_category_position", "Move a category to a specific 0-based position in the server channel list.", schema(
            "category_id" to strProp("Category ID"),
            "position" to intProp("Target 0-based position"),
            required = listOf("category_id", "position")), true, CAT, "manage") { args, ctx ->
            val catId = args["category_id"]!!.jsonPrimitive.content
            val position = args["position"]!!.jsonPrimitive.int
            guild(ctx).getCategoryById(catId) ?: return@Tool "Category not found"
            DiscordRestClient.patch("/guilds/${ctx.guildId}/channels", buildJsonArray {
                add(buildJsonObject { put("id", catId); put("position", position) })
            })
            "Category moved to position $position"
        },

        Tool("remove_channel_permission", "Remove a permission override from a channel.", schema(
            "channel_id" to strProp("Channel ID"),
            "target_id" to strProp("Role or member ID"),
            required = listOf("channel_id", "target_id")), true, CAT, "permissions") { args, ctx ->
            val g = guild(ctx)
            val ch = g.getGuildChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val permCh = ch as? IPermissionContainer
                ?: return@Tool "This channel type doesn't support permission overrides"
            val targetId = args["target_id"]!!.jsonPrimitive.content.toLongOrNull()
                ?: return@Tool "Invalid target ID"
            val override = permCh.permissionOverrides.find { it.idLong == targetId }
                ?: return@Tool "Override not found"
            override.delete().complete()
            "Permission override removed"
        },
    )
}
