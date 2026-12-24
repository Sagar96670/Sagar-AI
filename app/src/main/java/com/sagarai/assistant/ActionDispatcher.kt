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
                        if (SagarAccessibilityService.clickFirstYouTubeVideoResult(search) || attempts >= 5) return
                        attempts += 1
                        handler.postDelayed(this, 850L)
                    }
                }
                handler.postDelayed(retryClick, 1800L)
                "YouTube search opened for $search. Matching non-sponsored video results will be tried if Accessibility is enabled."
            }
            "open_app" -> openInstalledApp(command.query)
            "close_app" -> safelyCloseApp(command.query)
            "focus_search" -> {
                val pkg = if (command.target.equals("chrome", true)) "com.android.chrome" else "com.google.android.youtube"
                val focused = SagarAccessibilityService.focusSearchInActiveApp(pkg)
                if (focused && command.query.isNotBlank()) SagarAccessibilityService.fillSearchInActiveApp(pkg, command.query)
                if (focused) "Search field focused${if (command.query.isNotBlank()) " and query entered" else ""}." else "Open ${if (pkg == "com.android.chrome") "Chrome" else "YouTube"} and enable Sagar-AI Accessibility to use its search field."
            }
            "scroll_screen" -> if (SagarAccessibilityService.scrollActiveApp(command.query)) "Scrolled ${command.query}." else "Could not scroll the current app. Enable Accessibility or open a scrollable screen."
            "click_middle_result" -> {
                val pkg = if (command.target.equals("chrome", true)) "com.android.chrome" else "com.google.android.youtube"
                if (SagarAccessibilityService.clickMiddleActiveResult(pkg)) "Tapped the middle visible result." else "Could not find a middle result in the requested app."
            }
            "play_pause" -> if (SagarAccessibilityService.playPauseActiveMedia()) "Media play/pause control tapped." else "No accessible play/pause control was found."
            "expand_quick_settings" -> if (SagarAccessibilityService.expandQuickSettingsPanel()) "Quick Settings expanded." else "Enable Sagar-AI Accessibility to expand Quick Settings."
            "expand_notifications" -> if (SagarAccessibilityService.expandNotificationPanel()) "Notification shade expanded." else "Enable Sagar-AI Accessibility to expand notifications."
            "wifi_toggle" -> {
                val panel = Intent("android.settings.panel.action.INTERNET_CONNECTIVITY").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(panel) }
                catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                "Android restricts direct Wi-Fi toggling for ordinary apps; opened the Internet/Wi-Fi panel or Settings fallback so you can switch it."
            }
            "hotspot_settings" -> {
                val intent = Intent("android.settings.TETHER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(intent); "Hotspot settings opened." }
                catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Hotspot panel unavailable; opened Android Settings instead." }
            }

            "call_number" -> {
                val number = command.number.filter { it.isDigit() || it in "+*#,;()-" }
                require(number.any { it.isDigit() }) { "A contact name must be resolved and confirmed before dispatching a call; no valid phone number was provided." }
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

    private fun installedApps(): List<Pair<String, String>> {
        return try {
            context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                .asSequence()
                .filter { it.packageName != context.packageName }
                .mapNotNull { info ->
                    val launch = context.packageManager.getLaunchIntentForPackage(info.packageName)
                    if (launch == null) null
                    else context.packageManager.getApplicationLabel(info).toString().trim()
                        .takeIf { it.isNotBlank() }?.let { it to info.packageName }
                }
                .distinctBy { it.second }
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun findInstalledApp(name: String): Pair<String, String>? {
        val wanted = name.trim().lowercase(Locale.ROOT)
        if (wanted.isBlank()) return null
        val apps = installedApps()
        return apps.firstOrNull { it.first.lowercase(Locale.ROOT) == wanted }
            ?: apps.firstOrNull { it.first.lowercase(Locale.ROOT).contains(wanted) }
    }

    private fun openInstalledApp(name: String): String {
        require(name.isNotBlank()) { "Please say the app name you want to open." }
        val match = findInstalledApp(name)
            ?: throw IllegalArgumentException("I couldn't find an installed app named $name. Please say its full app name.")
        val launch = context.packageManager.getLaunchIntentForPackage(match.second)
            ?: throw IllegalStateException("${match.first} is installed but Android does not expose a launch screen.")
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opening ${match.first}."
    }

    private fun safelyCloseApp(name: String): String {
        val match = findInstalledApp(name)
        if (match != null) {
            val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${match.second}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(details)
            return "Android does not allow Sagar-AI to force-stop another app. Opened App Info for ${match.first}; use Force stop there if you choose."
        }
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(home)
        return if (name.isBlank()) {
            "Returned to Home. Android does not allow third-party apps to force-stop other apps."
        } else {
            "I couldn't identify $name, so I returned to Home. Android does not allow third-party apps to force-stop other apps."
        }
    }

    companion object {
        @Volatile private var torchState: Boolean = false
    }
}
