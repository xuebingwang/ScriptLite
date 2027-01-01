package com.scriptlite.app

import android.app.Activity
import android.app.Fragment
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * T03 基础页面框架：首页 / 脚本 / 模板 / 关于 四个页面 + 底部导航。
 *
 * 使用 Android Framework 的 Fragment/View，不引入额外 UI 依赖库。
 * 首次启动前先经过 T02 隐私说明页（见 [PrivacyActivity]）。
 */
class MainActivity : Activity() {

    companion object {
        const val TAB_HOME = 0
        const val TAB_SCRIPTS = 1
        const val TAB_TEMPLATES = 2
        const val TAB_ABOUT = 3
        private const val KEY_CURRENT_TAB = "current_tab"

        /** 底部四页导航标签（阶段 B 自检页仅核对导航未被改动）。 */
        val TAB_LABELS = listOf("首页", "脚本", "模板", "关于")
        private val TAB_ICONS = listOf(
            R.drawable.ic_nav_home,
            R.drawable.ic_nav_script,
            R.drawable.ic_nav_template,
            R.drawable.ic_nav_about,
        )
    }

    private var currentTab = TAB_HOME
    private lateinit var tabViews: List<TextView>
    private lateinit var tabIcons: MutableList<ImageView>
    private lateinit var tabItems: MutableList<LinearLayout>
    private lateinit var contentContainer: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // T02：首次启动先展示隐私说明，确认前不进入主界面。
        if (!PrivacyPrefs.isAccepted(this)) {
            startActivity(
                Intent(this, PrivacyActivity::class.java)
                    .putExtra(PrivacyActivity.EXTRA_FIRST_LAUNCH, true),
            )
            finish()
            return
        }

        // 首次进入主界面时写入内置示例脚本/模板（不覆盖已有文件）
        SampleLibrary.seedIfNeeded(this)

        contentContainer = FrameLayout(this).apply {
            id = R.id.content_container
            setBackgroundColor(Palette.background)
        }

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Palette.surface)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(68),
            )
        }
        tabIcons = ArrayList()
        tabItems = ArrayList()
        tabViews = TAB_LABELS.mapIndexed { index, label ->
            val icon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setImageResource(TAB_ICONS[index])
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val text = TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
                isClickable = true
                isFocusable = true
                setOnClickListener { switchTab(index) }
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setOnClickListener { switchTab(index) }
                addView(icon)
                addView(text)
            }
            bottomBar.addView(
                item,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = dp(3)
                    marginEnd = dp(3)
                },
            )
            tabIcons.add(icon)
            tabItems.add(item)
            text
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.background)
            addView(contentContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(View(this@MainActivity).apply {
                setBackgroundColor(Palette.divider)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
            addView(bottomBar)
        }
        setContentView(root)

        val restoredTab = savedInstanceState?.getInt(KEY_CURRENT_TAB, TAB_HOME) ?: TAB_HOME
        if (savedInstanceState == null) {
            switchTab(restoredTab)
        } else {
            currentTab = restoredTab
            updateTabStyles()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_CURRENT_TAB, currentTab)
    }

    /** 供各页面 Fragment 调用，切换底部导航页。 */
    fun switchTab(index: Int) {
        if (index !in TAB_LABELS.indices) return
        val fragment: Fragment = when (index) {
            TAB_SCRIPTS -> ScriptListFragment()
            TAB_TEMPLATES -> TemplateListFragment()
            TAB_ABOUT -> AboutFragment()
            else -> HomeFragment()
        }
        currentTab = index
        fragmentManager.beginTransaction()
            .replace(R.id.content_container, fragment)
            .commitAllowingStateLoss()
        updateTabStyles()
    }

    private fun updateTabStyles() {
        tabViews.forEachIndexed { index, view ->
            val selected = index == currentTab
            val color = if (selected) Palette.accent else Palette.textSecondary
            view.setTextColor(color)
            view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            view.isSelected = selected
            tabIcons[index].setColorFilter(color)
            tabItems[index].background = rippleDrawable(
                roundedBackground(
                    if (selected) Palette.accentSoft else Color.TRANSPARENT,
                    14,
                ),
                Color.argb(24, 47, 111, 237),
            )
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (currentTab != TAB_HOME) {
            switchTab(TAB_HOME)
        } else {
            super.onBackPressed()
        }
    }
}
