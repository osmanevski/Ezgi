package com.osmanevski.ezgi

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val vm: PlayerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        // Çubuk simgeleri uygulamanın temasını izler, sistemin değil: koyu temada beyaz, açıkta koyu.
        ThemePrefs.init(this)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        applySystemBars(ThemePrefs.isDark(systemDark))
        super.onCreate(savedInstanceState)
        History.init(this)

        val audioPermission =
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE

        setContent {
            val dark = ezgiIsDark()
            LaunchedEffect(dark) {
                applySystemBars(dark)
                // Pencere zemini de temayla: açık temada geçişlerde koyu zemin parlamasın.
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (dark) 0xFF121014.toInt() else 0xFFFAF7F3.toInt()))
            }
            EzgiTheme {
                var granted by remember { mutableStateOf(isGranted(audioPermission)) }
                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { result -> granted = result[audioPermission] == true || isGranted(audioPermission) }

                LaunchedEffect(Unit) {
                    if (!granted) {
                        val ask = buildList {
                            add(audioPermission)
                            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                            if (Build.VERSION.SDK_INT < 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                        launcher.launch(ask.toTypedArray())
                    }
                }
                LaunchedEffect(granted) { if (granted) vm.reloadLibrary() }

                if (granted) EzgiApp(vm)
                else PermissionScreen(onAsk = { launcher.launch(arrayOf(audioPermission)) })
            }
        }
    }

    private fun applySystemBars(dark: Boolean) {
        val style =
            if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
            else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    private fun isGranted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
}
