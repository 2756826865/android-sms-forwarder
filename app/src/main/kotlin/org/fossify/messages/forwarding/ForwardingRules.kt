package org.fossify.messages.forwarding

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

// ========================================================
// 1. 统一动作与匹配条件模型
// ========================================================

enum class RuleActionType {
    SEND_CHANNEL
}

enum class RuleTemplateMode {
    GLOBAL,
    CUSTOM
}

data class RegexReplacement(
    val pattern: String,
    val replacement: String,
    val ignoreCase: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject()
        .put("pattern", pattern)
        .put("replacement", replacement)
        .put("ignoreCase", ignoreCase)

    companion object {
        fun fromJson(json: JSONObject): RegexReplacement = RegexReplacement(
            pattern = json.optString("pattern"),
            replacement = json.optString("replacement"),
            ignoreCase = json.optBoolean("ignoreCase", false)
        )
    }
}

data class ForwardingRuleAction(
    val id: String = UUID.randomUUID().toString(),
    val type: RuleActionType = RuleActionType.SEND_CHANNEL,
    val channelType: String,
    val targetInstanceId: String,
    val enabled: Boolean = true,
    val templateMode: RuleTemplateMode = RuleTemplateMode.GLOBAL,
    val customTemplate: String? = null,
    val regexReplacements: List<RegexReplacement> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("type", type.name)
        .put("channelType", channelType)
        .put("targetInstanceId", targetInstanceId)
        .put("enabled", enabled)
        .put("templateMode", templateMode.name)
        .put("customTemplate", customTemplate.orEmpty())
        .put("regexReplacements", JSONArray().apply {
            regexReplacements.forEach { put(it.toJson()) }
        })

    companion object {
        fun fromJson(json: JSONObject): ForwardingRuleAction = ForwardingRuleAction(
            id = json.optString("id", UUID.randomUUID().toString()),
            type = runCatching { RuleActionType.valueOf(json.optString("type")) }.getOrDefault(RuleActionType.SEND_CHANNEL),
            channelType = json.optString("channelType"),
            targetInstanceId = json.optString("targetInstanceId"),
            enabled = json.optBoolean("enabled", true),
            templateMode = runCatching { RuleTemplateMode.valueOf(json.optString("templateMode")) }.getOrDefault(RuleTemplateMode.GLOBAL),
            customTemplate = json.optString("customTemplate").takeIf(String::isNotBlank),
            regexReplacements = buildList {
                val arr = json.optJSONArray("regexReplacements") ?: return@buildList
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(RegexReplacement.fromJson(it)) }
                }
            }
        )
    }
}

enum class RuleTargetField(val displayName: String) {
    SENDER("发件人号码"),
    BODY("短信正文")
}

enum class RuleOperator(val displayName: String) {
    CONTAINS("包含"),
    EQUALS("完全匹配"),
    REGEX("正则匹配")
}

enum class RuleConditionRelation(val displayName: String) {
    ALL("全部满足 (AND)"),
    ANY("任一满足 (OR)")
}

data class ForwardingRuleCondition(
    val id: String = UUID.randomUUID().toString(),
    val field: RuleTargetField,
    val operator: RuleOperator,
    val value: String,
    val ignoreCase: Boolean = true,
    val enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("field", field.name)
        .put("operator", operator.name)
        .put("value", value)
        .put("ignoreCase", ignoreCase)
        .put("enabled", enabled)

    companion object {
        fun fromJson(json: JSONObject): ForwardingRuleCondition = ForwardingRuleCondition(
            id = json.optString("id", UUID.randomUUID().toString()),
            field = runCatching { RuleTargetField.valueOf(json.optString("field")) }.getOrDefault(RuleTargetField.BODY),
            operator = runCatching { RuleOperator.valueOf(json.optString("operator")) }.getOrDefault(RuleOperator.CONTAINS),
            value = json.optString("value"),
            ignoreCase = json.optBoolean("ignoreCase", true),
            enabled = json.optBoolean("enabled", true)
        )
    }
}

data class ForwardingTarget(
    val ruleId: String,
    val actionId: String,
    val channelType: String,
    val instanceId: String,
    val renderedContent: String,
    val allowSimLabelPrefix: Boolean = false
)

// ========================================================
// 2. 统一规则实体定义 (ForwardingRule)
// ========================================================

