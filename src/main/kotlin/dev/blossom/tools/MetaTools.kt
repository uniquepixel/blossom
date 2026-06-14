package dev.blossom.tools

import kotlinx.serialization.json.*

/**
 * The four always-on meta-tools.  These are included in every request regardless
 * of which categories the model has opened.
 *
 * list_tool_categories  – returns the full category/subcategory tree
 * get_category_tools    – opens a category and returns tool summaries
 * spawn_subagent        – creates a subagent thread for a subtask
 * finish                – signals the agent is done with the current task
 */
object MetaTools {

    val LIST_CATEGORIES = Tool(
        name = "list_tool_categories",
        description = "List all available tool categories and subcategories. " +
            "Call this first to discover what you can do before opening specific categories.",
        parameters = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
            put("required", JsonArray(emptyList()))
        },
        mutating = false,
        category = "_meta",
        subcategory = "meta",
        handler = { _, _ ->
            ToolRegistry.categoryTree()
        },
    )

    val GET_CATEGORY_TOOLS = Tool(
        name = "get_category_tools",
        description = "Retrieve and activate the tools in a category (and optionally a subcategory). " +
            "After calling this, those tools become available in your next request. " +
            "Returns a summary of each tool's name, description, and whether it requires approval.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("category") {
                    put("type", "string")
                    put("description", "Category name (from list_tool_categories)")
                }
                putJsonObject("subcategory") {
                    put("type", "string")
                    put("description", "Optional subcategory to load only a subset")
                }
            }
            put("required", buildJsonArray { add("category") })
        },
        mutating = false,
        category = "_meta",
        subcategory = "meta",
        handler = { args, _ ->
            val cat = args["category"]?.jsonPrimitive?.content ?: return@Tool "Missing 'category'"
            val sub = args["subcategory"]?.jsonPrimitive?.contentOrNull
            val tools = ToolRegistry.toolsFor(cat, sub)
            if (tools.isEmpty()) return@Tool "No tools found for category='$cat' subcategory='$sub'"
            buildString {
                appendLine("Tools in $cat${if (sub != null) "/$sub" else ""}:")
                for (t in tools) {
                    val tag = if (t.mutating) "[MUTATING – requires approval]" else "[read-only]"
                    appendLine("  • ${t.name} $tag\n    ${t.description}")
                }
            }
        },
    )

    val SPAWN_SUBAGENT = Tool(
        name = "spawn_subagent",
        description = "Spawn a subagent to handle a specific subtask in a separate thread. " +
            "The subagent will work autonomously and post its result back here when done. " +
            "Use this for parallelizable or large subtasks to keep the main conversation focused.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("task") {
                    put("type", "string")
                    put("description", "Detailed description of what the subagent should do")
                }
                putJsonObject("allowed_categories") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                    put("description", "Tool categories the subagent may use (empty = all)")
                }
                putJsonObject("approval_mode") {
                    put("type", "string")
                    put("enum", buildJsonArray { add("human"); add("parent-checked") })
                    put("description", "How mutating tool calls are approved. Default: guild setting.")
                }
            }
            put("required", buildJsonArray { add("task") })
        },
        mutating = false,
        category = "_meta",
        subcategory = "meta",
        // Real handler is wired in by AgentSession (needs session context), so this stub is replaced.
        handler = { _, _ -> "spawn_subagent is handled by the session layer" },
    )

    val FINISH = Tool(
        name = "finish",
        description = "Signal that you have completed the user's request and summarize what was done. " +
            "Always call this when the task is fully complete — do not call it mid-task.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("summary") {
                    put("type", "string")
                    put("description", "Brief summary of what was accomplished")
                }
            }
            put("required", buildJsonArray { add("summary") })
        },
        mutating = false,
        category = "_meta",
        subcategory = "meta",
        handler = { args, _ ->
            val summary = args["summary"]?.jsonPrimitive?.content ?: "Task complete."
            "FINISH:$summary"
        },
    )

    val all = listOf(LIST_CATEGORIES, GET_CATEGORY_TOOLS, SPAWN_SUBAGENT, FINISH)
}
