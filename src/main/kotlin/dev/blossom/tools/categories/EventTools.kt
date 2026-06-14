package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.entities.ScheduledEvent

private const val CAT = "events"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object EventTools {
    val all: List<Tool> = listOf(

        Tool("list_scheduled_events", "List all scheduled events in the server.", schema(), false, CAT, "get") { _, ctx ->
            val events = guild(ctx).scheduledEvents
            if (events.isEmpty()) "No scheduled events"
            else events.joinToString("\n") { e ->
                "${e.name} [${e.id}] status=${e.status} start=${e.startTime} subscribers=${"?"}"
            }
        },

        Tool("get_scheduled_event", "Get details about a scheduled event.", schema("event_id" to strProp("Event ID"), required = listOf("event_id")), false, CAT, "get") { args, ctx ->
            val e = guild(ctx).getScheduledEventById(args["event_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Event not found"
            buildString {
                appendLine("Name: ${e.name}")
                appendLine("Description: ${e.description ?: "none"}")
                appendLine("Status: ${e.status}")
                appendLine("Start: ${e.startTime}")
                appendLine("End: ${e.endTime ?: "none"}")
                appendLine("Location: ${e.location ?: e.channel?.name ?: "none"}")
                appendLine("Subscribers: ${"?"}")
            }
        },

        Tool("create_scheduled_event", "Create a scheduled event (voice channel or external location).", schema(
            "name" to strProp("Event name"),
            "description" to strProp("Event description"),
            "start_time_iso" to strProp("Start time in ISO-8601 (e.g. 2024-12-31T20:00:00Z)"),
            "end_time_iso" to strProp("End time in ISO-8601 (required for external events)"),
            "voice_channel_id" to strProp("Voice channel ID (for voice events)"),
            "location" to strProp("External location string (for external events)"),
            required = listOf("name", "start_time_iso")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val name = args["name"]!!.jsonPrimitive.content
            val startTime = java.time.OffsetDateTime.parse(args["start_time_iso"]!!.jsonPrimitive.content)
            val vcId = args["voice_channel_id"]?.jsonPrimitive?.contentOrNull
            val location = args["location"]?.jsonPrimitive?.contentOrNull
            val endTimeStr = args["end_time_iso"]?.jsonPrimitive?.contentOrNull

            val action = if (vcId != null) {
                val vc = g.getVoiceChannelById(vcId) ?: return@Tool "Voice channel not found"
                g.createScheduledEvent(name, vc, startTime)
            } else if (location != null && endTimeStr != null) {
                val endTime = java.time.OffsetDateTime.parse(endTimeStr)
                g.createScheduledEvent(name, location, startTime, endTime)
            } else {
                return@Tool "Provide either voice_channel_id or (location + end_time_iso)"
            }
            args["description"]?.jsonPrimitive?.contentOrNull?.let { action.setDescription(it) }
            val event = action.complete()
            "Created event '${event.name}' [${event.id}]"
        },

        Tool("edit_scheduled_event", "Edit an existing scheduled event's name, description, start/end time, or location.", schema(
            "event_id" to strProp("Event ID"),
            "name" to strProp("New event name"),
            "description" to strProp("New event description"),
            "start_time_iso" to strProp("New start time in ISO-8601"),
            "end_time_iso" to strProp("New end time in ISO-8601"),
            "location" to strProp("New external location string"),
            required = listOf("event_id")), true, CAT, "manage") { args, ctx ->
            val e = guild(ctx).getScheduledEventById(args["event_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Event not found"
            val mgr = e.manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["description"]?.jsonPrimitive?.contentOrNull?.let { mgr.setDescription(it) }
            args["start_time_iso"]?.jsonPrimitive?.contentOrNull?.let { mgr.setStartTime(java.time.OffsetDateTime.parse(it)) }
            args["end_time_iso"]?.jsonPrimitive?.contentOrNull?.let { mgr.setEndTime(java.time.OffsetDateTime.parse(it)) }
            args["location"]?.jsonPrimitive?.contentOrNull?.let { mgr.setLocation(it) }
            mgr.complete()
            "Scheduled event updated"
        },

        Tool("cancel_scheduled_event", "Cancel (delete) a scheduled event.", schema("event_id" to strProp("Event ID"), required = listOf("event_id")), true, CAT, "manage") { args, ctx ->
            val e = guild(ctx).getScheduledEventById(args["event_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Event not found"
            e.delete().complete()
            "Event '${e.name}' cancelled"
        },
    )
}
