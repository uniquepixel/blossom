package dev.blossom.agent

import dev.blossom.bot.ApprovalGate
import dev.blossom.bot.ApprovalResult
import dev.blossom.bot.PendingAction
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
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import org.slf4j.LoggerFactory
import java.util.UUID

private val log = LoggerFactory.getLogger("AgentSession")

class AgentSession(
    val meta: ConversationMeta,
    private val jda: JDA,
    private val thread: ThreadChannel? = null,
    private val parentSession: AgentSession? = null,
    private val isSummon: Boolean = false,
    summonReply: GuildMessageChannel? = null,
    summonLog: GuildMessageChannel? = null,
    private val triggerMessageId: String? = null,
) {
    private data class Incoming(val authorId: String?, val content: String)

    private val replyChannel: GuildMessageChannel = summonReply ?: thread!!
    private val logChannel: GuildMessageChannel? = if (isSummon) summonLog else thread
    private val approvalChannel: GuildMessageChannel =
        if (isSummon) replyChannel
        else if (meta.isSubagent && parentSession != null) parentSession.replyChannel
        else thread!!

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val steeringQueue = Channel<Incoming>(capacity = Channel.UNLIMITED)
    private val history = mutableListOf<ChatMessage>()
    private val activeTools = mutableMapOf<String, Tool>()

    var running = false; private set
    /** True while the loop is blocked waiting for the user's next message (e.g. after a clarifying question). */
    var awaitingInput = false; private set
    /** Summon only: set once the model has told the user "give me a moment" (they may have walked away). */
    private var deferred = false

    private var currentRequesterId: String? = null
    val activeRequesterId: String? get() = currentRequesterId

    private var awaitReplyRequested = false

    init {
        MetaTools.all.forEach { activeTools[it.name] = it }
    }

    // ─── Public API ──────────────────────────────────────────────────────────────

    fun receiveUserMessage(content: String, authorId: String? = null) {
        log.info("[${meta.threadId}] user message received (${content.length} chars)")
        steeringQueue.trySend(Incoming(authorId, content))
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
        log.info("[${meta.threadId}] starting agent loop (subagent=${meta.isSubagent})")
        scope.launch {
            try {
                agentLoop()
            } catch (e: CancellationException) {
                // normal stop
            } catch (e: Exception) {
                log.error("[${meta.threadId}] agent loop crashed", e)
                human("❌ An error occurred: ${e.message?.take(500)}")
            } finally {
                running = false
                log.info("[${meta.threadId}] agent loop stopped")
            }
        }
    }

    private suspend fun agentLoop() {
        val pendingUserMsgs = mutableListOf<Incoming>()
        while (true) {
            val msg = steeringQueue.tryReceive().getOrNull() ?: break
            pendingUserMsgs.add(msg)
        }
        for (incoming in pendingUserMsgs) {
            if (incoming.authorId != null) currentRequesterId = incoming.authorId
            history.add(ChatMessage(role = "user", content = incoming.content))
        }

        val sysPrompt = if (isSummon)
            SystemPrompt.buildSummon(requesterId = currentRequesterId, guildId = meta.guildId, originChannelId = replyChannel.id)
        else
            SystemPrompt.build(
                isSubagent = meta.isSubagent,
                task = if (meta.isSubagent) meta.title else null,
                allowedCategories = meta.delegatedScope.toSet(),
            )

        val maxIter = Config.bot.maxIterationsPerTask
        var iter = 0

        if (history.size == 1 && !meta.isSubagent && !isSummon && thread != null) {
            scope.launch { generateTitle(history.first().content ?: "") }
        }

        setTyping(true)

        while (iter < maxIter) {
            iter++
            log.info("[${meta.threadId}] iteration $iter — history=${history.size} msgs activeTools=${activeTools.size}")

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
                human("⚠️ OpenRouter daily quota exhausted. Please try again tomorrow or purchase more credits.")
                return
            } catch (e: OpenRouterException) {
                human("⚠️ API error: ${e.message?.take(300)}")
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
                log.info("[${meta.threadId}] text response — waiting for next user message")
                val fullContent = assistantMsg.content ?: ""
                if (isSummon) {
                    // deliverable/question → origin channel (pings only if the task was deferred)
                    if (fullContent.isNotBlank()) deliver(fullContent)
                } else {
                    // existing dedicated logic unchanged (contentLive already shown; overflow only)
                    if (contentLive == null && fullContent.isNotBlank()) human(fullContent)
                    else if (fullContent.length > 1990) fullContent.drop(1990).chunked(2000).forEach { human(it) }
                }
                setTyping(false)

                awaitingInput = true
                val nextMsg = steeringQueue.receive()
                awaitingInput = false
                if (nextMsg.authorId != null) currentRequesterId = nextMsg.authorId
                log.info("[${meta.threadId}] next user message received — resuming loop")
                history.add(ChatMessage(role = "user", content = nextMsg.content))
                setTyping(true)
                continue
            }

            // Tool calls — contentLive already showed any pre-tool text; announce & execute each
            log.info("[${meta.threadId}] ${toolCalls.size} tool call(s): ${toolCalls.map { it.function.name }}")

            // Run notify_admin up-front so the admin is pinged the MOMENT an approval card
            // appears — not after they respond (requestBatchApproval below blocks the loop).
            // This lets the model, in one turn, ping the admin AND request a mutating action.
            val preResults = HashMap<String, String>()
            for (tc in toolCalls) {
                if (tc.function.name == "notify_admin") preResults[tc.id] = handleToolCall(tc)
            }

            // Batch approval: collect all mutating calls and request approval in one card
            val needApproval = toolCalls.filter { requiresApproval(it) }
            val approvals: Map<String, ApprovalResult> = if (needApproval.isEmpty()) {
                emptyMap()
            } else {
                val approvalThread = approvalChannel
                val batchId = UUID.randomUUID().toString().take(8)
                val actions = needApproval.map { tc ->
                    PendingAction(
                        tc.id,
                        tc.function.name,
                        renderArgLabel(tc.function.arguments, useMentions = true),
                        renderArgLabel(tc.function.arguments, useMentions = false),
                    )
                }
                log.info("[${meta.threadId}] requesting batch approval for ${actions.size} action(s)")
                ApprovalGate.requestBatchApproval(approvalThread, approvalThread.id, batchId, actions, requestedBy = currentRequesterId)
            }

            val verbose = Config.bot.verboseToolOutput
            if (verbose) {
                // Verbose / debug mode: post ⚙️ + → result per tool, exactly as before
                for (tc in toolCalls) {
                    val argsPreview = tc.function.arguments.let { a -> if (a.length > 200) a.take(200) + "…" else a }
                    log.info("[${meta.threadId}] calling tool '${tc.function.name}' args=${tc.function.arguments.length}ch")
                    logTrace("⚙️ `${tc.function.name}`\n```json\n$argsPreview\n```")

                    val result = when {
                        preResults.containsKey(tc.id) -> preResults.getValue(tc.id)
                        requiresApproval(tc) -> {
                            val r = approvals[tc.id]
                            if (r == null || !r.approved) "Tool call denied by admin. Reason: ${r?.reason ?: "no reason given"}"
                            else handleToolCall(tc)
                        }
                        else -> handleToolCall(tc)
                    }
                    log.info("[${meta.threadId}] tool '${tc.function.name}' result=${result.take(120)}")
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
                        if (summary.isNotBlank()) { if (isSummon) deliver(summary) else human(summary) }
                        if (isSummon && triggerMessageId != null) runCatching { replyChannel.addReactionById(triggerMessageId!!, net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode("✅")).queue() }
                        if (meta.isSubagent) {
                            parentSession?.receiveUserMessage("[Subagent ${meta.title} completed] $summary")
                        }
                        setTyping(false)
                        return
                    }

                    val resultPreview = result.take(300).let { if (result.length > 300) "$it…" else it }
                    logTrace("```\n→ $resultPreview\n```")

                    val steering = steeringQueue.tryReceive().getOrNull()
                    if (steering != null) {
                        history.add(ChatMessage(role = "user", content = "[Steering] ${steering.content}"))
                    }
                }
            } else {
                // Clean mode: post ONE combined explanation (only if model gave no prose), then execute silently
                if (contentLive == null) {
                    logTrace(describeToolCalls(toolCalls))
                }
                // Collect execution errors (deduped: message → count) so a batch failure
                // posts ONE summary instead of one ⚠️ per call. Denials are never posted
                // here — the approval card already shows the outcome and the admin's reason.
                val failures = LinkedHashMap<String, Int>()
                for (tc in toolCalls) {
                    log.info("[${meta.threadId}] calling tool '${tc.function.name}' args=${tc.function.arguments.length}ch")

                    val result = when {
                        preResults.containsKey(tc.id) -> preResults.getValue(tc.id)
                        requiresApproval(tc) -> {
                            val r = approvals[tc.id]
                            if (r == null || !r.approved) "Tool call denied by admin. Reason: ${r?.reason ?: "no reason given"}"
                            else handleToolCall(tc)
                        }
                        else -> handleToolCall(tc)
                    }
                    log.info("[${meta.threadId}] tool '${tc.function.name}' result=${result.take(120)}")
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
                        if (summary.isNotBlank()) { if (isSummon) deliver(summary) else human(summary) }
                        if (isSummon && triggerMessageId != null) runCatching { replyChannel.addReactionById(triggerMessageId!!, net.dv8tion.jda.api.entities.emoji.Emoji.fromUnicode("✅")).queue() }
                        if (meta.isSubagent) {
                            parentSession?.receiveUserMessage("[Subagent ${meta.title} completed] $summary")
                        }
                        setTyping(false)
                        return
                    }

                    if (result.startsWith("Error")) {
                        val key = "${humanizeToolName(tc.function.name)}: ${result.take(180)}"
                        failures[key] = (failures[key] ?: 0) + 1
                    }

                    val steering = steeringQueue.tryReceive().getOrNull()
                    if (steering != null) {
                        history.add(ChatMessage(role = "user", content = "[Steering] ${steering.content}"))
                    }
                }
                if (failures.isNotEmpty()) {
                    logTrace(failures.entries.joinToString("\n") { (msg, n) ->
                        "⚠️ $msg" + if (n > 1) " (×$n)" else ""
                    })
                }
            }

            if (awaitReplyRequested) {
                awaitReplyRequested = false
                setTyping(false)
                awaitingInput = true
                val next = steeringQueue.receive()
                awaitingInput = false
                if (next.authorId != null) currentRequesterId = next.authorId
                history.add(ChatMessage(role = "user", content = next.content))
                setTyping(true)
            }
        }

        human("⚠️ Reached maximum iteration limit ($maxIter). If the task is incomplete, please ask again.")
        setTyping(false)
    }

    // ─── Live message (streaming edits) ──────────────────────────────────────────

    private inner class LiveMessage(private val prefix: String) {
        private val accum = StringBuilder()
        private var discordMsg: Message? = null
        private var lastEditMs = 0L

        fun start() {
            val ch = logChannel ?: return
            discordMsg = ch.sendMessage(if (prefix.isNotEmpty()) "$prefix…" else "…").setAllowedMentions(emptyList()).complete()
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

        if (name == "defer") {
            val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})
            val note = args["note"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Einen Moment 🙂"
            deferred = true
            human(note)   // post to the user channel, no ping (they're still present)
            return "Acknowledged to the user. Now do the work, then deliver the result with `finish`."
        }

        if (name == "say") {
            val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})
            val message = args["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val wait = args["wait_for_reply"]?.jsonPrimitive?.booleanOrNull ?: false
            if (message != null) deliver(message)
            if (wait) awaitReplyRequested = true
            return if (wait) "Message sent to the user. The loop will now wait for their reply."
                   else "Message sent to the user. Continue working."
        }

        if (name == "notify_admin") {
            val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})
            val message = args["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "👋"
            // Whitelist ONLY the conversation's admin so this is the one message that actually
            // pings them; nothing else in the text can notify. Subagents notify the parent thread.
            approvalChannel.sendMessage("<@${meta.createdBy}> $message")
                .setAllowedMentions(emptyList())
                .mentionUsers(meta.createdBy)
                .complete()
            return "Admin notified (pinged)."
        }

        val tool = activeTools[name] ?: ToolRegistry.find(name)
            ?: return "Error: tool '$name' not found or not yet loaded. Call get_category_tools first."

        val args = runCatching { Json.parseToJsonElement(tc.function.arguments).jsonObject }.getOrDefault(buildJsonObject {})

        if (meta.isSubagent && meta.delegatedScope.isNotEmpty() && tool.category !in meta.delegatedScope) {
            return "Error: tool '$name' is outside your delegated scope (${meta.delegatedScope.joinToString()})"
        }

        // Summon read-scoping: a summoned Blossom may only read what the REQUESTER can see.
        // (Mutating tools are gated by admin approval instead, so they bypass this.)
        if (isSummon && !tool.mutating) {
            summonReadGuard(name, args)?.let { return it }
        }

        return runCatching {
            tool.handler(args, toolContext())
        }.getOrElse { "Error executing $name: ${it.message ?: it.toString()}" }
    }

    private fun requiresApproval(tc: ToolCallWire): Boolean {
        val name = tc.function.name
        if (name in setOf("list_tool_categories", "get_category_tools", "spawn_subagent", "finish", "notify_admin", "defer", "say")) return false
        val tool = activeTools[name] ?: ToolRegistry.find(name) ?: return false
        if (meta.isSubagent && meta.delegatedScope.isNotEmpty() && tool.category !in meta.delegatedScope) return false
        return tool.mutating && tool.name !in meta.alwaysApproveTools
    }

    private fun renderArgLabel(argsJson: String, useMentions: Boolean): String {
        val obj = runCatching { Json.parseToJsonElement(argsJson).jsonObject }.getOrNull()
            ?: return argsJson.replace("\n", " ").let { if (it.length > 180) it.take(180) + "…" else it }
        val g = jda.getGuildById(meta.guildId)
        val targetType = obj["target_type"]?.jsonPrimitive?.contentOrNull
        val parts = obj.entries.mapNotNull { (k, v) ->
            val s = (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
            when (k) {
                "role_id" -> if (useMentions) "<@&$s>" else "@" + (g?.getRoleById(s)?.name ?: s)
                "channel_id", "category_id" -> if (useMentions) "<#$s>" else "#" + (g?.getGuildChannelById(s)?.name ?: s)
                "member_id", "user_id" -> if (useMentions) "<@$s>" else "@" + (g?.getMemberById(s)?.effectiveName ?: s)
                "target_id" -> when (targetType) {
                    "role" -> if (useMentions) "<@&$s>" else "@" + (g?.getRoleById(s)?.name ?: s)
                    "member" -> if (useMentions) "<@$s>" else "@" + (g?.getMemberById(s)?.effectiveName ?: s)
                    else -> s
                }
                "target_type" -> null  // implied by the rendered target above
                else -> "$k=$s"
            }
        }
        val out = parts.joinToString(", ")
        return if (out.length > 180) out.take(180) + "…" else out
    }

    // ─── Security guard (summon) ──────────────────────────────────────────────────

    private val MESSAGE_READ_TOOLS = setOf(
        "get_message", "get_recent_messages", "search_messages", "get_pinned_messages", "get_reactions"
    )
    private val AUDIT_TOOLS = setOf(
        "get_audit_log_full", "get_audit_log_for_user", "list_audit_action_types"
    )

    private fun summonReadGuard(toolName: String, args: JsonObject): String? {
        val rid = currentRequesterId ?: return "Error: I can't tell who's asking, so I won't read that."
        val guild = jda.getGuildById(meta.guildId) ?: return "Error: guild unavailable"
        var member = guild.getMemberById(rid)
            ?: runCatching { guild.retrieveMemberById(rid).complete() }.getOrNull()
            ?: return "Error: I can't verify your permissions, so I won't read that."

        // Scope reads to what the requester can actually see in Discord — which includes
        // everything their roles grant, not just per-user overrides. A server administrator
        // (or the guild owner) can view every channel, so their reads aren't scoped at all.
        // If the cached member doesn't already look like an admin, re-fetch fresh role data
        // once before trusting that: the member cache can lag behind role/permission changes,
        // which would otherwise wrongly deny someone who can see the channel.
        fun isAdmin(m: net.dv8tion.jda.api.entities.Member) =
            m.isOwner || m.hasPermission(net.dv8tion.jda.api.Permission.ADMINISTRATOR)
        if (!isAdmin(member)) {
            runCatching { guild.retrieveMemberById(rid).complete() }.getOrNull()?.let { member = it }
        }
        if (isAdmin(member)) return null

        val channelId = args["channel_id"]?.jsonPrimitive?.contentOrNull
            ?: args["category_id"]?.jsonPrimitive?.contentOrNull
        if (channelId != null) {
            val ch = guild.getGuildChannelById(channelId) ?: return "Channel not found"
            if (!member.hasPermission(ch, net.dv8tion.jda.api.Permission.VIEW_CHANNEL))
                return "Error: you don't have access to that channel, so I won't read or use it."
            if (toolName in MESSAGE_READ_TOOLS && !member.hasPermission(ch, net.dv8tion.jda.api.Permission.MESSAGE_HISTORY))
                return "Error: you can't read message history in that channel, so I won't."
        }
        if (toolName in AUDIT_TOOLS && !member.hasPermission(net.dv8tion.jda.api.Permission.VIEW_AUDIT_LOGS))
            return "Error: you don't have permission to view the audit log."
        return null
    }

    // ─── Subagent spawning ────────────────────────────────────────────────────────

    private suspend fun spawnSubagent(args: JsonObject): String {
        val dThread = thread ?: return "Subagents are not available for summoned tasks."
        val task = args["task"]?.jsonPrimitive?.contentOrNull ?: return "Missing 'task'"
        val allowedCats = args["allowed_categories"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        val approvalModeOverride = args["approval_mode"]?.jsonPrimitive?.contentOrNull

        val parentChannel = dThread.parentChannel.asTextChannel()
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

        human("🔀 **Subagent spawned** → ${subThread.asMention}\nTask: $task")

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
        requesterId = currentRequesterId,
    )

    /** Turn a snake_case tool name into a friendly present-tense phrase, e.g. create_channel -> "Creating a channel". */
    private fun humanizeToolName(name: String): String {
        // meta-tools get bespoke phrasing
        when (name) {
            "list_tool_categories" -> return "Looking through the available tools"
            "get_category_tools"   -> return "Loading more tools"
            "spawn_subagent"       -> return "Handing off to a subagent"
            "finish"               -> return "Wrapping up"
        }
        val parts = name.split("_")
        val verb = parts.firstOrNull() ?: name
        val rest = parts.drop(1).joinToString(" ")
        val gerund = when (verb) {
            "get", "list", "fetch", "view", "read", "retrieve" -> "Checking"
            "create", "add", "make", "new"                     -> "Creating"
            "delete", "remove", "purge", "clear"               -> "Removing"
            "update", "edit", "modify", "set", "rename", "move" -> "Updating"
            "send", "post"                                     -> "Sending"
            "ban"                                              -> "Banning"
            "kick"                                             -> "Kicking"
            "mute", "timeout"                                  -> "Timing out"
            else -> verb.replaceFirstChar { it.uppercase() } + "ing"
        }
        return (gerund + " " + rest).trim()
    }

    /** Build ONE combined sentence describing a batch of tool calls (fallback when the model gave no prose). */
    private fun describeToolCalls(calls: List<ToolCallWire>): String {
        // Group identical phrases with a count so 20 identical calls read
        // "Updating channel permission ×20" instead of repeating 20 times.
        val counts = LinkedHashMap<String, Int>()
        for (c in calls) {
            val p = humanizeToolName(c.function.name)
            counts[p] = (counts[p] ?: 0) + 1
        }
        val phrases = counts.map { (p, n) -> if (n > 1) "$p ×$n" else p }
        val joined = when (phrases.size) {
            0 -> "Working on it"
            1 -> phrases[0]
            2 -> phrases[0] + " and " + phrases[1].replaceFirstChar { it.lowercase() }
            else -> phrases.dropLast(1).joinToString(", ") + ", and " + phrases.last().replaceFirstChar { it.lowercase() }
        }
        return "-# " + joined + "…"
    }

    private fun send(channel: GuildMessageChannel, text: String) {
        var remaining = text
        while (remaining.isNotEmpty()) {
            val chunk = remaining.take(2000)
            remaining = remaining.drop(2000)
            channel.sendMessage(chunk).setAllowedMentions(emptyList()).complete()
        }
    }

    /** Human-facing output: the model's answers, summaries, user-visible notices. */
    private fun human(text: String) = send(replyChannel, text)

    /** Diagnostic output: tool trace, the pre-tool explanation line, error/activity noise. */
    private fun logTrace(text: String) { logChannel?.let { send(it, text) } }

    /**
     * Summon delivery to the user. If the task was deferred (the user was told "give me a moment"
     * and may have walked away), ping ONLY the requester. For an immediate answer the user is still
     * present, so deliver without any ping.
     */
    private fun deliver(text: String) {
        val rid = currentRequesterId
        if (deferred && rid != null) {
            var remaining = "<@$rid> $text"
            var firstChunk = true
            while (remaining.isNotEmpty()) {
                val chunk = remaining.take(2000); remaining = remaining.drop(2000)
                val action = replyChannel.sendMessage(chunk).setAllowedMentions(emptyList())
                if (firstChunk) action.mentionUsers(rid)   // whitelist only the requester
                action.complete(); firstChunk = false
            }
        } else {
            send(replyChannel, text)
        }
    }

    private var typingJob: Job? = null

    private fun setTyping(on: Boolean) {
        if (isSummon) return
        typingJob?.cancel()
        typingJob = null
        if (on) {
            typingJob = scope.launch {
                while (true) {
                    replyChannel.sendTyping().queue()
                    delay(8_000)
                }
            }
        }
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
            thread?.manager?.setName(title)?.queue()
        }
    }
}
