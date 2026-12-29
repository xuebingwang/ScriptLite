package com.scriptlite.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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
 * Phase-L 本地资源库：扫描应用本地目录中的脚本与模板文件。
 *
 * 存储位置（均无需任何运行时权限，不引入 `INTERNET`）：
 * - 优先 `getExternalFilesDir(null)`（应用外部私有目录）；
 * - 其次 `filesDir`（应用内部目录）。
 *
 * 扫描规则：
 * - 脚本：`scripts/` 下扩展名 `js` / `mjs`；
 * - 模板：`templates/` 下扩展名 `png` / `jpg` / `jpeg` / `webp` / `bmp`；
 * - 结果按修改时间倒序、同时间按名称升序，便于列表稳定展示。
 *
 * T28/T29 模板写入：
 * - [importPngFromUri] 通过 SAF 选中的 PNG 流复制到本地 `templates/`（校验 PNG 头与可解码）；
 * - [saveCroppedPng] 把应用内单矩形裁剪结果编码为 PNG 保存到本地 `templates/`；
 * - 两者都先写同目录临时文件再改名，避免中断留下半截模板。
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

    /**
     * T28：把 SAF 文件选择器选中的 PNG 导入到本地 `templates/`。
     *
     * - 不需要存储权限（URI 临时读授权）；
     * - 只接受 PNG：先落临时文件，校验 8 字节 PNG 签名并确认可解码后再改名；
     * - 文件名取显示名并清洗，重名自动追加 `_2`、`_3`…，统一以 `.png` 结尾。
     */
    fun importPngFromUri(context: Context, uri: Uri): File {
        val dir = templatesDir(context)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建模板目录: ${dir.absolutePath}")
        val displayName = queryDisplayName(context, uri) ?: "imported.png"
        val targetName = uniqueName(dir, sanitizePngBase(displayName), "png")
        val tmp = File(dir, ".import-${System.nanoTime()}.tmp")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("无法读取所选文件")
            input.use { src ->
                FileOutputStream(tmp).use { dst -> src.copyTo(dst) }
            }
            if (!isPngFile(tmp)) throw IOException("所选文件不是有效的 PNG 图片")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw IOException("PNG 图片无法解码")
            }
            val dest = File(dir, targetName)
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = false)
                tmp.delete()
            }
            return dest
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * T29：把单矩形裁剪结果保存为 PNG 到本地 `templates/`。
     *
     * 输出名为 `<源文件名>_crop.png`（重名追加 `_2`、`_3`…），同样先写临时文件再改名。
     */
    fun saveCroppedPng(
        context: Context,
        source: File,
        sourceBitmap: Bitmap,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ): File {
        if (width <= 0 || height <= 0) throw IllegalArgumentException("裁剪区域必须大于 0")
        if (x < 0 || y < 0 || x + width > sourceBitmap.width || y + height > sourceBitmap.height) {
            throw IllegalArgumentException("裁剪区域超出图片范围")
        }
        val dir = templatesDir(context)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建模板目录: ${dir.absolutePath}")
        val base = sanitizePngBase(source.name).let { if (it.endsWith("_crop", ignoreCase = true)) it else "${it}_crop" }
        val targetName = uniqueName(dir, base, "png")
        val tmp = File(dir, ".crop-${System.nanoTime()}.tmp")
        var cropped: Bitmap? = null
        try {
            cropped = Bitmap.createBitmap(sourceBitmap, x, y, width, height)
            FileOutputStream(tmp).use { out ->
                if (!cropped.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("PNG 编码失败")
                }
            }
            val dest = File(dir, targetName)
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = false)
                tmp.delete()
            }
            return dest
        } finally {
            if (tmp.exists()) tmp.delete()
            cropped?.let { if (it !== sourceBitmap) it.recycle() }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        val projection = arrayOf(OpenableColumns.DISPLAY_NAME)
        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    private fun sanitizePngBase(name: String): String {
        val leaf = name.substringAfterLast('/').substringAfterLast('\\').trim()
        val stem = if (leaf.lowercase(Locale.ROOT).endsWith(".png")) leaf.dropLast(4) else leaf
        val cleaned = stem.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fff]+"), "_")
            .trim('.', ' ', '_')
        return cleaned.ifBlank { "template" }
    }

    private fun uniqueName(dir: File, base: String, extension: String): String {
        var candidate = "$base.$extension"
        var index = 2
        while (File(dir, candidate).exists()) {
            candidate = "${base}_$index.$extension"
            index++
        }
        return candidate
    }

    private fun isPngFile(file: File): Boolean {
        val magic = ByteArray(8)
        val read = runCatching { file.inputStream().use { it.read(magic) } }.getOrDefault(0)
        val expected = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
        return read == 8 && magic.contentEquals(expected)
    }

    /**
     * T65：删除本地模板图片。
     *
     * 只允许删除 `templates/` 目录下扩展名受支持的图片文件（拒绝越界路径与非模板文件）；
     * 文件本来不存在时返回 `false`，失败抛异常由列表页展示错误。
     */
    @Synchronized
    fun deleteTemplate(context: Context, file: File): Boolean {
        val canonical = runCatching { file.canonicalFile }.getOrElse {
            throw IllegalArgumentException("模板路径非法：${it.message ?: "无法解析路径"}")
        }
        val extension = canonical.extension.lowercase(Locale.ROOT)
        if (extension !in IMAGE_EXTENSIONS) {
            throw IllegalArgumentException("模板扩展名不支持：${canonical.name}")
        }
        val parent = canonical.parentFile ?: throw IllegalArgumentException("模板路径非法：缺少目录")
        val allowed = roots(context).any { root ->
            runCatching { File(root, TEMPLATES_DIR).canonicalFile }.getOrNull() == parent
        }
        if (!allowed) throw IllegalArgumentException("模板路径非法：不在本地 templates/ 目录内")
        if (!canonical.exists()) return false
        if (!canonical.isFile) throw IOException("不是模板文件：${canonical.name}")
        return canonical.delete()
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
