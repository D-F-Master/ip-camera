package com.example.ipcamera.util

import android.content.Context
import androidx.core.content.edit

data class CameraConfig(
    val cameraId: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateBps: Int,
    val iFrameIntervalSec: Int,
    val autoSkipBlackCamera: Boolean,
    val codec: String,
    val rotation: Int = 0,
    val mirror: Boolean = false
)

class Preferences(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("ipcamera_prefs", Context.MODE_PRIVATE)

    var port: Int
        get() = sp.getInt("port", 8554)
        set(value) = sp.edit { putInt("port", value) }

    var username: String
        get() = sp.getString("username", "admin") ?: "admin"
        set(value) = sp.edit { putString("username", value) }

    var password: String
        get() = sp.getString("password", "123456") ?: "123456"
        set(value) = sp.edit { putString("password", value) }

    var codec: String
        get() = sp.getString("codec", "h265") ?: "h265"
        set(value) = sp.edit { putString("codec", value) }

    var cameraId: String
        get() = sp.getString("cameraId", "") ?: ""
        set(value) = sp.edit { putString("cameraId", value) }

    var captureWidth: Int
        get() = sp.getInt("captureWidth", 1280)
        set(value) = sp.edit { putInt("captureWidth", value) }

    var captureHeight: Int
        get() = sp.getInt("captureHeight", 720)
        set(value) = sp.edit { putInt("captureHeight", value) }

    var fps: Int
        get() = sp.getInt("fps", 25)
        set(value) = sp.edit { putInt("fps", value) }

    var bitrateBps: Int
        get() = sp.getInt("bitrateBps", 2_000_000)
        set(value) = sp.edit { putInt("bitrateBps", value) }

    var iFrameIntervalSec: Int
        get() = sp.getInt("iFrameIntervalSec", 2)
        set(value) = sp.edit { putInt("iFrameIntervalSec", value) }

    var autoSkipBlackCamera: Boolean
        get() = sp.getBoolean("autoSkipBlackCamera", true)
        set(value) = sp.edit { putBoolean("autoSkipBlackCamera", value) }

    /** 画面旋转角度：0/90/180/270（顺时针）。 */
    var rotation: Int
        get() = sp.getInt("rotation", 0)
        set(value) = sp.edit { putInt("rotation", value) }

    /** 水平镜像。 */
    var mirror: Boolean
        get() = sp.getBoolean("mirror", false)
        set(value) = sp.edit { putBoolean("mirror", value) }

    fun cameraConfig(): CameraConfig = CameraConfig(
        cameraId = cameraId,
        width = captureWidth,
        height = captureHeight,
        fps = fps,
        bitrateBps = bitrateBps,
        iFrameIntervalSec = iFrameIntervalSec,
        autoSkipBlackCamera = autoSkipBlackCamera,
        codec = codec,
        rotation = rotation,
        mirror = mirror
    )

    fun saveAll(
        port: Int,
        username: String,
        password: String,
        codec: String,
        cameraId: String,
        width: Int,
        height: Int,
        fps: Int,
        bitrateBps: Int,
        iFrameIntervalSec: Int,
        autoSkipBlackCamera: Boolean,
        rotation: Int,
        mirror: Boolean
    ) {
        sp.edit {
            putInt("port", port)
            putString("username", username)
            putString("password", password)
            putString("codec", codec)
            putString("cameraId", cameraId)
            putInt("captureWidth", width)
            putInt("captureHeight", height)
            putInt("fps", fps)
            putInt("bitrateBps", bitrateBps)
            putInt("iFrameIntervalSec", iFrameIntervalSec)
            putBoolean("autoSkipBlackCamera", autoSkipBlackCamera)
            putInt("rotation", rotation)
            putBoolean("mirror", mirror)
        }
    }
}
