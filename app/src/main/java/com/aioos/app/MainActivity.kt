package com.aioos.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.aioos.app.service.VmForegroundService
import com.aioos.app.service.VmSessionBus
import com.aioos.app.ui.HomeScreen
import com.aioos.app.ui.NewVmWizardScreen
import com.aioos.app.ui.VmDisplayScreen

private enum class AppRoute { HOME, NEW_VM, DISPLAY }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AioOsRoot()
                }
            }
        }
    }
}

@Composable
fun AioOsRoot() {
    val context = LocalContext.current
    val isRunning by VmSessionBus.isRunning.collectAsState()
    var route by remember { mutableStateOf(AppRoute.HOME) }

    when (route) {
        AppRoute.NEW_VM -> {
            NewVmWizardScreen(
                onCancel = { route = AppRoute.HOME },
                onCreated = { route = AppRoute.HOME }
            )
        }
        AppRoute.DISPLAY -> {
            if (isRunning) {
                VmDisplayScreen(
                    onBackToSetup = { route = AppRoute.HOME },
                    onStopVm = {
                        VmForegroundService.stop(context)
                        route = AppRoute.HOME
                    }
                )
            } else {
                HomeScreen(
                    onNewVm = { route = AppRoute.NEW_VM },
                    onOpenDisplay = { route = AppRoute.DISPLAY }
                )
            }
        }
        AppRoute.HOME -> {
            HomeScreen(
                onNewVm = { route = AppRoute.NEW_VM },
                onOpenDisplay = { route = AppRoute.DISPLAY }
            )
        }
    }
}
