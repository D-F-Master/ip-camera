package com.example.ipcamera.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 将摄像头输出通过 OpenGL 渲染到编码器输入 Surface，
 * 并在画面右上角叠加当前时间，使 RTSP 流带上时间水印。
 */
class GlCameraRenderer {
    private val tag = "GlCameraRenderer"

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null

    private var encoderWindowSurface: Surface? = null
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderWidth = 0
    private var encoderHeight = 0

    private var cameraTextureId = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private var inputWidth = 0
    private var inputHeight = 0

    private var oesProgram = 0
    private var oesPositionLoc = 0
    private var oesTexCoordLoc = 0
    private var oesTexMatrixLoc = 0
    private var oesSamplerLoc = 0
    private var oesAngleLoc = 0
    private var oesMirrorLoc = 0
    private var oesAspectLoc = 0
    private var oesScaleLoc = 0

    private var textProgram = 0
    private var textPositionLoc = 0
    private var textTexCoordLoc = 0
    private var textSamplerLoc = 0
    private var textTextureId = 0
    private var hasText = false
    private var textWidthPx = 1
    private var textHeightPx = 1
    private var lastTextSecond = -1L
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private val texMatrix = FloatArray(16)

    /** 画面调整：旋转角度（顺时针 0/90/180/270）与水平镜像。 */
    @Volatile
    var rotationDegrees: Int = 0
        private set
    @Volatile
    var mirrorEnabled: Boolean = false
        private set
    private var initialized = false
    private var released = false

