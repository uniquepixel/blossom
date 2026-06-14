package dev.blossom.bot

import dev.blossom.persistence.GuildConfig
import dev.blossom.persistence.GuildStore
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.interactions.components.ActionRow
import net.dv8tion.jda.api.interactions.components.buttons.Button
import java.awt.Color

object SetupService {

    private const val AI_CHANNEL_NAME = "blossom-ai"

    /**
     * Designate an existing channel or create a new one, lock it to admins only,
     * and post the persistent ticket message.
     *
     * @param guild       The target guild
     * @param channelId   Existing channel ID, or null to create one
     * @return            The guild config (updated)
     */
    fun setup(guild: Guild, channelId: String? = null): GuildConfig {
        val cfg = GuildStore.load(guild.id)

        val ch = if (channelId != null) {
            guild.getTextChannelById(channelId)
                ?: error("Channel $channelId not found")
        } else {
            guild.createTextChannel(AI_CHANNEL_NAME).complete()
        }

        // Lock to admins only: deny @everyone, allow admins
        ch.upsertPermissionOverride(guild.publicRole)
            .deny(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND)
            .complete()
        guild.roles.filter { it.hasPermission(Permission.ADMINISTRATOR) }.forEach { adminRole ->
            ch.upsertPermissionOverride(adminRole)
                .grant(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY)
                .complete()
        }

        // Delete old ticket message if exists
        cfg.ticketMessageId?.let { oldId ->
            runCatching { ch.deleteMessageById(oldId).complete() }
        }

        // Post new ticket message
        val embed = EmbedBuilder()
            .setTitle("🌸 Blossom — AI Server Manager")
            .setColor(Color(0xB57BEE))
            .setDescription(
                "Welcome to your AI-powered server management agent.\n\n" +
                "Click **New conversation** to start a chat with Blossom. " +
                "She can manage channels, members, roles, moderation, voice, events, and more.\n\n" +
                "Use **Manage chats** to view or delete past conversations."
            )
            .setFooter("Only server administrators can interact with Blossom.")
            .build()

        val ticketMsg = ch.sendMessageEmbeds(embed)
            .setComponents(
                ActionRow.of(
                    Button.primary(TicketComponents.NEW_CONVERSATION_ID, "➕ New conversation"),
                    Button.secondary(TicketComponents.MANAGE_CHATS_ID, "🗂 Manage chats"),
                )
            ).complete()

        cfg.aiChannelId = ch.id
        cfg.ticketMessageId = ticketMsg.id
        GuildStore.save(cfg)

        return cfg
    }
}
