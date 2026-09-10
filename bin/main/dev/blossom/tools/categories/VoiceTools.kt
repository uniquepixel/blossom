package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*

private const val CAT = "voice"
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

object VoiceTools {
    val all: List<Tool> = listOf(

        Tool("list_voice_channels", "List all voice channels and their current members.", schema(), false, CAT, "get") { _, ctx ->
            val g = guild(ctx)
            g.voiceChannels.joinToString("\n") { vc ->
                val members = vc.members.joinToString { it.user.name }
                "${vc.name} [${vc.id}] limit=${vc.userLimit} members=[${members.ifEmpty { "empty" }}]"
            }.ifEmpty { "No voice channels" }
        },

        Tool("get_voice_state", "Get the current voice state of a member.", schema("member_id" to strProp("Member ID"), required = listOf("member_id")), false, CAT, "get") { args, ctx ->
            val m = guild(ctx).getMemberById(args["member_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Member not found"
            val vs = m.voiceState ?: return@Tool "No voice state"
            buildString {
                appendLine("In voice: ${vs.channel != null}")
                appendLine("Channel: ${vs.channel?.name ?: "none"}")
                appendLine("Muted: ${vs.isMuted}")
                appendLine("Deafened: ${vs.isDeafened}")
                appendLine("Self-muted: ${vs.isSelfMuted}")
                appendLine("Self-deafened: ${vs.isSelfDeafened}")
                appendLine("Streaming: ${vs.isStream}")
                appendLine("Video: ${vs.isSendingVideo}")
                appendLine("Suppressed (stage): ${vs.isSuppressed}")
            }
        },

        Tool("move_member_to_voice", "Move a member to a different voice channel.", schema(
            "member_id" to strProp("Member ID"),
            "channel_id" to strProp("Target voice channel ID"),
            required = listOf("member_id", "channel_id")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            val vc = g.getVoiceChannelById(args["channel_id"]!!.jsonPrimitive.content) ?: return@Tool "Voice channel not found"
            g.moveVoiceMember(m, vc).complete()
            "Moved ${m.user.name} to ${vc.name}"
        },

        Tool("disconnect_member_from_voice", "Disconnect a member from their current voice channel.", schema("member_id" to strProp("Member ID"), required = listOf("member_id")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            g.kickVoiceMember(m).complete()
            "Disconnected ${m.user.name} from voice"
        },

        Tool("server_mute_member", "Server-mute or unmute a member in voice.", schema(
            "member_id" to strProp("Member ID"),
            "muted" to boolProp("true to mute, false to unmute"),
            required = listOf("member_id", "muted")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            g.mute(m, args["muted"]!!.jsonPrimitive.boolean).complete()
            if (args["muted"]!!.jsonPrimitive.boolean) "Server-muted ${m.user.name}" else "Server-unmuted ${m.user.name}"
        },

        Tool("server_deafen_member", "Server-deafen or undeafen a member in voice.", schema(
            "member_id" to strProp("Member ID"),
            "deafened" to boolProp("true to deafen, false to undeafen"),
            required = listOf("member_id", "deafened")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val m = g.getMemberById(args["member_id"]!!.jsonPrimitive.content) ?: return@Tool "Member not found"
            g.deafen(m, args["deafened"]!!.jsonPrimitive.boolean).complete()
            if (args["deafened"]!!.jsonPrimitive.boolean) "Server-deafened ${m.user.name}" else "Server-undeafened ${m.user.name}"
        },

        Tool("edit_voice_channel", "Edit a voice channel's name, bitrate, or user limit.", schema(
            "channel_id" to strProp("Voice channel ID"),
            "name" to strProp("New name"),
            "bitrate" to intProp("Bitrate in bps (e.g. 64000)"),
            "user_limit" to intProp("User limit (0 = unlimited)"),
            required = listOf("channel_id")), true, CAT, "manage") { args, ctx ->
            val vc = guild(ctx).getVoiceChannelById(args["channel_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Voice channel not found"
            val mgr = vc.manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["bitrate"]?.jsonPrimitive?.intOrNull?.let { mgr.setBitrate(it) }
            val limit = args["user_limit"]?.jsonPrimitive?.intOrNull
            if (limit != null) mgr.setUserLimit(limit)
            mgr.complete()
            "Voice channel updated"
        },
    )
}
