package com.meixu6693.dshdeck.core.harness

/**
 * 手机控制对外的唯一错误码表。插件只透传，不翻译、不改写。
 * 约定见 docs/design/specs/2026-12-08-phone-control-architecture.md §8。
 */
object PhoneErrorCodes {
    /** 插件侧：连不上 App（传输未送达），可安全重试。 */
    const val APP_UNREACHABLE = "phone_app_unreachable"
    /** 插件侧：App 在启动中，服务未就绪，可短退避重试。 */
    const val APP_NOT_READY = "phone_app_not_ready"

    const val PLUGIN_DISABLED = "phone_plugin_disabled"
    const val SETUP_REQUIRED = "phone_setup_required"
    const val PERMISSION_DENIED = "phone_permission_denied"
    const val PERMISSION_CHANGED = "phone_permission_changed"
    const val SCREEN_CHANGED = "phone_screen_changed"
    /** 动作可能已生效、回执丢失：绝不自动重发。 */
    const val EXECUTION_UNCONFIRMED = "phone_execution_unconfirmed"
    const val RECOVERY_NEEDS_USER = "phone_recovery_needs_user"
    const val TARGET_CHANGED = "phone_target_changed"
    /** 同一个 callId 正在执行中。 */
    const val IN_FLIGHT = "phone_in_flight"
    const val IN_USE = "phone_in_use_by_other_session"
    const val UNSUPPORTED = "unsupported"
    const val INVALID_ARGUMENTS = "invalid_arguments"

    /** 未执行就失败：同一个 callId 重试是安全的。 */
    private val PRE_EXECUTION = setOf(
        PLUGIN_DISABLED, SETUP_REQUIRED, PERMISSION_DENIED, PERMISSION_CHANGED,
        IN_USE, IN_FLIGHT, UNSUPPORTED, INVALID_ARGUMENTS,
    )

    /** 动作可能已经落到设备上：只能重新观察并让用户确认，不能重发。 */
    private val POSSIBLY_EXECUTED = setOf(EXECUTION_UNCONFIRMED, SCREEN_CHANGED, TARGET_CHANGED)

    /** 插件可以自动重试的错误：只包括「确认没送到」或「正在处理中」。权限类错误重试没有意义。 */
    private val RETRYABLE = setOf(APP_UNREACHABLE, APP_NOT_READY, IN_FLIGHT)

    /** 插件能否用同一个 callId 自动重试。 */
    fun retryable(code: String): Boolean = code in RETRYABLE

    /** 该结果是否可能已经产生副作用（决定是否可以重新观察后继续）。 */
    fun possiblyExecuted(code: String): Boolean = code in POSSIBLY_EXECUTED

    /** 失败结果是否值得写入幂等表；执行前失败不写，否则重试会被旧失败挡住。 */
    fun cacheable(code: String?): Boolean = code == null || code !in PRE_EXECUTION
}