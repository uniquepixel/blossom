@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package dev.blossom.agent

import dev.blossom.config.Config
import dev.blossom.tools.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.TimeUnit

private val log = LoggerFactory.getLogger("OpenRouterClient")

// ─── Wire types ───────────────────────────────────────────────────────────────

@Serializable
data class ChatMessage(
    val role: String,
    val content: String? = null,
    val tool_calls: List<ToolCallWire>? = null,
    val tool_call_id: String? = null,
    val name: String? = null,
    /** Reasoning returned by the model — stripped before re-sending in history. */
    val reasoning: String? = null,
) {
    /** Return a copy safe to include in outbound API requests (no reasoning field). */
    fun forRequest() = if (reasoning == null) this else copy(reasoning = null)
}

@Serializable
data class ToolCallWire(
    val id: String,
    @EncodeDefault val type: String = "function",
    val function: FunctionCallWire,
)

@Serializable
data class FunctionCallWire(
    val name: String,
    val arguments: String,
)

@Serializable
data class ChatResponse(
    val id: String? = null,
    val choices: List<Choice>,
    val usage: Usage? = null,
)

@Serializable
data class Choice(
    val message: ChatMessage,
    val finish_reason: String? = null,
)

@Serializable
data class Usage(
    val prompt_tokens: Int = 0,
    val completion_tokens: Int = 0,
    val total_tokens: Int = 0,
)

// ─── Streaming wire types (private) ──────────────────────────────────────────

@Serializable
private data class StreamChunk(
    val choices: List<StreamChoice> = emptyList(),
)

@Serializable
private data class StreamChoice(
    val delta: StreamDelta,
    val index: Int = 0,
    val finish_reason: String? = null,
)

@Serializable
private data class StreamDelta(
    val role: String? = null,
    val content: String? = null,
    val reasoning: String? = null,
    val tool_calls: List<ToolCallChunk>? = null,
)

@Serializable
private data class ToolCallChunk(
    val index: Int,
    val id: String? = null,
    val type: String? = null,
    val function: FunctionChunk? = null,
)

@Serializable
private data class FunctionChunk(
    val name: String? = null,
    val arguments: String? = null,
)

private class ToolCallBuilder {
    var id: String = UUID.randomUUID().toString()
    var name = ""
    val args = StringBuilder()
}

// ─── Rate limiter (token bucket: 20 req/min) ─────────────────────────────────

private object RateLimiter {
    private val mutex = Mutex()
    private val timestamps = ArrayDeque<Long>(21)
    private const val MAX_PER_MINUTE = 20

    suspend fun acquire() {
        while (true) {
            val waitMs: Long = mutex.withLock {
                val now = System.currentTimeMillis()
                while (timestamps.isNotEmpty() && now - timestamps.first() > 60_000) timestamps.removeFirst()
                if (timestamps.size >= MAX_PER_MINUTE) {
                    60_000L - (now - timestamps.first()) + 100
                } else {
                    timestamps.addLast(now)
                    0L
                }
            }
            if (waitMs <= 0L) return
            log.info("Rate limit bucket full (${MAX_PER_MINUTE}/min) — waiting ${waitMs}ms")
            delay(waitMs)
        }
    }
}

// ─── Client ───────────────────────────────────────────────────────────────────

object OpenRouterClient {
    var currentModelId: String = Config.bot.modelId
        private set

