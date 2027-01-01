package com.scriptlite.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 首次进入主界面时把内置示例脚本/模板复制到本地库（每个安装仅执行一次）。
 *
 * - 示例内容来自 `assets/samples/scripts/` 与 `assets/samples/templates/`；
 * - 通过 [ScriptStore.createScript] 写入脚本，已有同名文件自动追加 `_2`、`_3`…，不覆盖用户文件；
 * - 模板先写临时文件再改名，同样不覆盖已有模板；
 * - 删除示例后不会自动恢复；清空应用数据可重新生成。
 */
object SampleLibrary {
    private const val PREFS_NAME = "scriptlite_samples"
    private const val KEY_SEEDED = "seeded_v1"
    private const val ASSET_SCRIPTS = "samples/scripts"
    private const val ASSET_TEMPLATES = "samples/templates"

    @Synchronized
    fun seedIfNeeded(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SEEDED, false)) return

        val stamp = System.currentTimeMillis()
        val seeded = runCatching {
            LocalLibrary.ensureDirs(context)
            seedScripts(context, stamp)
            seedTemplates(context, stamp)
        }
        if (seeded.isSuccess) {
            prefs.edit().putBoolean(KEY_SEEDED, true).apply()
        } else {
            // 资源异常时保持未标记状态，下次启动可重试；不阻塞主界面进入。
            seeded.exceptionOrNull()?.let { error ->
                android.util.Log.w("ScriptLite", "内置样例初始化失败: ${error.message}", error)
            }
        }
    }

    private fun seedScripts(context: Context, stamp: Long) {
        val names = context.assets.list(ASSET_SCRIPTS)
            ?.filter { it.endsWith(".js", ignoreCase = true) }
            ?.sorted()
            .orEmpty()
        names.forEach { name ->
            val content = context.assets.open("$ASSET_SCRIPTS/$name")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val file = ScriptStore.createScript(context, name, content)
            file.setLastModified(stamp)
        }
    }

    private fun seedTemplates(context: Context, stamp: Long) {
        val names = context.assets.list(ASSET_TEMPLATES)
            ?.filter { it.endsWith(".png", ignoreCase = true) }
            ?.sorted()
            .orEmpty()
        val dir = LocalLibrary.templatesDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("无法创建模板目录：${dir.absolutePath}")
        }
        names.forEach { name ->
            val bytes = context.assets.open("$ASSET_TEMPLATES/$name").use { it.readBytes() }
            val dest = uniqueFile(dir, name)
            val tmp = File(dir, ".sample-${System.nanoTime()}.tmp")
            try {
                FileOutputStream(tmp).use { it.write(bytes) }
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = false)
                    tmp.delete()
                }
                dest.setLastModified(stamp)
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        if (!File(dir, name).exists()) return File(dir, name)
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 2
        while (true) {
            val candidate = File(dir, "${base}_$index$extension")
            if (!candidate.exists()) return candidate
            index++
        }
    }
}
