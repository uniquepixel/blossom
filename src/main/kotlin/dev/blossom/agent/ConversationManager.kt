package dev.blossom.agent

import dev.blossom.persistence.ConversationMeta
import dev.blossom.persistence.ConversationStore
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.entities.emoji.Emoji
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

private val log = LoggerFactory.getLogger("ConversationManager")

object ConversationManager {
    private val sessions = ConcurrentHashMap<String, AgentSession>()
    private val summonSessions = ConcurrentHashMap<String, AgentSession>()  // keyed by origin channel id

    /** Active summon session for a channel, if any. */
    fun summonFor(channelId: String): AgentSession? = summonSessions[channelId]

    /**
     * Start a fresh summon session in a normal channel. Posts a brief acknowledgement + 👀 reaction,
     * then kicks off the agent with the user's request. Transient — not persisted to disk.
     */
    fun startSummon(
        jda: JDA,
        guild: Guild,
        originChannel: GuildMessageChannel,
        requester: Member,
        requestText: String,
        triggerMessageId: String,
        logChannel: GuildMessageChannel?,
    ) {
        val meta = ConversationMeta(
            threadId = "summon:${originChannel.id}",   // synthetic key; NOT saved to disk
            guildId = guild.id,
            title = "Summon in #${originChannel.name}",
            createdBy = requester.id,
        )
        val session = AgentSession(
            meta, jda,
            isSummon = true,
            summonReply = originChannel,
            summonLog = logChannel,
            triggerMessageId = triggerMessageId,
        )
        summonSessions[originChannel.id] = session
        // Only the 👀 reaction is immediate ("seen"). Whether to post a "give me a moment" note
        // is the model's decision (the `defer` tool) — a simple question is answered directly.
        runCatching { originChannel.addReactionById(triggerMessageId, Emoji.fromUnicode("👀")).queue() }
        session.receiveUserMessage(requestText, authorId = requester.id)
    }

    fun register(threadId: String, session: AgentSession) {
        sessions[threadId] = session
    }

    fun get(threadId: String): AgentSession? = sessions[threadId]

    fun remove(threadId: String) {
        sessions.remove(threadId)?.stop()
    }

    /**
     * Create a brand-new session for a freshly-created thread.
     * Sends the greeting message.
     */
    fun createNew(meta: ConversationMeta, jda: JDA, thread: ThreadChannel): AgentSession {
        val session = AgentSession(meta, jda, thread)
        sessions[meta.threadId] = session
        ConversationStore.save(meta)
        thread.sendMessage(
            "👋 **New conversation started.** I'm Blossom, your Discord server management agent.\n" +
            "Send me a message to get started — I can do almost anything on this server."
        ).queue()
        return session
    }

    /**
     * On bot restart: scan all conversation JSON files for this guild and attempt to rehydrate
     * sessions by reading their Discord thread's message history.
     *
     * This is best-effort: if a thread was deleted or is archived we skip it.
     */
    fun rehydrateGuild(guildId: String, jda: JDA) {
        val metas = ConversationStore.allForGuild(guildId) +
            ConversationStore.allForGuild(guildId).flatMap { ConversationStore.allSubagentsOf(it.threadId) }

        for (meta in metas) {
            val thread = jda.getThreadChannelById(meta.threadId) ?: continue
            if (thread.isArchived) continue

            log.info("Rehydrating conversation '${meta.title}' [${meta.threadId}]")
            val session = AgentSession(meta, jda, thread)
            val history = buildHistoryFromDiscord(thread, meta)
            session.loadHistory(history)
            sessions[meta.threadId] = session
        }
    }

    /**
     * Reconstruct message history from a Discord thread.
     *
     * Blossom's own messages → "assistant" role
     * Other messages → "user" role (only admin messages reach the thread, so this is safe)
     *
     * Tool call/result encoding is lost on restart (Discord doesn't store it),
     * so we reconstruct a simplified "text-only" history that gives the model context
     * without confusing it with phantom tool_calls.
     */
    private fun buildHistoryFromDiscord(thread: ThreadChannel, meta: ConversationMeta): List<ChatMessage> {
        val msgs = try {
            thread.history.retrievePast(100).complete().reversed()
        } catch (e: Exception) {
            log.warn("Could not retrieve history for ${meta.threadId}: ${e.message}")
            return emptyList()
        }
        val selfId = thread.jda.selfUser.id
        return msgs
            .filter { it.author.id != selfId || !it.contentRaw.startsWith("👋") } // skip greeting
            .mapNotNull { msg ->
                when {
                    msg.author.isBot && msg.author.id == selfId ->
                        ChatMessage(role = "assistant", content = msg.contentRaw.take(2000))
                    !msg.author.isBot ->
                        ChatMessage(role = "user", content = msg.contentRaw.take(2000))
                    else -> null
                }
            }
    }
}
