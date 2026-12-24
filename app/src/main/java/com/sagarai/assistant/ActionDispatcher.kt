package com.sagarai.assistant

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.Settings

class ActionDispatcher(private val context: Context) {
    fun execute(command: AssistantCommand): String {
        return when (command.action) {
            "open_youtube" -> {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                "YouTube opened"
            }
            "call_number" -> {
                val number = command.number.filter { it.isDigit() || it in "+*#,;()-" }
                require(number.any { it.isDigit() }) { "No valid phone number was provided; nothing was dialed." }
                val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                "Dialer opened for confirmation"
            }
            "set_volume" -> {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val percent = command.value.coerceIn(0, 100)
                val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val target = (maximum * percent / 100f).toInt()
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                "Media volume set to $percent%"
            }
            "toggle_torch" -> {
                val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                    cameraManager.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: throw IllegalStateException("This device does not have a camera flash.")
                val currentlyOn = torchState
                val nextState = !currentlyOn
                cameraManager.setTorchMode(cameraId, nextState)
                torchState = nextState
                if (nextState) "Torch turned on" else "Torch turned off"
            }
            "open_settings" -> {
                val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                "Android Settings opened"
            }
            "none" -> "No Android action requested"
            else -> "Unsupported action ignored"
        }
    }

    companion object {
        @Volatile
        private var torchState: Boolean = false
    }
}
