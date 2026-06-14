package dev.blossom.agent

import dev.blossom.bot.ApprovalGate
import dev.blossom.config.Config
import dev.blossom.persistence.ConversationMeta
import dev.blossom.persistence.ConversationStore
import dev.blossom.tools.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import org.slf4j.LoggerFactory
import java.util.UUID

private val log = LoggerFactory.getLogger("AgentSession")

class AgentSession(
    val meta: ConversationMeta,
    private val jda: JDA,
    private val thread: ThreadChannel,
    private val parentSession: AgentSession? = null,
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val steeringQueue = Channel<String>(capacity = Channel.UNLIMITED)
    private val history = mutableListOf<ChatMessage>()
    private val activeTools = mutableMapOf<String, Tool>()

    var running = false; private set

    init {
        MetaTools.all.forEach { activeTools[it.name] = it }
    }

    // ─── Public API ──────────────────────────────────────────────────────────────

    fun receiveUserMessage(content: String) {
        steeringQueue.trySend(content)
        if (!running) startLoop()
    }

    fun loadHistory(messages: List<ChatMessage>) {
        history.addAll(messages)
    }

    fun stop() {
        scope.cancel()
        running = false
    }

    // ─── Loop ────────────────────────────────────────────────────────────────────

    private fun startLoop() {
        running = true
        scope.launch {
            try {
                agentLoop()
            } catch (e: CancellationException) {
                // normal stop
            } catch (e: Exception) {
                log.error("Agent loop error in thread ${meta.threadId}", e)
                postToThread("❌ An error occurred: ${e.message?.take(500)}")
            } finally {
                running = false
            }
        }
    }

    private suspend fun agentLoop() {
        val sysPrompt = SystemPrompt.build(
            isSubagent = meta.isSubagent,
            task = if (meta.isSubagent) meta.title else null,
            allowedCategories = meta.delegatedScope.toSet(),
        )

        val pendingUserMsgs = mutableListOf<String>()
        while (true) {
            val msg = steeringQueue.tryReceive().getOrNull() ?: break
            pendingUserMsgs.add(msg)
        }
        for (userMsg in pendingUserMsgs) {
            history.add(ChatMessage(role = "user", content = userMsg))
        }

        val maxIter = Config.bot.maxIterationsPerTask
        var iter = 0

        if (history.size == 1 && !meta.isSubagent) {
            scope.launch { generateTitle(history.first().content ?: "") }
        }

        setTyping(true)

        while (iter < maxIter) {
            iter++

            val messages = buildList {
                add(ChatMessage(role = "system", content = sysPrompt))
                addAll(history.map { it.forRequest() })
            }

            // Live messages for streaming output — created lazily on first token
            var reasoningLive: LiveMessage? = null
            var contentLive: LiveMessage? = null

            val response = try {
                OpenRouterClient.chatStream(
                    messages = messages,
                    tools = activeTools.values.map { it.toSpec() },
                    onReasoning = { token ->
                        if (reasoningLive == null) {
                            reasoningLive = LiveMessage("-# 💭 ").also { it.start() }
                        }
                        reasoningLive!!.append(token)
                    },
                    onContent = { token ->
                        if (contentLive == null) {
                            contentLive = LiveMessage("").also { it.start() }
                        }
                        contentLive!!.append(token)
                    },
                )
            } catch (e: QuotaExhaustedException) {
                postToThread("⚠️ OpenRouter daily quota exhausted. Please try again tomorrow or purchase more credits.")
                return
            } catch (e: OpenRouterException) {
                postToThread("⚠️ API error: ${e.message?.take(300)}")
                return
            }

            // Finalize live messages (last edit with full text)
            reasoningLive?.finish()
            contentLive?.finish()

            val choice = response.choices.firstOrNull() ?: break
            val assistantMsg = choice.message
            history.add(assistantMsg)

            val toolCalls = assistantMsg.tool_calls
            if (toolCalls.isNullOrEmpty()) {
                // contentLive already shows the response; post overflow chunks if content > 1990 chars
                val fullContent = assistantMsg.content ?: ""
                if (contentLive == null && fullContent.isNotBlank()) {
                    postToThread(fullContent)
                } else if (fullContent.length > 1990) {
                    fullContent.drop(1990).chunked(2000).forEach { postToThread(it) }
                }
                setTyping(false)

                val nextMsg = steeringQueue.receive()
                history.add(ChatMessage(role = "user", content = nextMsg))
                setTyping(true)
                continue
            }

            // Tool calls — contentLive already showed any pre-tool text; announce & execute each
            for (tc in toolCalls) {
                val argsPreview = tc.function.arguments.let { a -> if (a.length > 200) a.take(200) + "…" else a }
                postToThread("⚙️ `${tc.function.name}`\n```json\n$argsPreview\n```")

                val result = handleToolCall(tc)
                history.add(
                    ChatMessage(
                        role = "tool",
                        tool_call_id = tc.id,
                        name = tc.function.name,
                        content = result,
                    )
                )

                if (result.startsWith("FINISH:")) {
                    val summary = result.removePrefix("FINISH:")
                    if (summary.isNotBlank()) postToThread(summary)
                    if (meta.isSubagent) {
                        parentSession?.receiveUserMessage("[Subagent ${meta.title} completed] $summary")
                    }
                    setTyping(false)
                    return
                }

                val resultPreview = result.take(300).let { if (result.length > 300) "$it…" else it }
                postToThread("```\n→ $resultPreview\n```")

                val steering = steeringQueue.tryReceive().getOrNull()
                if (steering != null) {
                    history.add(ChatMessage(role = "user", content = "[Steering] $steering"))
                }
            }
        }

        postToThread("⚠️ Reached maximum iteration limit ($maxIter). If the task is incomplete, please ask again.")
        setTyping(false)
    }

    // ─── Live message (streaming edits) ──────────────────────────────────────────

    private inner class LiveMessage(private val prefix: String) {
        private val accum = StringBuilder()
        private var discordMsg: Message? = null
        private var lastEditMs = 0L

        fun start() {
            discordMsg = thread.sendMessage(if (prefix.isNotEmpty()) "$prefix…" else "…").complete()
            lastEditMs = System.currentTimeMillis()
        }

        fun append(token: String) {
            accum.append(token)
            val now = System.currentTimeMillis()
            if (now - lastEditMs >= 1000L) {
                tryEdit()
                lastEditMs = now
            }
        }

        fun finish() {
            tryEdit()
        }

        private fun tryEdit() {
            val text = buildText()
            runCatching { discordMsg?.editMessage(text)?.complete() }
        }

        private fun buildText(): String {
            // Subtext lines (-#) can't span newlines — collapse to spaces
            val content = if (prefix.startsWith("-#")) accum.toString().replace("\n", " ") else accum.toString()
            val full = "$prefix$content"
            return if (full.length > 1990) full.take(1990) + "…" else full
        }
    }

    // ─── Tool dispatch ────────────────────────────────────────────────────────────

    private suspend fun handleToolCall(tc: ToolCallWire): String {
        val name = tc.function.name

        if (name == "get_category_tools") {
            val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})
            val result = MetaTools.GET_CATEGORY_TOOLS.handler(args, toolContext())
            val cat = args["category"]?.jsonPrimitive?.contentOrNull ?: ""
            val sub = args["subcategory"]?.jsonPrimitive?.contentOrNull
            val newTools = ToolRegistry.toolsFor(cat, sub)
            newTools.forEach { t ->
                if (meta.delegatedScope.isEmpty() || t.category in meta.delegatedScope) {
                    activeTools[t.name] = t
                }
            }
            return result
        }

        if (name == "spawn_subagent") {
            val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})
            return spawnSubagent(args)
        }

        if (name == "finish") {
            val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})
            return MetaTools.FINISH.handler(args, toolContext())
        }

        val tool = activeTools[name] ?: ToolRegistry.find(name)
            ?: return "Error: tool '$name' not found or not yet loaded. Call get_category_tools first."

        val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})

        if (meta.isSubagent && meta.delegatedScope.isNotEmpty() && tool.category !in meta.delegatedScope) {
            return "Error: tool '$name' is outside your delegated scope (${meta.delegatedScope.joinToString()})"
        }

        if (tool.mutating && tool.name !in meta.alwaysApproveTools) {
            val callId = UUID.randomUUID().toString().take(8)
            val approvalThread = getApprovalThread()
            val result = ApprovalGate.requestApproval(approvalThread, approvalThread.id, callId, tool.name, args)
            if (result.alwaysApprove) meta.alwaysApproveTools.add(tool.name).also { ConversationStore.save(meta) }
            if (!result.approved) return "Tool call denied by admin. Reason: ${result.reason ?: "no reason given"}"
        }

        return runCatching {
            tool.handler(args, toolContext())
        }.getOrElse { "Error executing $name: ${it.message ?: it.toString()}" }
    }

    private fun getApprovalThread(): ThreadChannel =
        if (meta.isSubagent && parentSession != null) parentSession.thread else thread

    // ─── Subagent spawning ────────────────────────────────────────────────────────

    private suspend fun spawnSubagent(args: JsonObject): String {
        val task = args["task"]?.jsonPrimitive?.contentOrNull ?: return "Missing 'task'"
        val allowedCats = args["allowed_categories"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        val approvalModeOverride = args["approval_mode"]?.jsonPrimitive?.contentOrNull

        val parentChannel = thread.parentChannel.asTextChannel()
        val subThread = parentChannel.createThreadChannel("🤖 Subagent: ${task.take(50)}")
            .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_1_HOUR)
            .complete()

        // Delete the Discord "thread created" system message
        parentChannel.getHistory().retrievePast(5).complete()
            .firstOrNull { it.type == net.dv8tion.jda.api.entities.MessageType.THREAD_CREATED }
            ?.delete()?.queue()

        val guild = jda.getGuildById(meta.guildId)!!
        (subThread as? net.dv8tion.jda.api.entities.channel.attribute.IPermissionContainer)
            ?.upsertPermissionOverride(guild.publicRole)
            ?.deny(net.dv8tion.jda.api.Permission.MESSAGE_SEND)
            ?.complete()

        thread.sendMessage("🔀 **Subagent spawned** → ${subThread.asMention}\nTask: $task").complete()

        val subMeta = ConversationMeta(
            threadId = subThread.id,
            guildId = meta.guildId,
            title = task.take(80),
            createdBy = meta.createdBy,
            parentThreadId = meta.threadId,
            isSubagent = true,
            delegatedScope = allowedCats,
            approvalMode = approvalModeOverride ?: meta.approvalMode,
        )
        ConversationStore.save(subMeta)

        val subSession = AgentSession(subMeta, jda, subThread, parentSession = this)
        ConversationManager.register(subThread.id, subSession)
        subSession.receiveUserMessage(task)

        return "Subagent spawned in ${subThread.asMention}. It will notify this thread when done."
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────────

    private fun toolContext() = ToolContext(
        jda = jda,
        guildId = meta.guildId,
        threadId = meta.threadId,
        allowedCategories = meta.delegatedScope.toSet(),
    )

    private fun postToThread(text: String) {
        var remaining = text
        while (remaining.isNotEmpty()) {
            val chunk = remaining.take(2000)
            remaining = remaining.drop(2000)
            thread.sendMessage(chunk).complete()
        }
    }

    private fun setTyping(on: Boolean) {
        if (on) thread.sendTyping().queue()
    }

    private suspend fun generateTitle(firstUserMessage: String) {
        runCatching {
            val resp = OpenRouterClient.chat(
                messages = listOf(
                    ChatMessage(role = "system", content = "Generate a short 3-6 word title for a conversation that starts with the following user message. Return ONLY the title, no punctuation."),
                    ChatMessage(role = "user", content = firstUserMessage.take(500)),
                ),
                tools = emptyList(),
            )
            val title = resp.choices.firstOrNull()?.message?.content?.trim()?.take(80) ?: return
            meta.title = title
            ConversationStore.save(meta)
            thread.manager.setName(title).queue()
        }
    }
}
