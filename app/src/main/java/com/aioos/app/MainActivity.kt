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
            val aioDarkColors = darkColorScheme(
                primary = Color(0xFF38BDF8),
                onPrimary = Color(0xFF041E2F),
                primaryContainer = Color(0xFF0C4A6E),
                onPrimaryContainer = Color(0xFFE0F2FE),
                secondary = Color(0xFF818CF8),
                onSecondary = Color(0xFF1E1B4B),
                secondaryContainer = Color(0xFF1E293B),
                onSecondaryContainer = Color(0xFFE2E8F0),
                background = Color(0xFF090D16),
                surface = Color(0xFF0F172A),
                surfaceVariant = Color(0xFF1E293B),
                onBackground = Color(0xFFF1F5F9),
                onSurface = Color(0xFFF1F5F9),
                onSurfaceVariant = Color(0xFF94A3B8),
                error = Color(0xFFF87171)
            )
            val aioLightColors = lightColorScheme(
                primary = Color(0xFF0284C7),
                onPrimary = Color.White,
                primaryContainer = Color(0xFFE0F2FE),
                onPrimaryContainer = Color(0xFF0C4A6E),
                secondary = Color(0xFF4F46E5),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFE2E8F0),
                onSecondaryContainer = Color(0xFF0F172A),
                background = Color(0xFFF8FAFC),
                surface = Color.White,
                surfaceVariant = Color(0xFFF1F5F9),
                onBackground = Color(0xFF0F172A),
                onSurface = Color(0xFF0F172A),
                onSurfaceVariant = Color(0xFF475569)
            )
            MaterialTheme(
                colorScheme = if (useDark) aioDarkColors else aioLightColors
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
        launch(kotlinx.coroutines.Dispatchers.IO) {
            playStartupTune()
        }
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

private fun playStartupTune() {
    runCatching {
        val sampleRate = 44100
        val notes = listOf(
            523.25 to 0.16, // C5
            659.25 to 0.16, // E5
            783.99 to 0.18, // G5
            1046.50 to 0.34 // C6
        )
        val totalSamples = notes.sumOf { (sampleRate * it.second).toInt() }
        val pcm = ShortArray(totalSamples)
        var offset = 0
        for ((freq, dur) in notes) {
            val count = (sampleRate * dur).toInt()
            for (i in 0 until count) {
                val t = i.toDouble() / sampleRate
                val env = (1.0 - (i.toDouble() / count)) * minOf(1.0, i / (sampleRate * 0.015))
                val wave = kotlin.math.sin(2.0 * kotlin.math.PI * freq * t) * 0.65 +
                    kotlin.math.sin(2.0 * kotlin.math.PI * (freq * 2.0) * t) * 0.15
                pcm[offset + i] = (wave * env * Short.MAX_VALUE * 0.45).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            offset += count
        }
        val attrs = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = android.media.AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = android.media.AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setTransferMode(android.media.AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        track.play()
        Thread.sleep(900)
        track.stop()
        track.release()
    }
}
