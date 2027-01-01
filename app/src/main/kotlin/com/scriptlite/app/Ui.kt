package com.scriptlite.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.StateSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** T03 页面框架共用的轻量 UI 工具，仅依赖 Android Framework，不引入额外 UI 依赖库。 */
internal object Palette {
    val background = Color.rgb(245, 247, 251)
    val surface = Color.WHITE
    val surfaceAlt = Color.rgb(248, 250, 252)
    val textPrimary = Color.rgb(24, 32, 48)
    val textSecondary = Color.rgb(92, 102, 119)
    val accent = Color.rgb(47, 111, 237)
    val accentSoft = Color.rgb(232, 239, 254)
    val divider = Color.rgb(226, 231, 240)
    val success = Color.rgb(21, 128, 61)
    val successSoft = Color.rgb(234, 247, 239)
    val warning = Color.rgb(180, 83, 9)
    val warningSoft = Color.rgb(255, 247, 237)
    val warningBorder = Color.rgb(245, 211, 165)
    val danger = Color.rgb(220, 38, 38)
    val dangerSoft = Color.rgb(254, 242, 242)
    val codeBackground = Color.rgb(17, 24, 39)
    val codeText = Color.rgb(226, 232, 240)
    val codeMuted = Color.rgb(148, 163, 184)
}

internal enum class Tone(val foreground: Int, val background: Int) {
    INFO(Palette.accent, Palette.accentSoft),
    SUCCESS(Palette.success, Palette.successSoft),
    WARNING(Palette.warning, Palette.warningSoft),
    DANGER(Palette.danger, Palette.dangerSoft),
    NEUTRAL(Palette.textSecondary, Palette.surfaceAlt),
}

internal enum class ButtonStyle {
    PRIMARY,
    SECONDARY,
    SUBTLE,
    DANGER,
}

internal fun Context.dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

internal fun Context.roundedBackground(
    color: Int,
    radiusDp: Int,
    strokeColor: Int? = null,
    strokeDp: Int = 1,
    oval: Boolean = false,
): GradientDrawable = GradientDrawable().apply {
    shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
    if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
}

internal fun Context.rippleDrawable(content: Drawable, rippleColor: Int = Color.argb(38, 0, 0, 0)): Drawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)

internal fun Context.inputBackground(): Drawable = StateListDrawable().apply {
    addState(
        intArrayOf(android.R.attr.state_focused),
        roundedBackground(Color.WHITE, 12, Palette.accent, 2),
    )
    addState(
        StateSet.WILD_CARD,
        roundedBackground(Color.WHITE, 12, Palette.divider, 1),
    )
}

internal fun Context.iconView(iconRes: Int, sizeDp: Int, color: Int): ImageView = ImageView(this).apply {
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    setImageResource(iconRes)
    setColorFilter(color)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.iconBadge(iconRes: Int, tone: Tone = Tone.INFO, sizeDp: Int = 40): ImageView =
    ImageView(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(9), dp(9), dp(9), dp(9))
        setImageResource(iconRes)
        setColorFilter(tone.foreground)
        background = roundedBackground(tone.background, sizeDp / 2, oval = true)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

internal fun Context.pageTitle(text: String): TextView = TextView(this).apply {
    this.text = text
    textSize = 24f
    setTextColor(Palette.textPrimary)
    typeface = Typeface.DEFAULT_BOLD
}

internal fun Context.sectionTitle(text: String): TextView = TextView(this).apply {
    this.text = text
    textSize = 16f
    setTextColor(Palette.textPrimary)
    typeface = Typeface.DEFAULT_BOLD
}

internal fun Context.bodyText(text: String, secondary: Boolean = false): TextView = TextView(this).apply {
    this.text = text
    textSize = 14f
    setTextColor(if (secondary) Palette.textSecondary else Palette.textPrimary)
    setLineSpacing(dp(3).toFloat(), 1f)
}

internal fun Context.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(16), dp(15), dp(16), dp(15))
    background = roundedBackground(Palette.surface, 16, Palette.divider, 1)
    elevation = dp(1).toFloat()
}

