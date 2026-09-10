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

    val NOTIFY_ADMIN = Tool(
        name = "notify_admin",
        description = "Send a message to the admin that actually PINGS them (a real notification). " +
            "Your normal replies never ping — use this only to get their attention: when they asked " +
            "you to ping/notify them (e.g. \"ping me when you're done\"), or when you are blocked and " +
            "need their input to continue. Use sparingly; one ping, not many.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("message") {
                    put("type", "string")
                    put("description", "What to tell the admin (the ping is added automatically)")
                }
            }
            put("required", buildJsonArray { add("message") })
        },
        mutating = false,
        category = "_meta",
        subcategory = "meta",
        // Real handler is wired in by AgentSession (needs the thread + admin id), so this stub is replaced.
        handler = { _, _ -> "notify_admin is handled by the session layer" },
    )

    val DEFER = Tool(
        name = "defer",
        description = "ONLY for a summoned task, and ONLY when you genuinely cannot answer right away and will " +
            "need to do background work first (multiple steps, reading a lot of history, drafting something). " +
            "Posts a short, friendly 'give me a moment' note to the user (it does NOT ping them). " +
            "For anything you can answer immediately, do NOT defer — just answer with `finish`. " +
            "Write the `note` yourself in a natural, varied way (e.g. \"Klar, Sekunde.\" / \"Lass mich kurz nachschauen.\" / \"Bin gleich zurück.\") — do not reuse a fixed phrase.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("note") {
                    put("type", "string")
                    put("description", "Short friendly acknowledgement, written in your own words — vary it naturally each time")
                }
            }
            put("required", buildJsonArray { add("note") })
        },
        mutating = false,
        category = "_meta",
        subcategory = "meta",
        // Real handler is wired in by AgentSession (needs the channel), so this stub is replaced.
        handler = { _, _ -> "defer is handled by the session layer" },
    )

    val SAY = Tool(
        name = "say",
        description = "Summoned tasks only. Send a message to the user in the channel WITHOUT finishing the task — " +
            "e.g. a clarifying question or a short interim update. Set `wait_for_reply=true` if you need their answer " +
            "before continuing (the loop pauses until they reply); set it false (default) to post and keep working. " +
            "To deliver your FINAL answer, use `finish` instead, not `say`.",
        parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("message") { put("type", "string"); put("description", "What to say to the user, in your own words") }
                putJsonObject("wait_for_reply") { put("type", "boolean"); put("description", "true = wait for the user's reply before continuing; false = keep working") }
            }
            put("required", buildJsonArray { add("message") })
        },
        mutating = false, category = "_meta", subcategory = "meta",
        handler = { _, _ -> "say is handled by the session layer" },
    )

    val all = listOf(LIST_CATEGORIES, GET_CATEGORY_TOOLS, SPAWN_SUBAGENT, FINISH, NOTIFY_ADMIN, DEFER, SAY)
}
