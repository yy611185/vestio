package com.example.myapplication.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.*
import com.example.myapplication.ui.theme.MyApplicationTheme
import java.net.URI
import com.example.myapplication.BuildConfig
import kotlinx.coroutines.launch

private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

internal fun resolveInitialServerAddress(saved: String?, online: Boolean, configured: String, debug: Boolean): String {
    val preset = configured.trim().trimEnd('/')
    val stored = saved?.trim()?.trimEnd('/').orEmpty()
    if (preset.isNotEmpty() && (stored.isEmpty() || (!online && stored == HttpLedgerApiTransport.EMULATOR_ADDRESS))) {
        return preset
    }
    if (stored.isNotEmpty()) return stored
    return if (debug) HttpLedgerApiTransport.EMULATOR_ADDRESS else ""
}

internal fun shouldPromptInitialConnection(configured: String, online: Boolean, demoChosen: Boolean): Boolean =
    configured.isNotBlank() && !online && !demoChosen

@Composable
fun ConnectedLedgerApp(demo: DemoLedgerRepository) {
    val prefs = LocalContext.current.getSharedPreferences("ledger_connection", 0)
    val initialOnline = remember { prefs.getBoolean("online", false) }
    var address by remember {
        mutableStateOf(resolveInitialServerAddress(
            prefs.getString("address", null), initialOnline, BuildConfig.DEFAULT_SERVER_URL, BuildConfig.DEBUG
        ))
    }
    var username by remember { mutableStateOf(prefs.getString("username", "").orEmpty()) }
    var token by remember { mutableStateOf(SessionVault.load(prefs, address)) }
    var online by remember { mutableStateOf(initialOnline) }
    var showConnection by rememberSaveable {
        mutableStateOf(shouldPromptInitialConnection(
            BuildConfig.DEFAULT_SERVER_URL, initialOnline, prefs.getBoolean("demo_chosen", false)
        ))
    }
    var sessionNotice by rememberSaveable { mutableStateOf<String?>(null) }

    val logout = rememberLedgerOperation()
    val scope = rememberCoroutineScope()
    var logoutError by remember { mutableStateOf<String?>(null) }
    val repository = remember(online, address, token, demo) {
        val session = token
        if (online && session != null) RemoteLedgerRepository(LedgerApi(HttpLedgerApiTransport(address, session))) else demo
    }
    val active = online && token != null
    if (!online || active) key(if (active) address to username else "demo") {
        LedgerApp(repository, if (active) "在线实连" else "离线演示",
            sessionKey = if (active) "$address|$username" else "demo",
            onConnection = { logoutError = null; showConnection = true },
            onExpired = { notice ->
                prefs.edit().remove("token").remove("sealed_session").apply()
                token = null
                sessionNotice = notice ?: "登录已失效，请重新登录。"
                showConnection = true
            })
    }
    if (showConnection || (online && !active)) {
        val dark = LocalContext.current.getSharedPreferences("ledger_display", 0).getBoolean("dark", false)
        MyApplicationTheme(darkTheme = dark) {
            ConnectionDialog(address, username, active, online && !active, sessionNotice,
                onDismiss = { logoutError = null; showConnection = false },
                loggingOut = logout.busy, logoutError = logoutError,
                onDemo = {
                    val current = token
                    val endpoint = address
                    fun clearSession() {
                        logoutError = null
                        prefs.edit().putBoolean("online", false).putBoolean("demo_chosen", true).remove("token").remove("sealed_session").apply()
                        online = false
                        token = null
                        sessionNotice = null
                        showConnection = false
                    }
                    if (current == null || logoutError != null) clearSession()
                    else logout.run({ LedgerApi(HttpLedgerApiTransport(endpoint, current)).logout() },
                        { clearSession() }, {
                            if (it is LedgerHttpException && it.status == 401) clearSession()
                            else logoutError = "服务器注销失败。再次点击仅清除本机登录。"
                        })
                },
                onConnected = { server, session ->
                    val prevToken = token
                    val prevAddress = address
                    if (prevToken != null && (prevAddress != server || username != session.username)) {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { LedgerApi(HttpLedgerApiTransport(prevAddress, prevToken)).logout() }
                        }
                    }
                    val sealed = SessionVault.seal(session.token, server)
                    prefs.edit().putString("address", server).putString("username", session.username)
                        .remove("token").putString("sealed_session", sealed).putBoolean("online", true)
                        .putBoolean("demo_chosen", false).apply()
                    logoutError = null
                    address = server
                    username = session.username
                    token = session.token
                    online = true
                    sessionNotice = null
                    showConnection = false
                })
        }
    }
}

