package dev.blossom.tools

import dev.blossom.tools.categories.*

/**
 * Central registry.  All tools are registered here at startup.
 *
 * The model starts each session with only the four meta-tools and discovers
 * categories on demand via list_tool_categories / get_category_tools.
 * When a category is "opened", its tools are merged into the session's active set.
 */
object ToolRegistry {

    /** category → subcategory → list of tools */
    private val registry: MutableMap<String, MutableMap<String, MutableList<Tool>>> = mutableMapOf()

    /** flat lookup by name */
    private val byName: MutableMap<String, Tool> = mutableMapOf()

    init {
        registerAll(ChannelTools.all)
        registerAll(MessageTools.all)
        registerAll(MemberTools.all)
        registerAll(RoleTools.all)
        registerAll(ModerationTools.all)
        registerAll(GuildTools.all)
        registerAll(ThreadTools.all)
        registerAll(EmojiStickerTools.all)
        registerAll(WebhookTools.all)
        registerAll(VoiceTools.all)
        registerAll(EventTools.all)
        registerAll(InviteTools.all)
        registerAll(AutoModTools.all)
        registerAll(AuditLogTools.all)
    }

    private fun registerAll(tools: List<Tool>) {
        for (t in tools) {
            registry
                .getOrPut(t.category) { mutableMapOf() }
                .getOrPut(t.subcategory) { mutableListOf() }
                .add(t)
            byName[t.name] = t
        }
    }

    fun find(name: String): Tool? = byName[name]

    /** Returns a human-readable category tree for list_tool_categories. */
    fun categoryTree(): String = buildString {
        for ((cat, subs) in registry) {
            appendLine("• $cat")
            for ((sub, tools) in subs) {
                appendLine("    ↳ $sub (${tools.size} tools)")
            }
        }
    }

    /** Returns summaries of tools in a category (optionally filtered to one subcategory). */
    fun summariesFor(category: String, subcategory: String? = null): List<Tool> {
        val subs = registry[category.lowercase()] ?: return emptyList()
        return if (subcategory != null) {
            subs[subcategory.lowercase()] ?: emptyList()
        } else {
            subs.values.flatten()
        }
    }

    /** Full tool objects for a category/subcategory, used to build the active set. */
    fun toolsFor(category: String, subcategory: String? = null): List<Tool> =
        summariesFor(category, subcategory)

    fun categories(): Set<String> = registry.keys
    fun subcategories(category: String): Set<String> = registry[category.lowercase()]?.keys ?: emptySet()
}
