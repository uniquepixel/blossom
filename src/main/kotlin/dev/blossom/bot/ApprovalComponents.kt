package dev.blossom.bot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.interactions.components.ActionRow
import net.dv8tion.jda.api.interactions.components.buttons.Button
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import java.awt.Color
import java.util.concurrent.ConcurrentHashMap

data class ApprovalResult(
    val approved: Boolean,
    val reason: String? = null,
    val alwaysApprove: Boolean = false,
)

object ApprovalGate {
    // callId → deferred result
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
                // Post a deny modal or just mark denied; for simplicity, deny immediately.
                // (A richer implementation would open a Modal for the reason.)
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
}
