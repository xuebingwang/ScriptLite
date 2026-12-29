package com.scriptlite.editor

import android.content.Context

/** T61：加载内置 WebView 编辑器 HTML（随 `feature-editor` AAR 资产合并进 `:app`）。 */
object EditorAssets {
    const val EDITOR_ASSET = "editor.html"

    fun load(context: Context): String =
        context.assets.open(EDITOR_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
}
