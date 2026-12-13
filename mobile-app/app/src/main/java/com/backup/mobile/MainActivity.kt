package com.backup.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.backup.mobile.ui.BackupApp
import com.backup.mobile.ui.MainViewModel
import com.backup.mobile.ui.theme.BackupTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BackupTheme {
                BackupApp(vm)
            }
        }
    }
}
