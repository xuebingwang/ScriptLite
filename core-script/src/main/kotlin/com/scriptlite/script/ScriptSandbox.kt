package com.scriptlite.script

/**
 * T53 脚本 API 白名单与引擎层沙箱策略。
 *
 * 隔离模型（MVP 非进程隔离，边界由 QuickJS 执行上下文 + 白名单构成）：
 * 1. **白名单注入**：宿主只能通过 [QuickJsScriptEngine.defineFunction] 注册
 *    [allowsBinding] 允许的函数；未列入白名单的名字在绑定阶段直接抛 [IllegalArgumentException]，
 *    不会进入 JS 全局。
 * 2. **内部绑定隐藏**：`internalBindings` 仅供宿主 prelude 包装使用，[QuickJsScriptEngine.sealSandbox]
 *    会把它们从 `globalThis` 移除（或置为不可写 `undefined`）。
 * 3. **危险全局拦截**：[blockedGlobals] 中的文件/网络/宿主桥对象名（`java`/`android`/`File`/
 *    `require`/`fetch`/`XMLHttpRequest`/`WebSocket` 等）被安装为不可配置 getter/setter，
 *    脚本访问或写入时立即抛 `Error("SANDBOX_BLOCKED: ...")`；其他未绑定名字保持 `undefined`，
 *    调用时按 JS 语义抛 `ReferenceError`。
 * 4. **公共 API 校验**：[sealSandbox] 会确认所有 `publicApis` 已作为函数存在，否则抛
 *    [ScriptInternalException]，避免白名单与宿主 prelude 漂移。
 *
 * 脚本侧只暴露 ECMAScript 标准内建 + [publicApis]；不暴露任何文件系统/网络/Java/Android 对象。
 */
data class ScriptApiWhitelist(
    val publicApis: Set<String>,
    val internalBindings: Set<String> = emptySet(),
    val blockedGlobals: Set<String> = DEFAULT_BLOCKED_GLOBALS,
) {
    init {
        require(publicApis.isNotEmpty()) { "publicApis 不能为空" }
        require(publicApis.none { it.isBlank() }) { "publicApis 不能包含空白名称" }
        require(internalBindings.none { it.isBlank() }) { "internalBindings 不能包含空白名称" }
        require(publicApis.intersect(internalBindings).isEmpty()) {
            "publicApis 与 internalBindings 不能重名: ${publicApis.intersect(internalBindings)}"
        }
        require(publicApis.intersect(blockedGlobals).isEmpty()) {
            "publicApis 不能包含被屏蔽的全局名: ${publicApis.intersect(blockedGlobals)}"
        }
        require(publicApis.none { it in RESERVED_GLOBALS }) {
            "publicApis 不能覆盖保留全局名: ${publicApis.filter { it in RESERVED_GLOBALS }}"
        }
    }

    /** 宿主可注入的函数名（公共 API 或内部绑定）。 */
    fun allowsBinding(name: String): Boolean = name in publicApis || name in internalBindings

    /** 封存后是否仍应对脚本可见。 */
    fun isPublic(name: String): Boolean = name in publicApis

    companion object {
        /**
         * 明确屏蔽的文件/网络/宿主桥全局名。QuickJS 默认不会提供这些对象；引擎仍显式安装拦截器，
         * 使违规访问具有稳定的错误码 `SANDBOX_BLOCKED`，而不是依赖运行时默认缺失。
         */
        val DEFAULT_BLOCKED_GLOBALS: Set<String> = linkedSetOf(
            // Java / Android 宿主桥与文件系统
            "java", "android", "javax", "File", "Files", "FileReader", "FileWriter",
            "require", "process", "global", "load", "readFile", "writeFile", "open",
            "child_process", "fs", "fs/promises", "path", "os", "std",
            // 网络与浏览器网络 API
            "fetch", "XMLHttpRequest", "WebSocket", "EventSource", "net", "http", "https",
            "tls", "dgram", "dns",
            "HttpURLConnection", "URLConnection", "URL", "Socket", "ServerSocket",
            // 其他常见脚本运行时的越权入口
            "Deno", "Bun", "importScripts", "Worker", "SharedWorker",
        )

        private val RESERVED_GLOBALS: Set<String> = setOf(
            "globalThis", "Object", "Function", "Array", "JSON", "Math", "String", "Number",
            "Boolean", "Error", "TypeError", "Promise", "Symbol", "Reflect", "Proxy",
            "eval", "undefined", "NaN", "Infinity",
        )
    }
}

/** [QuickJsScriptEngine.sealSandbox] 执行结果摘要，供日志/验收观测。 */
data class ScriptSandboxReport(
    val publicApis: Int,
    val hiddenBindings: Int,
    val blockedGlobals: Int,
)
