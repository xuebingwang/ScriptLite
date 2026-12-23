package com.scriptlite.a11y

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArraySet

/**
 * T11 无障碍状态检测与开启引导。
 *
 * - 状态本身复用 T10 的 [AccessibilityServiceSnapshot]（[ScriptAccessibilityService.snapshot]）；
 * - 结合系统设置中的 `enabled_accessibility_services` / `accessibility_enabled` 区分
 *   “未开启”与“已启用但尚未连接”；
 * - [openAccessibilitySettings] 跳转系统无障碍设置页（产品首页/关于页/自检页继续使用同一入口）；
 * - 通过 [addListener] 订阅连接/配置/断开状态广播（T14 断连恢复复用）。
 */
enum class AccessibilityGuideState {
    /** 服务已连接且配置校验通过。 */
    CONNECTED,

    /** 服务已连接但配置缺失/不完整。 */
    CONFIG_INVALID,

    /** 服务未连接，且系统设置中未启用本服务。 */
    DISABLED,

    /** 系统设置中已启用本服务，但当前尚未绑定/连接（可能等待系统绑定或被系统回收）。 */
    ENABLED_NOT_CONNECTED,
}

data class AccessibilityGuide(
    val state: AccessibilityGuideState,
    val title: String,
    val message: String,
    val actionLabel: String,
    val needsSettings: Boolean,
)

/** T14 断连/重连恢复状态：由 [AccessibilityStatusMonitor] 维护的进程内可观测状态。 */
data class AccessibilityRecoveryState(
    val disconnectCount: Int = 0,
    val reconnectCount: Int = 0,
    val lastDisconnect: AccessibilityError? = null,
    val recovered: Boolean = false,
    val showDisconnectPrompt: Boolean = false,
    val prompt: String? = null,
)

/** 状态广播事件：每次连接、配置无效、断开都会触发。 */
data class AccessibilityStatusEvent(
    val change: AccessibilityServiceChange,
    val snapshot: AccessibilityServiceSnapshot,
    val recovery: AccessibilityRecoveryState,
    val atElapsedMs: Long,
)

object AccessibilityStatusMonitor {
    private val listeners = CopyOnWriteArraySet<(AccessibilityStatusEvent) -> Unit>()

    private val lock = Any()
    private var disconnectCount = 0
    private var reconnectCount = 0
    private var lastDisconnect: AccessibilityError? = null
    private var recovered = false
    private var wasDisconnected = false
    private var showDisconnectPrompt = false
    private var prompt: String? = null

    init {
        AccessibilityServiceStateStore.addStateListener { change -> onStateChange(change) }
    }

    fun snapshot(): AccessibilityServiceSnapshot = ScriptAccessibilityService.snapshot()

    fun defaultComponent(context: Context): ComponentName =
        ComponentName(context, ScriptAccessibilityService::class.java)

    /**
     * 读取系统设置，判断本服务是否在无障碍列表中被启用。
     * 注意：系统设置“已启用”不等于服务已绑定；是否真正可用以 [AccessibilityServiceSnapshot.connected] 为准。
     */
    fun isEnabledInSettings(
        context: Context,
        component: ComponentName = defaultComponent(context),
    ): Boolean {
        val resolver = context.contentResolver
        val enabledFlag = runCatching {
            Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        }.getOrDefault(0)
        if (enabledFlag != 1) return false
        val enabled = runCatching {
            Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        if (enabled.isBlank()) return false
        return enabled.split(':').any { entry ->
            val parsed = ComponentName.unflattenFromString(entry.trim())
            parsed != null &&
                parsed.packageName == component.packageName &&
                parsed.className == component.className
        }
    }

    /** 计算当前引导态与文案（纯读取，不修改状态）。 */
    fun guide(
        context: Context,
        component: ComponentName = defaultComponent(context),
    ): AccessibilityGuide {
        val snap = snapshot()
        return when {
            snap.status == AccessibilityServiceStatus.CONNECTED && snap.connected -> AccessibilityGuide(
                state = AccessibilityGuideState.CONNECTED,
                title = "无障碍服务已开启",
                message = "服务已连接，可使用截图、找图、找色、节点读取与手势能力。",
                actionLabel = "打开系统无障碍设置",
                needsSettings = false,
            )
            snap.status == AccessibilityServiceStatus.CONFIG_INVALID -> AccessibilityGuide(
                state = AccessibilityGuideState.CONFIG_INVALID,
                title = "无障碍服务配置不完整",
                message = snap.lastError?.message
                    ?: "服务已连接但配置校验未通过，请前往系统无障碍设置重新开启 ScriptLite。",
                actionLabel = "去系统设置检查",
                needsSettings = true,
            )
            isEnabledInSettings(context, component) -> AccessibilityGuide(
                state = AccessibilityGuideState.ENABLED_NOT_CONNECTED,
                title = "无障碍服务已启用但尚未连接",
                message = "系统已启用本服务，但当前尚未绑定；请稍候，或前往系统无障碍设置重新开关一次。",
                actionLabel = "去系统无障碍设置",
                needsSettings = true,
            )
            else -> AccessibilityGuide(
                state = AccessibilityGuideState.DISABLED,
                title = "无障碍服务未开启",
                message = "请在系统无障碍设置中找到 ScriptLite 并开启，用于读取界面、执行手势与截图。",
                actionLabel = "去开启无障碍设置",
                needsSettings = true,
            )
        }
    }

    /** 跳转系统无障碍设置页；返回是否成功发起跳转。 */
    fun openAccessibilitySettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { context.startActivity(intent) }
            .onFailure { AccessibilityLog.e("open accessibility settings failed", it) }
            .isSuccess
        AccessibilityLog.i("open accessibility settings: ok=$ok")
        return ok
    }

