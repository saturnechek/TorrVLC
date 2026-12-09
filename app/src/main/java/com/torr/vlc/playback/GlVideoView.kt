package com.torr.vlc.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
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
 * а мы выводим его своим шейдером.
 *
 * Режимы апскейла (upscale):
 *  0 — билинейный + резкость/насыщенность (как раньше);
 *  1 — bicubic (Catmull-Rom);
 *  2 — Lanczos3;
 *  3 — FSR 1.0: EASU (адаптивный апскейл) + RCAS (контрастная резкость);
 *  4 — Anime4K (адаптация Original x2 для краёв аниме).
 *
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

    /** 0 — off, 1 — bicubic, 2 — lanczos3, 3 — FSR 1.0, 4 — Anime4K */
    var upscale: Int = 0
        set(v) {
            field = v
            renderer.upscale = v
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
        @Volatile var upscale = 0
        @Volatile var pending: ((Bitmap) -> Unit)? = null

        private var pSimple = 0
        private var pBicubic = 0
        private var pLanczos = 0
        private var pEasu = 0
        private var pRcas = 0
        private var pAnime = 0
        private var pPost = 0

        private var texId = 0
        private var tex: SurfaceTexture? = null

        private var w = 1
        private var h = 1
        private val matrix = FloatArray(16)

        // промежуточные буферы для двухпроходных фильтров
        private val sceneFbo = IntArray(2)
        private val sceneTex = IntArray(2)
        private var sceneW = 0
        private var sceneH = 0

        // буфер для «стеклянного» снимка
        private var fboId = 0
        private var fboTex = 0
        private var fboW = 1
        private var fboH = 1

        private var frameTex = 0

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

        /** Общие функции для фильтров, работающих с внешней текстурой VLC. */
        private val extHeader = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 vUv;
            uniform samplerExternalOES uTex;
            uniform mat4 uMatrix;
            uniform vec2 uVideo;
            uniform vec4 uContent;
            uniform vec2 uOrigin;
            uniform vec2 uSize;

            vec3 tap(vec2 p) {
                p = clamp(p, vec2(0.0), uVideo - 1.0);
                vec2 uv = uContent.xy + (p / uVideo) * (uContent.zw - uContent.xy);
                return texture2D(uTex, (uMatrix * vec4(uv, 0.0, 1.0)).xy).rgb;
            }

            vec2 srcPos() {
                return uOrigin + vUv * uSize;
            }
        """.trimIndent()

        private val simpleSrc = extHeader + """

            uniform float uSharp;
            uniform float uSat;

            void main() {
                vec2 p = srcPos();
                vec3 c = tap(p);
                vec3 col = c;
                if (uSharp > 0.001) {
                    vec3 n = tap(p - vec2(0.0, 1.0));
                    vec3 s = tap(p + vec2(0.0, 1.0));
                    vec3 e = tap(p + vec2(1.0, 0.0));
                    vec3 wv = tap(p - vec2(1.0, 0.0));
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

        private val bicubicSrc = extHeader + """

            void main() {
                vec2 pos = srcPos() - 0.5;
                vec2 base = floor(pos);
                vec2 f = pos - base;

                float fx2 = f.x * f.x;
                float fx3 = fx2 * f.x;
                float wx0 = -0.5 * fx3 + fx2 - 0.5 * f.x;
                float wx1 = 1.5 * fx3 - 2.5 * fx2 + 1.0;
                float wx2 = -1.5 * fx3 + 2.0 * fx2 + 0.5 * f.x;
                float wx3 = 0.5 * fx3 - 0.5 * fx2;

                float fy2 = f.y * f.y;
                float fy3 = fy2 * f.y;
                float wy0 = -0.5 * fy3 + fy2 - 0.5 * f.y;
                float wy1 = 1.5 * fy3 - 2.5 * fy2 + 1.0;
                float wy2 = -1.5 * fy3 + 2.0 * fy2 + 0.5 * f.y;
                float wy3 = 0.5 * fy3 - 0.5 * fy2;

                vec3 c00 = tap(base + vec2(-1.0, -1.0));
                vec3 c10 = tap(base + vec2( 0.0, -1.0));
                vec3 c20 = tap(base + vec2( 1.0, -1.0));
                vec3 c30 = tap(base + vec2( 2.0, -1.0));
                vec3 c01 = tap(base + vec2(-1.0,  0.0));
                vec3 c11 = tap(base + vec2( 0.0,  0.0));
                vec3 c21 = tap(base + vec2( 1.0,  0.0));
                vec3 c31 = tap(base + vec2( 2.0,  0.0));
                vec3 c02 = tap(base + vec2(-1.0,  1.0));
                vec3 c12 = tap(base + vec2( 0.0,  1.0));
                vec3 c22 = tap(base + vec2( 1.0,  1.0));
                vec3 c32 = tap(base + vec2( 2.0,  1.0));
                vec3 c03 = tap(base + vec2(-1.0,  2.0));
                vec3 c13 = tap(base + vec2( 0.0,  2.0));
                vec3 c23 = tap(base + vec2( 1.0,  2.0));
                vec3 c33 = tap(base + vec2( 2.0,  2.0));

                vec3 col = c00 * wx0 * wy0 + c10 * wx1 * wy0 + c20 * wx2 * wy0 + c30 * wx3 * wy0
                         + c01 * wx0 * wy1 + c11 * wx1 * wy1 + c21 * wx2 * wy1 + c31 * wx3 * wy1
                         + c02 * wx0 * wy2 + c12 * wx1 * wy2 + c22 * wx2 * wy2 + c32 * wx3 * wy2
                         + c03 * wx0 * wy3 + c13 * wx1 * wy3 + c23 * wx2 * wy3 + c33 * wx3 * wy3;

                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """.trimIndent()

        private val lanczosSrc = extHeader + """

            float lanczos(float x) {
                x = abs(x);
                if (x < 0.0001) return 1.0;
                if (x >= 3.0) return 0.0;
                float px = 3.14159265 * x;
                return (sin(px) / px) * (sin(px / 3.0) / (px / 3.0));
            }

            void main() {
                vec2 pos = srcPos() - 0.5;
                vec2 base = floor(pos);
                vec2 f = pos - base;

                float wx0 = lanczos(-2.0 - f.x);
                float wx1 = lanczos(-1.0 - f.x);
                float wx2 = lanczos( 0.0 - f.x);
                float wx3 = lanczos( 1.0 - f.x);
                float wx4 = lanczos( 2.0 - f.x);
                float wx5 = lanczos( 3.0 - f.x);
                float wy0 = lanczos(-2.0 - f.y);
                float wy1 = lanczos(-1.0 - f.y);
                float wy2 = lanczos( 0.0 - f.y);
                float wy3 = lanczos( 1.0 - f.y);
                float wy4 = lanczos( 2.0 - f.y);
                float wy5 = lanczos( 3.0 - f.y);

                vec3 r0 = tap(base + vec2(-2.0, -2.0)) * wx0 + tap(base + vec2(-1.0, -2.0)) * wx1
                        + tap(base + vec2( 0.0, -2.0)) * wx2 + tap(base + vec2( 1.0, -2.0)) * wx3
                        + tap(base + vec2( 2.0, -2.0)) * wx4 + tap(base + vec2( 3.0, -2.0)) * wx5;
                vec3 r1 = tap(base + vec2(-2.0, -1.0)) * wx0 + tap(base + vec2(-1.0, -1.0)) * wx1
                        + tap(base + vec2( 0.0, -1.0)) * wx2 + tap(base + vec2( 1.0, -1.0)) * wx3
                        + tap(base + vec2( 2.0, -1.0)) * wx4 + tap(base + vec2( 3.0, -1.0)) * wx5;
                vec3 r2 = tap(base + vec2(-2.0,  0.0)) * wx0 + tap(base + vec2(-1.0,  0.0)) * wx1
                        + tap(base + vec2( 0.0,  0.0)) * wx2 + tap(base + vec2( 1.0,  0.0)) * wx3
                        + tap(base + vec2( 2.0,  0.0)) * wx4 + tap(base + vec2( 3.0,  0.0)) * wx5;
                vec3 r3 = tap(base + vec2(-2.0,  1.0)) * wx0 + tap(base + vec2(-1.0,  1.0)) * wx1
                        + tap(base + vec2( 0.0,  1.0)) * wx2 + tap(base + vec2( 1.0,  1.0)) * wx3
                        + tap(base + vec2( 2.0,  1.0)) * wx4 + tap(base + vec2( 3.0,  1.0)) * wx5;
                vec3 r4 = tap(base + vec2(-2.0,  2.0)) * wx0 + tap(base + vec2(-1.0,  2.0)) * wx1
                        + tap(base + vec2( 0.0,  2.0)) * wx2 + tap(base + vec2( 1.0,  2.0)) * wx3
                        + tap(base + vec2( 2.0,  2.0)) * wx4 + tap(base + vec2( 3.0,  2.0)) * wx5;
                vec3 r5 = tap(base + vec2(-2.0,  3.0)) * wx0 + tap(base + vec2(-1.0,  3.0)) * wx1
                        + tap(base + vec2( 0.0,  3.0)) * wx2 + tap(base + vec2( 1.0,  3.0)) * wx3
                        + tap(base + vec2( 2.0,  3.0)) * wx4 + tap(base + vec2( 3.0,  3.0)) * wx5;

                vec3 col = r0 * wy0 + r1 * wy1 + r2 * wy2 + r3 * wy3 + r4 * wy4 + r5 * wy5;
                float wsum = (wx0 + wx1 + wx2 + wx3 + wx4 + wx5) * (wy0 + wy1 + wy2 + wy3 + wy4 + wy5);
                gl_FragColor = vec4(clamp(col / max(wsum, 0.0001), 0.0, 1.0), 1.0);
            }
        """.trimIndent()

        /** FSR 1.0 EASU — адаптивный пространственный апскейл. */
        private val easuSrc = extHeader + """

            float lum(vec3 c) {
                return c.b * 0.5 + c.r * 0.5 + c.g;
            }

            void acumDir(inout vec2 dir, inout float len, vec2 f, float w,
                         float lA, float lB, float lC, float lD, float lE) {
                float dc = lD - lC;
                float cb = lC - lB;
                float lenX = max(abs(dc), abs(cb));
                lenX = 1.0 / max(lenX, 0.00001);
                float dirX = lD - lB;
                dir.x += dirX * w;
                lenX = clamp(abs(dirX) * lenX, 0.0, 1.0);
                lenX *= lenX;
                len += lenX * w;

                float ec = lE - lC;
                float ca = lC - lA;
                float lenY = max(abs(ec), abs(ca));
                lenY = 1.0 / max(lenY, 0.00001);
                float dirY = lE - lA;
                dir.y += dirY * w;
                lenY = clamp(abs(dirY) * lenY, 0.0, 1.0);
                lenY *= lenY;
                len += lenY * w;
            }

            void acumTap(inout vec3 aC, inout float aW, vec2 off, vec2 dir,
                         vec2 len2, float lob, float clp, vec3 c) {
                vec2 v = vec2(
                    off.x * dir.x + off.y * dir.y,
                    off.x * (-dir.y) + off.y * dir.x
                );
                v *= len2;
                float d2 = min(dot(v, v), clp);
                float wB = 0.4 * d2 - 1.0;
                float wA = lob * d2 - 1.0;
                wB *= wB;
                wA *= wA;
                wB = 1.5625 * wB - 0.5625;
                float w = wB * wA;
                aC += c * w;
                aW += w;
            }

            void main() {
                vec2 pp = srcPos();
                vec2 fp = floor(pp);
                vec2 f = pp - fp;

                vec3 b  = tap(fp + vec2( 0.0, -1.0));
                vec3 c  = tap(fp + vec2( 1.0, -1.0));
                vec3 e  = tap(fp + vec2(-1.0,  0.0));
                vec3 ff = tap(fp);
                vec3 g  = tap(fp + vec2( 1.0,  0.0));
                vec3 hh = tap(fp + vec2( 2.0,  0.0));
                vec3 i  = tap(fp + vec2(-1.0,  1.0));
                vec3 j  = tap(fp + vec2( 0.0,  1.0));
                vec3 k  = tap(fp + vec2( 1.0,  1.0));
                vec3 l  = tap(fp + vec2( 2.0,  1.0));
                vec3 n  = tap(fp + vec2( 0.0,  2.0));
                vec3 o  = tap(fp + vec2( 1.0,  2.0));

                float bL = lum(b);
                float cL = lum(c);
                float iL = lum(i);
                float jL = lum(j);
                float fL = lum(ff);
                float eL = lum(e);
                float kL = lum(k);
                float lL = lum(l);
                float hL = lum(hh);
                float gL = lum(g);
                float oL = lum(o);
                float nL = lum(n);

                vec2 dir = vec2(0.0);
                float len = 0.0;
                acumDir(dir, len, f, (1.0 - f.x) * (1.0 - f.y), bL, eL, fL, gL, jL);
                acumDir(dir, len, f, f.x * (1.0 - f.y),         cL, fL, gL, hL, kL);
                acumDir(dir, len, f, (1.0 - f.x) * f.y,         fL, iL, jL, kL, nL);
                acumDir(dir, len, f, f.x * f.y,                 gL, jL, kL, lL, oL);

                float dr = dot(dir, dir);
                if (dr < 1.0 / 32768.0) {
                    dir = vec2(1.0, 0.0);
                } else {
                    dir *= inversesqrt(dr);
                }
                len *= 0.5;
                len *= len;

                float stretch = dot(dir, dir) / max(abs(dir.x), abs(dir.y));
                vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
                float lob = 0.5 + (0.21 - 0.5) * len;
                float clp = 1.0 / lob;

                vec3 mn = min(min(ff, g), min(j, k));
                vec3 mx = max(max(ff, g), max(j, k));

                vec3 aC = vec3(0.0);
                float aW = 0.0;
                acumTap(aC, aW, vec2( 0.0, -1.0) - f, dir, len2, lob, clp, b);
                acumTap(aC, aW, vec2( 1.0, -1.0) - f, dir, len2, lob, clp, c);
                acumTap(aC, aW, vec2(-1.0,  1.0) - f, dir, len2, lob, clp, i);
                acumTap(aC, aW, vec2( 0.0,  1.0) - f, dir, len2, lob, clp, j);
                acumTap(aC, aW, vec2( 0.0,  0.0) - f, dir, len2, lob, clp, ff);
                acumTap(aC, aW, vec2(-1.0,  0.0) - f, dir, len2, lob, clp, e);
                acumTap(aC, aW, vec2( 1.0,  1.0) - f, dir, len2, lob, clp, k);
                acumTap(aC, aW, vec2( 2.0,  1.0) - f, dir, len2, lob, clp, l);
                acumTap(aC, aW, vec2( 2.0,  0.0) - f, dir, len2, lob, clp, hh);
                acumTap(aC, aW, vec2( 1.0,  0.0) - f, dir, len2, lob, clp, g);
                acumTap(aC, aW, vec2( 1.0,  2.0) - f, dir, len2, lob, clp, o);
                acumTap(aC, aW, vec2( 0.0,  2.0) - f, dir, len2, lob, clp, n);

                vec3 col = clamp(aC / max(aW, 0.00001), mn, mx);
                gl_FragColor = vec4(col, 1.0);
            }
        """.trimIndent()

        /** Anime4K Original x2 (адаптация под одиночный проход): усиление краёв по градиенту. */
        private val animeSrc = extHeader + """

            float luma(vec3 c) {
                return dot(c, vec3(0.299, 0.587, 0.114));
            }

            float edgePower(float x) {
                float x2 = x * x;
                float x3 = x2 * x;
                float x4 = x2 * x2;
                float x5 = x2 * x3;
                return 11.68129591 * x5 - 42.46906057 * x4 + 60.28286266 * x3
                     - 41.84451327 * x2 + 14.05517353 * x - 1.08152193;
            }

            void main() {
                vec2 p = srcPos();
                vec3 c = tap(p);

                float tl = luma(tap(p + vec2(-1.0, -1.0)));
                float t  = luma(tap(p + vec2( 0.0, -1.0)));
                float tr = luma(tap(p + vec2( 1.0, -1.0)));
                float l  = luma(tap(p + vec2(-1.0,  0.0)));
                float r  = luma(tap(p + vec2( 1.0,  0.0)));
                float bl = luma(tap(p + vec2(-1.0,  1.0)));
                float b  = luma(tap(p + vec2( 0.0,  1.0)));
                float br = luma(tap(p + vec2( 1.0,  1.0)));

                float gx = (tr + 2.0 * r + br) - (tl + 2.0 * l + bl);
                float gy = (bl + 2.0 * b + br) - (tl + 2.0 * t + tr);
                float norm = clamp(sqrt(gx * gx + gy * gy) * 0.5, 0.0, 1.0);
                float dval = clamp(edgePower(norm) * 0.75, 0.0, 1.0);

                if (dval < 0.02) {
                    gl_FragColor = vec4(c, 1.0);
                    return;
                }

                float ratio = abs(gx) / max(abs(gx) + abs(gy), 0.00001);
                vec3 xv = tap(p + vec2(-sign(gx), 0.0));
                vec3 yv = tap(p + vec2(0.0, -sign(gy)));
                vec3 avg = xv * ratio + yv * (1.0 - ratio);
                vec3 col = mix(c, avg, dval);
                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """.trimIndent()

        private val rcasSrc = """
            precision highp float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec2 uTexel;
            uniform float uSharp;
            uniform float uSat;

            float lum(vec3 c) {
                return c.b * 0.5 + c.r * 0.5 + c.g;
            }

            void main() {
                vec3 bb = texture2D(uTex, vUv + vec2(0.0, -uTexel.y)).rgb;
                vec3 dd = texture2D(uTex, vUv + vec2(-uTexel.x, 0.0)).rgb;
                vec3 ee = texture2D(uTex, vUv).rgb;
                vec3 f  = texture2D(uTex, vUv + vec2(uTexel.x, 0.0)).rgb;
                vec3 hh = texture2D(uTex, vUv + vec2(0.0, uTexel.y)).rgb;

                float bL = lum(bb);
                float dL = lum(dd);
                float eL = lum(ee);
                float fL = lum(f);
                float hL = lum(hh);

                float nz = 0.25 * (bL + dL + fL + hL) - eL;
                float rng = max(max(max(bL, dL), max(eL, fL)), hL)
                          - min(min(min(bL, dL), min(eL, fL)), hL);
                nz = clamp(abs(nz) / max(rng, 0.00001), 0.0, 1.0);
                nz = -0.5 * nz + 1.0;

                vec3 mn = min(min(bb, dd), min(f, hh));
                vec3 mx = max(max(bb, dd), max(f, hh));

                vec3 hitMin = min(mn, ee) / max(4.0 * mx, vec3(0.00001));
                vec3 hitMax = (vec3(1.0) - max(mx, ee)) / min(4.0 * mn - vec3(4.0), vec3(-0.00001));
                vec3 lobeC = max(-hitMin, hitMax);
                float lobe = max(-(0.25 - 0.0625), min(max(lobeC.r, max(lobeC.g, lobeC.b)), 0.0));
                lobe *= uSharp * nz;

                float rcpL = 1.0 / (4.0 * lobe + 1.0);
                vec3 col = (lobe * (bb + dd + hh + f) + ee) * rcpL;

                float l = dot(col, vec3(0.299, 0.587, 0.114));
                col = mix(vec3(l), col, uSat);
                gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        """.trimIndent()

        private val postSrc = """
            precision highp float;
            varying vec2 vUv;
            uniform sampler2D uTex;
            uniform vec2 uTexel;
            uniform float uSharp;
            uniform float uSat;

            void main() {
                vec3 c = texture2D(uTex, vUv).rgb;
                vec3 col = c;
                if (uSharp > 0.001) {
                    vec3 n = texture2D(uTex, vUv + vec2(0.0, -uTexel.y)).rgb;
                    vec3 s = texture2D(uTex, vUv + vec2(0.0, uTexel.y)).rgb;
                    vec3 e = texture2D(uTex, vUv + vec2(uTexel.x, 0.0)).rgb;
                    vec3 wv = texture2D(uTex, vUv + vec2(-uTexel.x, 0.0)).rgb;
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

            pSimple = build(simpleSrc)
            pBicubic = build(bicubicSrc)
            pLanczos = build(lanczosSrc)
            pEasu = build(easuSrc)
            pRcas = build(rcasSrc)
            pAnime = build(animeSrc)
            pPost = build(postSrc)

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

            drawPipeline(w, h)

            val cb = pending
            if (cb != null) {
                pending = null
                capture(cb)
            }
        }

        // ---------------- render passes ----------------

        private fun contentRect(width: Int, height: Int): RectF {
            val vw = if (videoW > 0) videoW.toFloat() else width.toFloat()
            val vh = if (videoH > 0) videoH.toFloat() else height.toFloat()
            val videoAr = vw / vh
            val viewAr = width.toFloat() / height.toFloat()
            val cw: Float
            val ch: Float
            if (videoAr > viewAr) {
                cw = width.toFloat()
                ch = cw / videoAr
            } else {
                ch = height.toFloat()
                cw = ch * videoAr
            }
            val u0 = ((width - cw) * 0.5f) / width
            val v0 = ((height - ch) * 0.5f) / height
            return RectF(u0, v0, u0 + cw / width, v0 + ch / height)
        }

        private fun drawPipeline(width: Int, height: Int) {
            val content = contentRect(width, height)

            // исходная область в пикселях видео
            val vw = if (videoW > 0) videoW.toFloat() else width.toFloat()
            val vh = if (videoH > 0) videoH.toFloat() else height.toFloat()
            val videoAr = vw / vh
            val viewAr = width.toFloat() / height.toFloat()
            var ox = 0f
            var oy = 0f
            var sx = vw
            var sy = vh
            if (mode == 1) {
                if (videoAr > viewAr) {
                    sx = vh * viewAr
                    ox = (vw - sx) * 0.5f
                } else {
                    sy = vw / viewAr
                    oy = (vh - sy) * 0.5f
                }
            }
            val destX = if (mode == 0) content.width() else 1f
            val destY = if (mode == 0) content.height() else 1f

            val filterProg = when (upscale) {
                1 -> pBicubic
                2 -> pLanczos
                3 -> pEasu
                4 -> pAnime
                else -> 0
            }
            val filterReady = filterProg != 0 && (upscale == 3 || pPost != 0) &&
                (upscale != 3 || pRcas != 0)
            val useFilter = upscale != 0 && videoW > 0 && videoH > 0 && filterReady

            if (!useFilter) {
                beginPass(pSimple, 0, width, height, destX, destY)
                bindExternal()
                setSourceUniforms(pSimple, content, ox, oy, sx, sy)
                GLES20.glUniform1f(loc(pSimple, "uSharp"), sharp)
                GLES20.glUniform1f(loc(pSimple, "uSat"), sat)
                drawQuad()
                endPass()
                return
            }

            ensureSceneFbos(width, height)
            when (upscale) {
                2 -> { // Lanczos3
                    beginPass(pLanczos, sceneFbo[0], width, height, destX, destY)
                    bindExternal()
                    setSourceUniforms(pLanczos, content, ox, oy, sx, sy)
                    drawQuad()
                    drawPost(sceneTex[0], width, height, 1f, 1f)
                }

                3 -> { // FSR 1.0
                    beginPass(pEasu, sceneFbo[0], width, height, destX, destY)
                    bindExternal()
                    setSourceUniforms(pEasu, content, ox, oy, sx, sy)
                    drawQuad()
                    // RCAS + насыщенность
                    beginPass(pRcas, 0, width, height, 1f, 1f)
                    bindSceneTex(sceneTex[0], pRcas)
                    GLES20.glUniform2f(loc(pRcas, "uTexel"), 1f / width, 1f / height)
                    GLES20.glUniform1f(loc(pRcas, "uSharp"), (0.30f + sharp * 1.2f).coerceIn(0f, 1f))
                    GLES20.glUniform1f(loc(pRcas, "uSat"), sat)
                    drawQuad()
                    endPass()
                }

                4 -> { // Anime4K
                    beginPass(pAnime, sceneFbo[0], width, height, destX, destY)
                    bindExternal()
                    setSourceUniforms(pAnime, content, ox, oy, sx, sy)
                    drawQuad()
                    drawPost(sceneTex[0], width, height, 1f, 1f)
                }

                else -> { // bicubic
                    beginPass(pBicubic, sceneFbo[0], width, height, destX, destY)
                    bindExternal()
                    setSourceUniforms(pBicubic, content, ox, oy, sx, sy)
                    drawQuad()
                    drawPost(sceneTex[0], width, height, 1f, 1f)
                }
            }
        }

        private fun drawPost(tex2d: Int, width: Int, height: Int, scaleX: Float, scaleY: Float) {
            beginPass(pPost, 0, width, height, scaleX, scaleY)
            bindSceneTex(tex2d, pPost)
            GLES20.glUniform2f(loc(pPost, "uTexel"), 1f / width, 1f / height)
            GLES20.glUniform1f(loc(pPost, "uSharp"), sharp)
            GLES20.glUniform1f(loc(pPost, "uSat"), sat)
            drawQuad()
            endPass()
        }

        private fun beginPass(prog: Int, fbo: Int, width: Int, height: Int, sx: Float, sy: Float) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glViewport(0, 0, width, height)
            if (fbo == 0) {
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            } else {
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            }
            GLES20.glUseProgram(prog)
            GLES20.glUniform2f(loc(prog, "uScale"), sx, sy)
            GLES20.glEnableVertexAttribArray(0)
            GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glEnableVertexAttribArray(1)
            GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 0, uvs)
        }

        private fun drawQuad() {
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        private fun endPass() {
            GLES20.glDisableVertexAttribArray(0)
            GLES20.glDisableVertexAttribArray(1)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }

        private fun bindExternal() {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        }

        private fun bindSceneTex(tex2d: Int, prog: Int) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex2d)
            GLES20.glUniform1i(loc(prog, "uTex"), 0)
        }

        private fun setSourceUniforms(
            prog: Int,
            content: RectF,
            ox: Float,
            oy: Float,
            sx: Float,
            sy: Float
        ) {
            GLES20.glUniformMatrix4fv(loc(prog, "uMatrix"), 1, false, matrix, 0)
            GLES20.glUniform2f(
                loc(prog, "uVideo"),
                if (videoW > 0) videoW.toFloat() else 1f,
                if (videoH > 0) videoH.toFloat() else 1f
            )
            GLES20.glUniform4f(loc(prog, "uContent"), content.left, content.top, content.right, content.bottom)
            GLES20.glUniform2f(loc(prog, "uOrigin"), ox, oy)
            GLES20.glUniform2f(loc(prog, "uSize"), sx, sy)
        }

        private fun loc(prog: Int, name: String): Int =
            GLES20.glGetUniformLocation(prog, name)

        // ---------------- scene FBOs ----------------

        private fun ensureSceneFbos(width: Int, height: Int) {
            if (sceneFbo[0] == 0) {
                GLES20.glGenFramebuffers(2, sceneFbo, 0)
                GLES20.glGenTextures(2, sceneTex, 0)
            }
            if (sceneW == width && sceneH == height) return
            for (i in 0..1) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneTex[i])
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
                )
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sceneFbo[i])
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, sceneTex[i], 0
                )
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            sceneW = width
            sceneH = height
        }

        // ---------------- capture ----------------

        private fun capture(cb: (Bitmap) -> Unit) {
            try {
                val tw = 180
                val th = maxOf(2, (tw.toFloat() * h / w).toInt())
                ensureFbo(tw, th)
                val content = contentRect(tw, th)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
                GLES20.glViewport(0, 0, tw, th)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glUseProgram(pSimple)
                GLES20.glUniform2f(loc(pSimple, "uScale"), content.width(), content.height())
                GLES20.glEnableVertexAttribArray(0)
                GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
                GLES20.glEnableVertexAttribArray(1)
                GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 0, uvs)
                bindExternal()
                val capW = if (videoW > 0) videoW.toFloat() else tw.toFloat()
                val capH = if (videoH > 0) videoH.toFloat() else th.toFloat()
                setSourceUniforms(pSimple, content, 0f, 0f, capW, capH)
                GLES20.glUniform1f(loc(pSimple, "uSharp"), 0f)
                GLES20.glUniform1f(loc(pSimple, "uSat"), 1f)
                drawQuad()
                GLES20.glDisableVertexAttribArray(0)
                GLES20.glDisableVertexAttribArray(1)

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

        // ---------------- shaders ----------------

        private fun build(fragmentSrc: String): Int {
            val vs = compile(GLES20.GL_VERTEX_SHADER, vertexSrc)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glBindAttribLocation(p, 0, "aPos")
            GLES20.glBindAttribLocation(p, 1, "aUv")
            GLES20.glLinkProgram(p)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                android.util.Log.e("GlVideoView", "link: " + GLES20.glGetProgramInfoLog(p))
            }
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            return if (ok[0] == 0) 0 else p
        }

        private fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                android.util.Log.e("GlVideoView", "shader: " + GLES20.glGetShaderInfoLog(s))
            }
            return s
        }
    }
}
