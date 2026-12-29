package com.scriptlite.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** T03 页面框架共用的轻量 UI 工具，仅依赖 Android Framework，不引入额外 UI 依赖库。 */
internal object Palette {
    val background = Color.rgb(245, 247, 251)
    val surface = Color.WHITE
    val textPrimary = Color.rgb(24, 32, 48)
    val textSecondary = Color.rgb(88, 98, 118)
    val accent = Color.rgb(47, 111, 237)
    val accentSoft = Color.rgb(232, 239, 254)
    val divider = Color.rgb(226, 231, 240)
    val warning = Color.rgb(180, 83, 9)
    val warningSoft = Color.rgb(255, 247, 237)
}

internal fun Context.dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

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
    setPadding(dp(16), dp(16), dp(16), dp(16))
    background = GradientDrawable().apply {
        setColor(Palette.surface)
        cornerRadius = dp(14).toFloat()
        setStroke(dp(1), Palette.divider)
    }
}

internal fun Context.horizontalButton(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
): TextView = TextView(this).apply {
    this.text = text
    textSize = 15f
    gravity = Gravity.CENTER
    setPadding(dp(12), dp(12), dp(12), dp(12))
    setTextColor(if (primary) Color.WHITE else Palette.textPrimary)
    typeface = Typeface.DEFAULT_BOLD
    isClickable = true
    isFocusable = true
    background = GradientDrawable().apply {
        setColor(if (primary) Palette.accent else Color.WHITE)
        cornerRadius = dp(10).toFloat()
        if (!primary) setStroke(dp(1), Palette.divider)
    }
    setOnClickListener { onClick() }
}

internal fun Context.permissionRow(name: String, detail: String, status: String): View {
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(bodyText(name).apply { typeface = Typeface.DEFAULT_BOLD })
        addView(bodyText(detail, secondary = true).apply {
            setPadding(0, dp(2), 0, 0)
        })
        addView(bodyText(status, secondary = true).apply {
            setPadding(0, dp(2), 0, 0)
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
    background = GradientDrawable().apply {
        setColor(Palette.surface)
        cornerRadius = dp(12).toFloat()
        setStroke(dp(1), Palette.divider)
    }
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
    background = GradientDrawable().apply {
        setColor(Palette.surface)
        cornerRadius = dp(12).toFloat()
        setStroke(dp(1), Palette.divider)
    }
    addView(ImageView(this@mediaRow).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        scaleType = ImageView.ScaleType.CENTER_CROP
        if (thumbnail != null) {
            setImageBitmap(thumbnail)
        } else {
            setBackgroundColor(Palette.accentSoft)
        }
    })
    addView(LinearLayout(this@mediaRow).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(dp(12), 0, 0, 0)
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
        addView(horizontalButton(actionLabel, primary = false, onClick = onAction).apply {
            textSize = 13f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(8) }
        })
    }
}

/** 空态卡片：标题 + 说明 + 可选操作按钮。 */
internal fun Context.emptyCard(
    title: String,
    detail: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
): LinearLayout = card().apply {
    addView(sectionTitle(title))
    addView(View(this@emptyCard).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) })
    addView(bodyText(detail, secondary = true))
    if (actionLabel != null && onAction != null) {
        addView(View(this@emptyCard).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) })
        addView(horizontalButton(actionLabel, primary = false, onClick = onAction))
    }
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

internal fun Context.verticalPage(vararg children: View): LinearLayout {
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(20))
        setBackgroundColor(Palette.background)
        children.forEach { child ->
            addView(child)
            addView(View(this@verticalPage).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) })
        }
    }
}
