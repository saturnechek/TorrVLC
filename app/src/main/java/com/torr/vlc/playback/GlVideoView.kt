package com.torr.vlc.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Видеоповерхность с GL-проходом: VLC рисует кадр в SurfaceTexture,
 * а мы выводим его своим шейдером (RCAS-подобная резкость + насыщенность).
 * Умеет отдавать уменьшенный кадр для «стеклянного» фона панелей.
 */
class GlVideoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    private val renderer = Renderer()
    @Volatile private var surfaceTex: SurfaceTexture? = null
    private var surfaceCallback: ((SurfaceTexture) -> Unit)? = null

    var sharpness: Float = 0.35f
        set(v) {
            field = v
            renderer.sharp = v
            requestRender()
        }

    var saturation: Float = 1f
        set(v) {
            field = v
            renderer.sat = v
            requestRender()
        }

    /** 0 — стандартный, 1 — обрезать (заполнить), 2 — растянуть */
    var frameMode: Int = 0
        set(v) {
            field = v
            renderer.mode = v
            requestRender()
        }

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        preserveEGLContextOnPause = true
        renderer.host = this
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setOnSurfaceTextureReady(cb: (SurfaceTexture) -> Unit) {
        surfaceCallback = cb
        surfaceTex?.let(cb)
    }

    fun surfaceTexture(): SurfaceTexture? = surfaceTex

    fun notifyVideoSize(width: Int, height: Int) {
        renderer.videoW = width
        renderer.videoH = height
        requestRender()
    }

    /** Снимок текущего кадра (небольшой, для размытия). Колбэк — на главном потоке. */
    fun captureFrame(cb: (Bitmap) -> Unit) {
        renderer.pending = cb
        requestRender()
    }

    private class Renderer : GLSurfaceView.Renderer {

        lateinit var host: GlVideoView
        @Volatile var sharp = 0.35f
        @Volatile var sat = 1f
        @Volatile var videoW = 0
        @Volatile var videoH = 0
        @Volatile var mode = 0
        @Volatile var pending: ((Bitmap) -> Unit)? = null

        private var program = 0
        private var texId = 0
        private var aPos = 0
        private var aUv = 0
        private var uTex = 0
        private var uMatrix = 0
        private var uTexel = 0
        private var uSharp = 0
        private var uSat = 0
        private var uScale = 0
        private var tex: SurfaceTexture? = null

        private var w = 1
        private var h = 1
        private val matrix = FloatArray(16)

        private var fboId = 0
        private var fboTex = 0
        private var fboW = 1
        private var fboH = 1

        private val quad: FloatBuffer = ByteBuffer
            .allocateDirect(4 * 4 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
                position(0)
            }

        private val uvs: FloatBuffer = ByteBuffer
            .allocateDirect(4 * 4 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
                position(0)
            }

        private val vertexSrc = """
            attribute vec4 aPos;
            attribute vec2 aUv;
            uniform vec2 uScale;
            varying vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos.xy * uScale, 0.0, 1.0);
            }
        """.trimIndent()

        private val fragmentSrc = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES uTex;
            uniform mat4 uMatrix;
            uniform vec2 uTexel;
            uniform float uSharp;
            uniform float uSat;
            void main() {
                vec2 uv = (uMatrix * vec4(vUv, 0.0, 1.0)).xy;
                vec3 c = texture2D(uTex, uv).rgb;
                vec3 col = c;
                if (uSharp > 0.001) {
                    vec3 n = texture2D(uTex, uv + vec2(0.0, -uTexel.y)).rgb;
                    vec3 s = texture2D(uTex, uv + vec2(0.0,  uTexel.y)).rgb;
                    vec3 e = texture2D(uTex, uv + vec2( uTexel.x, 0.0)).rgb;
                    vec3 wv = texture2D(uTex, uv + vec2(-uTexel.x, 0.0)).rgb;
                    vec3 blur = (n + s + e + wv) * 0.25;
                    vec3 sh = c + (c - blur) * uSharp;
                    vec3 mn = min(min(min(n, s), min(e, wv)), c);
                    vec3 mx = max(max(max(n, s), max(e, wv)), c);
                    col = clamp(sh, mn, mx);
                }
                float l = dot(col, vec3(0.299, 0.587, 0.114));
                col = mix(vec3(l), col, uSat);
                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """.trimIndent()

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_BLEND)
            program = build()
            aPos = GLES20.glGetAttribLocation(program, "aPos")
            aUv = GLES20.glGetAttribLocation(program, "aUv")
            uTex = GLES20.glGetUniformLocation(program, "uTex")
            uMatrix = GLES20.glGetUniformLocation(program, "uMatrix")
            uTexel = GLES20.glGetUniformLocation(program, "uTexel")
            uSharp = GLES20.glGetUniformLocation(program, "uSharp")
            uSat = GLES20.glGetUniformLocation(program, "uSat")
            uScale = GLES20.glGetUniformLocation(program, "uScale")

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texId = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
            )

            val st = SurfaceTexture(texId)
            st.setDefaultBufferSize(maxOf(2, w), maxOf(2, h))
            st.setOnFrameAvailableListener({ host.requestRender() }, Handler(Looper.getMainLooper()))
            tex = st
            host.surfaceTex = st
            host.post { host.surfaceCallback?.invoke(st) }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            w = maxOf(1, width)
            h = maxOf(1, height)
            GLES20.glViewport(0, 0, w, h)
            tex?.setDefaultBufferSize(w, h)
            host.post { host.requestRender() }
        }

        override fun onDrawFrame(gl: GL10?) {
            val st = tex ?: return
            try {
                st.updateTexImage()
                st.getTransformMatrix(matrix)
            } catch (_: Exception) {
                return
            }

            draw(w, h)

            val cb = pending
            if (cb != null) {
                pending = null
                capture(cb)
            }
        }

        private fun draw(width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glUniform1i(uTex, 0)
            GLES20.glUniformMatrix4fv(uMatrix, 1, false, matrix, 0)

            val tw = if (videoW > 0) videoW.toFloat() else width.toFloat()
            val th = if (videoH > 0) videoH.toFloat() else height.toFloat()
            GLES20.glUniform2f(uTexel, 1f / tw, 1f / th)
            GLES20.glUniform1f(uSharp, sharp)
            GLES20.glUniform1f(uSat, sat)

            val (sx, sy) = frameScale(width, height)
            GLES20.glUniform2f(uScale, sx, sy)

            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, uvs)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aUv)
        }

        private fun capture(cb: (Bitmap) -> Unit) {
            try {
                val tw = 180
                val th = maxOf(2, (tw.toFloat() * h / w).toInt())
                ensureFbo(tw, th)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
                draw(tw, th)
                val buf = ByteBuffer.allocateDirect(tw * th * 4).order(ByteOrder.nativeOrder())
                GLES20.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                buf.rewind()
                val raw = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                raw.copyPixelsFromBuffer(buf)
                val flip = Matrix().apply { preScale(1f, -1f) }
                val out = Bitmap.createBitmap(raw, 0, 0, tw, th, flip, true)
                raw.recycle()
                host.post { cb(out) }
            } catch (_: Throwable) {
                // без стеклянного фона — не критично
            }
        }

        private fun ensureFbo(width: Int, height: Int) {
            if (fboId != 0 && fboW == width && fboH == height) return
            if (fboId == 0) {
                val ids = IntArray(1)
                GLES20.glGenFramebuffers(1, ids, 0)
                fboId = ids[0]
            }
            if (fboTex != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(fboTex), 0)
            }
            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            fboTex = texIds[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
            )
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, fboTex, 0
            )
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            fboW = width
            fboH = height
        }

        private fun frameScale(width: Int, height: Int): Pair<Float, Float> {
            val m = mode
            if (m == 0 || videoW <= 0 || videoH <= 0 || width < 2 || height < 2) {
                return 1f to 1f
            }
            val videoAr = videoW.toFloat() / videoH
            val viewAr = width.toFloat() / height
            // VLC вписывает кадр в поверхность с чёрными полями — считаем размер контента
            val contentW: Float
            val contentH: Float
            if (videoAr > viewAr) {
                contentW = width.toFloat()
                contentH = contentW / videoAr
            } else {
                contentH = height.toFloat()
                contentW = contentH * videoAr
            }
            if (contentW < 2f || contentH < 2f) return 1f to 1f
            return if (m == 1) {
                val s = maxOf(width / contentW, height / contentH)
                s to s
            } else {
                (width / contentW) to (height / contentH)
            }
        }

        private fun build(): Int {
            val vs = compile(GLES20.GL_VERTEX_SHADER, vertexSrc)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            return p
        }

        private fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }
    }
}
