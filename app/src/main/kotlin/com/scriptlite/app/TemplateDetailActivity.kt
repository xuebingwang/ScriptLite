package com.scriptlite.app

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File

/**
 * Phase-L 模板详情：预览本地模板图片，并进入 T29 应用内单矩形裁剪页。
 */
class TemplateDetailActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "template_path"
        private const val PREVIEW_MAX_DIM = 1080
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val file = intent.getStringExtra(EXTRA_PATH)?.let { File(it) }
        if (file == null || !file.isFile || !LocalLibrary.isUnderRoots(this, file)) {
            buildMessage("模板文件无效或不在本地模板目录内")
            return
        }
        buildUi(file)
    }

    private fun realScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun buildMessage(message: String) {
        setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                setBackgroundColor(Palette.background)
                addView(
                    verticalPage(
                        pageHeader(
                            title = "模板详情",
                            onBack = { finish() },
                            backContentDescription = "返回按钮",
                        ),
                        emptyCard(title = "无法打开模板", detail = message),
                    ),
                )
            },
        )
    }

    private fun buildUi(file: File) {
        val page = verticalPage()

        page.addView(
            pageHeader(
                title = file.name,
                onBack = { finish() },
                backContentDescription = "返回按钮",
            ),
        )
        page.addView(vSpace(12))

        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            BitmapFactory.decodeFile(file.absolutePath, this)
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, PREVIEW_MAX_DIM, PREVIEW_MAX_DIM)
        }
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()

        page.addView(
            card().apply {
                addView(sectionTitle("预览"))
                addView(View(this@TemplateDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
                if (bitmap != null) {
                    addView(
                        bodyText("${bitmap.width} × ${bitmap.height}", secondary = true).apply {
                            textSize = 12f
                        },
                    )
                    addView(
                        ImageView(this@TemplateDetailActivity).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                dp(300),
                            ).apply { topMargin = dp(8) }
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            setPadding(dp(10), dp(10), dp(10), dp(10))
                            background = CheckerboardDrawable(resources.displayMetrics.density)
                            clipRounded(this, 12)
                            setImageBitmap(bitmap)
                        },
                    )
                } else {
                    addView(bodyText("无法解码该图片", secondary = true))
                }
            },
        )
        page.addView(vSpace(12))

        val (screenWidth, screenHeight) = realScreenSize()
        val templateOversize = bounds.outWidth > screenWidth || bounds.outHeight > screenHeight
        page.addView(
            card().apply {
                addView(sectionTitle("分辨率提示"))
                addView(View(this@TemplateDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
                addView(
                    bodyText(
                        "模板尺寸：${bounds.outWidth} × ${bounds.outHeight}；当前设备屏幕：${screenWidth} × ${screenHeight}",
                        secondary = true,
                    ).apply {
                        textSize = 13f
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = roundedBackground(Palette.surfaceAlt, 10, Palette.divider, 1)
                    },
                )
                if (templateOversize) {
                    addView(View(this@TemplateDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
                    addView(
                        bodyText(
                            "模板尺寸超过当前设备屏幕，无法匹配；请按当前设备分辨率重新裁剪或导入同分辨率 PNG。",
                        ).apply {
                            textSize = 13f
                            setTextColor(Palette.warning)
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            background = roundedBackground(Palette.warningSoft, 10, Palette.warningBorder, 1)
                        },
                    )
                } else {
                    addView(View(this@TemplateDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(6)) })
                    addView(
                        bodyText(
                            "MVP 仅保证与当前设备同分辨率截图裁剪/导入的模板匹配；跨分辨率模板不保证命中，请在本机重新裁剪或导入同分辨率 PNG。",
                            secondary = true,
                        ).apply { textSize = 13f },
                    )
                }
            },
        )
        page.addView(vSpace(12))

        page.addView(
            card().apply {
                addView(sectionTitle("文件信息"))
                addView(View(this@TemplateDetailActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
                addView(bodyText("路径：${file.absolutePath}", secondary = true).apply { textSize = 12f })
                addView(bodyText("大小：${LocalLibrary.formatSize(file.length())}", secondary = true).apply {
                    textSize = 13f
                    setPadding(0, dp(4), 0, 0)
                })
                addView(bodyText("修改时间：${LocalLibrary.formatTime(file.lastModified())}", secondary = true).apply {
                    textSize = 13f
                    setPadding(0, dp(4), 0, 0)
                })
            },
        )

        val cropButton = styledButton("裁剪模板", ButtonStyle.PRIMARY) {
            startActivity(
                Intent(this, TemplateCropActivity::class.java)
                    .putExtra(TemplateCropActivity.EXTRA_PATH, file.absolutePath),
            )
        }
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.surface)
            setPadding(dp(20), dp(10), dp(20), dp(14))
            addView(cropButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.background)
            addView(
                ScrollView(this@TemplateDetailActivity).apply {
                    isFillViewport = true
                    setBackgroundColor(Palette.background)
                    addView(page)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
            addView(View(this@TemplateDetailActivity).apply {
                setBackgroundColor(Palette.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
            addView(bottomBar)
        }
        setContentView(root)
    }

    private fun sampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= reqWidth && height / (sample * 2) >= reqHeight) {
            sample *= 2
        }
        return sample
    }
}
