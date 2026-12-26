package com.eggman.backstage.rules

import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.Schema
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolResult
import java.util.Locale
import java.util.UUID

object RuleTools {
    fun all(): Array<Tool> = arrayOf(
        Management("add_notification_rule", "Save a rule that runs an instruction when a matching app notification arrives.",
            Schema.obj(
                "name" to Schema.str("Display name"),
                "packages" to Schema.arr("Android package names", Schema.str("Package name")),
                "sender" to Schema.str("Optional sender, matched case-insensitively"),
                "words" to Schema.arr("Optional words or phrases", Schema.str("Word or phrase")),
                "word_match" to Schema.enum("Match any or all words", "any", "all"),
                "instruction" to Schema.str("The user's instruction when the rule matches"),
                "target" to Schema.enum("Where the instruction runs", "auto", "desktop", "phone", "hidden"),
                "cooldown_seconds" to Schema.int("Cooldown per conversation, 0–3600. Default 60."),
                "max_per_hour" to Schema.int("Rule limit per hour, 1–100. Default 10."),
                required = listOf("name", "packages", "instruction"),
            ), mutating = true) { ctx, args, app ->
            val rule = NotificationRule(
                id = UUID.randomUUID().toString(), name = args.string("name").trim(),
                packages = args.stringList("packages").map(String::trim).distinct(),
                sender = args.optString("sender").orEmpty().trim(), words = args.stringList("words").map(String::trim).distinct(),
                wordMatch = enumValueOf<WordMatch>((args.optString("word_match") ?: "any").uppercase(Locale.ROOT)),
                instruction = args.string("instruction").trim(),
                target = enumValueOf<Target>((args.optString("target") ?: "auto").uppercase(Locale.ROOT)),
                cooldownSeconds = args.optInt("cooldown_seconds") ?: 60,
                maxPerHour = args.optInt("max_per_hour") ?: 10, createdBy = RuleAuthor.CHAT,
            ).validate()
            if (rule.describe().length > MAX_SHOWN) return@Management errorResult("The rule is too long to show for approval. Shorten the instruction.")
            if (ctx.hooks?.confirmAlways("Save this notification rule?\n\n${rule.describe()}") != true) {
                return@Management errorResult("Rule creation was not approved.")
            }
            AutomationStore.get(app).save(rule)
            ToolResult(listOfNotNull("Saved rule ${rule.id} with Ask approval.", AutomationAccess.ruleProblem(app, rule)).joinToString(" "))
        },
        Management("list_notification_rules", "List saved notification rules.", Schema.obj()) { _, _, app ->
            val rules = AutomationStore.get(app).rules()
            ToolResult(rules.joinToString("\n\n") { "${it.id}\n${it.describe()}" }.ifEmpty { "No saved rules." })
        },
        Management("delete_notification_rule", "Delete a saved notification rule by ID.",
            Schema.obj("id" to Schema.str("Rule ID"), required = listOf("id")), mutating = true) { ctx, args, app ->
            val store = AutomationStore.get(app)
            val rule = store.rules().firstOrNull { it.id == args.string("id") } ?: return@Management errorResult("Rule not found.")
            if (ctx.hooks?.confirmAlways("Delete this notification rule?\n\n${rule.describe()}") != true) {
                return@Management errorResult("Rule deletion was not approved.")
            }
            if (store.deleteRule(rule.id, expected = rule)) ToolResult("Deleted ${rule.name}.")
            else errorResult("The rule was removed or changed before deletion.")
        },
        object : Base("reply_to_notification", "Reply directly to the notification that started this rule task.",
            Schema.obj("text" to Schema.str("Reply text"), required = listOf("text")), mutating = true) {
            override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
                val request = ctx.taskRequest?.takeIf { RuleToolPolicy.mayReply(it.source) }
                    ?: return errorResult("Direct replies are only available in a notification rule task.")
                val runtime = AutomationRules.current ?: return errorResult("The original notification is unavailable.")
                val recipient = runtime.replyRecipient(request).getOrElse {
                    return errorResult(it.message ?: "The notification is unavailable.")
                }
                val text = args.string("text").trim()
                if (text.isBlank() || text.length > MAX_SHOWN) return errorResult("Enter a reply of up to 3,500 characters.")
                // Unattended auto-allow and text waivers must never authorize a reply.
                if (ctx.hooks?.confirmAlways("Send this reply to $recipient?\n\n$text") != true) {
                    return errorResult("Reply was not approved.")
                }
                return runtime.sendReply(request, text)?.let(::errorResult) ?: ToolResult("Reply sent.")
            }
        },
    )

    /** The approval question shows the whole text and is refused above 4,000 characters. */
    private const val MAX_SHOWN = 3_500

    private abstract class Base(
        override val name: String, override val description: String,
        override val schema: org.json.JSONObject, override val mutating: Boolean,
    ) : Tool {
        override val targets: Set<TargetKind> = emptySet()
        override val agentOnly: Boolean = true
    }

    private class Management(
        name: String, description: String, schema: org.json.JSONObject, mutating: Boolean = false,
        private val execute: suspend (ToolContext, Args, android.content.Context) -> ToolResult,
    ) : Base(name, description, schema, mutating) {
        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            if (!RuleToolPolicy.mayManage(ctx.taskRequest?.source) || ctx.hooks == null) {
                return errorResult("Notification rules can only be managed from a conversation with the user.")
            }
            val runtime = AutomationRules.current ?: return errorResult("Notification rules are unavailable.")
            return try {
                execute(ctx, args, runtime.app)
            } catch (e: IllegalArgumentException) {
                errorResult(e.message ?: "Invalid rule.")
            }
        }
    }

    private fun errorResult(message: String) = ToolResult(message, isError = true)
}
