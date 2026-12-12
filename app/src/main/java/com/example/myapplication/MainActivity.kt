package com.example.myapplication

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.myapplication.data.DemoLedgerRepository
import com.example.myapplication.ui.ConnectedLedgerApp

class MainActivity : ComponentActivity() {
    private val repository = DemoLedgerRepository()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ConnectedLedgerApp(repository) }
    }
}
