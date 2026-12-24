package com.sagarai.assistant

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.util.Locale

class ActionDispatcher(private val context: Context) {
    fun execute(command: AssistantCommand): String {
        return when (command.action) {
            "open_youtube" -> {
                val search = command.query.trim()
                val uri = if (search.isBlank()) {
                    Uri.parse("https://www.youtube.com")
                } else {
                    Uri.Builder().scheme("https").authority("www.youtube.com")
                        .appendPath("results").appendQueryParameter("search_query", search).build()
                }
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                if (search.isBlank()) "YouTube opened" else "YouTube search opened for: $search"
            }
            "play_youtube_video" -> {
                val search = command.query.trim()
                require(search.isNotBlank()) { "Please say what video you want to play." }
                val uri = Uri.Builder().scheme("https").authority("www.youtube.com")
                    .appendPath("results").appendQueryParameter("search_query", search).build()
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                val handler = android.os.Handler(android.os.Looper.getMainLooper())
                val retryClick = object : Runnable {
                    private var attempts = 0
                    override fun run() {
                        if (SagarAccessibilityService.clickFirstYouTubeVideoResult() || attempts >= 3) return
                        attempts += 1
                        handler.postDelayed(this, 700L)
                    }
                }
                handler.postDelayed(retryClick, 1600L)
                "YouTube search opened for $search. The first video result will be tapped if Accessibility is enabled."
            }

            "call_number" -> {
                val number = command.number.filter { it.isDigit() || it in "+*#,;()-" }
                require(number.any { it.isDigit() }) { "No valid phone number was provided." }
                if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CALL_PHONE)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    throw SecurityException("CALL_PHONE permission is required before placing a call.")
                }
                val intent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                "Calling $number"
            }
            "set_volume" -> {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val percent = command.value.coerceIn(0, 100)
                val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (maximum * percent / 100f).toInt(), 0)
                "Media volume set to $percent%"
            }
            "set_brightness" -> {
                val activity = context as? Activity
                    ?: throw IllegalStateException("Screen brightness is only available while Sagar-AI is open.")
                val percent = command.value.coerceIn(1, 100)
                val attributes = activity.window.attributes
                attributes.screenBrightness = percent / 100f
                activity.window.attributes = attributes
                "Sagar-AI screen brightness set to $percent%"
            }
            "adjust_volume" -> {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val next = when (command.query.lowercase(Locale.ROOT)) {
                    "up" -> (current + 1).coerceAtMost(maximum)
                    "down" -> (current - 1).coerceAtLeast(0)
                    else -> current
                }
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                if (next > current) "Volume increased" else if (next < current) "Volume decreased" else "Volume unchanged"
            }
            "set_torch" -> {
                val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                    cameraManager.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: throw IllegalStateException("This device does not have a camera flash.")
                val enabled = command.value != 0
                cameraManager.setTorchMode(cameraId, enabled)
                torchState = enabled
                if (enabled) "Torch turned on" else "Torch turned off"
            }
            "toggle_torch" -> {
                val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                    cameraManager.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: throw IllegalStateException("This device does not have a camera flash.")
                val nextState = !torchState
                cameraManager.setTorchMode(cameraId, nextState)
                torchState = nextState
                if (nextState) "Torch turned on" else "Torch turned off"
            }
            "open_settings" -> {
                val action = when (command.target.lowercase(Locale.ROOT)) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                    else -> Settings.ACTION_SETTINGS
                }
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                when (command.target) {
                    "wifi" -> "Wi-Fi settings opened"
                    "accessibility" -> "Accessibility settings opened"
                    else -> "Android Settings opened"
                }
            }
            "none" -> "No Android action requested"
            else -> "Unsupported action ignored"
        }
    }

    companion object {
        @Volatile private var torchState: Boolean = false
    }
}