    /** 当前断连/重连恢复状态。 */
    fun recoveryState(): AccessibilityRecoveryState = synchronized(lock) {
        AccessibilityRecoveryState(
            disconnectCount = disconnectCount,
            reconnectCount = reconnectCount,
            lastDisconnect = lastDisconnect,
            recovered = recovered,
            showDisconnectPrompt = showDisconnectPrompt,
            prompt = prompt,
        )
    }

    /** 订阅状态广播；回调线程为状态变化发生线程（服务回调通常为主线程）。 */
    fun addListener(listener: (AccessibilityStatusEvent) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (AccessibilityStatusEvent) -> Unit) {
        listeners.remove(listener)
    }

    /** 生成当前事件（用于刷新/验收）。 */
    fun currentEvent(): AccessibilityStatusEvent {
        val snap = snapshot()
        val change = when {
            snap.status == AccessibilityServiceStatus.CONNECTED && snap.connected -> AccessibilityServiceChange.CONNECTED
            snap.status == AccessibilityServiceStatus.CONFIG_INVALID -> AccessibilityServiceChange.CONFIG_INVALID
            else -> AccessibilityServiceChange.DISCONNECTED
        }
        return AccessibilityStatusEvent(
            change = change,
            snapshot = snap,
            recovery = recoveryState(),
            atElapsedMs = SystemClock.elapsedRealtime(),
        )
    }

    private fun onStateChange(change: AccessibilityServiceChange) {
        val snap = ScriptAccessibilityService.snapshot()
        val recovery = synchronized(lock) {
            when (change) {
                AccessibilityServiceChange.DISCONNECTED -> {
                    val error = snap.lastDisconnect ?: snap.lastError
                    disconnectCount++
                    wasDisconnected = true
                    recovered = false
                    showDisconnectPrompt = true
                    lastDisconnect = error
                    prompt = buildPrompt(error)
                }
                AccessibilityServiceChange.CONNECTED -> {
                    if (wasDisconnected) {
                        reconnectCount++
                        wasDisconnected = false
                        recovered = true
                    }
                    showDisconnectPrompt = false
                    prompt = null
                }
                AccessibilityServiceChange.CONFIG_INVALID -> {
                    // 配置无效时服务虽已绑定但不可用；不视为恢复成功，保留提示。
                    showDisconnectPrompt = true
                    recovered = false
                    prompt = snap.lastError?.message ?: "无障碍服务配置不完整，请前往系统设置重新开启。"
                }
            }
            recoveryState()
        }
        val event = AccessibilityStatusEvent(
            change = change,
            snapshot = snap,
            recovery = recovery,
            atElapsedMs = SystemClock.elapsedRealtime(),
        )
        AccessibilityLog.i(
            "status change: change=$change status=${snap.status} connected=${snap.connected} " +
                "connectionCount=${snap.connectionCount} lastDisconnect=${snap.lastDisconnect?.code} " +
                "recovery(disconnect=${recovery.disconnectCount},reconnect=${recovery.reconnectCount}," +
                "recovered=${recovery.recovered},prompt=${recovery.showDisconnectPrompt})",
        )
        listeners.forEach { listener ->
            runCatching { listener(event) }.onFailure {
                AccessibilityLog.e("status listener failed", it)
            }
        }
    }

    private fun buildPrompt(error: AccessibilityError?): String {
        val reason = when (error?.code) {
            AccessibilityErrorCode.UNBOUND -> "服务被系统解绑或已关闭"
            AccessibilityErrorCode.DESTROYED -> "服务已被销毁"
            AccessibilityErrorCode.INTERRUPTED -> "服务被系统中断"
            else -> "服务连接已断开"
        }
        return "$reason（${error?.code ?: AccessibilityErrorCode.NOT_CONNECTED}），请前往系统无障碍设置重新开启 ScriptLite。"
    }
}
