package com.example.myapplication.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.myapplication.BuildConfig
import com.example.myapplication.data.*
import java.io.File
import kotlinx.coroutines.*

internal class Updates {
    var releases by mutableStateOf<AppReleasesResponse?>(null)
    var prompt by mutableStateOf<AppReleaseInfo?>(null)
    var busy by mutableStateOf(false)
    var status by mutableStateOf("正在读取云端版本…")
    var last: Long? = null
    var dismissed: Int? = null
    lateinit var check: (Boolean) -> Unit
}

internal val LocalUpdates = compositionLocalOf<Updates?> { null }
private val current = BuildConfig.VERSION_CODE

@Composable
internal fun updateSession(repo: RemoteLedgerRepository, onExpired: () -> Unit = {}): Updates {
    val state = remember { Updates() }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dir = File(LocalContext.current.cacheDir, "updates")
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            dir.listFiles()?.filter { it.extension == "apk" && (it.nameWithoutExtension.substringBefore('-')
                .toIntOrNull() ?: Int.MAX_VALUE) <= current }?.forEach { it.delete() }
        }
    }
    DisposableEffect(lifecycle) {
        state.check = { manual ->
            val now = SystemClock.elapsedRealtime()
            if (!state.busy && state.prompt == null && (manual || state.last?.let { now - it >= 1800000 } != false)) {
                state.busy = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) { repo.appReleases() }
                        state.last = SystemClock.elapsedRealtime()
                        state.releases = result
                        val release = result.latest
                        state.status = when {
                            release == null -> "云端暂无发布"
                            !release.newer(current) -> "云端 ${release.version} · 已是最新版本"
                            !release.apkAvailable -> "云端 ${release.version} · 暂无安装包"
                            else -> "云端 ${release.version} · 可更新"
                        }
                        if (release != null && release.newer(current) && release.apkAvailable &&
                            (manual || release.required(current) || state.dismissed != release.versionCode)) {
                            state.prompt = release
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: LedgerHttpException) {
                        if (e.status == 401) {
                            state.prompt = null
                            onExpired()
                        } else {
                            state.status = "检查更新失败，请稍后重试"
                        }
                    } catch (_: Exception) {
                        state.status = "检查更新失败，请稍后重试"
                    } finally {
                        state.busy = false
                    }
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state.check(false)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    state.prompt?.let { release ->
        UpdateDialog(repo, dir, release, onExpired = {
            state.prompt = null
            onExpired()
        }) {
            state.dismissed = release.versionCode
            state.prompt = null
        }
    }
    return state
}

@Composable
internal fun UpdateCard(state: Updates) {
    var expanded by remember { mutableStateOf(false) }
    LedgerCard {
        SectionTitle("版本与更新")
        Meta("当前版本 v${BuildConfig.VERSION_NAME} ($current)")
        Meta(state.status)
        LedgerTextButton(enabled = !state.busy, onClick = { state.check(true) }) {
            ActionLabel(if (state.busy) "检查中…" else "检查更新", androidx.compose.material3.LocalTextStyle.current)
        }
        LedgerTextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起历史更新记录" else "历史更新记录")
        }
        if (expanded) {
            val history = state.releases?.history.orEmpty()
            if (history.isEmpty()) Meta("暂无记录")
            history.forEach {
                HorizontalDivider()
                Text("${it.version} · ${it.releasedAt.take(10)}")
                Meta(it.notes)
            }
        }
    }
}

private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1048576.0)

@Composable
private fun UpdateDialog(
    repo: RemoteLedgerRepository, dir: File, release: AppReleaseInfo,
    onExpired: () -> Unit, close: () -> Unit
) {
    val context = LocalContext.current
    val required = release.required(current)
    val scope = rememberCoroutineScope()
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableLongStateOf(0) }
    var verified by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf("") }
    fun allowed() = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()
    var permission by remember { mutableStateOf(false) }
    fun install(file: File) {
        try {
            permission = !allowed()
            if (permission) return
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            verified = null
            error = "无法打开安装程序，请重新下载或检查系统设置"
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && permission && allowed()) verified?.let(::install)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun start() {
        error = ""
        verified?.let { file ->
            if (allowed()) install(file)
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            } catch (_: Exception) {
                error = "请从系统设置手动允许维序安装未知应用"
            }
            return
        }
        downloading = true
        progress = 0
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    dir.listFiles()?.filter { it.extension == "apk" && it.name.startsWith("${release.versionCode}-") }?.forEach { it.delete() }
                    val target = File.createTempFile("${release.versionCode}-", ".apk", dir)
                    try {
                        val job = coroutineContext.job
                        var lastUiUpdate = 0L
                        repo.downloadApk(release.version, target, release.apkSha256) { bytes, _ ->
                            job.ensureActive()
                            val nowMs = SystemClock.elapsedRealtime()
                            if (nowMs - lastUiUpdate >= 100L) {
                                lastUiUpdate = nowMs
                                scope.launch(Dispatchers.Main.immediate) { progress = bytes }
                            }
                        }
                        scope.launch(Dispatchers.Main.immediate) { progress = target.length() }
                        target
                    } catch (e: Throwable) {
                        target.delete()
                        throw e
                    }
                }
                verified = file
                install(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LedgerHttpException) {
                if (e.status == 401) {
                    onExpired()
                } else {
                    error = e.message.orEmpty().ifBlank { "下载失败，请检查网络和存储空间后重试" }
                }
            } catch (e: Exception) {
                error = if (e is IllegalStateException) e.message.orEmpty() else "下载失败，请检查网络和存储空间后重试"
            } finally {
                downloading = false
            }
        }
    }
    AlertDialog(
        modifier = bentoDialogRim(),
        containerColor = bentoDialogSurface(),
        properties = DialogProperties(dismissOnBackPress = !required, dismissOnClickOutside = !required),
        onDismissRequest = { if (!required) close() },
        title = { Text("更新至 ${release.version}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Meta("${release.releasedAt.take(10)} · ${mb(release.apkSize)}")
                if (required) Text("此版本需要升级后才能继续使用。")
                Text(release.notes, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
                if (downloading) {
                    if (release.apkSize > 0) {
                        val fraction = (progress.toFloat() / release.apkSize).coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { fraction })
                        Meta("${(fraction * 100).toInt()}% · ${mb(progress)}")
                    } else {
                        LinearProgressIndicator()
                        Meta("已下载 ${mb(progress)}")
                    }
                }
                if (permission) Text("请在系统“安装未知应用”设置中允许维序安装应用，返回后将继续安装。")
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { if (!required) TextButton(onClick = close) { Text("稍后再说") } },
        confirmButton = {
            TextButton(enabled = !downloading, onClick = ::start) {
                Text(when {
                    permission -> "前往设置"
                    verified != null -> "继续安装"
                    downloading -> "下载中…"
                    else -> "立即更新"
                })
            }
        }
    )
}
