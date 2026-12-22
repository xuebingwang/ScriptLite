package com.scriptlite.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/**
 * 正式无障碍服务（T10）。
 *
 * 职责：
 * - 维护服务实例与连接状态（[instance] / [isConnected] 保持原有语义，E2E 截图能力不回退）；
 * - 在 [onServiceConnected] 校验系统下发的 `AccessibilityServiceInfo`（能力/事件类型/节流配置），
 *   配置缺失或不完整时进入 [AccessibilityServiceStatus.CONFIG_INVALID] 并记录错误码与日志；
 * - 事件策略：接收 `typeWindowStateChanged|typeWindowContentChanged`，默认不按包名过滤，
 *   可通过 [updateEventPolicy] 配置包名白名单；事件日志按策略节流但不丢弃事件（计数器完整累加）；
 * - 异常路径：未连接、被系统解绑、用户关闭无障碍（表现为解绑/销毁）、系统中断、事件处理异常
 *   均记录到 [snapshot] 并写入 logcat（tag: [AccessibilityLog.TAG]）。
 *
 * 节点树、手势、状态引导、断连恢复 UI 分别属于 T12/T13/T11/T14，不在 T10 实现。
 */
open class ScriptAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ScriptAccessibilityService? = null
            private set

        val isConnected: Boolean
            get() = instance != null

        @Volatile
        private var activePolicy: AccessibilityEventPolicy = AccessibilityEventPolicy()

        val eventPolicy: AccessibilityEventPolicy
            get() = activePolicy

        /** 更新事件策略；立即生效，无需重启服务。 */
        fun updateEventPolicy(policy: AccessibilityEventPolicy) {
            activePolicy = policy
            AccessibilityLog.i(
                "event policy updated: allowlist=${policy.packageAllowlist ?: "ALL"} " +
                    "logThrottleMs=${policy.logThrottleMs}",
            )
        }

        /** 恢复默认事件策略：不按包名过滤，日志节流 1000ms。 */
        fun resetEventPolicy() {
            updateEventPolicy(AccessibilityEventPolicy())
        }

        /** 当前服务状态快照（未连接时也返回最近一次断开/错误信息）。 */
        fun snapshot(): AccessibilityServiceSnapshot =
            AccessibilityServiceStateStore.snapshot(isConnected, activePolicy)

        val lastError: AccessibilityError?
            get() = AccessibilityServiceStateStore.lastError
    }

    private var lastEventLogAtElapsedMs = 0L
    private var suppressedSinceLastLog = 0L

    override fun onCreate() {
        super.onCreate()
        AccessibilityLog.i("service onCreate")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val info = runCatching { serviceInfo }.getOrNull()
        val validation = AccessibilityServiceConfigValidator.validate(info)
        val newConnection = instance !== this
        instance = this
        AccessibilityServiceStateStore.onConnected(validation, newConnection)
        if (newConnection) {
            // T21：新连接清空旧连接留下的截图缓存，避免返回断连前的陈旧帧。
            ScreenshotCache.onServiceReconnected()
        }
        val prefix = if (newConnection) "service connected" else "service info refreshed (already connected)"
        if (validation.valid) {
            AccessibilityLog.i(
                "$prefix: eventTypes=0x${validation.summary?.eventTypes?.toString(16)} " +
                    "capabilities=0x${validation.summary?.capabilities?.toString(16)} " +
                    "canTakeScreenshot=${validation.summary?.canTakeScreenshot} " +
                    "notificationTimeoutMs=${validation.summary?.notificationTimeoutMs} " +
                    "policyAllowlist=${activePolicy.packageAllowlist ?: "ALL"}",
            )
        } else {
            AccessibilityLog.e(
                "$prefix with INVALID config: code=" +
                    "${AccessibilityServiceStateStore.lastError?.code} " +
                    "warnings=${validation.warnings} summary=${validation.summary}",
            )
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event == null) {
                AccessibilityLog.w("onAccessibilityEvent: null event ignored")
                return
            }
            val policy = activePolicy
            val packageName = event.packageName?.toString()
            if (!policy.accepts(packageName)) {
                AccessibilityServiceStateStore.onEventFiltered()
                return
            }
            val className = event.className?.toString()
            AccessibilityServiceStateStore.onEventAccepted(event.eventType, packageName, className)
            logEventThrottled(policy, event.eventType, packageName, className)
        } catch (t: Throwable) {
            val error = AccessibilityError(
                code = AccessibilityErrorCode.EVENT_HANDLER_ERROR,
                message = "事件处理异常: ${t::class.java.simpleName}: ${t.message}",
                atElapsedMs = SystemClock.elapsedRealtime(),
            )
            AccessibilityServiceStateStore.recordError(error)
            AccessibilityLog.e("onAccessibilityEvent failed: ${error.message}", t)
        }
    }

    private fun logEventThrottled(
        policy: AccessibilityEventPolicy,
        eventType: Int,
        packageName: String?,
        className: String?,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (lastEventLogAtElapsedMs == 0L || now - lastEventLogAtElapsedMs >= policy.logThrottleMs) {
            val suppressed = suppressedSinceLastLog
            suppressedSinceLastLog = 0L
            lastEventLogAtElapsedMs = now
            val stats = AccessibilityServiceStateStore.snapshot(isConnected, policy).eventStats
            AccessibilityLog.i(
                "event accepted: total=${stats.acceptedEvents} type=0x${eventType.toString(16)} " +
                    "pkg=$packageName cls=$className suppressedSinceLastLog=$suppressed " +
                    "totalSuppressedLogs=${stats.suppressedEventLogs}",
            )
        } else {
            // 仅抑制日志输出；事件已完成计数，不会丢失。
            suppressedSinceLastLog++
            AccessibilityServiceStateStore.addSuppressedEventLogs(1L)
        }
    }

    override fun onInterrupt() {
        val error = AccessibilityError(
            code = AccessibilityErrorCode.INTERRUPTED,
            message = "系统中断无障碍反馈（onInterrupt）",
            atElapsedMs = SystemClock.elapsedRealtime(),
        )
        AccessibilityServiceStateStore.recordError(error)
        AccessibilityLog.w("onInterrupt: ${error.message}")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        val error = AccessibilityError(
            code = AccessibilityErrorCode.UNBOUND,
            message = "服务被系统解绑（用户关闭无障碍或系统回收）",
            atElapsedMs = SystemClock.elapsedRealtime(),
        )
        if (instance === this) instance = null
        AccessibilityServiceStateStore.onDisconnected(error)
        AccessibilityLog.w("onUnbind: code=${error.code} ${error.message}")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            if (AccessibilityServiceStateStore.status != AccessibilityServiceStatus.DISCONNECTED) {
                val error = AccessibilityError(
                    code = AccessibilityErrorCode.DESTROYED,
                    message = "服务被销毁（onDestroy 前未收到 onUnbind）",
                    atElapsedMs = SystemClock.elapsedRealtime(),
                )
                AccessibilityServiceStateStore.onDisconnected(error)
                AccessibilityLog.w("onDestroy without unbind: code=${error.code}")
            }
        }
        AccessibilityLog.i("service onDestroy")
        super.onDestroy()
    }
}
