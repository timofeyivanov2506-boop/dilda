package com.klipper.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.klipper.app.ui.KlipperScreen
import com.klipper.app.ui.KlipperTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            KlipperTheme {
                val state = vm.state.collectAsStateWithLifecycle().value
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) {
                        runCatching {
                            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        vm.setVideo(uri)
                    }
                }
                val bannerPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) vm.setBanner(uri)
                }
                KlipperScreen(
                    state = state,
                    onPick = { picker.launch(arrayOf("video/*")) },
                    onPickBanner = { bannerPicker.launch(arrayOf("image/*", "video/*")) },
                    onLink = vm::setLink,
                    onStart = vm::start,
                    onCancel = vm::cancel,
                    onSettings = vm::updateSettings,
                    onShare = { uri, mime ->
                        startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).apply {
                                    type = mime
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }, "Поделиться"
                            )
                        )
                    }
                )
            }
        }
    }
}
