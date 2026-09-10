package dev.blossom.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class BotConfig(
    val discordToken: String,
    val openrouterApiKey: String,
    val modelId: String = "nvidia/nemotron-3-ultra-550b-a55b:free",
    val maxIterationsPerTask: Int = 40,
    val defaultApprovalMode: String = "human",  // "human" | "parent-checked"
    val openrouterReferer: String = "https://github.com/blossom-discord-agent",
    val openrouterTitle: String = "Blossom Discord Agent",
    val enableReasoning: Boolean = false,
    val verboseToolOutput: Boolean = false,
)

object Config {
    private val json = Json { ignoreUnknownKeys = true }

    val bot: BotConfig by lazy { load() }

    private fun load(): BotConfig {
        // Priority: env vars > config.json
        val token = System.getenv("DISCORD_TOKEN")
        val apiKey = System.getenv("OPENROUTER_API_KEY")

        if (token != null && apiKey != null) {
            return BotConfig(
                discordToken = token,
                openrouterApiKey = apiKey,
                modelId = System.getenv("MODEL_ID") ?: "nvidia/nemotron-3-ultra-550b-a55b:free",
                maxIterationsPerTask = System.getenv("MAX_ITERATIONS")?.toIntOrNull() ?: 40,
                defaultApprovalMode = System.getenv("DEFAULT_APPROVAL_MODE") ?: "human",
                verboseToolOutput = System.getenv("VERBOSE_TOOL_OUTPUT")?.toBooleanStrictOrNull() ?: false,
            )
        }

        val configFile = File("config.json")
        check(configFile.exists()) {
            "No config found. Set DISCORD_TOKEN + OPENROUTER_API_KEY env vars, or create config.json."
        }
        return json.decodeFromString<BotConfig>(configFile.readText())
    }
}
