package com.qqmusictv.util

import android.content.Context
import android.os.Build
import com.qqmusictv.BuildConfig
import com.qqmusictv.data.NetworkLog
import com.qqmusictv.media.InAppWebServer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 收集诊断信息打成 zip，用于扫码下载 / 分享 bug 反馈。
 * 内容：
 *   crash.log          上次崩溃堆栈（CrashReporter 写）
 *   network.log        最近 500 条 HTTP 请求（NetworkLog）
 *   app.log            InAppWebServer 里的 app 内部日志（最近 300 条）
 *   logcat.txt         `logcat -d` 全量（最近~4000 行，带 -t 限制）
 *   app_info.json      设备信息 / XTune 版本 / 时间戳
 *
 * zip 文件一次性生成后缓存在 cache 目录，后续 /debug.zip HTTP 端点直接返回这个文件。
 * 用户每次点"导出日志"都会重新打一遍。
 */
@Singleton
class DebugLogZipper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val webServer: InAppWebServer,
) {
    private val cacheDir: File get() = File(context.cacheDir, "debug_logs").apply { mkdirs() }

    companion object {
        /** HTTP 端点 /debug.zip 读这个最新文件。 */
        @Volatile var latestZip: File? = null
    }

    /** 打 zip 并返回文件路径。 */
    suspend fun build(): File = withContext(Dispatchers.IO) {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val out = File(cacheDir, "xtune_debug_$ts.zip")
        // 只保留最近 2 份，避免 cacheDir 被占满。
        cacheDir.listFiles()?.filter { it.name.startsWith("xtune_debug_") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(2)?.forEach { it.delete() }

        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            writeString(zos, "app_info.json", appInfoJson())
            writeString(zos, "app.log", webServer.logText())
            writeString(zos, "network.log", NetworkLog.getAll().joinToString("\n"))
            // crash.log 可能不存在（没崩过）
            CrashReporter.lastCrash(context)?.let { writeString(zos, "crash.log", it) }
            writeString(zos, "logcat.txt", collectLogcat())
        }
        latestZip = out
        out
    }

    /** 生成二维码 URL：用户手机扫这个地址就能下载 zip。 */
    suspend fun qrUrl(): String {
        val ep = webServer.endpoint.value
        return "http://${ep.address}:${ep.port}/debug.zip"
    }

    /** logcat 全量。`-t 4000` 限制最多 4000 行，避免 zip 过大。 */
    private fun collectLogcat(): String = try {
        val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "4000"))
        proc.waitFor()
        BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
    } catch (e: Exception) {
        "(无法获取 logcat: ${e.message})"
    }

    private fun appInfoJson(): String {
        val ep = webServer.endpoint.value
        val json = JSONObject().apply {
            put("app_name", context.applicationInfo.loadLabel(context.packageManager).toString())
            put("app_version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            put("build_type", BuildConfig.BUILD_TYPE)
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android_version", Build.VERSION.RELEASE)
            put("sdk_int", Build.VERSION.SDK_INT)
            put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "?")
            put("screen_width", context.resources.displayMetrics.widthPixels)
            put("screen_height", context.resources.displayMetrics.heightPixels)
            put("screen_density", context.resources.displayMetrics.density)
            put("lan_ip", ep.address)
            put("lan_port", ep.port)
            put("timestamp", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        }
        return json.toString(2)
    }

    private fun writeString(zos: ZipOutputStream, name: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        zos.putNextEntry(ZipEntry(name))
        zos.write(bytes)
        zos.closeEntry()
    }
}
