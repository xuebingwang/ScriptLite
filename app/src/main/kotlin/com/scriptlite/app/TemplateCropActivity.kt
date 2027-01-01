package com.scriptlite.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * T29：应用内单矩形裁剪并保存 PNG。
 *
 * - 在图片预览上按住拖动选择单个矩形选区（源图像素坐标，越界自动夹紧）；
 * - 点击“保存裁剪”把选区裁成 PNG 保存到本地 `templates/`（`<源名>_crop.png`，重名追加序号）；
 * - 保存结果可被模板列表扫描到，并可被脚本 `findImage("xxx.png", ...)` 加载。
 */
class TemplateCropActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "template_crop_path"
        const val EXTRA_SAVED_PATH = "template_crop_saved_path"
    }

    private var cropView: CropView? = null
    private var statusText: TextView? = null
    private var sourceFile: File? = null
    private var sourceBitmap: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val file = intent.getStringExtra(EXTRA_PATH)?.let { File(it) }
        if (file == null || !file.isFile || !LocalLibrary.isUnderRoots(this, file)) {
            buildMessage("模板文件无效或不在本地模板目录内")
            return
        }
        val bitmap = runCatching {
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
            )
        }.getOrNull()
        if (bitmap == null) {
            buildMessage("无法解码该图片，不能裁剪")
            return
        }
        sourceFile = file
        sourceBitmap = bitmap
        buildUi(file, bitmap)
    }

    private fun buildMessage(message: String) {
        setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                setBackgroundColor(Palette.background)
                addView(
                    verticalPage(
                        pageHeader(
                            title = "裁剪模板",
                            onBack = { finish() },
                            backContentDescription = "返回按钮",
                        ),
                        emptyCard(title = "无法裁剪", detail = message),
                    ),
                )
            },
        )
    }

    private fun buildUi(file: File, bitmap: Bitmap) {
        val page = verticalPage()
        page.addView(
            pageHeader(
                title = "裁剪模板",
                onBack = { finish() },
                backContentDescription = "返回按钮",
            ),
        )
        page.addView(
            bodyText(
                "在图片上按住并拖动选择单个矩形区域，然后点击“保存裁剪”。",
                secondary = true,
            ),
        )
        page.addView(vSpace(12))

        page.addView(
            card().apply {
                addView(sectionTitle("源模板"))
                addView(View(this@TemplateCropActivity).apply { layoutParams = android.widget.LinearLayout.LayoutParams(1, dp(8)) })
                addView(
                    bodyText("源模板：${file.name} · ${bitmap.width} × ${bitmap.height}", secondary = true).apply {
                        textSize = 13f
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = roundedBackground(Palette.surfaceAlt, 10, Palette.divider, 1)
                    },
                )
            },
        )
        page.addView(vSpace(12))

        val view = CropView(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                dp(400),
            )
            contentDescription = "裁剪选区预览"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            clipRounded(this, 14)
            setBitmap(bitmap)
        }
        cropView = view
        page.addView(view)
        page.addView(vSpace(10))

        val status = bodyText("选区：（未选择）", secondary = true).apply {
            textSize = 13f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBackground(Palette.surfaceAlt, 10, Palette.divider, 1)
        }
        statusText = status
        view.onSelectionChanged = { rect ->
            status.text = if (rect == null) {
                "选区：（未选择）"
            } else {
                "选区：(${rect.left}, ${rect.top}) ${rect.width()} × ${rect.height()}"
            }
        }
        page.addView(status)

        val saveButton = styledButton("保存裁剪", ButtonStyle.PRIMARY) { saveCrop() }
        val backButton = styledButton("返回", ButtonStyle.SECONDARY) { finish() }
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.surface)
            setPadding(dp(20), dp(10), dp(20), dp(14))
            addView(buttonRow(backButton, saveButton))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.background)
            addView(
                ScrollView(this@TemplateCropActivity).apply {
                    isFillViewport = true
                    setBackgroundColor(Palette.background)
                    addView(page)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
            addView(View(this@TemplateCropActivity).apply {
                setBackgroundColor(Palette.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
            addView(bottomBar)
        }
        setContentView(root)
    }

    private fun saveCrop() {
        val file = sourceFile ?: return
        val bitmap = sourceBitmap ?: return
        val rect = cropView?.selectedRect()
        if (rect == null || rect.width() <= 0 || rect.height() <= 0) {
            statusText?.text = "请先在图片上拖动选择裁剪区域"
            Toast.makeText(this, "请先选择裁剪区域", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            LocalLibrary.saveCroppedPng(
                context = this,
                source = file,
                sourceBitmap = bitmap,
                x = rect.left,
                y = rect.top,
                width = rect.width(),
                height = rect.height(),
            )
        }.onSuccess { saved ->
            statusText?.text = "已保存：${saved.name}\n路径：${saved.absolutePath}"
            setResult(
                RESULT_OK,
                Intent().putExtra(EXTRA_SAVED_PATH, saved.absolutePath),
            )
            Toast.makeText(this, "已保存：${saved.name}", Toast.LENGTH_SHORT).show()
        }.onFailure { error ->
            statusText?.text = "保存失败：${error.message ?: error.javaClass.simpleName}"
            Toast.makeText(this, "保存失败", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * 单矩形选区视图：图片按 FIT_CENTER 显示，触摸拖动映射为源图像素坐标。
 */
private class CropView(context: Context) : View(context) {

    private var bitmap: Bitmap? = null
    private val displayRect = RectF()
    private var selection: Rect? = null
    private var dragStartX = 0f
    private var dragStartY = 0f
    private val density = resources.displayMetrics.density

    private val dimPaint = Paint().apply { color = Color.argb(140, 0, 0, 0) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.accent
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    var onSelectionChanged: ((Rect?) -> Unit)? = null

    fun setBitmap(value: Bitmap) {
        bitmap = value
        selection = null
        updateDisplayRect()
        invalidate()
    }

    fun selectedRect(): Rect? = selection?.let { Rect(it) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateDisplayRect()
    }

    private fun updateDisplayRect() {
        val b = bitmap ?: return
        if (width <= 0 || height <= 0) return
        val scale = min(width.toFloat() / b.width, height.toFloat() / b.height)
        val dw = b.width * scale
        val dh = b.height * scale
        val left = (width - dw) / 2f
        val top = (height - dh) / 2f
        displayRect.set(left, top, left + dw, top + dh)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val b = bitmap ?: return
        if (displayRect.isEmpty) updateDisplayRect()
        canvas.drawColor(Color.rgb(24, 32, 48))
        canvas.drawBitmap(b, null, displayRect, null)

        val sel = selection ?: return
        val r = sourceToView(sel)
        canvas.drawRect(displayRect.left, displayRect.top, displayRect.right, r.top, dimPaint)
        canvas.drawRect(displayRect.left, r.bottom, displayRect.right, displayRect.bottom, dimPaint)
        canvas.drawRect(displayRect.left, r.top, r.left, r.bottom, dimPaint)
        canvas.drawRect(r.right, r.top, displayRect.right, r.bottom, dimPaint)
        canvas.drawRect(r, borderPaint)
        val radius = 6f * density
        canvas.drawCircle(r.left, r.top, radius, handlePaint)
        canvas.drawCircle(r.right, r.top, radius, handlePaint)
        canvas.drawCircle(r.left, r.bottom, radius, handlePaint)
        canvas.drawCircle(r.right, r.bottom, radius, handlePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val b = bitmap ?: return false
        if (displayRect.isEmpty) updateDisplayRect()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val p = clampToSource(event.x, event.y)
                dragStartX = p[0]
                dragStartY = p[1]
                updateSelection(p[0], p[1], b)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val p = clampToSource(event.x, event.y)
                updateSelection(p[0], p[1], b)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val p = clampToSource(event.x, event.y)
                updateSelection(p[0], p[1], b)
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** 视图坐标 -> 源图像素连续坐标（夹紧到图片显示区域）。 */
    private fun clampToSource(x: Float, y: Float): FloatArray {
        val b = bitmap ?: return floatArrayOf(0f, 0f)
        val clampedX = x.coerceIn(displayRect.left, displayRect.right)
        val clampedY = y.coerceIn(displayRect.top, displayRect.bottom)
        val sx = (clampedX - displayRect.left) / displayRect.width() * b.width
        val sy = (clampedY - displayRect.top) / displayRect.height() * b.height
        return floatArrayOf(sx.coerceIn(0f, b.width.toFloat()), sy.coerceIn(0f, b.height.toFloat()))
    }

    private fun updateSelection(curX: Float, curY: Float, b: Bitmap) {
        val minX = min(dragStartX, curX)
        val maxX = max(dragStartX, curX)
        val minY = min(dragStartY, curY)
        val maxY = max(dragStartY, curY)
        var left = floor(minX).toInt().coerceIn(0, b.width - 1)
        var top = floor(minY).toInt().coerceIn(0, b.height - 1)
        var right = ceil(maxX).toInt().coerceIn(left + 1, b.width)
        var bottom = ceil(maxY).toInt().coerceIn(top + 1, b.height)
        if (right <= left) right = min(b.width, left + 1)
        if (bottom <= top) bottom = min(b.height, top + 1)
        val rect = Rect(left, top, right, bottom)
        if (rect != selection) {
            selection = rect
            onSelectionChanged?.invoke(Rect(rect))
            invalidate()
        }
    }

    private fun sourceToView(rect: Rect): RectF {
        val b = bitmap ?: return RectF()
        val sx = displayRect.width() / b.width
        val sy = displayRect.height() / b.height
        return RectF(
            displayRect.left + rect.left * sx,
            displayRect.top + rect.top * sy,
            displayRect.left + rect.right * sx,
            displayRect.top + rect.bottom * sy,
        )
    }
}