data class ForwardingRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = false,
    val priority: Int = 0,
    val simScope: String = SIM_ALL,
    val conditionRelation: RuleConditionRelation = RuleConditionRelation.ALL,
    val conditions: List<ForwardingRuleCondition> = emptyList(),
    val actions: List<ForwardingRuleAction> = emptyList(),
    val customTemplate: String = "",
    val regexReplacements: List<RegexReplacement> = emptyList(),
    /** 命中本规则后停止继续评估后续更低优先级的规则（默认 false 保持多规则并集兼容）。 */
    val stopOnMatch: Boolean = false,

    // 免打扰设置 (Do Not Disturb)
    val doNotDisturbEnabled: Boolean = false,
    val dndStart: String = "22:00",
    val dndEnd: String = "06:00",
    val dndDays: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7),

    // 兼容历史字段 (保留以平滑兼容老数据与经典版)
    val matchMode: String = MATCH_ALL,
    val includeKeywords: List<String> = emptyList(),
    val excludeKeywords: List<String> = emptyList(),
    val includeRegex: String = "",
    val excludeRegex: String = "",
    val channels: List<String> = emptyList(),
    val targetInstanceIds: List<String> = emptyList(),
    val timeWindowEnabled: Boolean = false,
    val timeStart: String = "00:00",
    val timeEnd: String = "23:59",
    val activeDays: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7)
) {
    companion object {
        const val SIM_ALL = "ALL"
        const val SIM_1 = "SIM1"
        const val SIM_2 = "SIM2"
        const val MATCH_ALL = "ALL"
        const val MATCH_ANY = "ANY"
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

// ========================================================
// 3. 规则决策结果
// ========================================================

data class ForwardingRuleDecision(
    val targets: List<ForwardingTarget>,
    val allowedChannels: Set<String>,
    val blockedChannels: Set<String>,
    val matchedRules: List<ForwardingRule>,
    val allowedInstanceIds: Set<String> = emptySet(),
    val reason: String,
    val isDndBlocked: Boolean = false,
    val diagnostics: List<String> = emptyList()
) {
    fun isAllowed(channel: String) = allowedChannels.contains(channel)
    fun isInstanceAllowed(instanceId: String) = allowedInstanceIds.isEmpty() || allowedInstanceIds.contains(instanceId)
}

// ========================================================
// 4. 统一规则匹配引擎 (ForwardingRuleEngine)
// ========================================================

class ForwardingRuleEngine(
    private val rules: List<ForwardingRule>,
    private val instancesById: Map<String, ForwardingChannelInstance> = emptyMap(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    constructor(
        rules: List<ForwardingRule>,
        clock: () -> Long,
    ) : this(rules = rules, instancesById = emptyMap(), clock = clock)

    fun evaluate(
        sender: String,
        body: String,
        subscriptionId: Int,
        channelCandidates: Set<String>,
        simSlotIndex: Int? = null,
        resolveContent: (ForwardingRule, ForwardingRuleAction, String) -> String = { _, _, text -> text }
    ): ForwardingRuleDecision {
        // priority 是持久化模型的一部分，必须参与真实执行。相同优先级仍保持管理页顺序，
        // 这样旧数据和用户通过“上移/下移”建立的顺序不会被打乱。
        val activeRules = rules.withIndex()
            .filter { it.value.enabled }
            .sortedWith(
                compareByDescending<IndexedValue<ForwardingRule>> { it.value.priority }
                    .thenBy { it.index }
            )
            .map { it.value }
        if (activeRules.isEmpty()) {
            return ForwardingRuleDecision(
                targets = emptyList(),
                allowedChannels = emptySet(),
                blockedChannels = channelCandidates,
                matchedRules = emptyList(),
                allowedInstanceIds = emptySet(),
                reason = "无启用规则，不发送"
            )
        }

        val matchedRules = mutableListOf<ForwardingRule>()
        val generatedTargets = mutableListOf<ForwardingTarget>()
        var dndBlockedCount = 0
        val diagnostics = mutableListOf<String>()
        var ruleNumber = 0

        fun emitTargetOrExpandGroup(
            ruleId: String,
            actionId: String,
            channelType: String,
            instanceId: String,
            renderedContent: String,
            allowSimLabelPrefix: Boolean,
        ) {
            val resolvedInstance = instanceId.takeIf(String::isNotBlank)?.let { instancesById[it] }
            val effectiveChannelType = channelType.ifBlank { resolvedInstance?.channelType.orEmpty() }
            if (effectiveChannelType == ForwardingChannels.SMS_DIRECT &&
                ForwardingChannels.SMS_DIRECT !in channelCandidates
            ) {
                return
            }
            if (resolvedInstance != null && resolvedInstance.channelType == ForwardingChannels.CHANNEL_GROUP) {
                val mode = resolvedInstance.optString("executionMode", GroupExecutionPolicy.ALL)
                val memberIds = runCatching {
                    val arr = JSONObject(resolvedInstance.configJson).optJSONArray("members")
                    buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                arr.optString(i).trim().takeIf(String::isNotBlank)?.let(::add)
                            }
                        }
                    }
                }.getOrDefault(emptyList())
                if (mode == GroupExecutionPolicy.ALL && memberIds.isNotEmpty()) {
                    for (memberId in memberIds) {
                        if (memberId == instanceId) continue
                        val memberInst = instancesById[memberId] ?: continue
                        if (!memberInst.enabled || memberInst.channelType == ForwardingChannels.CHANNEL_GROUP) continue
                        if (memberInst.channelType == ForwardingChannels.SMS_DIRECT &&
                            ForwardingChannels.SMS_DIRECT !in channelCandidates
                        ) {
                            continue
                        }
                        generatedTargets.add(
                            ForwardingTarget(
                                ruleId = ruleId,
                                actionId = "${actionId}_grp_$memberId",
                                channelType = memberInst.channelType,
                                instanceId = memberInst.id,
                                renderedContent = renderedContent,
                                allowSimLabelPrefix = allowSimLabelPrefix,
                            )
                        )
                    }
                    return
                }
            }
            generatedTargets.add(
                ForwardingTarget(
                    ruleId = ruleId,
                    actionId = actionId,
                    channelType = effectiveChannelType,
                    instanceId = instanceId,
                    renderedContent = renderedContent,
                    allowSimLabelPrefix = allowSimLabelPrefix,
                )
            )
        }

        for (rule in activeRules) {
            ruleNumber++
            val prefix = "规则 $ruleNumber"
            // 1. 卡槽匹配
            if (!simMatches(rule.simScope, simSlotIndex)) {
                diagnostics.add("$prefix：SIM 不满足要求${if (simSlotIndex == null) "（当前卡槽未知）" else ""}")
                continue
            }

            // 2. 免打扰判定
            val dndActive = if (rule.doNotDisturbEnabled) {
                isTimeRangeActive(rule.dndStart, rule.dndEnd, rule.dndDays, clock())
            } else if (rule.timeWindowEnabled) {
                // 兼容老版本的反向时间窗口（00:00~23:59 全天窗口保留末分钟包含语义）
                !isTimeRangeActive(
                    rule.timeStart,
                    rule.timeEnd,
                    rule.activeDays,
                    clock(),
                    inclusiveEnd = rule.timeEnd.trim() == "23:59",
                )
            } else {
                false
            }
            if (dndActive) {
                dndBlockedCount++
                diagnostics.add("$prefix：免打扰或允许时段限制，未继续检查正文条件")
                continue
            }

            // 3. 条件匹配
            if (!matchesConditions(rule, sender, body)) {
                diagnostics.addAll(explainConditions(rule, sender, body).map { "$prefix：$it" })
                continue
            }

            matchedRules.add(rule)
            diagnostics.add("$prefix：条件匹配通过")

            // 4. 执行按顺序的正则替换
            val textAfterRuleReplacements = applyRegexReplacements(body, rule.regexReplacements)

            // 5. 生成该规则的靶向动作目标
            if (rule.actions.isNotEmpty()) {
                val enabledActions = rule.actions.filter { action ->
                    val effectiveType = action.channelType.ifBlank {
                        instancesById[action.targetInstanceId]?.channelType.orEmpty()
                    }
                    action.enabled && (
                        effectiveType != ForwardingChannels.SMS_DIRECT ||
                            ForwardingChannels.SMS_DIRECT in channelCandidates
                        )
                }
                for (action in enabledActions) {
                    val effectiveType = action.channelType.ifBlank {
                        instancesById[action.targetInstanceId]?.channelType.orEmpty()
                    }
                    val resolvedAction = if (action.channelType.isBlank() && effectiveType.isNotBlank()) {
                        action.copy(channelType = effectiveType)
                    } else {
                        action
                    }
                    val finalActionBody = applyRegexReplacements(textAfterRuleReplacements, resolvedAction.regexReplacements)
                    val rendered = resolveContent(rule, resolvedAction, finalActionBody)
                    emitTargetOrExpandGroup(
                        ruleId = rule.id,
                        actionId = resolvedAction.id,
                        channelType = effectiveType,
                        instanceId = resolvedAction.targetInstanceId,
                        renderedContent = rendered,
                        allowSimLabelPrefix = resolvedAction.templateMode != RuleTemplateMode.CUSTOM && rule.customTemplate.isBlank(),
                    )
                }
            } else {
                // 兼容老版本 channels / targetInstanceIds
                val instanceTargets = rule.targetInstanceIds.filter(String::isNotBlank)
                if (instanceTargets.isNotEmpty()) {
                    instanceTargets.forEach { instId ->
                        val resolvedType = instancesById[instId]?.channelType.orEmpty()
                        val actionObj = ForwardingRuleAction(channelType = resolvedType, targetInstanceId = instId)
                        emitTargetOrExpandGroup(
                            ruleId = rule.id,
                            actionId = "legacy_action_${rule.id}_$instId",
                            channelType = resolvedType,
                            instanceId = instId,
                            renderedContent = resolveContent(rule, actionObj, textAfterRuleReplacements),
                            allowSimLabelPrefix = rule.customTemplate.isBlank(),
                        )
                    }
                } else if (rule.channels.isNotEmpty()) {
                    rule.channels.filter { it in channelCandidates }.forEach { ch ->
                        emitTargetOrExpandGroup(
                            ruleId = rule.id,
                            actionId = "legacy_action_${rule.id}_$ch",
                            channelType = ch,
                            instanceId = "",
                            renderedContent = resolveContent(
                                rule,
                                ForwardingRuleAction(channelType = ch, targetInstanceId = ""),
                                textAfterRuleReplacements,
                            ),
                            allowSimLabelPrefix = rule.customTemplate.isBlank(),
                        )
                    }
                }
            }
            if (rule.stopOnMatch) {
                diagnostics.add("$prefix：已开启命中即停止，跳过后续低优规则")
                break
            }
        }

        if (matchedRules.isEmpty()) {
            val reason = if (dndBlockedCount > 0) "有规则被时段限制跳过，其余规则未命中" else "没有命中任何启用的规则"
            return ForwardingRuleDecision(
                targets = emptyList(),
                allowedChannels = emptySet(),
                blockedChannels = channelCandidates,
                matchedRules = emptyList(),
                allowedInstanceIds = emptySet(),
                reason = reason,
                isDndBlocked = dndBlockedCount > 0,
                diagnostics = diagnostics
            )
        }

        // 去重目标：同一 instanceId 默认不重复投递（含顺序通道组全部成员已被前序目标覆盖的情况）
        val deduplicatedTargets = buildList {
            val seenInstances = mutableSetOf<String>()
            val seenChannels = mutableSetOf<String>()
            for (target in generatedTargets) {
                if (target.instanceId.isNotBlank()) {
                    val groupInst = instancesById[target.instanceId]
                        ?.takeIf { it.channelType == ForwardingChannels.CHANNEL_GROUP }
                    if (groupInst != null) {
                        val memberIds = runCatching {
                            val arr = JSONObject(groupInst.configJson).optJSONArray("members")
                            buildList {
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        arr.optString(i).trim().takeIf(String::isNotBlank)?.let(::add)
                                    }
                                }
                            }
                        }.getOrDefault(emptyList())
                        if (memberIds.isNotEmpty() && memberIds.any { it in seenInstances }) {
                            continue
                        }
                        if (seenInstances.add(target.instanceId)) {
                            memberIds.forEach(seenInstances::add)
                            add(target)
                        }
                    } else if (seenInstances.add(target.instanceId)) {
                        add(target)
                    }
                } else if (target.channelType.isNotBlank()) {
                    if (seenChannels.add(target.channelType)) {
                        add(target)
                    }
                }
            }
        }

        val allowedChannels = deduplicatedTargets.map { it.channelType }.filter(String::isNotBlank).toSet()
        val allowedInstances = deduplicatedTargets.map { it.instanceId }.filter(String::isNotBlank).toSet()

        return ForwardingRuleDecision(
            targets = deduplicatedTargets,
            allowedChannels = allowedChannels,
            blockedChannels = channelCandidates - allowedChannels,
            matchedRules = matchedRules,
            allowedInstanceIds = allowedInstances,
            reason = "命中 ${matchedRules.size} 条规则，生成 ${deduplicatedTargets.size} 个投递目标",
            diagnostics = diagnostics
        )
    }

    /** Local UI explanation: never include the number, body or configured secret values. */
    fun explainConditions(rule: ForwardingRule, sender: String, body: String): List<String> {
        val messageText = "$sender\n$body"
        if (rule.excludeKeywords.any { messageText.contains(it, ignoreCase = true) }) {
            return listOf("命中排除关键词，不转发")
        }
        if (rule.excludeRegex.isNotBlank() && safeContainsRegex(rule.excludeRegex, messageText, ignoreCase = true)) {
            return listOf("命中排除正则表达式，不转发")
        }
        if (rule.conditions.isEmpty()) return listOf(
            if (matchesConditions(rule, sender, body)) "旧版条件匹配通过" else "旧版包含/排除条件未满足"
        )
        val active = rule.conditions.filter { it.enabled }
        if (active.isEmpty()) return listOf("没有启用的匹配条件")
        return listOf("条件关系：${rule.conditionRelation.displayName}") + active.mapIndexed { index, condition ->
            val validRegex = condition.operator != RuleOperator.REGEX ||
                (condition.value.length <= MAX_REGEX_PATTERN_LENGTH && runCatching { Regex(condition.value) }.isSuccess)
            val matched = evaluateSingleCondition(
                if (condition.field == RuleTargetField.SENDER) sender else body,
                condition.operator, condition.value, condition.ignoreCase
            )
            "条件 ${index + 1}（${condition.field.displayName} / ${condition.operator.displayName}）：" +
                if (!validRegex) "正则表达式无效" else if (matched) "满足" else "不满足"
        }
    }

    private fun matchesConditions(rule: ForwardingRule, sender: String, body: String): Boolean {
        val messageText = "$sender\n$body"
        if (rule.excludeKeywords.any { messageText.contains(it, ignoreCase = true) }) return false
        if (rule.excludeRegex.isNotBlank() && safeContainsRegex(rule.excludeRegex, messageText, ignoreCase = true)) {
            return false
        }

        // 如果有结构化新条件，以结构化条件为准
        if (rule.conditions.isNotEmpty()) {
            val activeConds = rule.conditions.filter { it.enabled }
            if (activeConds.isEmpty()) return false

            val results = activeConds.map { cond ->
                val targetText = when (cond.field) {
                    RuleTargetField.SENDER -> sender
                    RuleTargetField.BODY -> body
                }
                evaluateSingleCondition(targetText, cond.operator, cond.value, cond.ignoreCase)
            }

            return when (rule.conditionRelation) {
                RuleConditionRelation.ALL -> results.all { it }
                RuleConditionRelation.ANY -> results.any { it }
            }
        }

        // 回退逻辑：老版本旧字段检查
        val positive = buildList {
            if (rule.includeKeywords.isNotEmpty()) {
                add(rule.includeKeywords.any { messageText.contains(it, ignoreCase = true) })
            }
            if (rule.includeRegex.isNotBlank()) {
                add(safeContainsRegex(rule.includeRegex, messageText, ignoreCase = true))
            }
        }
        if (positive.isEmpty()) return false
        return if (rule.matchMode == ForwardingRule.MATCH_ANY) positive.any { it } else positive.all { it }
    }

    private fun evaluateSingleCondition(
        text: String,
        operator: RuleOperator,
        value: String,
        ignoreCase: Boolean
    ): Boolean = runCatching {
        when (operator) {
            RuleOperator.CONTAINS -> text.contains(value, ignoreCase = ignoreCase)
            RuleOperator.EQUALS -> text.equals(value, ignoreCase = ignoreCase)
            RuleOperator.REGEX -> safeContainsRegex(value, text, ignoreCase = ignoreCase)
        }
    }.getOrDefault(false)

    private fun safeContainsRegex(pattern: String, text: String, ignoreCase: Boolean): Boolean {
        if (pattern.isBlank() || pattern.length > MAX_REGEX_PATTERN_LENGTH) return false
        val boundedInput = if (text.length > MAX_REGEX_INPUT_LENGTH) text.substring(0, MAX_REGEX_INPUT_LENGTH) else text
        return runCatching {
            val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
            Regex(pattern, options).containsMatchIn(BoundedCharSequence(boundedInput))
        }.getOrDefault(false)
    }

    fun applyRegexReplacements(content: String, replacements: List<RegexReplacement>): String {
        if (replacements.isEmpty() || content.isEmpty()) return content
        if (content.length > MAX_REGEX_INPUT_LENGTH) return content
        var result = content
        for (rep in replacements) {
            if (rep.pattern.isBlank() || rep.pattern.length > MAX_REGEX_PATTERN_LENGTH) continue
            if (result.length > MAX_REGEX_INPUT_LENGTH) break
            val options = if (rep.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
            val regex = runCatching { Regex(rep.pattern, options) }.getOrNull() ?: continue
            result = try {
                regex.replace(BoundedCharSequence(result), rep.replacement)
            } catch (_: IllegalArgumentException) {
                runCatching {
                    regex.replace(BoundedCharSequence(result), Regex.escapeReplacement(rep.replacement))
                }.getOrDefault(result)
            } catch (_: IndexOutOfBoundsException) {
                runCatching {
                    regex.replace(BoundedCharSequence(result), Regex.escapeReplacement(rep.replacement))
                }.getOrDefault(result)
            } catch (_: RuntimeException) {
                result
            }
        }
        return result
    }

    fun isTimeRangeActive(
        timeStart: String,
        timeEnd: String,
        activeDays: List<Int>,
        nowMillis: Long = clock(),
        inclusiveEnd: Boolean = false,
    ): Boolean = runCatching {
        if (activeDays.isEmpty()) return@runCatching false
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val standardDay = when (dayOfWeek) {
            Calendar.SUNDAY -> 7
            Calendar.MONDAY -> 1
            Calendar.TUESDAY -> 2
            Calendar.WEDNESDAY -> 3
            Calendar.THURSDAY -> 4
            Calendar.FRIDAY -> 5
            Calendar.SATURDAY -> 6
            else -> 1
        }

        val currentMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val startMinutes = parseMinutes(timeStart, 0)
        val endMinutes = parseMinutes(timeEnd, 23 * 60 + 59)

        if (startMinutes <= endMinutes) {
            val inWindow = if (inclusiveEnd) {
                currentMinutes in startMinutes..endMinutes
            } else {
                currentMinutes in startMinutes until endMinutes
            }
            activeDays.contains(standardDay) && inWindow
        } else {
            // 跨午夜场景（如周五 22:00 ~ 次日 06:00）：后半夜归属前一自然日的跨夜时段
            val prevDay = if (standardDay == 1) 7 else standardDay - 1
            val inMorningTail = if (inclusiveEnd) currentMinutes <= endMinutes else currentMinutes < endMinutes
            (currentMinutes >= startMinutes && activeDays.contains(standardDay)) ||
                (inMorningTail && activeDays.contains(prevDay))
        }
    }.getOrDefault(false)

    private class RegexStepBudgetExceeded : RuntimeException(null, null, false, false)

    private class BoundedCharSequence(
        private val delegate: CharSequence,
        private val counter: IntArray = IntArray(1),
    ) : CharSequence {
        override val length: Int
            get() = delegate.length

        override fun get(index: Int): Char {
            if (++counter[0] > MAX_REGEX_CHAR_OPS) {
                throw RegexStepBudgetExceeded()
            }
            return delegate[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            BoundedCharSequence(delegate.subSequence(startIndex, endIndex), counter)

        override fun toString(): String = delegate.toString()
    }

    companion object {
        private const val MAX_REGEX_PATTERN_LENGTH = 512
        private const val MAX_REGEX_INPUT_LENGTH = 4_096
        private const val MAX_REGEX_CHAR_OPS = 200_000
    }

    private fun parseMinutes(timeStr: String, defaultVal: Int): Int = runCatching {
        val parts = timeStr.trim().split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: return defaultVal
        val min = parts.getOrNull(1)?.toIntOrNull() ?: 0
        (hour.coerceIn(0, 23) * 60) + min.coerceIn(0, 59)
    }.getOrDefault(defaultVal)

    private fun simMatches(scope: String, slot: Int?): Boolean = when (scope) {
        ForwardingRule.SIM_1 -> slot == 0
        ForwardingRule.SIM_2 -> slot == 1
        else -> true
    }
}

// ========================================================
// 5. 持久化存储与 Schema v2 编解码 (ForwardingRulesConfig)
// ========================================================

class ForwardingRulesConfig internal constructor(
    private val context: Context? = null,
    customPrefs: android.content.SharedPreferences? = null,
) {
    constructor(context: Context) : this(context = context, customPrefs = null)

    private val prefs = customPrefs ?: context!!.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun resolveInstanceChannelTypes(): Map<String, String> {
        val ctx = context?.applicationContext ?: return emptyMap()
        return runCatching {
            org.fossify.messages.forwarding.repository.ChannelRepository.getInstance(ctx)
                .getInstances()
                .associate { it.id to it.channelType }
        }.getOrElse {
            runCatching {
                MultiForwardConfig(ctx).channelInstances().associate { it.id to it.channelType }
            }.getOrDefault(emptyMap())
        }
    }

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    var scope: Int
        get() = prefs.getInt(KEY_SCOPE, SCOPE_FORWARDING_ONLY).coerceIn(SCOPE_FORWARDING_ONLY, SCOPE_ALL)
        set(value) = prefs.edit().putInt(KEY_SCOPE, value.coerceIn(SCOPE_FORWARDING_ONLY, SCOPE_ALL)).apply()

    var rules: List<ForwardingRule>
        get() = decodeRules(prefs.getString(KEY_RULES, null).orEmpty())
        set(value) = prefs.edit().putString(KEY_RULES, encodeRules(value)).apply()

    var lastDecision: String
        get() = prefs.getString(KEY_LAST_DECISION, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_LAST_DECISION, value).apply()

    fun summary(): String = if (!enabled) {
        "未启用 · ${scopeLabel(scope)}"
    } else {
        "已启用 · ${rules.size} 条规则 · ${scopeLabel(scope)}"
    }

    fun channelCandidatesForScope(enabledChannels: Set<String>): Set<String> = when (scope) {
        SCOPE_FORWARDING_AND_SMS_DIRECT, SCOPE_ALL -> enabledChannels
        else -> {
            val instanceTypes = resolveInstanceChannelTypes()
            val hasExplicitRuleSmsDirect = rules.any { rule ->
                rule.enabled && (
                    ForwardingChannels.SMS_DIRECT in rule.channels ||
                        rule.targetInstanceIds.any { instanceTypes[it] == ForwardingChannels.SMS_DIRECT } ||
                        rule.actions.any {
                            it.enabled && (
                                it.channelType == ForwardingChannels.SMS_DIRECT ||
                                    instanceTypes[it.targetInstanceId] == ForwardingChannels.SMS_DIRECT
                                )
                        }
                    )
            }
            if (hasExplicitRuleSmsDirect) enabledChannels else enabledChannels - ForwardingChannels.SMS_DIRECT
        }
    }

    fun affectsRemoteCommands(): Boolean = enabled && scope == SCOPE_ALL

    fun encodeRules(rules: List<ForwardingRule>): String = JSONArray().apply {
        rules.forEach { rule ->
            put(
                JSONObject()
                    .put("schemaVersion", ForwardingRule.CURRENT_SCHEMA_VERSION)
                    .put("id", rule.id)
                    .put("name", rule.name)
                    .put("enabled", rule.enabled)
                    .put("priority", rule.priority)
                    .put("sim", rule.simScope)
                    .put("conditionRelation", rule.conditionRelation.name)
                    .put("conditions", JSONArray().apply {
                        rule.conditions.forEach { put(it.toJson()) }
                    })
                    .put("actions", JSONArray().apply {
                        rule.actions.forEach { put(it.toJson()) }
                    })
                    .put("customTemplate", rule.customTemplate)
                    .put("stopOnMatch", rule.stopOnMatch)
                    .put("regexReplacements", JSONArray().apply {
                        rule.regexReplacements.forEach { put(it.toJson()) }
                    })
                    .put("doNotDisturbEnabled", rule.doNotDisturbEnabled)
                    .put("dndStart", rule.dndStart)
                    .put("dndEnd", rule.dndEnd)
                    .put("dndDays", JSONArray(rule.dndDays))
                    // 兼容字段保留
                    .put("matchMode", rule.matchMode)
                    .put("includeKeywords", JSONArray(rule.includeKeywords))
                    .put("excludeKeywords", JSONArray(rule.excludeKeywords))
                    .put("includeRegex", rule.includeRegex)
                    .put("excludeRegex", rule.excludeRegex)
                    .put("channels", JSONArray(rule.channels))
                    .put("targetInstanceIds", JSONArray(rule.targetInstanceIds))
                    .put("timeWindowEnabled", rule.timeWindowEnabled)
                    .put("timeStart", rule.timeStart)
                    .put("timeEnd", rule.timeEnd)
                    .put("activeDays", JSONArray(rule.activeDays))
            )
        }
    }.toString()

    fun decodeRules(value: String): List<ForwardingRule> = runCatching {
        if (value.isBlank()) return@runCatching emptyList()
        val instanceTypes = resolveInstanceChannelTypes()
        val array = JSONArray(value)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val schemaVersion = item.optInt("schemaVersion", 1)

                val id = item.optString("id", UUID.randomUUID().toString())
                val name = item.optString("name")
                val enabled = item.optBoolean("enabled", false)
                val priority = item.optInt("priority", 0)
                val simScope = item.optString("sim", ForwardingRule.SIM_ALL)
                val conditionRelation = runCatching {
                    RuleConditionRelation.valueOf(item.optString("conditionRelation"))
                }.getOrDefault(RuleConditionRelation.ALL)

                // 解析 conditions
                val conditions = buildList {
                    val condArray = item.optJSONArray("conditions")
                    if (condArray != null) {
                        for (i in 0 until condArray.length()) {
                            condArray.optJSONObject(i)?.let { add(ForwardingRuleCondition.fromJson(it)) }
                        }
                    }
                }

                // 解析 actions
                val actions = buildList {
                    val actionArray = item.optJSONArray("actions")
                    if (actionArray != null) {
                        for (i in 0 until actionArray.length()) {
                            actionArray.optJSONObject(i)?.let { rawJson ->
                                val parsed = ForwardingRuleAction.fromJson(rawJson)
                                val hydratedType = parsed.channelType.ifBlank {
                                    instanceTypes[parsed.targetInstanceId].orEmpty()
                                }
                                add(
                                    if (parsed.channelType.isBlank() && hydratedType.isNotBlank()) {
                                        parsed.copy(channelType = hydratedType)
                                    } else {
                                        parsed
                                    }
                                )
                            }
                        }
                    }
                }

                val customTemplate = item.optString("customTemplate")
                val stopOnMatch = item.optBoolean("stopOnMatch", false)
                val regexReplacements = buildList {
                    val repArray = item.optJSONArray("regexReplacements") ?: return@buildList
                    for (i in 0 until repArray.length()) {
                        repArray.optJSONObject(i)?.let { add(RegexReplacement.fromJson(it)) }
                    }
                }

                val dndEnabled = item.optBoolean("doNotDisturbEnabled", false)
                val dndStart = item.optString("dndStart", "22:00")
                val dndEnd = item.optString("dndEnd", "06:00")
                val dndDays = if (item.has("dndDays")) {
                    item.optJSONArray("dndDays").toIntList(preserveEmpty = true)
                } else {
                    listOf(1, 2, 3, 4, 5, 6, 7)
                }

                // 历史字段严格按规则区分：
                // 情况 A：无 channels 键 -> 旧版本数据
                // 情况 B：明确有 channels 键 -> 严格保留其内容，即使为空数组也是用户未选择
                val hasChannelsField = item.has("channels")
                val channels = if (!hasChannelsField && schemaVersion < 2) {
                    // 旧版本数据无 channels 键，按旧版语义
                    ForwardingChannels.allRuleChannels
                } else {
                    item.optJSONArray("channels").toStringList()
                }

                val targetInstanceIds = item.optJSONArray("targetInstanceIds").toStringList()
                val includeKeywords = item.optJSONArray("includeKeywords").toStringList()
                val excludeKeywords = item.optJSONArray("excludeKeywords").toStringList()
                val includeRegex = item.optString("includeRegex")
                val excludeRegex = item.optString("excludeRegex")

                // 如果 actions 为空且来自旧版本，则从 channels/targetInstanceIds 幂等迁移
                val resolvedActions = if (actions.isEmpty() && (channels.isNotEmpty() || targetInstanceIds.isNotEmpty())) {
                    buildList {
                        targetInstanceIds.forEach { instId ->
                            add(
                                ForwardingRuleAction(
                                    channelType = instanceTypes[instId].orEmpty(),
                                    targetInstanceId = instId,
                                    enabled = true
                                )
                            )
                        }
                        channels.forEach { ch ->
                            add(
                                ForwardingRuleAction(
                                    channelType = ch,
                                    targetInstanceId = "",
                                    enabled = true
                                )
                            )
                        }
                    }
                } else {
                    actions
                }

                // 经典版旧规则（conditions 为空）必须保留空 conditions，交由 matchesConditions 按
                // "$sender\n$body" 与 matchMode（含多关键词 OR + 正则 AND）精确执行，禁止有损重写为仅 BODY 条件。
                val resolvedConditions = conditions
                val resolvedConditionRelation = conditionRelation

                add(
                    ForwardingRule(
                        id = id,
                        name = name,
                        enabled = enabled,
                        priority = priority,
                        simScope = simScope,
                        conditionRelation = resolvedConditionRelation,
                        conditions = resolvedConditions,
                        actions = resolvedActions,
                        customTemplate = customTemplate,
                        stopOnMatch = stopOnMatch,
                        regexReplacements = regexReplacements,
                        doNotDisturbEnabled = dndEnabled,
                        dndStart = dndStart,
                        dndEnd = dndEnd,
                        dndDays = dndDays,
                        matchMode = item.optString("matchMode", ForwardingRule.MATCH_ALL),
                        includeKeywords = includeKeywords,
                        excludeKeywords = excludeKeywords,
                        includeRegex = includeRegex,
                        excludeRegex = excludeRegex,
                        channels = channels,
                        targetInstanceIds = targetInstanceIds,
                        timeWindowEnabled = item.optBoolean("timeWindowEnabled", false),
                        timeStart = item.optString("timeStart", "00:00"),
                        timeEnd = item.optString("timeEnd", "23:59"),
                        activeDays = if (item.has("activeDays")) {
                            item.optJSONArray("activeDays").toIntList(preserveEmpty = true)
                        } else {
                            listOf(1, 2, 3, 4, 5, 6, 7)
                        }
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                optString(index).trim().takeIf(String::isNotBlank)?.let(::add)
            }
        }
    }

    private fun JSONArray?.toIntList(preserveEmpty: Boolean = false): List<Int> {
        if (this == null) return listOf(1, 2, 3, 4, 5, 6, 7)
        val parsed = buildList {
            for (index in 0 until length()) {
                optInt(index, -1).takeIf { it in 1..7 }?.let(::add)
            }
        }
        return if (preserveEmpty) parsed else parsed.ifEmpty { listOf(1, 2, 3, 4, 5, 6, 7) }
    }

    companion object {
        private const val PREFS_NAME = "forwarding_rules"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_SCOPE = "scope"
        private const val KEY_RULES = "rules"
        private const val KEY_LAST_DECISION = "last_decision"

        const val SCOPE_FORWARDING_ONLY = 0
        const val SCOPE_FORWARDING_AND_SMS_DIRECT = 1
        const val SCOPE_ALL = 2

        fun scopeLabel(scope: Int): String = when (scope) {
            SCOPE_FORWARDING_AND_SMS_DIRECT -> "规则 + 短信直发"
            SCOPE_ALL -> "全部功能受规则控制"
            else -> "仅规则转发"
        }
    }
}
