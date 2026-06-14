package dev.blossom

import dev.blossom.agent.ConversationManager
import dev.blossom.bot.DiscordListeners
import dev.blossom.config.Config
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.MemberCachePolicy
import net.dv8tion.jda.api.utils.cache.CacheFlag
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("Main")

fun main() {
    val cfg = Config.bot
    log.info("Starting Blossom Discord Agent (model: ${cfg.modelId})")

    val jda = JDABuilder.createDefault(cfg.discordToken)
        .enableIntents(
            GatewayIntent.GUILD_MESSAGES,       // read messages in guild channels/threads
            GatewayIntent.MESSAGE_CONTENT,      // [privileged] read message text
            GatewayIntent.GUILD_MEMBERS,        // [privileged] member join/leave + cache
            GatewayIntent.GUILD_VOICE_STATES,   // voice state for voice tools
            GatewayIntent.GUILD_MODERATION,     // ban/unban events
        )
        .enableCache(CacheFlag.VOICE_STATE)
        .setMemberCachePolicy(MemberCachePolicy.ALL)
        .addEventListeners(DiscordListeners())
        .setActivity(Activity.watching("your server"))
        .build()
        .awaitReady()

    log.info("JDA ready. Registering slash commands…")

    // Register global slash commands
    jda.updateCommands().addCommands(
        Commands.slash("setup", "Configure the Blossom AI channel for this server")
            .addOption(OptionType.CHANNEL, "channel", "Existing channel to use (leave blank to create one)", false),
    ).queue()

    // Rehydrate existing conversations for all guilds
    log.info("Rehydrating conversations for ${jda.guilds.size} guild(s)…")
    jda.guilds.forEach { guild ->
        ConversationManager.rehydrateGuild(guild.id, jda)
    }

    log.info("Blossom is ready.")
}
