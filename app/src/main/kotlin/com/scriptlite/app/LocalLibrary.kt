package com.scriptlite.app

import android.content.Context
import android.graphics.BitmapFactory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 本地脚本条目（由本地目录扫描得到，不是静态占位数据）。
 */
data class ScriptEntry(
    val name: String,
    val file: File,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/**
 * 本地模板条目（图片资源，扫描时同步读取图片尺寸）。
 */
data class TemplateEntry(
    val name: String,
    val file: File,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val width: Int,
    val height: Int,
)

/**
 * M2 本地资源库：扫描应用本地目录中的脚本与模板文件。
 *
 * 存储位置（均无需任何运行时权限，不引入 `INTERNET`）：
 * - 优先 `getExternalFilesDir(null)`（应用外部私有目录）；
 * - 其次 `filesDir`（应用内部目录）。
 *
 * 扫描规则：
 * - 脚本：`scripts/` 下扩展名 `js` / `mjs`；
 * - 模板：`templates/` 下扩展名 `png` / `jpg` / `jpeg` / `webp` / `bmp`；
 * - 结果按修改时间倒序、同时间按名称升序，便于列表稳定展示。
 */
object LocalLibrary {
    const val SCRIPTS_DIR = "scripts"
    const val TEMPLATES_DIR = "templates"

    private val SCRIPT_EXTENSIONS = setOf("js", "mjs")
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "bmp")

    /** 本地存储根目录（去重）。 */
    fun roots(context: Context): List<File> = listOfNotNull(
        context.getExternalFilesDir(null),
        context.filesDir,
    ).distinctBy { it.absolutePath }

    fun primaryRoot(context: Context): File = roots(context).first()

    fun scriptsDir(context: Context): File = File(primaryRoot(context), SCRIPTS_DIR)

    fun templatesDir(context: Context): File = File(primaryRoot(context), TEMPLATES_DIR)

    /** 确保脚本/模板目录存在（扫描前调用，避免目录缺失导致的空态误判）。 */
    fun ensureDirs(context: Context) {
        roots(context).forEach { root ->
            File(root, SCRIPTS_DIR).mkdirs()
            File(root, TEMPLATES_DIR).mkdirs()
        }
    }

    fun scanScripts(context: Context): List<ScriptEntry> {
        ensureDirs(context)
        return roots(context)
            .flatMap { root -> filesIn(File(root, SCRIPTS_DIR)) }
            .filter { it.extension.lowercase(Locale.ROOT) in SCRIPT_EXTENSIONS }
            .map { ScriptEntry(it.name, it, it.length(), it.lastModified()) }
            .sortedWith(
                compareByDescending<ScriptEntry> { it.modifiedAt }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
    }

    fun scanTemplates(context: Context): List<TemplateEntry> {
        ensureDirs(context)
        return roots(context)
            .flatMap { root -> filesIn(File(root, TEMPLATES_DIR)) }
            .filter { it.extension.lowercase(Locale.ROOT) in IMAGE_EXTENSIONS }
            .map { file ->
                val size = imageSize(file)
                TemplateEntry(
                    name = file.name,
                    file = file,
                    sizeBytes = file.length(),
                    modifiedAt = file.lastModified(),
                    width = size[0],
                    height = size[1],
                )
            }
            .sortedWith(
                compareByDescending<TemplateEntry> { it.modifiedAt }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
    }

    /** 校验文件确实位于本地存储根目录内（详情页只允许打开扫描到的本地文件）。 */
    fun isUnderRoots(context: Context, file: File): Boolean {
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return false
        return roots(context).any { root ->
            val rootCanonical = runCatching { root.canonicalFile }.getOrNull() ?: root
            canonical == rootCanonical || canonical.path.startsWith(rootCanonical.path + File.separator)
        }
    }

    fun readText(file: File): String = runCatching { file.readText() }.getOrDefault("")

    fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))
    }

    fun formatTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(millis))

    private fun filesIn(dir: File): List<File> = dir.listFiles()?.filter { it.isFile } ?: emptyList()

    private fun imageSize(file: File): IntArray {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        return try {
            BitmapFactory.decodeFile(file.absolutePath, options)
            intArrayOf(options.outWidth, options.outHeight)
        } catch (t: Throwable) {
            intArrayOf(0, 0)
        }
    }
}
