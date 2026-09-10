package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.audit.ActionType

private const val CAT = "audit_log"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object AuditLogTools {
    val all: List<Tool> = listOf(

        Tool("get_audit_log_full", "Retrieve audit log entries with rich filtering options.", schema(
            "action_type" to strProp("Action type name to filter by (e.g. BAN_ADD, MEMBER_KICK, CHANNEL_CREATE). Leave blank for all."),
            "user_id" to strProp("Filter by the ID of the user who performed the action"),
            "limit" to intProp("Number of entries (1–100, default 25)"),
            required = listOf()), false, CAT, "get") { args, ctx ->
            val g = guild(ctx)
            val limit = args["limit"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 100) ?: 25
            var query = g.retrieveAuditLogs().limit(limit)
            args["action_type"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { typeName ->
                val actionType = runCatching { ActionType.valueOf(typeName) }.getOrNull()
                    ?: return@Tool "Unknown action type '$typeName'. Valid types: ${ActionType.values().joinToString()}"
                query = query.type(actionType)
            }
            args["user_id"]?.jsonPrimitive?.contentOrNull?.let { uid ->
                query = query.user(net.dv8tion.jda.api.entities.UserSnowflake.fromId(uid))
            }
            val entries = query.complete()
            if (entries.isEmpty()) "No audit log entries found"
            else entries.joinToString("\n") { e ->
                "[${e.timeCreated.toLocalDateTime()}] ${e.type.name} by ${e.user?.name ?: "unknown"}" +
                    (e.targetId?.let { " → target:$it" } ?: "") +
                    (e.reason?.let { " — \"$it\"" } ?: "")
            }
        },

        Tool("get_audit_log_for_user", "Get recent audit actions performed ON a specific user (bans, kicks, role changes).", schema(
            "user_id" to strProp("Target user ID"),
            "limit" to intProp("Number of entries (default 20)"),
            required = listOf("user_id")), false, CAT, "get") { args, ctx ->
            val userId = args["user_id"]!!.jsonPrimitive.content
            val limit = args["limit"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 100) ?: 20
            val entries = guild(ctx).retrieveAuditLogs().limit(limit).complete()
                .filter { it.targetId == userId }
            if (entries.isEmpty()) "No audit log entries for user $userId"
            else entries.joinToString("\n") { e ->
                "[${e.timeCreated.toLocalDateTime()}] ${e.type.name} by ${e.user?.name ?: "unknown"}" +
                    (e.reason?.let { " — \"$it\"" } ?: "")
            }
        },

        Tool("list_audit_action_types", "List all available audit log action type names.", schema(), false, CAT, "get") { _, _ ->
            ActionType.values().joinToString("\n") { it.name }
        },
    )
}
