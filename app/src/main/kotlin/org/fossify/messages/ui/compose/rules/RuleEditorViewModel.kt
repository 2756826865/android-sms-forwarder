package org.fossify.messages.ui.compose.rules

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.fossify.messages.forwarding.ForwardingMessageFormatter
import org.fossify.messages.forwarding.ForwardingRule
import org.fossify.messages.forwarding.ForwardingRuleAction
import org.fossify.messages.forwarding.ForwardingRuleCondition
import org.fossify.messages.forwarding.ForwardingRuleEngine
import org.fossify.messages.forwarding.RegexReplacement
import org.fossify.messages.forwarding.RuleConditionRelation
import org.fossify.messages.forwarding.RuleOperator
import org.fossify.messages.forwarding.RuleTargetField
import org.fossify.messages.forwarding.RuleTemplateMode
import org.fossify.messages.forwarding.repository.RuleRepository
import org.fossify.messages.forwarding.repository.ChannelRepository
import java.util.UUID

class RuleEditorViewModel(
    context: Context,
    private val ruleId: String? = null
) : ViewModel() {

    private val appContext = context.applicationContext
    private val repository = RuleRepository.getInstance(appContext)
    private val channelRepository = ChannelRepository.getInstance(appContext)

    private val _uiState = MutableStateFlow(RuleEditorUiState())
    val uiState: StateFlow<RuleEditorUiState> = _uiState.asStateFlow()

    init {
        loadData()
    }

    private fun loadData() {
        // 规则必须能看见已绑定但暂时停用的实例，避免停用后名称丢失或无法解除关联。
        val instances = channelRepository.getInstances()
        if (!ruleId.isNullOrBlank()) {
            val existing = repository.getRuleById(ruleId)
            if (existing != null) {
                _uiState.update {
                    it.copy(
                        ruleId = existing.id,
                        isNew = false,
                        name = existing.name,
                        enabled = existing.enabled,
                        priority = existing.priority,
                        simScope = existing.simScope,
                        conditionRelation = existing.conditionRelation,
                        conditions = existing.conditions,
                        actions = existing.actions,
                        customTemplate = existing.customTemplate,
                        stopOnMatch = existing.stopOnMatch,
                        regexReplacements = existing.regexReplacements,
                        doNotDisturbEnabled = existing.doNotDisturbEnabled,
                        dndStart = existing.dndStart,
                        dndEnd = existing.dndEnd,
                        dndDays = existing.dndDays,
                        availableInstances = instances
                    )
                }
                runLiveTest()
                return
            }
        }

        // 新建规则：默认无通道、无动作、严格等待用户主动添加
        _uiState.update {
            it.copy(
                ruleId = UUID.randomUUID().toString(),
                isNew = true,
                name = "",
                enabled = false,
                simScope = ForwardingRule.SIM_ALL,
                conditions = emptyList(),
                actions = emptyList(),
                availableInstances = instances
            )
        }
        runLiveTest()
    }

    fun updateName(name: String) {
        _uiState.update { it.copy(name = name, nameError = null) }
    }

    fun updateEnabled(enabled: Boolean) {
        _uiState.update { it.copy(enabled = enabled) }
        runLiveTest()
    }

    fun updatePriority(priority: Int) {
        _uiState.update { it.copy(priority = priority) }
    }

    fun updateStopOnMatch(stopOnMatch: Boolean) {
        _uiState.update { it.copy(stopOnMatch = stopOnMatch) }
    }

    fun updateSimScope(simScope: String) {
        _uiState.update { it.copy(simScope = simScope) }
        runLiveTest()
    }

    fun updateConditionRelation(relation: RuleConditionRelation) {
        _uiState.update { it.copy(conditionRelation = relation) }
        runLiveTest()
    }

    fun addCondition(field: RuleTargetField = RuleTargetField.BODY, operator: RuleOperator = RuleOperator.CONTAINS, value: String = "") {
        val newCond = ForwardingRuleCondition(
            id = UUID.randomUUID().toString(),
            field = field,
            operator = operator,
            value = value,
            ignoreCase = true,
            enabled = true
        )
        _uiState.update {
            it.copy(conditions = it.conditions + newCond, conditionError = null)
        }
        runLiveTest()
    }

    fun updateCondition(id: String, field: RuleTargetField, operator: RuleOperator, value: String, ignoreCase: Boolean) {
        _uiState.update { state ->
            val updated = state.conditions.map { cond ->
                if (cond.id == id) {
                    cond.copy(field = field, operator = operator, value = value, ignoreCase = ignoreCase)
                } else cond
            }
            state.copy(conditions = updated, conditionError = null)
        }
        runLiveTest()
    }

    fun removeCondition(id: String) {
        _uiState.update { state ->
            state.copy(conditions = state.conditions.filterNot { it.id == id })
        }
        runLiveTest()
    }

    fun addAction(instanceId: String) {
        val inst = _uiState.value.availableInstances.firstOrNull { it.id == instanceId } ?: return
        val newAction = ForwardingRuleAction(
            id = UUID.randomUUID().toString(),
            channelType = inst.channelType,
            targetInstanceId = inst.id,
            enabled = true,
            templateMode = RuleTemplateMode.GLOBAL
        )
        _uiState.update { state ->
            if (state.actions.any { it.targetInstanceId == instanceId }) return@update state
            state.copy(actions = state.actions + newAction, actionError = null)
        }
        runLiveTest()
    }

    fun removeAction(actionId: String) {
        _uiState.update { state ->
            state.copy(actions = state.actions.filterNot { it.id == actionId })
        }
        runLiveTest()
    }

    fun updateActionTemplate(actionId: String, customTemplate: String) {
        _uiState.update { state ->
            val trimmed = customTemplate.trim()
            val updated = state.actions.map { action ->
                if (action.id == actionId) {
                    action.copy(
                        templateMode = if (trimmed.isNotBlank()) RuleTemplateMode.CUSTOM else RuleTemplateMode.GLOBAL,
                        customTemplate = customTemplate
                    )
                } else action
            }
            state.copy(actions = updated)
        }
        runLiveTest()
    }

    fun updateCustomTemplate(template: String) {
        _uiState.update { it.copy(customTemplate = template) }
        runLiveTest()
    }

    fun addRegexReplacement(pattern: String = "", replacement: String = "", ignoreCase: Boolean = true) {
        val item = RegexReplacement(pattern, replacement, ignoreCase)
        _uiState.update { it.copy(regexReplacements = it.regexReplacements + item) }
        runLiveTest()
    }

    fun updateRegexReplacement(index: Int, pattern: String, replacement: String, ignoreCase: Boolean) {
        _uiState.update { state ->
            val list = state.regexReplacements.toMutableList()
            if (index in 0 until list.size) {
                list[index] = RegexReplacement(pattern, replacement, ignoreCase)
            }
            state.copy(regexReplacements = list)
        }
        runLiveTest()
    }

    fun removeRegexReplacement(index: Int) {
        _uiState.update { state ->
            val list = state.regexReplacements.toMutableList()
            if (index in 0 until list.size) {
                list.removeAt(index)
            }
            state.copy(regexReplacements = list)
        }
        runLiveTest()
    }

    fun updateDoNotDisturb(enabled: Boolean, start: String, end: String, days: List<Int>) {
        _uiState.update {
            it.copy(
                doNotDisturbEnabled = enabled,
                dndStart = start,
                dndEnd = end,
                dndDays = days,
                dndError = null
            )
        }
        runLiveTest()
    }

    fun updateTestInputs(sender: String, body: String, simSlot: Int?) {
        _uiState.update {
            it.copy(testSender = sender, testBody = body, testSimSlot = simSlot)
        }
        runLiveTest()
    }

    fun runLiveTest() {
        val state = _uiState.value
        val draftRule = buildRuleFromState()

        val previewSim = ForwardingMessageFormatter.previewSim(appContext, state.testSimSlot)
        val engine = ForwardingRuleEngine(listOf(draftRule.copy(enabled = true)))
        val rawCandidates = channelRepository.getEnabledInstances(includeGroups = true)
            .map { it.channelType }
            .toSet()
        val rulesConfig = org.fossify.messages.forwarding.ForwardingRulesConfig(appContext)
        val candidates = rulesConfig.channelCandidatesForScope(rawCandidates)
        val decision = engine.evaluate(
            sender = state.testSender,
            body = state.testBody,
            subscriptionId = -1,
            channelCandidates = candidates,
            simSlotIndex = state.testSimSlot,
            resolveContent = { rule, action, text ->
                val template = action.customTemplate.takeIf { action.templateMode == RuleTemplateMode.CUSTOM }
                    ?: rule.customTemplate.takeIf(String::isNotBlank)
                if (template != null) {
                    ForwardingMessageFormatter.renderRuleTemplate(
                        appContext, template, state.testSender, text,
                        System.currentTimeMillis(), -1, simSnapshot = previewSim
                    )
                } else {
                    ForwardingMessageFormatter.format(
                        appContext, state.testSender, text,
                        System.currentTimeMillis(), -1, simSnapshot = previewSim
                    ).content
                }
            }
        )

        val activeConditions = draftRule.conditions.filter { it.enabled }
        val selectedInstances = draftRule.actions.mapNotNull { action ->
            state.availableInstances.firstOrNull { it.id == action.targetInstanceId }
        }
        val missingActionCount = draftRule.actions.count { action ->
            state.availableInstances.none { it.id == action.targetInstanceId }
        }
        val enabledInstances = selectedInstances.filter { it.enabled }

        val summary = when {
            activeConditions.isEmpty() ->
                "⚠️ 尚未添加启用的匹配条件"

            decision.matchedRules.isEmpty() ->
                "❌ 条件未命中：${decision.reason}"

            draftRule.actions.isEmpty() ->
                "⚠️ 条件已命中，但尚未指定转发通道"

            missingActionCount > 0 && enabledInstances.isEmpty() ->
                "⚠️ 条件已命中，但所选通道实例已不存在"

            enabledInstances.isEmpty() ->
                "⚠️ 条件已命中，但所选通道实例均已停用"

            decision.targets.isEmpty() ->
                "⚠️ 条件已命中，但当前规则作用域未覆盖短信直发通道（短信直发将独立运行）"

            else -> {
                val activeTargetIds = decision.targets.map { it.instanceId }.toSet()
                val dispatchedInstances = enabledInstances.filter { it.id in activeTargetIds }
                    .ifEmpty { enabledInstances }
                val names = dispatchedInstances.map { it.name.ifBlank { it.channelType } }.distinct().joinToString("、")
                val unavailableCount = draftRule.actions.size - dispatchedInstances.size
                if (unavailableCount > 0) {
                    "✅ 条件已命中，将转发至：$names；另有 $unavailableCount 个目标不可用或不受规则作用域控制"
                } else {
                    "✅ 条件已命中，将转发至：$names"
                }
            }
        }

        val rendered = if (decision.targets.size > 1) {
            decision.targets.mapIndexed { idx, target ->
                val instName = state.availableInstances.firstOrNull { it.id == target.instanceId }?.name
                    ?: target.channelType
                "【目标 ${idx + 1} · $instName】\n${target.renderedContent}"
            }.joinToString("\n\n")
        } else {
            decision.targets.firstOrNull()?.renderedContent
                ?: engine.applyRegexReplacements(state.testBody, draftRule.regexReplacements)
        }

        _uiState.update {
            it.copy(testResultSummary = summary + "\n" + decision.diagnostics.joinToString("\n"), testRenderedContent = rendered)
        }
    }

    fun saveRule(): Boolean {
        val state = _uiState.value
        var hasError = false

        var nameErr: String? = null
        if (state.name.isBlank()) {
            nameErr = "规则名称不能为空"
            hasError = true
        }

        var condErr: String? = null
        if (state.conditions.isEmpty()) {
            condErr = "至少需要添加一个匹配条件"
            hasError = true
        } else {
            for (cond in state.conditions) {
                if (cond.value.isBlank()) {
                    condErr = "条件值不能为空"
                    hasError = true
                    break
                }
                if (cond.operator == RuleOperator.REGEX) {
                    val isValid = runCatching { Regex(cond.value) }.isSuccess
                    if (!isValid) {
                        condErr = "正则表达式格式有误：${cond.value}"
                        hasError = true
                        break
                    }
                }
            }
        }

        if (condErr == null) {
            for (rep in state.regexReplacements) {
                if (rep.pattern.isNotBlank() && runCatching { Regex(rep.pattern) }.isFailure) {
                    condErr = "正则替换表达式格式有误：${rep.pattern}"
                    hasError = true
                    break
                }
            }
        }

        var dndErr: String? = null
        val timeFormatRegex = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
        if (state.doNotDisturbEnabled) {
            if (!timeFormatRegex.matches(state.dndStart.trim()) || !timeFormatRegex.matches(state.dndEnd.trim())) {
                dndErr = "免打扰时间格式需为 HH:mm（例如 22:00）"
                hasError = true
            } else if (state.dndDays.isEmpty()) {
                dndErr = "开启免打扰时段后请至少勾选一天生效星期"
                hasError = true
            }
        }

        var actErr: String? = null
        if (state.actions.isEmpty()) {
            actErr = "至少需要选择一个发送目标通道实例"
            hasError = true
        }

        if (hasError) {
            _uiState.update {
                it.copy(nameError = nameErr, conditionError = condErr, actionError = actErr, dndError = dndErr)
            }
            return false
        }

        val ruleToSave = buildRuleFromState()
        repository.saveRule(ruleToSave)
        _uiState.update { it.copy(isSavedSuccess = true) }
        return true
    }

    private fun buildRuleFromState(): ForwardingRule {
        val state = _uiState.value
        val existing = if (!state.isNew && state.ruleId.isNotBlank()) {
            repository.getRuleById(state.ruleId)
        } else {
            null
        }
        return ForwardingRule(
            id = state.ruleId,
            name = state.name.trim(),
            enabled = state.enabled,
            priority = state.priority,
            simScope = state.simScope,
            conditionRelation = state.conditionRelation,
            conditions = state.conditions,
            actions = state.actions,
            customTemplate = state.customTemplate.trim(),
            stopOnMatch = state.stopOnMatch,
            regexReplacements = state.regexReplacements,
            doNotDisturbEnabled = state.doNotDisturbEnabled,
            dndStart = state.dndStart.trim(),
            dndEnd = state.dndEnd.trim(),
            dndDays = state.dndDays,
            excludeKeywords = existing?.excludeKeywords.orEmpty(),
            excludeRegex = existing?.excludeRegex.orEmpty(),
            timeWindowEnabled = existing?.timeWindowEnabled ?: false,
            timeStart = existing?.timeStart ?: "00:00",
            timeEnd = existing?.timeEnd ?: "23:59",
            activeDays = existing?.activeDays ?: listOf(1, 2, 3, 4, 5, 6, 7),
        )
    }
}
