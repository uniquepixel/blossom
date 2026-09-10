package dev.blossom.tools

import kotlinx.serialization.json.JsonObject
import net.dv8tion.jda.api.JDA

/**
 * Context passed to every tool handler at execution time.
 * Kept in one place so handlers don't need to reach into the session directly.
 */
data class ToolContext(
    val jda: JDA,
    val guildId: String,
    val threadId: String,
    /** Allowed categories for subagents; empty = no restriction (parent session). */
    val allowedCategories: Set<String> = emptySet(),
    /** Non-null when Blossom was summoned by a user; tools must scope reads to this user. */
    val requesterId: String? = null,
)

/**
 * A single callable tool exposed to the model.
 *
 * @param name          OpenAI-compatible tool name (snake_case, unique globally).
 * @param description   Shown to the model as its understanding of what this does.
 * @param parameters    JSON Schema object for the tool's arguments.
 * @param mutating      If true, requires human/parent approval before execution.
 * @param category      Registry category (e.g. "channels").
 * @param subcategory   Registry subcategory (e.g. "get" | "manage").
 * @param handler       Suspend function: (args: JsonObject, ctx: ToolContext) → result string.
 */
data class Tool(
    val name: String,
    val description: String,
    val parameters: JsonObject,
    val mutating: Boolean,
    val category: String,
    val subcategory: String,
    val handler: suspend (args: JsonObject, ctx: ToolContext) -> String,
)

/** Wire format sent to the model for a single tool. */
data class ToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

fun Tool.toSpec() = ToolSpec(name, description, parameters)
