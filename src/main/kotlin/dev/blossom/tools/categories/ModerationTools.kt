package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.audit.ActionType

private const val CAT = "moderation"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object ModerationTools {
    val all: List<Tool> = listOf(

        Tool("get_audit_log", "Retrieve recent audit log entries, optionally filtered by action type.", schema(
            "action_type" to strProp("Filter by action type name (e.g. BAN_ADD, KICK, CHANNEL_CREATE) — leave blank for all"),
            "limit" to intProp("Number of entries (default 20, max 100)"),
            required = listOf()), false, CAT, "get") { args, ctx ->
            val g = guild(ctx)
            val limit = args["limit"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 100) ?: 20
            val entries = args["action_type"]?.jsonPrimitive?.contentOrNull?.let { typeName ->
                val actionType = runCatching { ActionType.valueOf(typeName) }.getOrNull()
                    ?: return@Tool "Unknown action type '$typeName'"
                g.retrieveAuditLogs().type(actionType).limit(limit).complete()
            } ?: g.retrieveAuditLogs().limit(limit).complete()
            entries.joinToString("\n") { e ->
                "[${e.type}] by ${e.user?.name ?: "unknown"} — ${e.reason ?: "no reason"} (${e.timeCreated})"
            }.ifEmpty { "No audit log entries" }
        },

        Tool("prune_inactive_members", "Prune members who have been inactive for N days and have no roles.", schema(
            "days" to intProp("Inactivity threshold in days (1–30)"),
            "dry_run" to strProp("'true' to count without actually pruning"),
            required = listOf("days")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val days = args["days"]!!.jsonPrimitive.int.coerceIn(1, 30)
            val dryRun = args["dry_run"]?.jsonPrimitive?.contentOrNull == "true"
            if (dryRun) {
                val count = g.retrievePrunableMemberCount(days).complete()
                "Would prune $count members inactive for $days+ days"
            } else {
                val count = g.prune(days).complete()
                "Pruned $count members"
            }
        },

        Tool("get_server_invites", "List all active invites in the server.", schema(), false, CAT, "get") { _, ctx ->
            val invites = guild(ctx).retrieveInvites().complete()
            if (invites.isEmpty()) "No active invites"
            else invites.joinToString("\n") { i ->
                "${i.code} — by ${i.inviter?.name ?: "unknown"} — #${i.channel?.name} — uses: ${i.uses}/${i.maxUses.takeIf { it > 0 } ?: "∞"}"
            }
        },

        Tool("delete_invite", "Delete a specific invite by code.", schema("code" to strProp("Invite code"), required = listOf("code")), true, CAT, "manage") { args, ctx ->
            val code = args["code"]!!.jsonPrimitive.content
            ctx.jda.getInviteUrl() // ensure JDA is valid
            guild(ctx).retrieveInvites().complete()
                .find { it.code == code }?.delete()?.complete()
                ?: return@Tool "Invite '$code' not found"
            "Invite '$code' deleted"
        },

        Tool("set_server_verification_level", "Set the server's member verification level.", schema(
            "level" to strProp("NONE | LOW | MEDIUM | HIGH | VERY_HIGH"),
            required = listOf("level")), true, CAT, "manage") { args, ctx ->
            val level = runCatching {
                net.dv8tion.jda.api.entities.Guild.VerificationLevel.valueOf(args["level"]!!.jsonPrimitive.content)
            }.getOrNull() ?: return@Tool "Invalid level. Use NONE, LOW, MEDIUM, HIGH, or VERY_HIGH"
            guild(ctx).manager.setVerificationLevel(level).complete()
            "Verification level set to $level"
        },

        Tool("set_explicit_content_filter", "Set the server's explicit content filter.", schema(
            "level" to strProp("DISABLED | WITHOUT_ROLES | ALL_MEMBERS"),
            required = listOf("level")), true, CAT, "manage") { args, ctx ->
            val level = runCatching {
                net.dv8tion.jda.api.entities.Guild.ExplicitContentLevel.valueOf(args["level"]!!.jsonPrimitive.content)
            }.getOrNull() ?: return@Tool "Invalid level. Use DISABLED, WITHOUT_ROLES, or ALL_MEMBERS"
            guild(ctx).manager.setExplicitContentLevel(level).complete()
            "Explicit content filter set to $level"
        },
    )
}
