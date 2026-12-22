package com.scriptlite.spike.quickjs

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SpikeCase(
    val id: String,
    val name: String,
    val passed: Boolean,
    val result: String,
    val exceptionType: String = "—",
    val elapsedMs: Double? = null,
    val returnValue: String = "—",
    val note: String = "",
)

data class SpikeReport(
    val available: Boolean,
    val device: String,
    val androidSdk: Int,
    val abi: String,
    val libraryVersion: String,
    val quickJsVersion: String,
    val passed: Boolean,
    val cases: List<SpikeCase>,
    val note: String = "",
) {
    fun toJson(): String {
        val root = JSONObject()
        root.put("available", available)
        root.put("device", device)
        root.put("androidSdk", androidSdk)
        root.put("abi", abi)
        root.put("libraryVersion", libraryVersion)
        root.put("quickJsVersion", quickJsVersion)
        root.put("passed", passed)
        root.put("note", note)
        root.put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
        root.put(
            "cases",
            JSONArray().apply {
                cases.forEach { c ->
                    put(
                        JSONObject().apply {
                            put("id", c.id)
                            put("name", c.name)
                            put("passed", c.passed)
                            put("result", c.result)
                            put("exceptionType", c.exceptionType)
                            c.elapsedMs?.let { put("elapsedMs", it) } ?: put("elapsedMs", JSONObject.NULL)
                            put("returnValue", c.returnValue)
                            put("note", c.note)
                        }
                    )
                }
            },
        )
        return root.toString(2)
    }

    fun toText(): String = buildString {
        appendLine("QuickJS Spike 1")
        appendLine("device: $device (API $androidSdk, $abi)")
        appendLine("quickjs-kt: $libraryVersion, QuickJS: $quickJsVersion")
        appendLine("passed: $passed")
        if (note.isNotBlank()) appendLine(note)
        appendLine()
        cases.forEach { c ->
            val elapsed = c.elapsedMs?.let { " (${"%.1f".format(Locale.US, it)} ms)" } ?: ""
            appendLine("[${if (c.passed) "PASS" else "FAIL"}] ${c.name}$elapsed")
            appendLine("  result=${c.result}; exception=${c.exceptionType}; return=${c.returnValue}")
            if (c.note.isNotBlank()) appendLine("  note=${c.note}")
        }
    }
}

fun SpikeReport.writeToDisk(context: Context): File {
    val dir = context.getExternalFilesDir(null) ?: context.filesDir
    val file = File(dir, "spike-quickjs-result.json")
    file.writeText(toJson() + "\n")
    return file
}
