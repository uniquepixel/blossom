package dev.blossom.bot

import dev.blossom.agent.ConversationManager
import dev.blossom.agent.OpenRouterClient
import dev.blossom.persistence.GuildStore
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.entities.emoji.Emoji
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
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
        event.guild.updateCommands().addCommands(
            Commands.slash("setup", "Configure the Blossom AI channel for this server")
                .addOption(OptionType.CHANNEL, "channel", "Existing channel to use (leave blank to create one)", false),
            Commands.slash("restart", "Shut down the bot process (service will restart it automatically)"),
            Commands.slash("model", "Switch the active LLM model at runtime (bot owner only)")
                .addOption(OptionType.STRING, "id", "OpenRouter model ID, e.g. meta-llama/llama-3.3-70b-instruct:free", true),
            Commands.slash("blossom-log", "Set the channel where Blossom posts its full reasoning/tool trace for summoned tasks (admin only)")
                .addOption(OptionType.CHANNEL, "channel", "Channel for debug logs (leave blank to disable logging)", false),
        ).queue()

        val systemCh = event.guild.systemChannel ?: return
        systemCh.sendMessage(
            "👋 **Blossom has joined!** Please run `/setup` in a channel to configure the AI management interface.\n" +
            "You'll need the **Administrator** permission to do this."
        ).queue()
    }

    // ─── Slash commands ───────────────────────────────────────────────────────

    override fun onSlashCommandInteraction(event: SlashCommandInteractionEvent) {
        when (event.name) {
            "setup" -> {
                if (!isAdmin(event.member)) {
                    event.reply("❌ Only server administrators can use this command.").setEphemeral(true).queue()
                    return
                }
                val channelOpt = event.getOption("channel")?.asChannel?.id
                runCatching {
                    val cfg = SetupService.setup(event.guild!!, channelOpt)
                    val ch = event.jda.getTextChannelById(cfg.aiChannelId!!)
                    event.reply("✅ Blossom AI channel configured: ${ch?.asMention ?: cfg.aiChannelId}").setEphemeral(true).queue()
                }.onFailure {
                    event.reply("❌ Setup failed: ${it.message}").setEphemeral(true).queue()
                }
            }
            "restart" -> {
                if (!isBotOwner(event.user.id)) {
                    event.reply("❌ Only the bot owner can use this command.").setEphemeral(true).queue()
                    return
                }
                event.reply("🔄 Restarting Blossom…").setEphemeral(true).queue {
                    log.info("Restart requested by ${event.user.name} — shutting down")
                    event.jda.shutdown()
                    Runtime.getRuntime().exit(0)
                }
            }
            "model" -> {
                if (!isBotOwner(event.user.id)) {
                    event.reply("❌ Only the bot owner can use this command.").setEphemeral(true).queue()
                    return
                }
                val newModel = event.getOption("id")!!.asString.trim()
                val oldModel = OpenRouterClient.currentModelId
                OpenRouterClient.setModel(newModel)
                event.reply("✅ Model switched.\n**Before:** `$oldModel`\n**Now:** `$newModel`").setEphemeral(true).queue()
            }
            "blossom-log" -> {
                if (!isAdmin(event.member)) {
                    event.reply("❌ Only server administrators can use this command.").setEphemeral(true).queue()
                    return
                }
                val cfg = GuildStore.load(event.guild!!.id)
                val channel = event.getOption("channel")?.asChannel
                if (channel != null) {
                    cfg.debugLogChannelId = channel.id
                    GuildStore.save(cfg)
                    event.reply("✅ Debug-Log-Channel gesetzt: ${channel.asMention}").setEphemeral(true).queue()
                } else {
                    cfg.debugLogChannelId = null
                    GuildStore.save(cfg)
                    event.reply("✅ Debug-Logging deaktiviert.").setEphemeral(true).queue()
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
        if (ApprovalGate.handleBatchButton(event)) return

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
        if (ApprovalGate.handleSelect(event)) return

        if (!isAdmin(event.member)) {
            event.reply("❌ Only administrators can use this.").setEphemeral(true).queue()
            return
        }
        when (event.componentId) {
            "blossom:select_conv" -> TicketComponents.handleSelectConv(event)
        }
    }

    override fun onModalInteraction(event: net.dv8tion.jda.api.events.interaction.ModalInteractionEvent) {
        if (ApprovalGate.handleModal(event)) return
    }

    // ─── Messages in AI threads + summon ─────────────────────────────────────

    override fun onMessageReceived(event: MessageReceivedEvent) {
        if (event.author.isBot) return
        if (!event.isFromGuild) return

        // ─ Existing dedicated AI-thread routing (unchanged behavior) ─
        if (event.isFromThread) {
            if (!isAdmin(event.guild.getMember(event.author))) return
            val thread = event.channel.asThreadChannel()
            val session = ConversationManager.get(thread.id) ?: return
            if (session.meta.isSubagent) return
            val cfg = GuildStore.load(event.guild.id)
            if (thread.parentChannel.id != cfg.aiChannelId) return
            session.receiveUserMessage(event.message.contentRaw)
            return
        }

        // ─ Summon: Blossom @-mentioned (or a reply/answer continues an active summon) ─
        handleSummonMessage(event)
    }

    private fun handleSummonMessage(event: MessageReceivedEvent) {
        val self = event.jda.selfUser
        val member = event.member ?: return
        val channel = event.channel as? GuildMessageChannel ?: return

        val cfg = GuildStore.load(event.guild.id)
        if (channel.id == cfg.aiChannelId) return  // dedicated channel uses the ticket/thread flow

        val isMention = event.message.mentions.isMentioned(self, Message.MentionType.USER)
        val repliedToBlossom = event.message.referencedMessage?.author?.id == self.id
        val existing = ConversationManager.summonFor(channel.id)
        val answeringQuestion = existing != null && existing.awaitingInput && existing.activeRequesterId == member.id

        // Only engage on a clear signal that this message is for Blossom; ignore unrelated chatter.
        if (!isMention && !repliedToBlossom && !answeringQuestion) return

        val text = event.message.contentRaw
            .replace("<@${self.id}>", "")
            .replace("<@!${self.id}>", "")
            .trim()

        if (existing != null) {
            // One shared session per channel keeps context. The request runs under THIS sender's
            // permission scope (the session updates its requester from the message author).
            if (text.isNotEmpty()) {
                existing.receiveUserMessage(text, authorId = member.id)
                runCatching { channel.addReactionById(event.messageId, Emoji.fromUnicode("👀")).queue() }
            }
            return
        }

        if (text.isEmpty()) {
            channel.sendMessage("Hi! Pinge mich zusammen mit deiner Anfrage, dann leg ich los. 🙂")
                .setAllowedMentions(emptyList()).queue()
            return
        }

        val logChannel = cfg.debugLogChannelId?.let { event.guild.getTextChannelById(it) }
        ConversationManager.startSummon(event.jda, event.guild, channel, member, text, event.messageId, logChannel)
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private fun isBotOwner(userId: String) = userId == "326398089298444290"

    private fun isAdmin(member: net.dv8tion.jda.api.entities.Member?): Boolean =
        member != null && (member.hasPermission(Permission.ADMINISTRATOR) || member.isOwner)
}
