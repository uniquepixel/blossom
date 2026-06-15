package dev.blossom.bot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.interactions.components.ActionRow
import net.dv8tion.jda.api.interactions.components.buttons.Button
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.StringSelectInteractionEvent
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent
import net.dv8tion.jda.api.interactions.components.selections.StringSelectMenu
import java.awt.Color
import java.util.concurrent.ConcurrentHashMap

data class ApprovalResult(
    val approved: Boolean,
    val reason: String? = null,
    val alwaysApprove: Boolean = false,
)

data class PendingAction(val callId: String, val toolName: String, val embedLabel: String, val menuLabel: String)

object ApprovalGate {
    // callId → deferred result (single-call path)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<ApprovalResult>>()

    fun buildId(threadId: String, callId: String) = "approve:${threadId}:${callId}"
    fun denyId(threadId: String, callId: String)  = "deny:${threadId}:${callId}"
    fun alwaysId(threadId: String, callId: String) = "always:${threadId}:${callId}"

    /**
     * Post an approval embed to the thread and suspend until the admin clicks a button.
     * Returns the ApprovalResult once a button is clicked.
     */
    suspend fun requestApproval(
        thread: ThreadChannel,
        threadId: String,
        callId: String,
        toolName: String,
        args: JsonObject,
    ): ApprovalResult {
        val deferred = CompletableDeferred<ApprovalResult>()
        pending[callId] = deferred

        val embed = EmbedBuilder()
            .setTitle("⚙️ Tool approval required")
            .setColor(Color(0xF0A500))
            .addField("Tool", "`$toolName`", true)
            .addField("Arguments", "```json\n${args.toString().take(900)}\n```", false)
            .setFooter("This is a mutating action — it will change the server.")
            .build()

        thread.sendMessageEmbeds(embed)
            .setComponents(
                ActionRow.of(
                    Button.success(buildId(threadId, callId), "✅ Approve"),
                    Button.danger(denyId(threadId, callId), "❌ Deny"),
                    Button.secondary(alwaysId(threadId, callId), "☑ Always approve '$toolName'"),
                )
            ).complete()

        return deferred.await()
    }

    /** Called by DiscordListeners when a button interaction comes in. Returns true if handled. */
    fun handleButton(event: ButtonInteractionEvent): Boolean {
        val id = event.componentId
        val (action, threadId, callId) = when {
            id.startsWith("approve:") -> Triple("approve", id.substringAfter("approve:").substringBefore(":"), id.substringAfterLast(":"))
            id.startsWith("deny:") -> Triple("deny", id.substringAfter("deny:").substringBefore(":"), id.substringAfterLast(":"))
            id.startsWith("always:") -> Triple("always", id.substringAfter("always:").substringBefore(":"), id.substringAfterLast(":"))
            else -> return false
        }
        val deferred = pending.remove(callId) ?: return false

        event.deferEdit().queue()
        event.message.editMessageComponents().queue()  // remove buttons

        when (action) {
            "approve" -> deferred.complete(ApprovalResult(approved = true))
            "deny" -> {
                deferred.complete(ApprovalResult(approved = false, reason = "Denied by admin."))
            }
            "always" -> deferred.complete(ApprovalResult(approved = true, alwaysApprove = true))
        }
        return true
    }

    /** For deny buttons that open a modal — complete with a reason once the modal is submitted. */
    fun completeDenial(callId: String, reason: String) {
        pending.remove(callId)?.complete(ApprovalResult(approved = false, reason = reason))
    }

    // ─── Batch approval subsystem ─────────────────────────────────────────────────

    private val pendingBatches = ConcurrentHashMap<String, BatchState>()

    private class BatchState(
        val deferred: CompletableDeferred<Map<String, ApprovalResult>>,
        val actions: List<PendingAction>,
    ) {
        val selected = mutableSetOf<String>()
        var message: net.dv8tion.jda.api.entities.Message? = null
        var stagedApproved: Set<String> = emptySet()
        var stagedDenied: Set<String> = emptySet()
    }

