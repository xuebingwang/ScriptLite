package com.scriptlite.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * T60 本地脚本 CRUD：统一落到 [LocalLibrary] 使用的 `scripts/` 目录。
 *
 * - 读取/扫描/排序/详情仍由 [LocalLibrary] 提供，本对象只补写操作，不改变既有只读行为；
 * - 写入统一 UTF-8，先写同目录临时文件再原子改名，避免中断留下半截脚本；
 * - 脚本名统一经过 [validateName] 校验并拒绝路径穿越/路径分隔符/隐藏文件；
 * - 新建重名自动追加 `_2`、`_3`…，重命名目标已存在则明确报错不覆盖；
 * - 保存/重命名/删除只接受本地 `scripts/` 目录下的 `.js`/`.mjs` 文件。
 */
object ScriptStore {
    const val DEFAULT_NEW_NAME = "new_script.js"

    private const val MAX_NAME_LENGTH = 120
    private val SCRIPT_EXTENSIONS = setOf("js", "mjs")
    private val INVALID_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")

    /** 所有本地 `scripts/` 目录（与 [LocalLibrary.scanScripts] 使用同一 roots 集合）。 */
    fun scriptsDirs(context: Context): List<File> =
        LocalLibrary.roots(context).map { File(it, LocalLibrary.SCRIPTS_DIR) }

    /**
     * 校验并规范化用户输入的脚本名：
     * - 去掉首尾空白；
     * - 拒绝空名、超长、`..`、路径分隔符、隐藏/临时文件名、非法字符；
     * - 无 `.js`/`.mjs` 后缀时自动补 `.js`。
     */
    fun validateName(rawName: String): String {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("脚本名不能为空")
        if (trimmed.length > MAX_NAME_LENGTH) {
            throw IllegalArgumentException("脚本名过长（上限 $MAX_NAME_LENGTH 字符）")
        }
        if (trimmed.contains("..")) {
            throw IllegalArgumentException("脚本名非法：不能包含路径穿越片段 ..")
        }
        if (trimmed.contains('/') || trimmed.contains('\\')) {
            throw IllegalArgumentException("脚本名非法：不能包含路径分隔符")
        }
        if (trimmed.startsWith('.')) {
            throw IllegalArgumentException("脚本名非法：不能以 . 开头（隐藏/临时文件）")
        }
        if (trimmed.endsWith('.')) {
            throw IllegalArgumentException("脚本名非法：不能以 . 结尾")
        }
        if (INVALID_NAME_CHARS.containsMatchIn(trimmed)) {
            throw IllegalArgumentException("脚本名非法：包含不允许的字符")
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        val normalized = if (lower.endsWith(".js") || lower.endsWith(".mjs")) trimmed else "$trimmed.js"
        if (normalized.length > MAX_NAME_LENGTH + 3) {
            throw IllegalArgumentException("脚本名过长（上限 $MAX_NAME_LENGTH 字符）")
        }
        return normalized
    }

    /** 判断文件是否是本地 `scripts/` 下可编辑的 `.js`/`.mjs` 脚本（拒绝越界路径）。 */
    fun isEditableScript(context: Context, file: File): Boolean =
        runCatching { requireScriptFile(context, file).isFile }.getOrDefault(false)

    /** 读取脚本 UTF-8 正文；路径非法或文件不存在时抛异常（供编辑器展示错误）。 */
    fun readScript(context: Context, file: File): String {
        val target = requireScriptFile(context, file)
        if (!target.isFile) throw IOException("脚本文件不存在：${target.name}")
        return target.readText(Charsets.UTF_8)
    }

    /**
     * 新建脚本：重名自动追加 `_2`、`_3`…，实际落盘文件作为返回值。
     * 调用方可通过比较返回文件名与 [validateName] 结果判断是否发生重名改名。
     */
    @Synchronized
    fun createScript(context: Context, rawName: String, content: String): File {
        val requestedName = validateName(rawName)
        val dir = LocalLibrary.scriptsDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("无法创建脚本目录：${dir.absolutePath}")
        }
        val actualName = uniqueName(dir, requestedName)
        val dest = File(dir, actualName)
        val canonicalDir = dir.canonicalFile
        val canonicalDest = dest.canonicalFile
        if (canonicalDest.parentFile != canonicalDir) {
            throw IllegalArgumentException("脚本名非法：解析路径越界")
        }
        atomicWrite(canonicalDest, content)
        return canonicalDest
    }

