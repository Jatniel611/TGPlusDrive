package com.tgplusdrive.app.telegram

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plan B para miniaturas cuando MediaCodec no puede decodificar el video
 * (p. ej. HEVC Main 10 en dispositivos sin decodificador de 10 bits): libVLC
 * decodifica por software y se captura el primer fotograma renderizado en una
 * textura OpenGL sin mostrar ninguna ventana.
 */
class VlcFrameExtractor(private val context: Context) {
    private val tag = "TGPlusDrive"

    fun extract(url: String, startMs: Long, timeoutMs: Long = 25_000): Bitmap? {
        val thread = HandlerThread("vlc-frame").also { it.start() }
        val handler = Handler(thread.looper)
        val ready = CountDownLatch(1)
        val frame = CountDownLatch(1)
        var bitmap: Bitmap? = null
        var failure: Throwable? = null
        val frameCount = AtomicInteger(0)
        val framesAtSeek = AtomicInteger(0)
        val frameLock = Object()
        var vlc: LibVLC? = null
        var player: MediaPlayer? = null
        var surfaceTexture: SurfaceTexture? = null
        var surface: Surface? = null
        // Estado EGL de la hebra de captura.
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        var textureId = 0
        var program = 0
        val width = 640
        val height = 360

        handler.post {
            try {
                display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                val version = IntArray(2)
                EGL14.eglInitialize(display, version, 0, version, 1)
                val configAttrs = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_NONE
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numConfigs = IntArray(1)
                EGL14.eglChooseConfig(display, configAttrs, 0, configs, 0, 1, numConfigs, 0)
                val config = configs[0] ?: error("EGL sin configuración")
                val contextAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
                eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttrs, 0)
                val pbufferAttrs = intArrayOf(
                    EGL14.EGL_WIDTH, width,
                    EGL14.EGL_HEIGHT, height,
                    EGL14.EGL_NONE
                )
                eglSurface = EGL14.eglCreatePbufferSurface(display, config, pbufferAttrs, 0)
                EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)

                val tex = IntArray(1)
                GLES20.glGenTextures(1, tex, 0)
                textureId = tex[0]
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

                program = buildProgram()

                val st = SurfaceTexture(textureId)
                st.setDefaultBufferSize(width, height)
                st.setOnFrameAvailableListener {
                    frameCount.incrementAndGet()
                    synchronized(frameLock) { frameLock.notifyAll() }
                    frame.countDown()
                }
                surfaceTexture = st
                surface = Surface(st)

                vlc = LibVLC(
                    context,
                    ArrayList(
                        listOf(
                            "--no-audio",
                            "--no-spu",
                            "--avcodec-hw=none",
                            "--no-drop-late-frames",
                            "--no-skip-frames",
                            "--network-caching=800",
                            "--file-caching=800"
                        )
                    )
                )
                val mp = MediaPlayer(vlc)
                player = mp
                var sought = false
                mp.setEventListener(object : MediaPlayer.EventListener {
                    override fun onEvent(event: MediaPlayer.Event) {
                        if (event.type == MediaPlayer.Event.Playing && startMs > 0 && !sought) {
                            sought = true
                            framesAtSeek.set(frameCount.get())
                            mp.setTime(startMs)
                        }
                    }
                })
                val media = Media(vlc, android.net.Uri.parse(url))
                media.addOption(":no-audio")
                media.addOption(":avcodec-hw=none")
                mp.media = media
                media.release()
                mp.vlcVout.setVideoSurface(st)
                mp.vlcVout.setWindowSize(width, height)
                mp.vlcVout.attachViews()
                mp.play()
                ready.countDown()
            } catch (e: Throwable) {
                failure = e
                ready.countDown()
            }
        }

        try {
            if (!ready.await(15, TimeUnit.SECONDS)) {
                Log.d(tag, "VlcFrameExtractor: sin inicio")
                return null
            }
            if (failure != null) {
                Log.d(tag, "VlcFrameExtractor: fallo al iniciar (${failure?.message})")
                return null
            }
            if (!frame.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                Log.d(tag, "VlcFrameExtractor: sin fotograma en ${timeoutMs}ms")
                return null
            }
            // Esperar a que el seek al instante pedido se aplique y VLC pinte
            // un fotograma de ese punto (no el negro inicial del arranque).
            if (startMs > 0) {
                val seekDeadline = System.currentTimeMillis() + 15_000
                val mp = player
                while (System.currentTimeMillis() < seekDeadline && mp != null && mp.time < startMs - 500) {
                    Thread.sleep(50)
                }
                // Esperar a que llegue un fotograma nuevo tras el seek.
                val target = framesAtSeek.get() + 1
                val frameDeadline = System.currentTimeMillis() + timeoutMs
                synchronized(frameLock) {
                    while (frameCount.get() < target && System.currentTimeMillis() < frameDeadline) {
                        frameLock.wait(100)
                    }
                }
                Thread.sleep(150)
            } else {
                Thread.sleep(120)
            }
            val capture = CountDownLatch(1)
            handler.post {
                try {
                    val st = surfaceTexture
                    if (st != null) {
                        st.updateTexImage()
                        val m = FloatArray(16)
                        st.getTransformMatrix(m)
                        bitmap = drawAndRead(m, textureId, program, width, height)
                    }
                } catch (e: Throwable) {
                    failure = e
                } finally {
                    capture.countDown()
                }
            }
            capture.await(10, TimeUnit.SECONDS)
            if (failure != null) {
                Log.d(tag, "VlcFrameExtractor: error al capturar (${failure?.message})")
            }
            return bitmap
        } finally {
            val done = CountDownLatch(1)
            handler.post {
                try {
                    player?.let {
                        runCatching { it.stop() }
                        runCatching { it.vlcVout.detachViews() }
                        runCatching { it.release() }
                    }
                    runCatching { surface?.release() }
                    runCatching { surfaceTexture?.release() }
                    runCatching { vlc?.release() }
                    if (display != EGL14.EGL_NO_DISPLAY) {
                        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                        if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                        if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                        EGL14.eglTerminate(display)
                    }
                } catch (_: Throwable) {
                } finally {
                    done.countDown()
                }
            }
            done.await(5, TimeUnit.SECONDS)
            handler.removeCallbacksAndMessages(null)
            thread.quitSafely()
        }
    }

    private fun buildProgram(): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return p
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        return shader
    }

    private fun drawAndRead(matrix: FloatArray, textureId: Int, program: Int, width: Int, height: Int): Bitmap {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)
        val posLoc = GLES20.glGetAttribLocation(program, "aPos")
        val texLoc = GLES20.glGetAttribLocation(program, "aTex")
        val matLoc = GLES20.glGetUniformLocation(program, "uMatrix")
        GLES20.glUniformMatrix4fv(matLoc, 1, false, matrix, 0)
        val positions = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val texCoords = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        val posBuf: FloatBuffer = ByteBuffer.allocateDirect(positions.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(positions)
            position(0)
        }
        val texBuf: FloatBuffer = ByteBuffer.allocateDirect(texCoords.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(texCoords)
            position(0)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "sTexture"), 0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(texLoc)

        val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN)
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val pixels = IntArray(width * height)
        // glReadPixels devuelve las filas de abajo hacia arriba.
        for (y in 0 until height) {
            val srcRow = (height - 1 - y) * width
            val dstRow = y * width
            for (x in 0 until width) {
                val i = (srcRow + x) * 4
                val r = buf.get(i).toInt() and 0xFF
                val g = buf.get(i + 1).toInt() and 0xFF
                val b = buf.get(i + 2).toInt() and 0xFF
                val a = buf.get(i + 3).toInt() and 0xFF
                pixels[dstRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uMatrix * aTex).xy;
            }
        """
        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTexture;
            varying vec2 vTex;
            void main() {
                gl_FragColor = texture2D(sTexture, vTex);
            }
        """
    }
}