@Composable
private fun ConnectionDialog(
    address: String, username: String, active: Boolean, required: Boolean, sessionNotice: String?,
    loggingOut: Boolean, logoutError: String?,
    onDismiss: () -> Unit, onDemo: () -> Unit, onConnected: (String, LedgerSession) -> Unit
) {
    var server by rememberSaveable { mutableStateOf(address) }
    var name by rememberSaveable { mutableStateOf(username) }
    var password by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var register by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val operation = rememberLedgerOperation()
    val android = LocalContext.current
    var hasLocalPermission by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 37 ||
            android.checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED)
    }
    var connectAfterPermission by remember { mutableStateOf(false) }
    fun connect() {
        error = null
        val attemptedAddress = server
        val credentials = Credentials(name.trim(), password, invite.trim().takeIf { register })
        operation.run({
            val normalized = HttpLedgerApiTransport.serverAddress(attemptedAddress)
            val api = LedgerApi(HttpLedgerApiTransport(normalized))
            val session = credentials.invite?.let { api.register(credentials.name, credentials.password, it) }
                ?: api.login(credentials.name, credentials.password)
            normalized to session
        }, { (normalized, session) -> onConnected(normalized, session) }, { error = it.ledgerMessage() })
    }
    val localPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasLocalPermission = granted
        if (!granted) error = "请在系统设置中允许本地网络访问后重试。"
        else if (connectAfterPermission) connect()
        connectAfterPermission = false
    }

    AlertDialog(modifier = bentoDialogRim(), containerColor = bentoDialogSurface(),
        onDismissRequest = { if (!required && !operation.busy && !loggingOut) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BrandMark(compact = true)
                Text("维序 Vestio")
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("个人投资与资产管理平台")
                sessionNotice?.let { StatusBanner(it, warn = it.contains("失效")) }
                Chips(listOf(false, true), register, { if (it) "邀请注册" else "登录" }, { register = it })
                InputField("服务器地址", server, { server = it }, keyboard = KeyboardType.Uri)
                Meta(when {
                    BuildConfig.DEFAULT_SERVER_URL.isNotBlank() -> "已预设服务器地址，可直接登录，也可按需修改。"
                    BuildConfig.DEBUG -> "调试地址 http://10.0.2.2:8000，线上使用 HTTPS 域名。"
                    else -> "填写 https:// 开头的域名，不含 /api/v1。"
                })
                AnimatedVisibility(
                    visible = register,
                    enter = VestioMotion.expand,
                    exit = VestioMotion.collapse
                ) {
                    Meta("密码至少 8 位，需包含小写字母和数字。")
                }
                logoutError?.let { StatusBanner(it, warn = true) }
                if (BuildConfig.DEBUG && !hasLocalPermission) LedgerTextButton(enabled = !operation.busy && !loggingOut, onClick = {
                    localPermission.launch(LOCAL_NETWORK_PERMISSION)
                }) { Text("允许访问本地网络") }
                InputField("用户名", name, { name = it })
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
                    colors = ledgerFieldColors(), shape = MaterialTheme.shapes.small,
                    label = { Text("密码") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password))
                AnimatedVisibility(
                    visible = register,
                    enter = VestioMotion.expand,
                    exit = VestioMotion.collapse
                ) {
                    InputField("邀请码", invite, { invite = it })
                }
                FormFeedback(error, operation.busy)
                LedgerTextButton(onClick = onDemo, enabled = !operation.busy && !loggingOut) {
                    Text(if (active) "退出登录并切换至离线演示" else "返回离线演示")
                }
            }
        },
        confirmButton = {
            PrimaryButton(enabled = !operation.busy && !loggingOut, onClick = {
                val host = runCatching { URI(server.trim()).host }.getOrNull()
                if (BuildConfig.DEBUG && host in setOf("10.0.2.2", "127.0.0.1", "localhost") && !hasLocalPermission) {
                    connectAfterPermission = true
                    localPermission.launch(LOCAL_NETWORK_PERMISSION)
                } else connect()
            }) { Text(if (register) "注册并连接" else "登录并连接") }
        },
        dismissButton = {
            if (!required) LedgerTextButton(onClick = onDismiss, enabled = !operation.busy && !loggingOut) { Text("取消") }
        })
}

private data class Credentials(val name: String, val password: String, val invite: String?)
