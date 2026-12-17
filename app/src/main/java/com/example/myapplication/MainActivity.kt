package com.example.myapplication

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.myapplication.data.DemoLedgerRepository
import com.example.myapplication.ui.ConnectedLedgerApp

class MainActivity : ComponentActivity() {
    private val repository = DemoLedgerRepository()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyBars(getSharedPreferences("ledger_display", MODE_PRIVATE).getBoolean("dark", false))
        setContent { ConnectedLedgerApp(repository) }
    }
}

private fun ComponentActivity.applyBars(dark: Boolean) {
    val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
        else SystemBarStyle.light(Color.TRANSPARENT, 0x99000000.toInt())
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
}

@Composable
internal fun LedgerSystemBars(dark: Boolean) {
    val activity = LocalContext.current as? ComponentActivity
    DisposableEffect(activity, dark) {
        activity?.applyBars(dark)
        onDispose {}
    }
}
