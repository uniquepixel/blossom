package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*

private const val CAT = "members"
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

object MemberTools {
    val all: List<Tool> = listOf(

        Tool("get_member", "Get info about a guild member by ID.", schema("member_id" to strProp("Member ID"), required = listOf("member_id")), false, CAT, "get") { args, ctx ->
            val m = guild(ctx).getMemberById(args["member_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Member not found"
            buildString {
                appendLine("Name: ${m.user.name} (${m.effectiveName})")
                appendLine("ID: ${m.id}")
                appendLine("Joined: ${m.timeJoined}")
                appendLine("Roles: ${m.roles.joinToString { it.name }}")
                appendLine("Boosting: ${m.timeBoosted != null}")
                appendLine("Pending: ${m.isPending}")
            }
        },

        Tool("list_members", "List all members in the server (fetches from API, may be slow for large servers).", schema("limit" to intProp("Max members to return (default 100)")), false, CAT, "get") { args, ctx ->
            val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 100
            val members = guild(ctx).loadMembers().get().take(limit)
            members.joinToString("\n") { "${it.user.name} [${it.id}] roles: ${it.roles.joinToString { r -> r.name }}" }
        },

        Tool("find_member_by_name", "Find members whose username or nickname contains the query.", schema("query" to strProp("Name search query"), required = listOf("query")), false, CAT, "get") { args, ctx ->
            val q = args["query"]!!.jsonPrimitive.content.lowercase()
            val g = guild(ctx)
            g.memberCache.filter { q in it.user.name.lowercase() || q in (it.nickname ?: "").lowercase() }
                .take(20)
                .joinToString("\n") { "${it.user.name} (${it.nickname ?: "no nick"}) [${it.id}]" }
                .ifEmpty { "No cached members matching '$q' (try list_members first to populate cache)" }
        },

        Tool("kick_member", "Kick a member from the server.", schema(
            "member_id" to strProp("Member ID"),
            "reason" to strProp("Reason for kick"),
            required = listOf("member_id")), true, CAT, "moderate") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Member not found"
            val reason = args["reason"]?.jsonPrimitive?.contentOrNull ?: "No reason provided"
            g.kick(m).reason(reason).complete()
            "Kicked ${m.user.name}"
        },

        Tool("ban_member", "Ban a member from the server.", schema(
            "member_id" to strProp("Member ID"),
            "reason" to strProp("Reason for ban"),
            "delete_message_days" to intProp("Days of messages to delete (0-7, default 0)"),
            required = listOf("member_id")), true, CAT, "moderate") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Member not found"
            val reason = args["reason"]?.jsonPrimitive?.contentOrNull ?: "No reason provided"
            val days = args["delete_message_days"]?.jsonPrimitive?.intOrNull?.coerceIn(0, 7) ?: 0
            g.ban(m, days, java.util.concurrent.TimeUnit.DAYS).reason(reason).complete()
            "Banned ${m.user.name}"
        },

        Tool("unban_member", "Unban a user by ID.", schema("user_id" to strProp("User ID to unban"), required = listOf("user_id")), true, CAT, "moderate") { args, ctx ->
            guild(ctx).unban(net.dv8tion.jda.api.entities.UserSnowflake.fromId(args["user_id"]!!.jsonPrimitive.content)).complete()
            "User unbanned"
        },

        Tool("timeout_member", "Timeout (mute) a member for a duration.", schema(
            "member_id" to strProp("Member ID"),
            "minutes" to intProp("Timeout duration in minutes"),
            "reason" to strProp("Reason"),
            required = listOf("member_id", "minutes")), true, CAT, "moderate") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Member not found"
            val mins = args["minutes"]!!.jsonPrimitive.int
            val reason = args["reason"]?.jsonPrimitive?.contentOrNull ?: "No reason provided"
            g.timeoutFor(m, mins.toLong(), java.util.concurrent.TimeUnit.MINUTES).reason(reason).complete()
            "Timed out ${m.user.name} for $mins minutes"
        },

        Tool("remove_timeout", "Remove an active timeout from a member.", schema("member_id" to strProp("Member ID"), required = listOf("member_id")), true, CAT, "moderate") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Member not found"
            g.removeTimeout(m).complete()
            "Timeout removed from ${m.user.name}"
        },

        Tool("add_role_to_member", "Add a role to a member.", schema(
            "member_id" to strProp("Member ID"),
            "role_id" to strProp("Role ID"),
            required = listOf("member_id", "role_id")), true, CAT, "roles") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            val r = g.getRoleById(args["role_id"]!!.jsonPrimitive.content) ?: return@Tool "Role not found"
            g.addRoleToMember(m, r).complete()
            "Role '${r.name}' added to ${m.user.name}"
        },

        Tool("remove_role_from_member", "Remove a role from a member.", schema(
            "member_id" to strProp("Member ID"),
            "role_id" to strProp("Role ID"),
            required = listOf("member_id", "role_id")), true, CAT, "roles") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            val r = g.getRoleById(args["role_id"]!!.jsonPrimitive.content) ?: return@Tool "Role not found"
            g.removeRoleFromMember(m, r).complete()
            "Role '${r.name}' removed from ${m.user.name}"
        },

        Tool("set_member_nickname", "Set or clear a member's server nickname.", schema(
            "member_id" to strProp("Member ID"),
            "nickname" to strProp("New nickname (empty string to clear)"),
            required = listOf("member_id")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            val nick = args["nickname"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }
            g.modifyNickname(m, nick).complete()
            if (nick == null) "Nickname cleared for ${m.user.name}" else "Nickname set to '$nick'"
        },

        Tool("get_banned_users", "Get the list of banned users in the server.", schema(), false, CAT, "get") { _, ctx ->
            val bans = guild(ctx).retrieveBanList().complete()
            if (bans.isEmpty()) "No bans"
            else bans.take(50).joinToString("\n") { "${it.user.name} [${it.user.id}] — ${it.reason ?: "no reason"}" }
        },
    )
}
