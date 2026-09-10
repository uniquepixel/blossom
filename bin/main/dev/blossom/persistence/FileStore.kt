package dev.blossom.persistence

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

// ─── Guild config ─────────────────────────────────────────────────────────────

@Serializable
data class GuildConfig(
    val guildId: String,
    var aiChannelId: String? = null,
    var ticketMessageId: String? = null,
    var defaultApprovalMode: String = "human",
    var subagentApprovalMode: String = "parent-checked",
    var debugLogChannelId: String? = null,
)

object GuildStore {
    private fun file(guildId: String) = File("data/guilds/$guildId.json")

    fun load(guildId: String): GuildConfig {
        val f = file(guildId)
        return if (f.exists()) json.decodeFromString(f.readText()) else GuildConfig(guildId)
    }

    fun save(config: GuildConfig) {
        val f = file(config.guildId)
        f.parentFile.mkdirs()
        f.writeText(json.encodeToString(config))
    }
}

// ─── Conversation metadata ────────────────────────────────────────────────────

@Serializable
data class ConversationMeta(
    val threadId: String,
    val guildId: String,
    var title: String = "New conversation",
    val createdBy: String,
    val createdAt: Long = System.currentTimeMillis(),
    val parentThreadId: String? = null,
    val isSubagent: Boolean = false,
    var delegatedScope: List<String> = emptyList(),
    var approvalMode: String = "human",
    /** tool name → always-approve flag for this conversation */
    val alwaysApproveTools: MutableSet<String> = mutableSetOf(),
)

object ConversationStore {
    private fun file(threadId: String) = File("data/conversations/$threadId.json")

    fun load(threadId: String): ConversationMeta? {
        val f = file(threadId)
        return if (f.exists()) json.decodeFromString(f.readText()) else null
    }

    fun save(meta: ConversationMeta) {
        val f = file(meta.threadId)
        f.parentFile.mkdirs()
        f.writeText(json.encodeToString(meta))
    }

    fun delete(threadId: String) {
        file(threadId).delete()
    }

    fun allForGuild(guildId: String): List<ConversationMeta> =
        File("data/conversations").listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { json.decodeFromString<ConversationMeta>(it.readText()) }.getOrNull() }
            ?.filter { it.guildId == guildId && !it.isSubagent }
            ?.sortedByDescending { it.createdAt }
            ?: emptyList()

    fun allSubagentsOf(parentThreadId: String): List<ConversationMeta> =
        File("data/conversations").listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { json.decodeFromString<ConversationMeta>(it.readText()) }.getOrNull() }
            ?.filter { it.parentThreadId == parentThreadId }
            ?: emptyList()
}