    private val quadBuffer: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f
            ))
            position(0)
        }

    private val textQuadBuffer: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    val cameraInputSurface: Surface?
        get() = cameraSurface

    /** 在 GL 线程初始化 EGL 和摄像头输入用的 SurfaceTexture。 */
    fun start() {
        if (glThread != null) return
        val latch = CountDownLatch(1)
        glThread = HandlerThread("gl-render").apply { start() }
        glHandler = Handler(glThread!!.looper)
        glHandler!!.post {
            try {
                initGl()
            } catch (e: Exception) {
                Log.e(tag, "initGl failed", e)
            } finally {
                latch.countDown()
            }
        }
        latch.await(5, TimeUnit.SECONDS)
        if (!initialized) {
            glThread?.quitSafely()
            glThread = null
            glHandler = null
            throw IllegalStateException("GL renderer initialization failed")
        }
    }

    /** 设置画面旋转与镜像，可在推流过程中随时调整。 */
    fun setTransform(rotation: Int, mirror: Boolean) {
        rotationDegrees = ((rotation % 360) + 360) % 360
        mirrorEnabled = mirror
    }

    /** 设置摄像头输入缓冲尺寸，需在相机创建流之前生效。 */
    fun setInputSize(width: Int, height: Int) {
        val handler = glHandler ?: return
        val latch = CountDownLatch(1)
        handler.post {
            try {
                if (!released) {
                    inputWidth = width
                    inputHeight = height
                    cameraSurfaceTexture?.setDefaultBufferSize(width, height)
                }
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(2, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
    }

    fun setEncoderSurface(surface: Surface?, sync: Boolean = false) {
        val handler = glHandler ?: return
        val task = Runnable {
            if (released || eglDisplay == EGL14.EGL_NO_DISPLAY) return@Runnable
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    eglContext
                )
                destroyWindowSurface(encoderEglSurface)
                encoderEglSurface = EGL14.EGL_NO_SURFACE
            }
            encoderWindowSurface = surface
            encoderWidth = 0
            encoderHeight = 0
            if (surface != null && surface.isValid) {
                val s = createWindowSurface(surface)
                encoderEglSurface = s
                if (s != EGL14.EGL_NO_SURFACE) {
                    val w = IntArray(1)
                    val h = IntArray(1)
                    EGL14.eglQuerySurface(eglDisplay, s, EGL14.EGL_WIDTH, w, 0)
                    EGL14.eglQuerySurface(eglDisplay, s, EGL14.EGL_HEIGHT, h, 0)
                    encoderWidth = w[0]
                    encoderHeight = h[0]
                }
            }
        }
        if (sync) {
            val latch = CountDownLatch(1)
            handler.post {
                try {
                    task.run()
                } finally {
                    latch.countDown()
                }
            }
            try {
                latch.await(2, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
        } else {
            handler.post(task)
        }
    }

    fun release() {
        val handler = glHandler
        if (handler != null) {
            val latch = CountDownLatch(1)
            handler.post {
                try {
                    releaseGl()
                } finally {
                    latch.countDown()
                }
            }
            try {
                latch.await(3, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
        }
        glThread?.quitSafely()
        glThread = null
        glHandler = null
    }

    private fun initGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) throw RuntimeException("eglGetDisplay failed")
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw RuntimeException("eglInitialize failed")
        }
        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
            numConfigs[0] == 0
        ) {
            throw RuntimeException("eglChooseConfig failed")
        }
        eglConfig = configs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay,
            eglConfig,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) throw RuntimeException("eglCreateContext failed")
        if (!EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                eglContext
            )
        ) {
            throw RuntimeException("eglMakeCurrent failed")
        }

        oesProgram = createProgram(OES_VERTEX_SHADER, OES_FRAGMENT_SHADER)
        oesPositionLoc = GLES20.glGetAttribLocation(oesProgram, "aPosition")
        oesTexCoordLoc = GLES20.glGetAttribLocation(oesProgram, "aTexCoord")
        oesTexMatrixLoc = GLES20.glGetUniformLocation(oesProgram, "uTexMatrix")
        oesSamplerLoc = GLES20.glGetUniformLocation(oesProgram, "sTexture")
        oesAngleLoc = GLES20.glGetUniformLocation(oesProgram, "uAngle")
        oesMirrorLoc = GLES20.glGetUniformLocation(oesProgram, "uMirror")
        oesAspectLoc = GLES20.glGetUniformLocation(oesProgram, "uAspect")
        oesScaleLoc = GLES20.glGetUniformLocation(oesProgram, "uScale")

        textProgram = createProgram(TEXT_VERTEX_SHADER, TEXT_FRAGMENT_SHADER)
        textPositionLoc = GLES20.glGetAttribLocation(textProgram, "aPosition")
        textTexCoordLoc = GLES20.glGetAttribLocation(textProgram, "aTexCoord")
        textSamplerLoc = GLES20.glGetUniformLocation(textProgram, "sTexture")

        val cameraTex = IntArray(1)
        GLES20.glGenTextures(1, cameraTex, 0)
        cameraTextureId = cameraTex[0]
        val st = SurfaceTexture(cameraTextureId)
        st.setOnFrameAvailableListener({ drawFrame() }, glHandler)
        cameraSurfaceTexture = st
        cameraSurface = Surface(st)

        val textTex = IntArray(1)
        GLES20.glGenTextures(1, textTex, 0)
        textTextureId = textTex[0]
        initialized = true
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw RuntimeException("Program link failed: $log")
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw RuntimeException("Shader compile failed: $log")
        }
        return shader
    }

    private var frameCount = 0L

    private fun drawFrame() {
        if (!initialized || released) return
        val st = cameraSurfaceTexture ?: return
        frameCount++
        if (frameCount == 1L || frameCount % 100L == 0L) Log.d(tag, "gl frame #$frameCount")
        try {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            val nowSecond = System.currentTimeMillis() / 1000
            if (nowSecond != lastTextSecond) {
                updateTextTexture()
                lastTextSecond = nowSecond
            }
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
                render(encoderEglSurface, encoderWidth, encoderHeight)
            }
        } catch (e: Exception) {
            Log.w(tag, "drawFrame failed", e)
        }
    }

    private var renderCount = 0L

    private fun render(eglSurface: EGLSurface, width: Int, height: Int) {
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            Log.w(tag, "eglMakeCurrent failed")
            return
        }
        renderCount++
        if (renderCount == 1L) Log.d(tag, "first render to encoder surface")
        val w = if (width > 0) width else 1280
        val h = if (height > 0) height else 720
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(oesProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glUniform1i(oesSamplerLoc, 0)
        GLES20.glUniformMatrix4fv(oesTexMatrixLoc, 1, false, texMatrix, 0)
        val aspect = w.toFloat() / h.toFloat()
        val rad = Math.toRadians(-rotationDegrees.toDouble())
        val cos = kotlin.math.abs(kotlin.math.cos(rad)).toFloat()
        val sin = kotlin.math.abs(kotlin.math.sin(rad)).toFloat()
        // 旋转后包围盒（以输出高度为单位），等比缩放放入画面，避免拉伸
        val bboxW = aspect * cos + sin
        val bboxH = aspect * sin + cos
        val fitScale = minOf(aspect / bboxW, 1f / bboxH)
        GLES20.glUniform1f(oesAngleLoc, rad.toFloat())
        GLES20.glUniform1f(oesMirrorLoc, if (mirrorEnabled) -1f else 1f)
        GLES20.glUniform1f(oesAspectLoc, aspect)
        GLES20.glUniform1f(oesScaleLoc, fitScale)
        quadBuffer.position(0)
        GLES20.glVertexAttribPointer(oesPositionLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
        GLES20.glEnableVertexAttribArray(oesPositionLoc)
        quadBuffer.position(2)
        GLES20.glVertexAttribPointer(oesTexCoordLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
        GLES20.glEnableVertexAttribArray(oesTexCoordLoc)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (renderCount == 1L) Log.d(tag, "draw err=0x${Integer.toHexString(GLES20.glGetError())}")

        if (hasText && textProgram != 0) {
            GLES20.glUseProgram(textProgram)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textTextureId)
            GLES20.glUniform1i(textSamplerLoc, 0)

            // 时间叠加在画面右上角
            val marginPx = h * 0.03f
            val targetH = h * 0.085f
            val targetW = targetH * textWidthPx / textHeightPx
            val xRight = 1f - 2f * marginPx / w
            val xLeft = 1f - 2f * (marginPx + targetW) / w
            val yTop = 1f - 2f * marginPx / h
            val yBottom = 1f - 2f * (marginPx + targetH) / h
            textQuadBuffer.clear()
            textQuadBuffer.put(floatArrayOf(
                xLeft, yBottom, 0f, 1f,
                xRight, yBottom, 1f, 1f,
                xLeft, yTop, 0f, 0f,
                xRight, yTop, 1f, 0f
            ))
            textQuadBuffer.position(0)
            GLES20.glVertexAttribPointer(textPositionLoc, 2, GLES20.GL_FLOAT, false, 16, textQuadBuffer)
            GLES20.glEnableVertexAttribArray(textPositionLoc)
            textQuadBuffer.position(2)
            GLES20.glVertexAttribPointer(textTexCoordLoc, 2, GLES20.GL_FLOAT, false, 16, textQuadBuffer)
            GLES20.glEnableVertexAttribArray(textTexCoordLoc)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, System.nanoTime())
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun updateTextTexture() {
        val time = timeFormat.format(Date())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 56f
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 2f, 2f, Color.BLACK)
        }
        val fm = paint.fontMetrics
        val textWidth = paint.measureText(time)
        val pad = 12f
        val bmpW = (textWidth + pad * 2).toInt().coerceAtLeast(1)
        val bmpH = (fm.bottom - fm.top + pad * 2).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.argb(110, 0, 0, 0))
        canvas.drawText(time, pad, pad - fm.top, paint)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        textWidthPx = bmpW
        textHeightPx = bmpH
        hasText = true
        bmp.recycle()
    }

    private fun createWindowSurface(window: Surface): EGLSurface {
        val cfg = eglConfig ?: throw IllegalStateException("EGL not initialized")
        return EGL14.eglCreateWindowSurface(eglDisplay, cfg, window, intArrayOf(EGL14.EGL_NONE), 0)
    }

    private fun destroyWindowSurface(surface: EGLSurface) {
        if (surface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            try {
                EGL14.eglDestroySurface(eglDisplay, surface)
            } catch (_: Exception) {
            }
        }
    }

    private fun releaseGl() {
        if (released) return
        released = true
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT
            )
            destroyWindowSurface(encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
            encoderWindowSurface = null
            cameraSurfaceTexture?.setOnFrameAvailableListener(null)
            cameraSurfaceTexture?.release()
            cameraSurfaceTexture = null
            cameraSurface?.release()
            cameraSurface = null
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            EGL14.eglTerminate(eglDisplay)
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    companion object {
        private const val OES_VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform float uAngle;
            uniform float uMirror;
            uniform float uAspect;
            uniform float uScale;
            varying vec2 vTexCoord;
            void main() {
                vec2 p = aPosition.xy * vec2(uAspect, 1.0);
                float c = cos(uAngle);
                float s = sin(uAngle);
                p = vec2(p.x * c - p.y * s, p.x * s + p.y * c) * uScale;
                p.x *= uMirror;
                gl_Position = vec4(p.x / uAspect, p.y, 0.0, 1.0);
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        private const val OES_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """

        private const val TEXT_VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord.xy;
            }
        """

        private const val TEXT_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """
    }
}