internal fun Context.statusPill(text: String, tone: Tone): TextView = TextView(this).apply {
    this.text = text
    textSize = 12f
    gravity = Gravity.CENTER
    setTextColor(tone.foreground)
    typeface = Typeface.DEFAULT_BOLD
    setPadding(dp(10), dp(4), dp(10), dp(4))
    background = roundedBackground(tone.background, 12)
    maxLines = 2
}

internal fun Context.applyButtonStyle(view: TextView, style: ButtonStyle) {
    val content = when (style) {
        ButtonStyle.PRIMARY -> roundedBackground(Palette.accent, 12)
        ButtonStyle.SECONDARY -> roundedBackground(Color.WHITE, 12, Palette.divider, 1)
        ButtonStyle.SUBTLE -> roundedBackground(Color.TRANSPARENT, 10)
        ButtonStyle.DANGER -> roundedBackground(Palette.dangerSoft, 12, Color.argb(60, 220, 38, 38), 1)
    }
    view.background = rippleDrawable(
        content,
        when (style) {
            ButtonStyle.PRIMARY -> Color.argb(56, 255, 255, 255)
            ButtonStyle.SUBTLE -> Color.argb(30, 47, 111, 237)
            ButtonStyle.DANGER -> Color.argb(30, 220, 38, 38)
            ButtonStyle.SECONDARY -> Color.argb(26, 47, 111, 237)
        },
    )
    view.setTextColor(
        when (style) {
            ButtonStyle.PRIMARY -> Color.WHITE
            ButtonStyle.SUBTLE -> Palette.accent
            ButtonStyle.DANGER -> Palette.danger
            ButtonStyle.SECONDARY -> Palette.textPrimary
        },
    )
}

internal fun Context.applyPillStyle(view: TextView, text: String, tone: Tone) {
    view.text = text
    view.setTextColor(tone.foreground)
    view.background = roundedBackground(tone.background, 12)
}

internal fun Context.styledButton(
    text: String,
    style: ButtonStyle,
    onClick: () -> Unit,
): TextView = TextView(this).apply {
    this.text = text
    textSize = 15f
    gravity = Gravity.CENTER
    setPadding(dp(12), dp(12), dp(12), dp(12))
    minHeight = dp(48)
    typeface = Typeface.DEFAULT_BOLD
    isClickable = true
    isFocusable = true
    applyButtonStyle(this, style)
    setOnClickListener { onClick() }
}

internal fun Context.horizontalButton(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
): TextView = styledButton(text, if (primary) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY, onClick)

internal fun Context.compactButton(
    text: String,
    style: ButtonStyle,
    onClick: () -> Unit,
): TextView = styledButton(text, style, onClick).apply {
    textSize = 13f
    minHeight = dp(40)
    setPadding(dp(10), dp(8), dp(10), dp(8))
}

internal fun Context.buttonRow(vararg buttons: View): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    buttons.forEachIndexed { index, button ->
        val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        if (index > 0) params.marginStart = dp(10)
        addView(button, params)
    }
}

internal fun Context.cardHeader(
    title: String,
    iconRes: Int,
    tone: Tone = Tone.INFO,
    trailing: View? = null,
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    addView(iconBadge(iconRes, tone))
    addView(
        sectionTitle(title).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(10), 0, 0, 0)
        },
    )
    if (trailing != null) {
        addView(trailing, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(8) })
    }
}

internal fun Context.applyNoticeStyle(view: TextView, text: String, tone: Tone = Tone.WARNING) {
    view.text = text
    view.setTextColor(tone.foreground)
    view.background = roundedBackground(
        tone.background,
        12,
        when (tone) {
            Tone.WARNING -> Palette.warningBorder
            Tone.DANGER -> Color.argb(70, 220, 38, 38)
            Tone.SUCCESS -> Color.argb(70, 21, 128, 61)
            else -> null
        },
        1,
    )
}