    suspend fun requestBatchApproval(
        thread: GuildMessageChannel,
        threadId: String,
        batchId: String,
        actions: List<PendingAction>,
        requestedBy: String? = null,
    ): Map<String, ApprovalResult> {
        val deferred = CompletableDeferred<Map<String, ApprovalResult>>()
        val state = BatchState(deferred, actions)
        pendingBatches[batchId] = state

        // Build embed description
        val lines = actions.mapIndexed { i, a ->
            val line = "**${i + 1}.** `${a.toolName}` — ${a.embedLabel}"
            if (line.length > 200) line.take(200) + "…" else line
        }
        val (descLines, overflow) = if (lines.size > 20) {
            lines.take(20) to lines.size - 20
        } else {
            lines to 0
        }
        val desc = buildString {
            descLines.forEach { appendLine(it) }
            if (overflow > 0) append("…and $overflow more")
        }.trim()

        val embedBuilder = EmbedBuilder()
            .setTitle("🛡️ Review ${actions.size} pending action(s)")
            .setColor(Color(0xF0A500))
            .setDescription(desc)
            .setFooter("Approve all, deny all, or select specific actions to approve. Denying lets you tell Blossom what to do instead.")
        if (requestedBy != null) {
            embedBuilder.addField("Requested by", "<@$requestedBy>", false)
        }
        val embed = embedBuilder.build()

        val allBtnId  = "batch:all:$threadId:$batchId"
        val selOkId   = "batch:selok:$threadId:$batchId"
        val denyAllId = "batch:deny:$threadId:$batchId"

        val components = mutableListOf<ActionRow>()

        if (actions.size in 1..25) {
            val menu = StringSelectMenu.create("batch:sel:$threadId:$batchId")
                .setPlaceholder("Pick specific actions to approve…")
                .setMinValues(0)
                .setMaxValues(actions.size)
                .also { builder ->
                    actions.forEachIndexed { i, a ->
                        val label = "${i + 1}. ${a.toolName}".take(100)
                        val desc  = a.menuLabel.take(100)
                        builder.addOption(label, a.callId, desc)
                    }
                }
                .build()
            components.add(ActionRow.of(menu))
            components.add(ActionRow.of(
                Button.success(allBtnId, "✅ Approve all"),
                Button.primary(selOkId, "✅ Approve selected"),
                Button.danger(denyAllId, "❌ Deny all"),
            ))
        } else {
            // > 25 actions: no select menu, no "approve selected"
            components.add(ActionRow.of(
                Button.success(allBtnId, "✅ Approve all"),
                Button.danger(denyAllId, "❌ Deny all"),
            ))
        }

        val msg = thread.sendMessageEmbeds(embed)
            .setComponents(components)
            .complete()
        state.message = msg

        return deferred.await()
    }

    fun handleBatchButton(event: ButtonInteractionEvent): Boolean {
        val id = event.componentId
        if (!id.startsWith("batch:")) return false

        // Format: batch:{kind}:{threadId}:{batchId}
        val parts = id.split(":")
        if (parts.size < 4) return true // malformed — ack and drop
        val kind     = parts[1]
        val threadId = parts[2]
        val batchId  = parts[3]

        val m = event.member
        if (m == null || !(m.hasPermission(net.dv8tion.jda.api.Permission.ADMINISTRATOR) || m.isOwner)) {
            event.reply("❌ Only server administrators can approve actions.").setEphemeral(true).queue()
            return true
        }

        val state = pendingBatches[batchId]
        if (state == null) {
            // Stale button — just ack
            event.deferEdit().queue()
            return true
        }

        when (kind) {
            "all" -> {
                event.deferEdit().queue()
                val approvedIds = state.actions.map { it.callId }.toSet()
                resolve(batchId, approvedIds, emptySet(), null, state)
            }
            "selok" -> {
                val approvedIds = state.selected.toSet()
                val deniedIds   = state.actions.map { it.callId }.toSet() - approvedIds
                if (deniedIds.isEmpty()) {
                    event.deferEdit().queue()
                    resolve(batchId, approvedIds, emptySet(), null, state)
                } else {
                    state.stagedApproved = approvedIds
                    state.stagedDenied   = deniedIds
                    val modal = buildDenyModal(threadId, batchId, event)
                    event.replyModal(modal).queue()
                }
            }
            "deny" -> {
                state.stagedApproved = emptySet()
                state.stagedDenied   = state.actions.map { it.callId }.toSet()
                val modal = buildDenyModal(threadId, batchId, event)
                event.replyModal(modal).queue()
            }
            else -> {
                event.deferEdit().queue()
            }
        }
        return true
    }

