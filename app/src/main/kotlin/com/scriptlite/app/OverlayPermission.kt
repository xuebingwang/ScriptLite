package com.scriptlite.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * T70 悬浮窗权限引导：统一封装权限检测与系统授权页跳转。
 *
 * - 权限检测统一走 `Settings.canDrawOverlays(context)`；
 * - 跳转使用 `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` 并携带 `package:` URI，
 *   直接落到本应用的悬浮窗权限页；
 * - 任何系统 Activity 缺失/拒绝都不抛出到 UI 层，由调用方展示可读提示。
 */
object OverlayPermission {
    fun canDrawOverlays(context: Context): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun settingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    )

    fun openSettings(context: Context): Boolean {
        val intent = settingsIntent(context)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    /** 页面展示用状态文案（未授权时明确提示需要跳转系统设置授权）。 */
    fun statusText(context: Context): String =
        if (canDrawOverlays(context)) {
            "悬浮窗权限：已授权（运行脚本时显示状态与停止按钮）"
        } else {
            "悬浮窗权限：未授权（请点击“去开启悬浮窗权限”，在系统设置中允许 ScriptLite 显示在其他应用上层）"
        }
}
