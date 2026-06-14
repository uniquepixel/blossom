package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel

private const val CAT = "threads"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun boolProp(desc: String) = buildJsonObject { put("type", "boolean"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object ThreadTools {
    val all: List<Tool> = listOf(

        Tool("list_threads", "List active threads in a channel or across the server.", schema(
            "channel_id" to strProp("Channel ID (omit for all server threads)"),
            required = listOf()), false, CAT, "get") { args, ctx ->
            val g = guild(ctx)
            val threads = args["channel_id"]?.jsonPrimitive?.contentOrNull?.let { id ->
                g.getTextChannelById(id)?.threadChannels ?: emptyList()
            } ?: g.threadChannels
            if (threads.isEmpty()) "No active threads"
            else threads.take(30).joinToString("\n") { "[${it.id}] ${it.name} (archived: ${it.isArchived}, locked: ${it.isLocked})" }
        },

        Tool("get_thread", "Get info about a thread.", schema("thread_id" to strProp("Thread ID"), required = listOf("thread_id")), false, CAT, "get") { args, ctx ->
            val t = guild(ctx).getThreadChannelById(args["thread_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Thread not found"
            buildString {
                appendLine("Name: ${t.name}")
                appendLine("ID: ${t.id}")
                appendLine("Archived: ${t.isArchived}")
                appendLine("Locked: ${t.isLocked}")
                appendLine("Auto-archive: ${t.autoArchiveDuration} min")
                appendLine("Parent: ${t.parentChannel.name}")
                appendLine("Owner: ${t.ownerId}")
                appendLine("Members: ${t.memberCount}")
                appendLine("Messages: ${t.messageCount}")
            }
        },

        Tool("create_thread", "Create a new public thread in a text channel.", schema(
            "channel_id" to strProp("Parent text channel ID"),
            "name" to strProp("Thread name"),
            "auto_archive_minutes" to intProp("Auto-archive duration (60, 1440, 4320, 10080)"),
            required = listOf("channel_id", "name")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val archiveMin = args["auto_archive_minutes"]?.jsonPrimitive?.intOrNull
                ?.let { ThreadChannel.AutoArchiveDuration.fromKey(it) }
                ?: ThreadChannel.AutoArchiveDuration.TIME_1_HOUR
            val thread = ch.createThreadChannel(args["name"]!!.jsonPrimitive.content)
                .setAutoArchiveDuration(archiveMin).complete()
            "Created thread '${thread.name}' [${thread.id}]"
        },

        Tool("archive_thread", "Archive a thread.", schema("thread_id" to strProp("Thread ID"), required = listOf("thread_id")), true, CAT, "manage") { args, ctx ->
            val t = guild(ctx).getThreadChannelById(args["thread_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Thread not found"
            t.manager.setArchived(true).complete()
            "Thread archived"
        },

        Tool("unarchive_thread", "Unarchive (reopen) a thread.", schema("thread_id" to strProp("Thread ID"), required = listOf("thread_id")), true, CAT, "manage") { args, ctx ->
            val t = guild(ctx).getThreadChannelById(args["thread_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Thread not found"
            t.manager.setArchived(false).complete()
            "Thread unarchived"
        },

        Tool("lock_thread", "Lock a thread so only moderators can post.", schema("thread_id" to strProp("Thread ID"), required = listOf("thread_id")), true, CAT, "manage") { args, ctx ->
            val t = guild(ctx).getThreadChannelById(args["thread_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Thread not found"
            t.manager.setLocked(true).complete()
            "Thread locked"
        },

        Tool("unlock_thread", "Unlock a previously locked thread.", schema("thread_id" to strProp("Thread ID"), required = listOf("thread_id")), true, CAT, "manage") { args, ctx ->
            val t = guild(ctx).getThreadChannelById(args["thread_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Thread not found"
            t.manager.setLocked(false).complete()
            "Thread unlocked"
        },

        Tool("create_forum_post", "Create a new post (thread) in a forum channel.", schema(
            "forum_channel_id" to strProp("Forum channel ID"),
            "title" to strProp("Post title"),
            "content" to strProp("Initial message content"),
            required = listOf("forum_channel_id", "title", "content")), true, CAT, "manage") { args, ctx ->
            val forum = ctx.jda.getForumChannelById(args["forum_channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Forum channel not found"
            val post = forum.createForumPost(
                args["title"]!!.jsonPrimitive.content,
                net.dv8tion.jda.api.utils.messages.MessageCreateData.fromContent(args["content"]!!.jsonPrimitive.content)
            ).complete()
            "Created forum post '${post.threadChannel.name}' [${post.threadChannel.id}]"
        },

        Tool("rename_thread", "Rename a thread.", schema("thread_id" to strProp("Thread ID"), "name" to strProp("New name"), required = listOf("thread_id", "name")), true, CAT, "manage") { args, ctx ->
            val t = guild(ctx).getThreadChannelById(args["thread_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Thread not found"
            t.manager.setName(args["name"]!!.jsonPrimitive.content).complete()
            "Thread renamed"
        },

        Tool("delete_thread", "Permanently delete a thread.", schema("thread_id" to strProp("Thread ID"), required = listOf("thread_id")), true, CAT, "manage") { args, ctx ->
            val t = guild(ctx).getThreadChannelById(args["thread_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Thread not found"
            t.delete().complete()
            "Thread deleted"
        },
    )
}
