package com.qinpan.coach

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import com.qinpan.coach.ui.AppUi
import com.qinpan.coach.ui.Colors

class MainActivity : ComponentActivity() {
    private lateinit var controller: AppController

    private fun blePermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = AppController(applicationContext)

        setContent {
            val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
                if (controller.ble.hasPermissions()) {
                    controller.onBlePermissionGranted()
                } else {
                    controller.toast("没有蓝牙权限，无法连接电钢琴", 3000)
                }
            }
            SideEffect {
                controller.onNeedPermission = { launcher.launch(blePermissions()) }
            }
            LaunchedEffect(Unit) {
                if (controller.ble.hasPermissions() && controller.ble.hasLastDevice()) {
                    controller.connectLastBle()
                }
            }
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Colors.ink,
                    surface = Colors.panel,
                    primary = Colors.brass,
                    onBackground = Colors.paper,
                    onSurface = Colors.paper
                )
            ) {
                AppUi(controller)
            }
        }
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!controller.textFieldFocused) {
            val down = event.action == KeyEvent.ACTION_DOWN
            val up = event.action == KeyEvent.ACTION_UP
            if (down || up) {
                when {
                    event.keyCode == KeyEvent.KEYCODE_SPACE -> {
                        if (down && event.repeatCount > 0) return true
                        controller.onSpaceKey(down)
                        return true
                    }
                    event.keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_7 -> {
                        if (down) controller.onDigitKey(event.keyCode - KeyEvent.KEYCODE_0)
                        return true
                    }
                    controller.inputMode == "keys" && event.unicodeChar != 0 -> {
                        val ch = event.unicodeChar.toChar().lowercaseChar()
                        if (ch in 'a'..'j') {
                            controller.onLetterKey(ch, event.isShiftPressed, down)
                            return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            controller.release()
        }
    }
}
