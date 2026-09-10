package dev.blossom.tools.categories

import dev.blossom.tools.Tool
import dev.blossom.tools.ToolContext
import kotlinx.serialization.json.*
import net.dv8tion.jda.api.entities.automod.build.AutoModRuleData
import net.dv8tion.jda.api.entities.automod.build.TriggerConfig

private const val CAT = "automod"
private fun strProp(desc: String) = buildJsonObject { put("type", "string"); put("description", desc) }
private fun intProp(desc: String) = buildJsonObject { put("type", "integer"); put("description", desc) }
private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) =
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (k, v) -> put(k, v) } }
        put("required", buildJsonArray { required.forEach { add(it) } })
    }
private fun guild(ctx: ToolContext) = ctx.jda.getGuildById(ctx.guildId)!!

object AutoModTools {
    val all: List<Tool> = listOf(

        Tool("list_automod_rules", "List all AutoMod rules in the server.", schema(), false, CAT, "get") { _, ctx ->
            val rules = guild(ctx).retrieveAutoModRules().complete()
            if (rules.isEmpty()) "No AutoMod rules"
            else rules.joinToString("\n") { r ->
                "${r.name} [${r.id}] trigger=${r.triggerType} enabled=${r.isEnabled}"
            }
        },

        Tool("get_automod_rule", "Get details about an AutoMod rule.", schema(
            "rule_id" to strProp("Rule ID"), required = listOf("rule_id")), false, CAT, "get") { args, ctx ->
            val rule = guild(ctx).retrieveAutoModRuleById(args["rule_id"]!!.jsonPrimitive.content).complete()
            buildString {
                appendLine("Name: ${rule.name}")
                appendLine("ID: ${rule.id}")
                appendLine("Trigger: ${rule.triggerType}")
                appendLine("Enabled: ${rule.isEnabled}")
                appendLine("Actions: ${rule.actions.joinToString { it.type.name }}")
                appendLine("Exempt roles: ${rule.exemptRoles.joinToString { it.name }}")
                appendLine("Exempt channels: ${rule.exemptChannels.joinToString { it.name }}")
            }
        },

        Tool("create_keyword_automod_rule", "Create an AutoMod keyword filter rule that blocks messages containing specified words.", schema(
            "name" to strProp("Rule name"),
            "keywords" to strProp("Comma-separated keywords to block"),
            required = listOf("name", "keywords")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val keywords = args["keywords"]!!.jsonPrimitive.content.split(",").map { it.trim() }
            val ruleData = AutoModRuleData.onMessage(
                args["name"]!!.jsonPrimitive.content,
                TriggerConfig.keywordFilter(keywords)
            )
            val rule = g.createAutoModRule(ruleData).complete()
            "Created AutoMod keyword rule '${rule.name}' [${rule.id}] — configure actions in Discord's AutoMod settings or via enable/disable tools"
        },

        Tool("enable_automod_rule", "Enable an AutoMod rule.", schema(
            "rule_id" to strProp("Rule ID"), required = listOf("rule_id")), true, CAT, "manage") { args, ctx ->
            val rule = guild(ctx).retrieveAutoModRuleById(args["rule_id"]!!.jsonPrimitive.content).complete()
            rule.manager.setEnabled(true).complete()
            "Rule enabled"
        },

        Tool("disable_automod_rule", "Disable an AutoMod rule.", schema(
            "rule_id" to strProp("Rule ID"), required = listOf("rule_id")), true, CAT, "manage") { args, ctx ->
            val rule = guild(ctx).retrieveAutoModRuleById(args["rule_id"]!!.jsonPrimitive.content).complete()
            rule.manager.setEnabled(false).complete()
            "Rule disabled"
        },

        Tool("edit_automod_rule", "Edit an AutoMod rule's name, enabled state, or exempt roles/channels.", schema(
            "rule_id" to strProp("Rule ID"),
            "name" to strProp("New rule name"),
            "enabled" to strProp("'true' or 'false'"),
            "exempt_role_ids" to strProp("Comma-separated role IDs to exempt"),
            "exempt_channel_ids" to strProp("Comma-separated channel IDs to exempt"),
            required = listOf("rule_id")), true, CAT, "manage") { args, ctx ->
            val g = guild(ctx)
            val rule = g.retrieveAutoModRuleById(args["rule_id"]!!.jsonPrimitive.content).complete()
            val mgr = rule.manager
            args["name"]?.jsonPrimitive?.contentOrNull?.let { mgr.setName(it) }
            args["enabled"]?.jsonPrimitive?.contentOrNull?.let { mgr.setEnabled(it == "true") }
            args["exempt_role_ids"]?.jsonPrimitive?.contentOrNull?.let { csv ->
                val roles = csv.split(",").mapNotNull { g.getRoleById(it.trim()) }
                mgr.setExemptRoles(roles)
            }
            args["exempt_channel_ids"]?.jsonPrimitive?.contentOrNull?.let { csv ->
                val channels = csv.split(",").mapNotNull { g.getGuildChannelById(it.trim()) }
                mgr.setExemptChannels(channels)
            }
            mgr.complete()
            "AutoMod rule updated"
        },

        Tool("delete_automod_rule", "Delete an AutoMod rule.", schema(
            "rule_id" to strProp("Rule ID"), required = listOf("rule_id")), true, CAT, "manage") { args, ctx ->
            val rule = guild(ctx).retrieveAutoModRuleById(args["rule_id"]!!.jsonPrimitive.content).complete()
            rule.delete().complete()
            "AutoMod rule deleted"
        },
    )
}
