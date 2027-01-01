package com.aioos.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aioos.app.service.VmForegroundService
import com.aioos.app.service.VmSessionBus
import com.aioos.app.ui.HomeScreen
import com.aioos.app.ui.NewVmWizardScreen
import com.aioos.app.ui.VmDisplayScreen
import com.aioos.app.vm.AppThemeMode
import com.aioos.app.vm.LocaleHelper
import com.aioos.app.vm.ThemeHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class AppRoute { HOME, NEW_VM, DISPLAY }

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var themeMode by remember { mutableStateOf(ThemeHelper.getTheme(this)) }
            var keepScreenOn by remember { mutableStateOf(ThemeHelper.isKeepScreenOn(this)) }

            LaunchedEffect(keepScreenOn) {
                if (keepScreenOn) {
                    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            val useDark = when (themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            MaterialTheme(
                colorScheme = if (useDark) darkColorScheme() else lightColorScheme()
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AioOsRoot(
                        onRecreateActivity = { recreate() },
                        onThemeChanged = { mode ->
                            themeMode = mode
                            ThemeHelper.setTheme(this, mode)
                        },
                        keepScreenOn = keepScreenOn,
                        onKeepScreenOnChanged = { enabled ->
                            keepScreenOn = enabled
                            ThemeHelper.setKeepScreenOn(this, enabled)
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun AioOsRoot(
    onRecreateActivity: () -> Unit,
    onThemeChanged: (AppThemeMode) -> Unit,
    keepScreenOn: Boolean,
    onKeepScreenOnChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val isRunning by VmSessionBus.isRunning.collectAsState()
    var route by remember { mutableStateOf(AppRoute.HOME) }
    var showSplash by remember { mutableStateOf(true) }

    val logoScale = remember { Animatable(0.68f) }
    val contentAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        launch {
            logoScale.animateTo(
                targetValue = 1.0f,
                animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing)
            )
        }
        launch {
            contentAlpha.animateTo(
                targetValue = 1.0f,
                animationSpec = tween(durationMillis = 550)
            )
        }
        delay(1150)
        showSplash = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                        },
                        keepScreenOn = keepScreenOn,
                        onKeepScreenOnChanged = onKeepScreenOnChanged
                    )
                } else {
                    HomeScreen(
                        onNewVm = { route = AppRoute.NEW_VM },
                        onOpenDisplay = { route = AppRoute.DISPLAY },
                        onLanguageChanged = onRecreateActivity,
                        onThemeChanged = onThemeChanged,
                        keepScreenOn = keepScreenOn,
                        onKeepScreenOnChanged = onKeepScreenOnChanged
                    )
                }
            }
            AppRoute.HOME -> {
                HomeScreen(
                    onNewVm = { route = AppRoute.NEW_VM },
                    onOpenDisplay = { route = AppRoute.DISPLAY },
                    onLanguageChanged = onRecreateActivity,
                    onThemeChanged = onThemeChanged,
                    keepScreenOn = keepScreenOn,
                    onKeepScreenOnChanged = onKeepScreenOnChanged
                )
            }
        }

        AnimatedVisibility(
            visible = showSplash,
            exit = fadeOut(animationSpec = tween(durationMillis = 380))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFF070B18), Color(0xFF0F172A), Color(0xFF091322))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .scale(logoScale.value)
                        .alpha(contentAlpha.value)
                ) {
                    Box(
                        modifier = Modifier
                            .size(108.dp)
                            .border(
                                width = 2.dp,
                                brush = Brush.linearGradient(listOf(Color(0xFF38BDF8), Color(0xFF818CF8))),
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = Color(0xFF0B1021),
                            modifier = Modifier.size(84.dp)
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_launcher_foreground),
                                contentDescription = "AIO OS",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = "AIO OS",
                        color = Color.White,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Windows & Linux Virtualization",
                        color = Color(0xFF7DD3FC),
                        fontSize = 13.sp,
                        letterSpacing = 0.6.sp
                    )
                }
            }
        }
    }
}