    fun setModel(modelId: String) {
        log.info("Model switching: ${currentModelId} → $modelId")
        currentModelId = modelId
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    /**
     * Streaming chat — calls [onReasoning] and [onContent] with each token as it arrives,
     * then returns the fully-assembled ChatResponse once the stream ends.
     */
    suspend fun chatStream(
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        onReasoning: (String) -> Unit = {},
        onContent: (String) -> Unit = {},
        maxRetries: Int = 4,
    ): ChatResponse {
        RateLimiter.acquire()
        val cfg = Config.bot
        val bodyStr = buildRequestBody(messages, tools, stream = true)
        log.info("→ chatStream | model=${currentModelId} msgs=${messages.size} tools=${tools.size} reasoning=${cfg.enableReasoning}")

        var retries = 0
        while (true) {
            val request = buildRequest(bodyStr, cfg)
            val t0 = System.currentTimeMillis()
            val resp = http.newCall(request).execute()
            when {
                resp.isSuccessful -> {
                    val fullContent = StringBuilder()
                    val fullReasoning = StringBuilder()
                    val toolBuilders = sortedMapOf<Int, ToolCallBuilder>()

                    val body = resp.body!!
                    try {
                        val source = body.source()
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data: ")) continue
                            val data = line.removePrefix("data: ").trim()
                            if (data == "[DONE]") break
                            val chunk = runCatching { json.decodeFromString<StreamChunk>(data) }.getOrNull() ?: continue
                            val delta = chunk.choices.firstOrNull()?.delta ?: continue

                            delta.reasoning?.takeIf { it.isNotEmpty() }?.let { token ->
                                fullReasoning.append(token)
                                onReasoning(token)
                            }
                            delta.content?.takeIf { it.isNotEmpty() }?.let { token ->
                                fullContent.append(token)
                                onContent(token)
                            }
                            delta.tool_calls?.forEach { tc ->
                                val b = toolBuilders.getOrPut(tc.index) { ToolCallBuilder() }
                                tc.id?.let { b.id = it }
                                tc.function?.name?.let { b.name += it }
                                tc.function?.arguments?.let { b.args.append(it) }
                            }
                        }
                    } finally {
                        resp.close()
                    }

                    val toolCalls = toolBuilders.values.map { b ->
                        ToolCallWire(id = b.id, function = FunctionCallWire(b.name, b.args.toString().trim()))
                    }.takeIf { it.isNotEmpty() }

                    val elapsedMs = System.currentTimeMillis() - t0
                    log.info("← chatStream done in ${elapsedMs}ms | content=${fullContent.length}ch reasoning=${fullReasoning.length}ch tools=${toolCalls?.size ?: 0}")

                    return ChatResponse(
                        choices = listOf(
                            Choice(
                                message = ChatMessage(
                                    role = "assistant",
                                    content = fullContent.toString().takeIf { it.isNotEmpty() },
                                    tool_calls = toolCalls,
                                    reasoning = fullReasoning.toString().takeIf { it.isNotEmpty() },
                                ),
                                finish_reason = "stop",
                            )
                        )
                    )
                }
                resp.code == 429 -> {
                    resp.close()
                    if (retries >= maxRetries) throw QuotaExhaustedException("Rate/quota limit hit after $maxRetries retries")
                    val backoffMs = (2.0.pow(retries) * 5_000).toLong().coerceAtMost(120_000)
                    log.warn("429 from OpenRouter — backoff ${backoffMs}ms (retry ${retries + 1}/$maxRetries)")
                    delay(backoffMs)
                    retries++
                    RateLimiter.acquire()
                }
                else -> {
                    val errBody = runCatching { resp.body?.string() }.getOrNull() ?: ""
                    resp.close()
                    throw OpenRouterException("HTTP ${resp.code}: $errBody")
                }
            }
        }
    }

    /** Non-streaming chat — used for short utility calls like title generation. */
    suspend fun chat(
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        maxRetries: Int = 4,
    ): ChatResponse {
        RateLimiter.acquire()
        val cfg = Config.bot
        val bodyStr = buildRequestBody(messages, tools, stream = false)
        log.info("→ chat | model=${currentModelId} msgs=${messages.size}")

        var retries = 0
        while (true) {
            val request = buildRequest(bodyStr, cfg)
            val t0 = System.currentTimeMillis()
            val resp = http.newCall(request).execute()
            when {
                resp.isSuccessful -> {
                    val text = resp.body!!.string()
                    log.info("← chat done in ${System.currentTimeMillis() - t0}ms")
                    return json.decodeFromString<ChatResponse>(text)
                }
                resp.code == 429 -> {
                    resp.close()
                    if (retries >= maxRetries) throw QuotaExhaustedException("Rate/quota limit hit after $maxRetries retries")
                    val backoffMs = (2.0.pow(retries) * 5_000).toLong().coerceAtMost(120_000)
                    log.warn("429 from OpenRouter — backoff ${backoffMs}ms (retry ${retries + 1}/$maxRetries)")
                    delay(backoffMs)
                    retries++
                    RateLimiter.acquire()
                }
                else -> {
                    val errBody = runCatching { resp.body?.string() }.getOrNull() ?: ""
                    resp.close()
                    throw OpenRouterException("HTTP ${resp.code}: $errBody")
                }
            }
        }
    }

    private fun buildRequestBody(messages: List<ChatMessage>, tools: List<ToolSpec>, stream: Boolean): String =
        buildJsonObject {
            put("model", currentModelId)
            put("stream", stream)
            put("messages", json.encodeToJsonElement(messages))
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    tools.forEach { spec ->
                        add(buildJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", spec.name)
                                put("description", spec.description)
                                put("parameters", spec.parameters)
                            }
                        })
                    }
                })
                put("tool_choice", "auto")
            }
            put("include_reasoning", Config.bot.enableReasoning)
        }.toString()

    private fun buildRequest(bodyStr: String, cfg: dev.blossom.config.BotConfig) =
        Request.Builder()
            .url("https://openrouter.ai/api/v1/chat/completions")
            .post(bodyStr.toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer ${cfg.openrouterApiKey}")
            .header("HTTP-Referer", cfg.openrouterReferer)
            .header("X-Title", cfg.openrouterTitle)
            .header("Content-Type", "application/json")
            .build()

    private fun Double.pow(exp: Int): Double {
        var result = 1.0
        repeat(exp) { result *= this }
        return result
    }
}

class QuotaExhaustedException(msg: String) : Exception(msg)
class OpenRouterException(msg: String) : Exception(msg)