    private fun buildDenyModal(
        threadId: String,
        batchId: String,
        @Suppress("UNUSED_PARAMETER") event: ButtonInteractionEvent,
    ): net.dv8tion.jda.api.interactions.modals.Modal {
        return net.dv8tion.jda.api.interactions.modals.Modal.create(
            "batch:denymodal:$threadId:$batchId",
            "Deny — tell Blossom what to do"
        ).addComponents(
            ActionRow.of(
                net.dv8tion.jda.api.interactions.components.text.TextInput.create(
                    "reason",
                    "What should Blossom do instead? (optional)",
                    net.dv8tion.jda.api.interactions.components.text.TextInputStyle.PARAGRAPH
                ).setRequired(false).setMaxLength(500).build()
            )
        ).build()
    }

    fun handleSelect(event: StringSelectInteractionEvent): Boolean {
        val id = event.componentId
        if (!id.startsWith("batch:sel:")) return false

        // Format: batch:sel:{threadId}:{batchId}
        val parts = id.split(":")
        if (parts.size < 4) return true
        val batchId = parts[3]

        val state = pendingBatches[batchId] ?: run {
            event.deferEdit().queue()
            return true
        }
        state.selected.clear()
        state.selected.addAll(event.values)
        event.deferEdit().queue()
        return true
    }

    fun handleModal(event: ModalInteractionEvent): Boolean {
        val modalId = event.modalId
        if (!modalId.startsWith("batch:denymodal:")) return false

        // Format: batch:denymodal:{threadId}:{batchId}
        val parts = modalId.split(":")
        if (parts.size < 4) return true
        val batchId = parts[3]

        val state = pendingBatches[batchId]
        if (state == null) {
            event.reply("✅ Recorded.").setEphemeral(true).queue()
            return true
        }

        val reason = event.getValue("reason")?.asString?.takeIf { it.isNotBlank() }
        resolve(batchId, state.stagedApproved, state.stagedDenied, reason, state)
        event.reply("✅ Recorded.").setEphemeral(true).queue()
        return true
    }

    private fun resolve(
        batchId: String,
        approvedIds: Set<String>,
        deniedIds: Set<String>,
        reason: String?,
        state: BatchState,
    ) {
        val result = mutableMapOf<String, ApprovalResult>()
        for (id in approvedIds) result[id] = ApprovalResult(approved = true)
        for (id in deniedIds)   result[id] = ApprovalResult(approved = false, reason = reason ?: "Denied by admin")

        pendingBatches.remove(batchId)?.deferred?.complete(result)

        // Strip components from the approval message and append a summary (with the
        // admin's reason, if any) — shown ONCE here instead of per denied call.
        val approved = approvedIds.size
        val denied   = deniedIds.size
        val summary  = buildString {
            append("✅ Approved $approved · ❌ Denied $denied")
            if (denied > 0 && !reason.isNullOrBlank()) append("\n💬 Reason: ${reason.take(300)}")
        }
        state.message?.editMessageComponents()?.queue()
        state.message?.editMessage(summary)?.queue()
    }
}
