package com.scriptlite.spike.quickjs

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Spike 1 可运行 demo：启动后自动在后台线程跑完全部用例，
 * 结果同时显示在界面、写入 logcat，并保存到应用外部私有目录的 JSON 文件。
 */
class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (20 * resources.displayMetrics.density).toInt()
        output = TextView(this).apply {
            text = "Spike QuickJS 运行中…（quickjs-kt ${SpikeEngine.LIBRARY_VERSION}）"
            textSize = 13f
            setTextColor(Color.rgb(24, 32, 48))
            setTextIsSelectable(true)
            setPadding(padding, padding, padding, padding)
        }
        setContentView(ScrollView(this).apply { addView(output) })

        if (!SpikeEngine.AVAILABLE) {
            output.text = "baseline 对照包：不包含 QuickJS。\n仅用于测量引入 quickjs-kt 前后的 APK 体积差。"
            Log.i(TAG, "SPIKE_QJS_BASELINE")
            return
        }

        scope.launch {
            val report = try {
                SpikeEngine.run(applicationContext)
            } catch (t: Throwable) {
                output.text = "Spike 运行崩溃：${t::class.java.name}: ${t.message}"
                Log.e(TAG, "SPIKE_QJS_CRASH", t)
                return@launch
            }
            val file = runCatching { report.writeToDisk(applicationContext) }.getOrElse {
                Log.e(TAG, "写结果文件失败", it)
                null
            }
            val text = report.toText() + "\n结果文件: ${file?.absolutePath ?: "写入失败"}"
            output.text = text
            Log.i(TAG, report.toJson())
            Log.i(TAG, "SPIKE_QJS_DONE passed=${report.passed} file=${file?.absolutePath}")
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SpikeQuickJS"
    }
}
