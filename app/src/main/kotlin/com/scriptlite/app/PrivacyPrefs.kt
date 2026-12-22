package com.scriptlite.app

import android.content.Context

/** 首次启动隐私说明的本地确认状态（不上传、不联网）。 */
internal object PrivacyPrefs {
    private const val FILE_NAME = "scriptlite_prefs"
    private const val KEY_PRIVACY_ACCEPTED_V1 = "privacy_accepted_v1"

    fun isAccepted(context: Context): Boolean {
        return context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PRIVACY_ACCEPTED_V1, false)
    }

    fun setAccepted(context: Context) {
        // commit 保证确认后立刻重启/杀进程也不会再次弹出隐私页。
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PRIVACY_ACCEPTED_V1, true)
            .commit()
    }
}
