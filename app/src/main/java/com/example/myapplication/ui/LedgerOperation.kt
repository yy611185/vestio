package com.example.myapplication.ui

import androidx.compose.runtime.*
import com.example.myapplication.data.LedgerHttpException
import com.example.myapplication.data.ledgerIo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException

internal class LedgerOperation(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set

    fun <T> run(work: () -> T, success: (T) -> Unit, failure: (Exception) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                success(ledgerIo(work))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure(error)
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberLedgerOperation(): LedgerOperation {
    val scope = rememberCoroutineScope()
    return remember(scope) { LedgerOperation(scope) }
}

internal fun Exception.ledgerMessage(): String = when (this) {
    is LedgerHttpException -> message ?: "服务器请求失败"
    is IOException -> "连接或文件读写失败，请检查连接后重试（${message.orEmpty()}）"
    else -> message ?: "操作失败，请重试"
}
