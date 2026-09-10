package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.Permission

private const val CAT = "roles"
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

object RoleTools {
    val all: List<Tool> = listOf(

        Tool("list_roles", "List all roles in the server with their permissions.", schema(), false, CAT, "get") { _, ctx ->
            guild(ctx).roles.joinToString("\n") { r ->
                "${r.name} [${r.id}] color=${r.colorRaw} pos=${r.position} perms=${r.permissions.joinToString { it.name }}"
            }.ifEmpty { "No roles" }
        },

        Tool("get_role", "Get info about a specific role.", schema("role_id" to strProp("Role ID"), required = listOf("role_id")), false, CAT, "get") { args, ctx ->
            val r = guild(ctx).getRoleById(args["role_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Role not found"
            buildString {
                appendLine("Name: ${r.name}")
                appendLine("ID: ${r.id}")
                appendLine("Color: ${r.colorRaw}")
                appendLine("Position: ${r.position}")
                appendLine("Hoisted: ${r.isHoisted}")
                appendLine("Mentionable: ${r.isMentionable}")
                appendLine("Managed: ${r.isManaged}")
                appendLine("Permissions: ${r.permissions.joinToString { it.name }}")
            }
        },

        Tool("create_role", "Create a new role.", schema(
            "name" to strProp("Role name"),
            "color" to intProp("Color as integer (e.g. 0xFF0000 for red)"),
            "hoisted" to boolProp("Show members with this role separately"),
            "mentionable" to boolProp("Allow anyone to @mention this role"),
            "permissions" to strProp("Comma-separated permission names (e.g. SEND_MESSAGES,VIEW_CHANNEL)"),
            required = listOf("name")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val action = g.createRole().setName(args["name"]!!.jsonPrimitive.content)
            args["color"]?.jsonPrimitive?.intOrNull?.let { action.setColor(it) }
            args["hoisted"]?.jsonPrimitive?.booleanOrNull?.let { action.setHoisted(it) }
            args["mentionable"]?.jsonPrimitive?.booleanOrNull?.let { action.setMentionable(it) }
            args["permissions"]?.jsonPrimitive?.contentOrNull?.let { permsStr ->
                val perms = permsStr.split(",").mapNotNull { runCatching { Permission.valueOf(it.trim()) }.getOrNull() }
                action.setPermissions(perms)
            }
            val role = action.complete()
            "Created role '${role.name}' [${role.id}]"
        },

        Tool("edit_role", "Edit an existing role's name, color, or permissions.", schema(
            "role_id" to strProp("Role ID"),
            "name" to strProp("New name"),
            "color" to intProp("New color as integer"),
            "hoisted" to boolProp("Hoisted flag"),
            "mentionable" to boolProp("Mentionable flag"),
            "permissions" to strProp("Comma-separated permission names (replaces current permissions)"),
            required = listOf("role_id")), true, CAT, "manage") { args, ctx ->
            val r = guild(ctx).getRoleById(args["role_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Role not found"
            val mgr = r.manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["color"]?.jsonPrimitive?.intOrNull?.let { mgr.setColor(it) }
            args["hoisted"]?.jsonPrimitive?.booleanOrNull?.let { mgr.setHoisted(it) }
            args["mentionable"]?.jsonPrimitive?.booleanOrNull?.let { mgr.setMentionable(it) }
            args["permissions"]?.jsonPrimitive?.contentOrNull?.let { permsStr ->
                val perms = permsStr.split(",").mapNotNull { runCatching { Permission.valueOf(it.trim()) }.getOrNull() }
                mgr.setPermissions(perms)
            }
            mgr.complete()
            "Role updated"
        },

        Tool("delete_role", "Delete a role.", schema("role_id" to strProp("Role ID"), required = listOf("role_id")), true, CAT, "manage") { args, ctx ->
            val r = guild(ctx).getRoleById(args["role_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Role not found"
            val name = r.name
            r.delete().complete()
            "Deleted role '$name'"
        },

        Tool("get_members_with_role", "Get members who have a specific role.", schema("role_id" to strProp("Role ID"), required = listOf("role_id")), false, CAT, "get") { args, ctx ->
            val g = guild(ctx)
            val r = g.getRoleById(args["role_id"]!!.jsonPrimitive.content) ?: return@Tool "Role not found"
            val members = g.getMembersWithRoles(r)
            if (members.isEmpty()) "No members with role '${r.name}'"
            else members.take(50).joinToString("\n") { "${it.user.name} [${it.id}]" }
        },

        Tool("set_role_position", "Move a role to a specific position in the hierarchy.", schema(
            "role_id" to strProp("Role ID"),
            "position" to intProp("New position (higher = more powerful)"),
            required = listOf("role_id", "position")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val r = g.getRoleById(args["role_id"]!!.jsonPrimitive.content) ?: return@Tool "Role not found"
            g.modifyRolePositions().selectPosition(r).moveTo(args["position"]!!.jsonPrimitive.int).complete()
            "Role position updated"
        },
    )
}
