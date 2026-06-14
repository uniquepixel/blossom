package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*

private const val CAT = "invites"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object InviteTools {
    val all: List<Tool> = listOf(

        Tool("list_invites", "List all active invites in the server.", schema(), false, CAT, "get") { _, ctx ->
            val invites = guild(ctx).retrieveInvites().complete()
            if (invites.isEmpty()) "No active invites"
            else invites.joinToString("\n") { i ->
                "https://discord.gg/${i.code} — #${i.channel?.name ?: "?"} — by ${i.inviter?.name ?: "?"} — uses: ${i.uses}/${i.maxUses ?: "∞"}"
            }
        },

        Tool("get_invite", "Get info about a specific invite code.", schema("code" to strProp("Invite code"), required = listOf("code")), false, CAT, "get") { args, ctx ->
            val i = net.dv8tion.jda.api.entities.Invite.resolve(ctx.jda, args["code"]!!.jsonPrimitive.content).complete()
            buildString {
                appendLine("Code: ${i.code}")
                appendLine("Guild: ${i.guild?.name ?: "DM"}")
                appendLine("Channel: #${i.channel?.name ?: "?"}")
                appendLine("Inviter: ${i.inviter?.name ?: "?"}")
                appendLine("Uses: ${i.uses} / ${i.maxUses.takeIf { it > 0 } ?: "∞"}")
                appendLine("Temp: ${i.isTemporary}")
            }
        },

        Tool("create_channel_invite", "Create an invite for a specific channel.", schema(
            "channel_id" to strProp("Channel ID"),
            "max_uses" to intProp("Max uses (0 = unlimited)"),
            "max_age_hours" to intProp("Expiry hours (0 = never expires)"),
            "temporary" to strProp("'true' for temporary membership"),
            "unique" to strProp("'true' to always create a new invite"),
            required = listOf("channel_id")), true, CAT, "manage") { args, ctx ->
            val ch = ctx.jda.getTextChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Channel not found"
            val action = ch.createInvite()
            args["max_uses"]?.jsonPrimitive?.intOrNull?.let { action.setMaxUses(it) }
            args["max_age_hours"]?.jsonPrimitive?.intOrNull?.let { action.setMaxAge(it.toLong(), java.util.concurrent.TimeUnit.HOURS) }
            if (args["temporary"]?.jsonPrimitive?.contentOrNull == "true") action.setTemporary(true)
            if (args["unique"]?.jsonPrimitive?.contentOrNull == "true") action.setUnique(true)
            val invite = action.complete()
            "Created invite: https://discord.gg/${invite.code}"
        },

        Tool("revoke_invite", "Revoke (delete) an invite by code.", schema("code" to strProp("Invite code"), required = listOf("code")), true, CAT, "manage") { args, ctx ->
            val code = args["code"]!!.jsonPrimitive.content
            val invite = guild(ctx).retrieveInvites().complete().find { it.code == code }
                ?: return@Tool "Invite not found"
            invite.delete().complete()
            "Invite '$code' revoked"
        },
    )
}
