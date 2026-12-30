package com.example.ipcamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.ipcamera.camera.CameraController
import com.example.ipcamera.rtsp.RtspServer
import com.example.ipcamera.util.Preferences
import java.net.InetAddress
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var textureView: android.view.TextureView
    private lateinit var btnStart: Button
    private lateinit var btnSwitch: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvAddress: TextView
    private lateinit var tvClients: TextView
    private lateinit var tvTime: TextView
    private lateinit var statusDot: View

    private var cameraController: CameraController? = null
    private var rtspServer: RtspServer? = null
    private var isRunning = false
    private var restartAfterSettings = false
    private var pendingPreview = false
    private var pendingStart = false

    private val clockHandler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private val clockTick = object : Runnable {
        override fun run() {
            tvTime.text = timeFormat.format(Date())
            if (isRunning) {
                tvClients.text = getString(R.string.online_clients, rtspServer?.clientCount() ?: 0)
            } else if (tvClients.text.isNotEmpty()) {
                tvClients.text = ""
            }
            clockHandler.postDelayed(this, 1000)
        }
    }

    private enum class ServiceState { IDLE, RUNNING, ERROR }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        textureView = findViewById(R.id.preview)
        btnStart = findViewById(R.id.btnStart)
        btnSwitch = findViewById(R.id.btnSwitch)
        tvStatus = findViewById(R.id.tvStatus)
        tvAddress = findViewById(R.id.tvAddress)
        tvClients = findViewById(R.id.tvClients)
        tvTime = findViewById(R.id.tvTime)
        statusDot = findViewById(R.id.statusDot)

        textureView.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                startPreview()
                if (pendingStart) {
                    pendingStart = false
                    startService()
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
                pendingPreview = false
                pendingStart = false
                if (isRunning) stopService()
                cameraController?.stop()
                cameraController = null
                return true
            }

            override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) {}
        }

        btnStart.setOnClickListener {
            Log.d("MainActivity", "btnStart clicked, isRunning=$isRunning")
            if (isRunning) stopService() else startService()
        }
        btnSwitch.setOnClickListener {
            val controller = cameraController
            if (controller == null) {
                startPreview()
                return@setOnClickListener
            }
            val newId = controller.switchCamera()
            if (newId.isNullOrBlank()) {
                Toast.makeText(this, "只有一个摄像头", Toast.LENGTH_SHORT).show()
            }
        }

        updateUI()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_settings) {
            // 设置页会打开摄像头；先释放主页相机并记录服务状态，返回时统一重建
            restartAfterSettings = isRunning
            if (isRunning) stopService()
            cameraController?.stop()
            cameraController = null
            startActivityForResult(Intent(this, SettingsActivity::class.java), 2001)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2001) {
            // 无论保存还是返回，都重建相机并恢复服务状态
            val wasRunning = restartAfterSettings
            restartAfterSettings = false
            stopService()
            cameraController?.stop()
            cameraController = null
            applyPreviewTransform()
            startPreview()
            if (wasRunning) {
                if (cameraController != null) startService() else pendingStart = true
            }
            updateUI()
        }
    }

    override fun onResume() {
        super.onResume()
        clockHandler.removeCallbacks(clockTick)
        clockHandler.post(clockTick)
        if (textureView.isAvailable) startPreview()
        if (isRunning) updateUI()
    }

    override fun onPause() {
        super.onPause()
        clockHandler.removeCallbacks(clockTick)
    }

    private fun ensureCameraPermission(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 1001)
        return false
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            val granted = grantResults.isNotEmpty() &&
                    grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted) {
                startPreview()
                if (pendingStart) {
                    pendingStart = false
                    startService()
                }
            } else {
                pendingPreview = false
                pendingStart = false
            }
        }
    }

    /** 首页始终显示摄像头预览，无需先开启服务。 */
    /** 按设置中的旋转/镜像调整首页预览。 */
    private fun applyPreviewTransform() {
        val prefs = Preferences(this)
        textureView.rotation = prefs.rotation.toFloat()
        textureView.scaleX = if (prefs.mirror) -1f else 1f
    }

    private fun startPreview() {
        Log.d("MainActivity", "startPreview entry, controller=${cameraController != null}")
        if (cameraController != null) return
        if (!ensureCameraPermission()) {
            pendingPreview = true
            Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_SHORT).show()
            return
        }
        val surfaceTexture = textureView.surfaceTexture
        if (surfaceTexture == null) {
            pendingPreview = true
            return
        }
        pendingPreview = false
        applyPreviewTransform()
        val surface = android.view.Surface(surfaceTexture)
        try {
            val prefs = Preferences(this)
            val controller = CameraController(
                this,
                config = prefs.cameraConfig(),
                onEncodedFrame = { data, ts -> rtspServer?.onH265Frame(data, ts) },
                onParameterSets = { v, s, p -> rtspServer?.setParameterSets(v, s, p) },
                onCameraSwitched = { id, userInitiated ->
                    Preferences(this).cameraId = id
                    if (userInitiated) {
                        runOnUiThread {
                            Toast.makeText(this, "已切换到摄像头 $id 并保存", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            cameraController = controller
            controller.startPreview(surface)
        } catch (e: Exception) {
            cameraController?.stop()
            cameraController = null
            applyStatus(ServiceState.ERROR, getString(R.string.status_error, e.message ?: "unknown error"))
        }
    }

    private fun startService() {
        Log.d("MainActivity", "startService entry, controller=${cameraController != null}")
        if (isRunning) return
        if (cameraController == null) {
            startPreview()
            if (cameraController == null) {
                pendingStart = true
                return
            }
        }
        val controller = cameraController ?: return
        val server: RtspServer? = try {
            val prefs = Preferences(this)
            val requestedCodec = prefs.codec
            val effectiveCodec = when {
                CameraController.isCodecSupported(requestedCodec) -> requestedCodec
                CameraController.isCodecSupported("h264") -> "h264"
                else -> requestedCodec
            }
            if (!effectiveCodec.equals(requestedCodec, true)) {
                Toast.makeText(this, "设备不支持所选编码，已回退到 H.264", Toast.LENGTH_LONG).show()
            }
            val s = RtspServer(prefs.port, prefs.username, prefs.password, effectiveCodec)
            // 先赋值再启动编码：编码器启动时会同步回调 onParameterSets，
            // 若此时 rtspServer 仍为 null，首批 SPS/PPS 会被丢弃。
            rtspServer = s
            try {
                s.start()
                controller.startStreaming(effectiveCodec)
            } catch (e: Exception) {
                try { s.stop() } catch (_: Exception) {}
                rtspServer = null
                throw e
            }
            s
        } catch (e: Exception) {
            try { controller.stopStreaming() } catch (_: Exception) {}
            isRunning = false
            btnStart.setText(R.string.start_service)
            tvAddress.text = ""
            applyStatus(ServiceState.ERROR, getString(R.string.status_error, e.message ?: "unknown error"))
            return
        }
        isRunning = true
        updateUI()
    }

    private fun stopService() {
        pendingStart = false
        rtspServer?.stop()
        rtspServer = null
        try { cameraController?.stopStreaming() } catch (_: Exception) {}
        isRunning = false
        updateUI()
    }

    private fun updateUI() {
        btnStart.setText(if (isRunning) R.string.stop_service else R.string.start_service)
        if (isRunning) {
            applyStatus(ServiceState.RUNNING, getString(R.string.status_running))
        } else {
            applyStatus(ServiceState.IDLE, getString(R.string.status_idle))
        }
        if (isRunning) {
            val prefs = Preferences(this)
            val port = prefs.port
            tvAddress.text = getString(R.string.rtsp_address, "rtsp://获取中...:$port/")
            Thread {
                val ip = getLocalIp()
                runOnUiThread {
                    if (isRunning) {
                        tvAddress.text = getString(R.string.rtsp_address, "rtsp://$ip:$port/")
                    }
                }
            }.start()
        } else {
            tvAddress.text = ""
        }
    }

    private fun applyStatus(state: ServiceState, text: String) {
        val color = ContextCompat.getColor(
            this,
            when (state) {
                ServiceState.RUNNING -> R.color.status_running
                ServiceState.IDLE -> R.color.status_idle
                ServiceState.ERROR -> R.color.status_error
            }
        )
        tvStatus.text = text
        tvStatus.setTextColor(color)
        statusDot.background?.mutate()?.setTint(color)
    }

    private fun getLocalIp(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                val addresses = ni.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (!addr.isLoopbackAddress && addr is InetAddress) {
                        val host = addr.hostAddress ?: ""
                        if (host.contains(".") && !host.startsWith("169.254")) return host
                    }
                }
            }
        } catch (e: Exception) {
        }
        return "127.0.0.1"
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isRunning) stopService()
        cameraController?.stop()
        cameraController = null
    }
}
