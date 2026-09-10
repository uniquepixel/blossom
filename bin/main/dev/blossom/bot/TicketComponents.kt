package dev.blossom.bot

import dev.blossom.agent.ConversationManager
import dev.blossom.persistence.ConversationMeta
import dev.blossom.persistence.ConversationStore
import dev.blossom.persistence.GuildStore
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageType
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent
import net.dv8tion.jda.api.interactions.components.ActionRow
import net.dv8tion.jda.api.interactions.components.buttons.Button
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu
import java.awt.Color
import java.time.Instant

object TicketComponents {
    const val NEW_CONVERSATION_ID = "blossom:new_conversation"
    const val MANAGE_CHATS_ID = "blossom:manage_chats"
    const val DELETE_CONV_PREFIX = "blossom:delete_conv:"
    const val CONFIRM_DELETE_PREFIX = "blossom:confirm_delete:"

    /** Handle the "New conversation" button. */
    fun handleNewConversation(event: ButtonInteractionEvent) {
        event.deferReply(true).queue()
        val guild = event.guild ?: return
        val cfg = GuildStore.load(guild.id)
        val aiChannel = guild.getTextChannelById(cfg.aiChannelId ?: return) ?: return

        val thread = aiChannel.createThreadChannel("New conversation")
            .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_24_HOURS)
            .complete()

        // Delete the Discord "thread created" system message from the parent channel
        aiChannel.getHistory().retrievePast(5).complete()
            .firstOrNull { it.type == MessageType.THREAD_CREATED }
            ?.delete()?.queue()

        val meta = ConversationMeta(
            threadId = thread.id,
            guildId = guild.id,
            createdBy = event.user.id,
            approvalMode = cfg.defaultApprovalMode,
        )

        ConversationManager.createNew(meta, event.jda, thread)

        event.hook.sendMessage("✅ New conversation created: ${thread.asMention}").setEphemeral(true).queue()
    }

    /** Handle the "Manage chats" button — show an ephemeral list of conversations. */
    fun handleManageChats(event: ButtonInteractionEvent) {
        event.deferReply(true).queue()
        val guild = event.guild ?: return
        val convs = ConversationStore.allForGuild(guild.id)

        if (convs.isEmpty()) {
            event.hook.sendMessage("No conversations found.").setEphemeral(true).queue()
            return
        }

        val embed = EmbedBuilder()
            .setTitle("🗂 Conversations")
            .setColor(Color(0xB57BEE))
            .setDescription("Select a conversation to delete it.")
            .build()

        // Build select menu (max 25 options)
        val menu = StringSelectMenu.create("blossom:select_conv")
            .setPlaceholder("Select a conversation…")
            .also { builder ->
                convs.take(25).forEach { c ->
                    val ts = java.time.Instant.ofEpochMilli(c.createdAt).toString().take(10)
                    val creator = guild.getMemberById(c.createdBy)?.effectiveName
                        ?: event.jda.getUserById(c.createdBy)?.name
                        ?: c.createdBy
                    builder.addOption(c.title.take(95), c.threadId, "$ts — by $creator")
                }
            }
            .build()

        event.hook.sendMessageEmbeds(embed)
            .addComponents(ActionRow.of(menu))
            .setEphemeral(true).queue()
    }

    /** Handle select-menu selection: show confirm delete button. */
    fun handleSelectConv(event: StringSelectInteractionEvent) {
        val threadId = event.values.firstOrNull() ?: return
        val meta = ConversationStore.load(threadId) ?: run {
            event.reply("Conversation not found.").setEphemeral(true).queue()
            return
        }
        event.reply("Delete conversation **${meta.title}**?\nThis will remove the Discord thread and all history.")
            .addComponents(
                ActionRow.of(
                    Button.danger("${CONFIRM_DELETE_PREFIX}$threadId", "🗑 Delete permanently"),
                    Button.secondary("blossom:cancel_delete", "Cancel"),
                )
            )
            .setEphemeral(true).queue()
    }

    /** Handle confirm-delete button. */
    fun handleConfirmDelete(event: ButtonInteractionEvent, threadId: String) {
        event.deferEdit().queue()
        val guild = event.guild ?: return
        val meta = ConversationStore.load(threadId) ?: run {
            event.hook.sendMessage("Conversation not found.").setEphemeral(true).queue()
            return
        }

        // Also delete subagents
        val subagents = ConversationStore.allSubagentsOf(threadId)
        for (sub in subagents) {
            guild.getThreadChannelById(sub.threadId)?.delete()?.queue()
            ConversationStore.delete(sub.threadId)
            ConversationManager.remove(sub.threadId)
        }

        // Delete the main thread
        guild.getThreadChannelById(threadId)?.delete()?.queue()
        ConversationStore.delete(threadId)
        ConversationManager.remove(threadId)

        event.hook.editOriginal("✅ Deleted conversation **${meta.title}** and its subagents.").queue()
    }
}
