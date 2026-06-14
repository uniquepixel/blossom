package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.entities.Icon

private const val CAT = "emoji_stickers"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object EmojiStickerTools {
    val all: List<Tool> = listOf(

        Tool("list_emojis", "List all custom emojis in the server.", schema(), false, CAT, "get") { _, ctx ->
            val emojis = guild(ctx).emojis
            if (emojis.isEmpty()) "No custom emojis"
            else emojis.joinToString("\n") { ":${it.name}: [${it.id}] animated=${it.isAnimated} managed=${it.isManaged}" }
        },

        Tool("list_stickers", "List all custom stickers in the server.", schema(), false, CAT, "get") { _, ctx ->
            val stickers = guild(ctx).stickers
            if (stickers.isEmpty()) "No custom stickers"
            else stickers.joinToString("\n") { "${it.name} [${it.id}] format=${it.formatType}" }
        },

        Tool("get_emoji", "Get info about a specific emoji.", schema("emoji_id" to strProp("Emoji ID"), required = listOf("emoji_id")), false, CAT, "get") { args, ctx ->
            val e = guild(ctx).getEmojiById(args["emoji_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Emoji not found"
            "Name: ${e.name}\nID: ${e.id}\nAnimated: ${e.isAnimated}\nManaged: ${e.isManaged}\nRoles: ${e.roles.joinToString { it.name }}"
        },

        Tool("create_emoji", "Create a custom emoji from a URL.", schema(
            "name" to strProp("Emoji name (alphanumeric + underscores)"),
            "image_url" to strProp("Image URL (PNG/GIF, max 256KB)"),
            required = listOf("name", "image_url")), true, CAT, "manage") { args, ctx ->
            val icon = Icon.from(java.net.URI(args["image_url"]!!.jsonPrimitive.content).toURL().openStream(), Icon.IconType.PNG)
            val emoji = guild(ctx).createEmoji(args["name"]!!.jsonPrimitive.content, icon).complete()
            "Created emoji :${emoji.name}: [${emoji.id}]"
        },

        Tool("rename_emoji", "Rename a custom emoji.", schema(
            "emoji_id" to strProp("Emoji ID"),
            "name" to strProp("New name"),
            required = listOf("emoji_id", "name")), true, CAT, "manage") { args, ctx ->
            val e = guild(ctx).getEmojiById(args["emoji_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Emoji not found"
            e.manager.setName(args["name"]!!.jsonPrimitive.content).complete()
            "Emoji renamed"
        },

        Tool("delete_emoji", "Delete a custom emoji.", schema("emoji_id" to strProp("Emoji ID"), required = listOf("emoji_id")), true, CAT, "manage") { args, ctx ->
            val e = guild(ctx).getEmojiById(args["emoji_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Emoji not found"
            e.delete().complete()
            "Emoji deleted"
        },

        Tool("create_sticker", "Upload a new custom sticker from an image URL (PNG/APNG, max 512KB).", schema(
            "name" to strProp("Sticker name (2-30 chars)"),
            "description" to strProp("Sticker description (2-100 chars)"),
            "related_emoji" to strProp("A single Unicode emoji related to this sticker"),
            "image_url" to strProp("URL of the sticker image (PNG or APNG)"),
            required = listOf("name", "description", "related_emoji", "image_url")), true, CAT, "manage") { args, ctx ->
            val url = args["image_url"]!!.jsonPrimitive.content
            val bytes = java.net.URI(url).toURL().readBytes()
            val upload = net.dv8tion.jda.api.utils.FileUpload.fromData(bytes, "sticker.png")
            val sticker = guild(ctx).createSticker(
                args["name"]!!.jsonPrimitive.content,
                args["description"]!!.jsonPrimitive.content,
                upload,
                args["related_emoji"]!!.jsonPrimitive.content,
            ).complete()
            "Created sticker '${sticker.name}' [${sticker.id}]"
        },

        Tool("rename_sticker", "Rename or update the description of a custom sticker.", schema(
            "sticker_id" to strProp("Sticker ID"),
            "name" to strProp("New name"),
            "description" to strProp("New description"),
            required = listOf("sticker_id")), true, CAT, "manage") { args, ctx ->
            val s = guild(ctx).getStickerById(args["sticker_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Sticker not found"
            val mgr = s.manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["description"]?.jsonPrimitive?.contentOrNull?.let { mgr.setDescription(it) }
            mgr.complete()
            "Sticker updated"
        },

        Tool("delete_sticker", "Delete a custom sticker.", schema("sticker_id" to strProp("Sticker ID"), required = listOf("sticker_id")), true, CAT, "manage") { args, ctx ->
            val s = guild(ctx).getStickerById(args["sticker_id"]!!.jsonPrimitive.content)
                ?: return@Tool "Sticker not found"
            s.delete().complete()
            "Sticker deleted"
        },
    )
}
