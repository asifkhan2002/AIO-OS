package com.aioos.app

import android.content.Context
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
import com.aioos.app.ui.FastWin11Screen
import com.aioos.app.ui.HomeScreen
import com.aioos.app.ui.NewVmWizardScreen
import com.aioos.app.ui.VmDisplayScreen
import com.aioos.app.vm.LocaleHelper

private enum class AppRoute { HOME, NEW_VM, DISPLAY, FAST_WIN11 }

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AioOsRoot(onRecreateActivity = { recreate() })
                }
            }
        }
    }
}

@Composable
fun AioOsRoot(onRecreateActivity: () -> Unit) {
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
        AppRoute.FAST_WIN11 -> {
            FastWin11Screen(onBack = { route = AppRoute.HOME })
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
                    onOpenDisplay = { route = AppRoute.DISPLAY },
                    onOpenFastWin11 = { route = AppRoute.FAST_WIN11 },
                    onLanguageChanged = onRecreateActivity
                )
            }
        }
        AppRoute.HOME -> {
            HomeScreen(
                onNewVm = { route = AppRoute.NEW_VM },
                onOpenDisplay = { route = AppRoute.DISPLAY },
                onOpenFastWin11 = { route = AppRoute.FAST_WIN11 },
                onLanguageChanged = onRecreateActivity
            )
        }
    }
}