internal fun Context.noticeBanner(text: String, tone: Tone = Tone.WARNING): TextView = bodyText(text).apply {
    textSize = 13f
    setPadding(dp(12), dp(10), dp(12), dp(10))
    applyNoticeStyle(this, text, tone)
}

internal fun Context.backButton(
    onClick: () -> Unit,
    id: Int? = null,
    contentDescription: String = "返回按钮",
): TextView = TextView(this).apply {
    this.text = "返回"
    this.contentDescription = contentDescription
    if (id != null) this.id = id
    textSize = 14f
    gravity = Gravity.CENTER_VERTICAL
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(Palette.accent)
    setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_arrow_back, 0, 0, 0)
    compoundDrawablePadding = dp(4)
    compoundDrawableTintList = ColorStateList.valueOf(Palette.accent)
    setPadding(dp(10), dp(8), dp(12), dp(8))
    minHeight = dp(48)
    isClickable = true
    isFocusable = true
    background = rippleDrawable(roundedBackground(Palette.accentSoft, 12), Color.argb(30, 47, 111, 237))
    setOnClickListener { onClick() }
}

internal fun Context.pageHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backId: Int? = null,
    backContentDescription: String = "返回按钮",
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    if (onBack != null) {
        val titleRow = LinearLayout(this@pageHeader).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(backButton(onBack, backId, backContentDescription))
        titleRow.addView(
            pageTitle(title).apply {
                textSize = 20f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(dp(10), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        addView(titleRow)
    } else {
        addView(pageTitle(title))
    }
    if (!subtitle.isNullOrBlank()) {
        addView(
            bodyText(subtitle, secondary = true).apply {
                setPadding(0, dp(6), 0, 0)
            },
        )
    }
}

internal fun Context.permissionRow(name: String, detail: String, status: String): View {
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(7), 0, dp(7))
        addView(bodyText(name).apply { typeface = Typeface.DEFAULT_BOLD })
        addView(bodyText(detail, secondary = true).apply {
            setPadding(0, dp(2), 0, 0)
        })
        addView(bodyText(status).apply {
            textSize = 13f
            setPadding(0, dp(4), 0, 0)
            setTextColor(if (status.startsWith("已声明")) Palette.accent else Palette.textSecondary)
        })
    }
}

/** 可点击的列表行卡片：标题 + 副标题，用于本地文件列表。 */
internal fun Context.listRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(16), dp(14), dp(16), dp(14))
    isClickable = true
    isFocusable = true
    background = rippleDrawable(
        roundedBackground(Palette.surface, 16, Palette.divider, 1),
        Color.argb(24, 47, 111, 237),
    )
    elevation = dp(1).toFloat()
    addView(TextView(this@listRow).apply {
        text = title
        textSize = 15f
        setTextColor(Palette.textPrimary)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    })
    addView(TextView(this@listRow).apply {
        text = subtitle
        textSize = 12f
        setTextColor(Palette.textSecondary)
        setPadding(0, dp(4), 0, 0)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    })
    setOnClickListener { onClick() }
}

