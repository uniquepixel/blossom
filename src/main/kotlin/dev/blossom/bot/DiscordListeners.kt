package dev.blossom.bot

import dev.blossom.agent.ConversationManager
import dev.blossom.persistence.GuildStore
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.events.guild.GuildJoinEvent
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.hooks.ListenerAdapter
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("DiscordListeners")

class DiscordListeners : ListenerAdapter() {

    // ─── Guild join: prompt admin to run /setup ───────────────────────────────

    override fun onGuildJoin(event: GuildJoinEvent) {
        val systemCh = event.guild.systemChannel ?: return
        systemCh.sendMessage(
            "👋 **Blossom has joined!** Please run `/setup` in a channel to configure the AI management interface.\n" +
            "You'll need the **Administrator** permission to do this."
        ).queue()
    }

    // ─── Slash commands ───────────────────────────────────────────────────────

    override fun onSlashCommandInteraction(event: SlashCommandInteractionEvent) {
        if (!isAdmin(event.member)) {
            event.reply("❌ Only server administrators can use this command.").setEphemeral(true).queue()
            return
        }
        when (event.name) {
            "setup" -> {
                val channelOpt = event.getOption("channel")?.asChannel?.id
                runCatching {
                    val cfg = SetupService.setup(event.guild!!, channelOpt)
                    val ch = event.jda.getTextChannelById(cfg.aiChannelId!!)
                    event.reply("✅ Blossom AI channel configured: ${ch?.asMention ?: cfg.aiChannelId}").setEphemeral(true).queue()
                }.onFailure {
                    event.reply("❌ Setup failed: ${it.message}").setEphemeral(true).queue()
                }
            }
            else -> event.reply("Unknown command.").setEphemeral(true).queue()
        }
    }

    // ─── Button interactions ──────────────────────────────────────────────────

    override fun onButtonInteraction(event: ButtonInteractionEvent) {
        val id = event.componentId

        // Approval gate buttons
        if (ApprovalGate.handleButton(event)) return

        // Ticket / management buttons — admin only
        if (!isAdmin(event.member)) {
            event.reply("❌ Only administrators can use this.").setEphemeral(true).queue()
            return
        }

        when {
            id == TicketComponents.NEW_CONVERSATION_ID -> TicketComponents.handleNewConversation(event)
            id == TicketComponents.MANAGE_CHATS_ID -> TicketComponents.handleManageChats(event)
            id.startsWith(TicketComponents.CONFIRM_DELETE_PREFIX) -> {
                val threadId = id.removePrefix(TicketComponents.CONFIRM_DELETE_PREFIX)
                TicketComponents.handleConfirmDelete(event, threadId)
            }
            id == "blossom:cancel_delete" -> event.deferEdit().queue()
            else -> log.warn("Unhandled button: $id")
        }
    }

    // ─── Select menu interactions ─────────────────────────────────────────────

    override fun onStringSelectInteraction(event: StringSelectInteractionEvent) {
        if (!isAdmin(event.member)) {
            event.reply("❌ Only administrators can use this.").setEphemeral(true).queue()
            return
        }
        when (event.componentId) {
            "blossom:select_conv" -> TicketComponents.handleSelectConv(event)
        }
    }

    // ─── Messages in AI threads ───────────────────────────────────────────────

    override fun onMessageReceived(event: MessageReceivedEvent) {
        if (event.author.isBot) return
        if (!event.isFromThread) return
        if (!isAdmin(event.guild.getMember(event.author))) return

        val thread = event.channel.asThreadChannel()
        val session = ConversationManager.get(thread.id) ?: return

        // Don't route messages from read-only subagent threads (humans can't post there anyway,
        // but belt-and-suspenders guard)
        if (session.meta.isSubagent) return

        val cfg = GuildStore.load(event.guild.id)
        if (thread.parentChannel.id != cfg.aiChannelId) return

        session.receiveUserMessage(event.message.contentRaw)
    }

    // ─── Helper ───────────────────────────────────────────────────────────────

    private fun isAdmin(member: net.dv8tion.jda.api.entities.Member?): Boolean =
        member != null && (member.hasPermission(Permission.ADMINISTRATOR) || member.isOwner)
}