    /** 保存已有脚本：校验路径后同目录临时文件原子替换，保持 UTF-8 原样内容。 */
    @Synchronized
    fun saveScript(context: Context, file: File, content: String): File {
        val target = requireScriptFile(context, file)
        if (!target.isFile) throw IOException("脚本文件不存在：${target.name}")
        atomicWrite(target, content)
        return target
    }

    /**
     * 按名称保存脚本（供 JS 桥 `save(name, content)` 使用）：
     * 同名文件已存在则原子覆盖，否则按新建流程落盘（重名由 [createScript] 处理）。
     */
    @Synchronized
    fun saveNamedScript(context: Context, rawName: String, content: String): File {
        val normalized = validateName(rawName)
        val existing = File(LocalLibrary.scriptsDir(context), normalized)
        return if (existing.isFile) saveScript(context, existing, content) else createScript(context, rawName, content)
    }

    /** 重命名已有脚本：目标重名时明确报错，不覆盖其他脚本；同目录原子改名。 */
    @Synchronized
    fun renameScript(context: Context, file: File, rawNewName: String): File {
        val source = requireScriptFile(context, file)
        if (!source.isFile) throw IOException("脚本文件不存在：${source.name}")
        val newName = validateName(rawNewName)
        if (newName == source.name) return source
        val parent = source.parentFile ?: throw IOException("脚本目录不存在")
        val dest = File(parent, newName)
        val canonicalParent = parent.canonicalFile
        val canonicalDest = dest.canonicalFile
        if (canonicalDest.parentFile != canonicalParent) {
            throw IllegalArgumentException("脚本名非法：解析路径越界")
        }
        if (canonicalDest.exists()) {
            throw IllegalArgumentException("同名脚本已存在：$newName")
        }
        try {
            try {
                Files.move(source.toPath(), canonicalDest.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source.toPath(), canonicalDest.toPath())
            }
        } catch (_: FileAlreadyExistsException) {
            throw IllegalArgumentException("同名脚本已存在：$newName")
        }
        return canonicalDest
    }

    /** 删除本地脚本；路径越界时抛错，文件本来就不存在时返回 `false`。 */
    @Synchronized
    fun deleteScript(context: Context, file: File): Boolean {
        val target = requireScriptFile(context, file)
        if (!target.exists()) return false
        if (!target.isFile) throw IOException("不是脚本文件：${target.name}")
        return target.delete()
    }

    private fun requireScriptFile(context: Context, file: File): File {
        val canonical = runCatching { file.canonicalFile }.getOrElse {
            throw IllegalArgumentException("脚本路径非法：${it.message ?: "无法解析路径"}")
        }
        val extension = canonical.extension.lowercase(Locale.ROOT)
        if (extension !in SCRIPT_EXTENSIONS) {
            throw IllegalArgumentException("脚本扩展名必须是 .js 或 .mjs")
        }
        val parent = canonical.parentFile ?: throw IllegalArgumentException("脚本路径非法：缺少目录")
        val allowed = scriptsDirs(context).any { dir ->
            runCatching { dir.canonicalFile }.getOrNull()?.let { it == parent } == true
        }
        if (!allowed) throw IllegalArgumentException("脚本路径非法：不在本地 scripts/ 目录内")
        return canonical
    }

    private fun uniqueName(dir: File, requestedName: String): String {
        if (!File(dir, requestedName).exists()) return requestedName
        val dot = requestedName.lastIndexOf('.')
        val base = if (dot > 0) requestedName.substring(0, dot) else requestedName
        val extension = if (dot > 0) requestedName.substring(dot) else ""
        var index = 2
        while (true) {
            val candidate = "${base}_$index$extension"
            if (!File(dir, candidate).exists()) return candidate
            index++
        }
    }

    /** 同目录临时文件 + fsync + 原子替换；失败时清理临时文件并抛 IOException。 */
    private fun atomicWrite(dest: File, content: String) {
        val parent = dest.parentFile ?: throw IOException("脚本目录不存在")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("无法创建脚本目录：${parent.absolutePath}")
        }
        val tmp = File(parent, ".${dest.name}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            val moved = runCatching {
                Files.move(
                    tmp.toPath(),
                    dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.isSuccess || runCatching {
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }.isSuccess || tmp.renameTo(dest)
            if (!moved) throw IOException("脚本原子写入失败：${dest.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
