package com.meixu6693.dshdeck.settings

import com.meixu6693.dshdeck.core.model.ModelRole

/**
 * 主模型此刻真实支持的推理强度档位。模型/服务商没写明时返回空表,设置页据此隐藏这一行,
 * 不用通用档位冒充服务商能力。
 */
fun ProviderStore.mainReasoningLevels(): List<String> {
    val cfg = configFor(ModelRole.Main) ?: return emptyList()
    return ReasoningOptions.of(cfg, listedOf(cfg))?.levels.orEmpty()
}

/** 主模型当前选中的推理强度;没选过为 null(按模型默认)。 */
fun ProviderStore.mainReasoningEffort(): String? = roles.value.reasoningEffort(ModelRole.Main)