/** 带缩略图的列表行卡片：缩略图 + 标题 + 副标题 + 可选操作按钮，用于模板文件列表。 */
internal fun Context.mediaRow(
    title: String,
    subtitle: String,
    thumbnail: Bitmap?,
    onClick: () -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    setPadding(dp(14), dp(12), dp(14), dp(12))
    background = roundedBackground(Palette.surface, 16, Palette.divider, 1)
    elevation = dp(1).toFloat()
    addView(ImageView(this@mediaRow).apply {
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = roundedBackground(Palette.surfaceAlt, 10, Palette.divider, 1)
        clipToOutline = true
        if (thumbnail != null) {
            setImageBitmap(thumbnail)
        } else {
            setImageResource(R.drawable.ic_image)
            setColorFilter(Palette.accent)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
    })
    addView(LinearLayout(this@mediaRow).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(dp(12), 0, dp(8), 0)
        isClickable = true
        isFocusable = true
        addView(TextView(this@mediaRow).apply {
            text = title
            textSize = 15f
            setTextColor(Palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(TextView(this@mediaRow).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Palette.textSecondary)
            setPadding(0, dp(4), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        setOnClickListener { onClick() }
    })
    if (actionLabel != null && onAction != null) {
        addView(compactButton(actionLabel, ButtonStyle.DANGER, onAction))
    }
}

/** 空态卡片：标题 + 说明 + 可选操作按钮。 */
internal fun Context.emptyCard(
    title: String,
    detail: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
): LinearLayout = card().apply {
    val header = LinearLayout(this@emptyCard).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    header.addView(iconBadge(R.drawable.ic_script_file, Tone.INFO, 36))
    header.addView(
        sectionTitle(title).apply {
            setPadding(dp(10), 0, 0, 0)
        },
    )
    addView(header)
    addView(View(this@emptyCard).apply { layoutParams = LinearLayout.LayoutParams(1, dp(10)) })
    addView(bodyText(detail, secondary = true))
    if (actionLabel != null && onAction != null) {
        addView(View(this@emptyCard).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) })
        addView(horizontalButton(actionLabel, primary = true, onClick = onAction))
    }
}

internal fun Context.codeBadge(label: String): TextView = TextView(this).apply {
    text = label
    textSize = 12f
    gravity = Gravity.CENTER
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(Palette.accent)
    background = roundedBackground(Palette.accentSoft, 10)
    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** 垂直列表容器（行之间留 10dp 间距）。 */
internal fun Context.listContainer(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
}

/** 向列表容器追加一行并补间距。 */
internal fun LinearLayout.addRow(row: View, spacingDp: Int = 10) {
    val params = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    )
    if (childCount > 0) {
        params.topMargin = resources.displayMetrics.let { (spacingDp * it.density).toInt() }
    }
    addView(row, params)
}

internal fun Context.vSpace(heightDp: Int): View = View(this).apply {
    layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
}

internal fun Context.verticalPage(vararg children: View): LinearLayout {
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(24))
        setBackgroundColor(Palette.background)
        children.forEach { child ->
            addView(child)
            addView(View(this@verticalPage).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) })
        }
    }
}

internal fun Context.clipRounded(view: View, radiusDp: Int) {
    val radius = dp(radiusDp).toFloat()
    view.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }
    view.clipToOutline = true
}

/** 透明图片缩略图背后的浅色棋盘格背景。 */
internal class CheckerboardDrawable(private val density: Float) : Drawable() {
    private val lightPaint = Paint().apply { color = Color.rgb(248, 250, 252) }
    private val darkPaint = Paint().apply { color = Color.rgb(235, 239, 246) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.divider
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val path = Path()
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val radius = 10f * density
        rect.set(b)
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(path)
        canvas.drawRect(rect, lightPaint)
        val tile = (6f * density).coerceAtLeast(2f)
        var y = b.top.toFloat()
        var row = 0
        while (y < b.bottom) {
            var x = b.left.toFloat() + if (row % 2 == 0) 0f else tile
            while (x < b.right) {
                canvas.drawRect(x, y, minOf(x + tile, b.right.toFloat()), minOf(y + tile, b.bottom.toFloat()), darkPaint)
                x += tile * 2f
            }
            y += tile
            row++
        }
        canvas.restoreToCount(save)
        rect.set(
            b.left + 0.5f * density,
            b.top + 0.5f * density,
            b.right - 0.5f * density,
            b.bottom - 0.5f * density,
        )
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.drawPath(path, borderPaint)
    }

    override fun setAlpha(alpha: Int) {
        lightPaint.alpha = alpha
        darkPaint.alpha = alpha
        borderPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        lightPaint.colorFilter = colorFilter
        darkPaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
