package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel

private const val CAT = "messages"

private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun boolProp(desc: String) = buildJsonObject { put("type", "boolean"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }

private fun guild(ctx: dev.blossom.tools.ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object MessageTools {
    val all: List<Tool> = listOf(

        Tool("send_message", "Send a message to a channel. By default this pings NOBODY, even if the text contains @everyone, @here, a role or a user mention — they render but do not notify. To deliberately notify people, set `mentions`.", schema(
            "channel_id" to strProp("Channel ID"),
            "content" to strProp("Message content"),
            "mentions" to strProp("Optional: who may actually be pinged. Comma-separated from: everyone, roles, users. Omit for no pings (default). Only use when the admin asked you to notify people."),
            required = listOf("channel_id", "content")), true, CAT, "send") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val allowed = args["mentions"]?.jsonPrimitive?.contentOrNull
                ?.split(",")?.mapNotNull {
                    when (it.trim().lowercase()) {
                        "everyone", "here" -> net.dv8tion.jda.api.entities.Message.MentionType.EVERYONE
                        "roles", "role"    -> net.dv8tion.jda.api.entities.Message.MentionType.ROLE
                        "users", "user"    -> net.dv8tion.jda.api.entities.Message.MentionType.USER
                        else -> null
                    }
                }?.distinct() ?: emptyList()
            val msg = ch.sendMessage(args["content"]!!.jsonPrimitive.content)
                .setAllowedMentions(allowed)
                .complete()
            "Message sent [${msg.id}]" + if (allowed.isEmpty()) " (no pings)"
                else " (allowed pings: ${allowed.joinToString { it.name.lowercase() }})"
        },

        Tool("send_embed", "Send an embed message to a channel.", schema(
            "channel_id" to strProp("Channel ID"),
            "title" to strProp("Embed title"),
            "description" to strProp("Embed description"),
            "color" to intProp("Color as integer (e.g. 0xFF5733)"),
            "footer" to strProp("Footer text"),
            required = listOf("channel_id", "description")), true, CAT, "send") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val embed = net.dv8tion.jda.api.EmbedBuilder().apply {
                args["title"]?.jsonPrimitive?.contentOrNull?.let { setTitle(it) }
                setDescription(args["description"]!!.jsonPrimitive.content)
                args["color"]?.jsonPrimitive?.intOrNull?.let { setColor(it) }
                args["footer"]?.jsonPrimitive?.contentOrNull?.let { setFooter(it) }
            }.build()
            val msg = ch.sendMessageEmbeds(embed).complete()
            "Embed sent [${msg.id}]"
        },

        Tool("edit_message", "Edit a message the bot sent.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            "content" to strProp("New content"),
            required = listOf("channel_id", "message_id", "content")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            ch.editMessageById(args["message_id"]!!.jsonPrimitive.content, args["content"]!!.jsonPrimitive.content)
                .setAllowedMentions(emptyList())
                .complete()
            "Message edited"
        },

        Tool("delete_message", "Delete a message.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            required = listOf("channel_id", "message_id")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            ch.deleteMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            "Message deleted"
        },

        Tool("bulk_delete_messages", "Bulk-delete up to 100 messages in a channel (messages must be < 14 days old).", schema(
            "channel_id" to strProp("Channel ID"),
            "count" to intProp("Number of recent messages to delete (max 100)"),
            required = listOf("channel_id", "count")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val count = (args["count"]!!.jsonPrimitive.int).coerceIn(2, 100)
            val msgs = ch.history.retrievePast(count).complete()
            ch.deleteMessages(msgs).complete()
            "Deleted ${msgs.size} messages"
        },

        Tool("get_message", "Retrieve a specific message.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            required = listOf("channel_id", "message_id")), false, CAT, "get") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val msg = ch.retrieveMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            "Author: ${msg.author.name} | Content: ${msg.contentRaw} | Attachments: ${msg.attachments.size}"
        },

        Tool("get_recent_messages", "Get the N most recent messages in a channel.", schema(
            "channel_id" to strProp("Channel ID"),
            "count" to intProp("Number of messages (max 100)"),
            required = listOf("channel_id", "count")), false, CAT, "get") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val count = (args["count"]!!.jsonPrimitive.int).coerceIn(1, 100)
            val msgs = ch.history.retrievePast(count).complete()
            msgs.joinToString("\n") { "[${it.id}] ${it.author.name}: ${it.contentRaw.take(200)}" }
        },

        Tool("pin_message", "Pin a message in a channel.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            required = listOf("channel_id", "message_id")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            ch.pinMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            "Message pinned"
        },

        Tool("unpin_message", "Unpin a message.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            required = listOf("channel_id", "message_id")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            ch.unpinMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            "Message unpinned"
        },

        Tool("add_reaction", "Add a reaction to a message.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            "emoji" to strProp("Unicode emoji or custom emoji format 'name:id'"),
            required = listOf("channel_id", "message_id", "emoji")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            ch.addReactionById(args["message_id"]!!.jsonPrimitive.content, net.dv8tion.jda.api.entities.emoji.Emoji.fromFormatted(args["emoji"]!!.jsonPrimitive.content)).complete()
            "Reaction added"
        },

        Tool("remove_reaction", "Remove a reaction from a message (bot's own reaction, or any user's if user_id given).", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            "emoji" to strProp("Unicode emoji or custom emoji format 'name:id'"),
            "user_id" to strProp("User ID whose reaction to remove (omit to remove bot's own)"),
            required = listOf("channel_id", "message_id", "emoji")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val msg = ch.retrieveMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            val emoji = net.dv8tion.jda.api.entities.emoji.Emoji.fromFormatted(args["emoji"]!!.jsonPrimitive.content)
            val userId = args["user_id"]?.jsonPrimitive?.contentOrNull
            if (userId != null) {
                val user = ctx.jda.retrieveUserById(userId).complete()
                msg.removeReaction(emoji, user).complete()
            } else {
                msg.removeReaction(emoji).complete()
            }
            "Reaction removed"
        },

        Tool("get_reactions", "Get the list of users who reacted with a specific emoji on a message.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            "emoji" to strProp("Unicode emoji or 'name:id' for custom emoji"),
            required = listOf("channel_id", "message_id", "emoji")), false, CAT, "get") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val msg = ch.retrieveMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            val emojiCode = net.dv8tion.jda.api.entities.emoji.Emoji.fromFormatted(args["emoji"]!!.jsonPrimitive.content).asReactionCode
            val reaction = msg.reactions.find { it.emoji.asReactionCode == emojiCode }
                ?: return@Tool "No reaction found with that emoji"
            val users = reaction.retrieveUsers().complete()
            if (users.isEmpty()) "No users" else users.joinToString("\n") { "${it.name} [${it.id}]" }
        },

        Tool("clear_reactions", "Clear all reactions, or all reactions of a specific emoji, from a message.", schema(
            "channel_id" to strProp("Channel ID"),
            "message_id" to strProp("Message ID"),
            "emoji" to strProp("Emoji to clear (omit to clear all reactions)"),
            required = listOf("channel_id", "message_id")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val msg = ch.retrieveMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            val emojiStr = args["emoji"]?.jsonPrimitive?.contentOrNull
            if (emojiStr != null) {
                msg.clearReactions(net.dv8tion.jda.api.entities.emoji.Emoji.fromFormatted(emojiStr)).complete()
            } else {
                msg.clearReactions().complete()
            }
            "Reactions cleared"
        },

        Tool("get_pinned_messages", "Get all pinned messages in a channel.", schema(
            "channel_id" to strProp("Channel ID"), required = listOf("channel_id")), false, CAT, "get") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val pinned = ch.retrievePinnedMessages().complete()
            if (pinned.isEmpty()) "No pinned messages"
            else pinned.joinToString("\n") { "[${it.id}] ${it.author.name}: ${it.contentRaw.take(200)}" }
        },

        Tool("publish_message", "Cross-post (publish) a message from an announcement channel to all followers.", schema(
            "channel_id" to strProp("Announcement channel ID"),
            "message_id" to strProp("Message ID to publish"),
            required = listOf("channel_id", "message_id")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getNewsChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Announcement channel not found"
            ch.crosspostMessageById(args["message_id"]!!.jsonPrimitive.content).complete()
            "Message published to all followers"
        },

        Tool("search_messages", "Search for messages containing a keyword in a channel (scans recent history).", schema(
            "channel_id" to strProp("Channel ID"),
            "query" to strProp("Search term"),
            "limit" to intProp("Max messages to scan (default 200)"),
            required = listOf("channel_id", "query")), false, CAT, "get") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val q = args["query"]!!.jsonPrimitive.content.lowercase()
            val limit = args["limit"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 200) ?: 200
            val msgs = ch.history.retrievePast(limit).complete()
                .filter { q in it.contentRaw.lowercase() }
            if (msgs.isEmpty()) "No messages found containing '$q'"
            else msgs.take(20).joinToString("\n") { "[${it.id}] ${it.author.name}: ${it.contentRaw.take(200)}" }
        },
    )
}
