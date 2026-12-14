package com.example

import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.example.service.AppThemeMode
import com.example.service.RadioPlayerService
import com.example.ui.RadioViewModel
import com.example.ui.screens.MainScreen
import com.example.ui.theme.MyApplicationTheme
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity(), ComponentCallbacks2 {
    private val viewModel: RadioViewModel by viewModels()
    private var controllerFuture: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(viewModel)
        setContent {
            val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
            LaunchedEffect(themeMode) {
                if (themeMode == AppThemeMode.LIGHT) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
                    )
                }
            }
            MyApplicationTheme(themeMode = themeMode) {
                MainScreen(viewModel = viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val sessionToken = SessionToken(
            this,
            ComponentName(this, RadioPlayerService::class.java)
        )
        val future = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                val controller = try {
                    if (future.isDone && !future.isCancelled) future.get() else null
                } catch (_: Exception) {
                    null
                }
                if (controller != null && controllerFuture === future) {
                    viewModel.attachMediaController(controller)
                }
            },
            ContextCompat.getMainExecutor(this)
        )
    }

    override fun onStop() {
        viewModel.detachMediaController()
        controllerFuture?.let {
            MediaController.releaseFuture(it)
        }
        controllerFuture = null
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_UI_HIDDEN) {
            (application as? NightbandApp)?.repository?.trimCaches()
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        (application as? NightbandApp)?.repository?.trimCaches()
    }
}
