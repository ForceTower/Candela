package dev.forcetower.candela.player.dovi.gl

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import dev.forcetower.candela.dovi.DoviReshapeParams
import dev.forcetower.candela.dovi.Pq
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

/**
 * Renders Dolby Vision profile 5 base layer frames into an HDR10 (BT.2020 PQ) output surface.
 *
 * The video decoder outputs into [inputSurface] (a SurfaceTexture); every frame is reshaped and
 * colour converted on the GPU with that frame's RPU parameters (looked up in [timeline]) and
 * drawn into the output window surface with a BT.2020 PQ colour space, keeping the frame's
 * presentation time. Without PQ output support the shader tone maps to SDR instead.
 */
class DoviGlRenderer(private val timeline: DoviFrameTimeline) {
    private val thread = HandlerThread("DoviGlRenderer").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outputWidth = 0
    private var outputHeight = 0

    private var program = 0
    private var texture = 0
    private var uniformBuffer = 0
    private var texTransformLocation = 0
    private val texTransform = FloatArray(16)
    private val slots: FloatBuffer = ByteBuffer.allocateDirect(DoviShaders.SLOTS * 16).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var uploadedParams: DoviReshapeParams? = null

    private lateinit var surfaceTexture: SurfaceTexture
    lateinit var inputSurface: Surface
        private set

    /** True when the output window is BT.2020 PQ (HDR10); false means SDR tone mapping. */
    @Volatile var hdrOutput: Boolean = false
        private set

    val framesRendered = AtomicLong()
    val framesWithoutParams = AtomicLong()

    @Volatile var error: String? = null
        private set

    private var supportsPq = false
    private var supportsSmpte2086 = false
    private var supportsCta8613 = false

    init {
        val latch = CountDownLatch(1)
        handler.post {
            try {
                setUp()
            } catch (e: RuntimeException) {
                error = e.message
                Log.e(TAG, "GL setup failed", e)
            } finally {
                latch.countDown()
            }
        }
        latch.await()
        error?.let { throw IllegalStateException("Dolby Vision GL renderer: $it") }
    }

    private var pendingOutput: Surface? = null

    /**
     * Sets (or clears) the window the reconstructed frames are drawn into. EGL connects to it
     * lazily, on the first decoded frame: only then is the decoder guaranteed to have moved to
     * [inputSurface] and released the window (a surface takes a single producer).
     */
    fun setOutputSurface(surface: Surface?, width: Int, height: Int) {
        handler.post {
            destroyWindowSurface()
            pendingOutput = surface
            outputWidth = width
            outputHeight = height
        }
    }

    fun setOutputSize(width: Int, height: Int) {
        handler.post {
            outputWidth = width
            outputHeight = height
        }
    }

    /** Releases GL resources; returns once the output window is disconnected. */
    fun release() {
        val latch = CountDownLatch(1)
        handler.post {
            destroyWindowSurface()
            pendingOutput = null
            latch.countDown()
            if (program != 0) GLES30.glDeleteProgram(program)
            if (texture != 0) GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
            if (uniformBuffer != 0) GLES30.glDeleteBuffers(1, intArrayOf(uniformBuffer), 0)
            surfaceTexture.release()
            inputSurface.release()
            if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
            thread.quitSafely()
        }
        latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
        val extensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty()
        supportsPq = "EGL_EXT_gl_colorspace_bt2020_pq" in extensions
        supportsSmpte2086 = "EGL_EXT_surface_SMPTE2086_metadata" in extensions
        supportsCta8613 = "EGL_EXT_surface_CTA861_3_metadata" in extensions

        config = chooseConfig(10, 2) ?: chooseConfig(8, 8) ?: error("No EGL config")
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        pbuffer = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) { "eglMakeCurrent failed" }

        val glExtensions = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()
        check("GL_EXT_YUV_target" in glExtensions) { "GL_EXT_YUV_target not supported" }

        program = buildProgram()
        texTransformLocation = GLES30.glGetUniformLocation(program, "uTexTransform")
        val blockIndex = GLES30.glGetUniformBlockIndex(program, "DoviParams")
        GLES30.glUniformBlockBinding(program, blockIndex, 0)
        val buffers = IntArray(1)
        GLES30.glGenBuffers(1, buffers, 0)
        uniformBuffer = buffers[0]
        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, uniformBuffer)
        GLES30.glBufferData(GLES30.GL_UNIFORM_BUFFER, DoviShaders.SLOTS * 16, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, uniformBuffer)

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        texture = textures[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        surfaceTexture = SurfaceTexture(texture)
        surfaceTexture.setOnFrameAvailableListener({ drawFrame() }, handler)
        inputSurface = Surface(surfaceTexture)
        setUpGeometry()
    }

    private fun chooseConfig(colorBits: Int, alphaBits: Int): EGLConfig? {
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, colorBits,
            EGL14.EGL_GREEN_SIZE, colorBits,
            EGL14.EGL_BLUE_SIZE, colorBits,
            EGL14.EGL_ALPHA_SIZE, alphaBits,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) return null
        return configs[0]
    }

    private fun createWindowSurface(surface: Surface) {
        uploadedParams = null
        val pq = supportsPq && config != null && colorBits() >= 10
        val attributes = if (pq) intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_PQ_EXT, EGL14.EGL_NONE) else intArrayOf(EGL14.EGL_NONE)
        windowSurface = EGL14.eglCreateWindowSurface(display, config, surface, attributes, 0)
        if (windowSurface == EGL14.EGL_NO_SURFACE && pq) {
            windowSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            hdrOutput = false
        } else {
            hdrOutput = pq
        }
        if (windowSurface == EGL14.EGL_NO_SURFACE) {
            error = "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}"
            Log.e(TAG, error!!)
        }
    }

    private fun colorBits(): Int {
        val value = IntArray(1)
        EGL14.eglGetConfigAttrib(display, config, EGL14.EGL_RED_SIZE, value, 0)
        return value[0]
    }

    private fun destroyWindowSurface() {
        if (windowSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
            EGL14.eglDestroySurface(display, windowSurface)
            windowSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private fun drawFrame() {
        surfaceTexture.updateTexImage()
        if (windowSurface == EGL14.EGL_NO_SURFACE) {
            val output = pendingOutput ?: return
            if (!output.isValid) return
            createWindowSurface(output)
            if (windowSurface == EGL14.EGL_NO_SURFACE) {
                pendingOutput = null // Don't retry every frame; wait for a new surface.
                return
            }
        }
        val timestampNs = surfaceTexture.timestamp
        val params = timeline.paramsForBuffer(timestampNs)
        if (params == null) {
            framesWithoutParams.incrementAndGet()
            return
        }
        EGL14.eglMakeCurrent(display, windowSurface, windowSurface, context)
        if (params !== uploadedParams) {
            uploadParams(params)
            setHdrMetadata(params)
            uploadedParams = params
        }
        surfaceTexture.getTransformMatrix(texTransform)
        GLES30.glViewport(0, 0, outputWidth, outputHeight)
        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(texTransformLocation, 1, false, texTransform, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, 0, uniformBuffer)
        GLES30.glBindVertexArray(vertexArray)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(display, windowSurface, timestampNs)
        if (EGL14.eglSwapBuffers(display, windowSurface)) framesRendered.incrementAndGet()
    }

    /** Packs [params] into the std140 uniform block layout of [DoviShaders.FRAGMENT]. */
    private fun uploadParams(p: DoviReshapeParams) {
        val s = FloatArray(DoviShaders.SLOTS * 4)
        fun put(slot: Int, x: Float, y: Float = 0f, z: Float = 0f, w: Float = 0f) {
            s[slot * 4] = x
            s[slot * 4 + 1] = y
            s[slot * 4 + 2] = z
            s[slot * 4 + 3] = w
        }
        put(DoviShaders.SLOT_PIVOT_LO, p.pivots[0].first(), p.pivots[1].first(), p.pivots[2].first())
        put(DoviShaders.SLOT_PIVOT_HI, p.pivots[0].last(), p.pivots[1].last(), p.pivots[2].last())
        for (c in 0 until 3) {
            val interior = FloatArray(8) { 1e9f }
            for (i in 1 until p.pivots[c].size - 1) interior[i - 1] = p.pivots[c][i]
            put(DoviShaders.SLOT_PIVOTS + c * 2, interior[0], interior[1], interior[2], interior[3])
            put(DoviShaders.SLOT_PIVOTS + c * 2 + 1, interior[4], interior[5], interior[6], interior[7])
            var mmrIndex = 0
            for (piece in 0 until p.pivots[c].size - 1) {
                val slot = DoviShaders.SLOT_COEFFS + c * 8 + piece
                if (p.method[c][piece] == 0) {
                    val k = p.polyCoef[c][piece]
                    put(slot, k[0], k[1], k[2], 0f)
                } else {
                    val order = p.mmrOrder[c][piece]
                    put(slot, p.mmrConstant[c][piece], mmrIndex.toFloat(), 0f, order.toFloat())
                    for (j in 0 until order) {
                        val k = p.mmrCoef[c][piece][j]
                        val base = DoviShaders.SLOT_MMR + c * 48 + mmrIndex
                        if (mmrIndex + 1 < 48) {
                            put(base, k[0], k[1], k[2], 0f)
                            put(base + 1, k[3], k[4], k[5], k[6])
                        }
                        mmrIndex += 2
                    }
                }
            }
        }
        for (r in 0 until 3) {
            put(DoviShaders.SLOT_NONLINEAR + r, p.nonlinear[r * 3], p.nonlinear[r * 3 + 1], p.nonlinear[r * 3 + 2])
            put(DoviShaders.SLOT_LMS + r, p.lmsToRgb[r * 3], p.lmsToRgb[r * 3 + 1], p.lmsToRgb[r * 3 + 2])
        }
        put(DoviShaders.SLOT_OFFSET, p.nonlinearOffset[0], p.nonlinearOffset[1], p.nonlinearOffset[2])
        // The YUV_target sampler returns code / (2^10 - 1); reshaping works on code / 2^10.
        put(DoviShaders.SLOT_MISC, 1023f / 1024f, if (hdrOutput) 0f else 1f, 203f, 1000f)
        slots.clear()
        slots.put(s)
        slots.position(0)
        GLES30.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, uniformBuffer)
        GLES30.glBufferSubData(GLES30.GL_UNIFORM_BUFFER, 0, s.size * 4, slots)
    }

    /** Static HDR10 metadata for the output surface (BT.2020 primaries, D65). */
    private fun setHdrMetadata(p: DoviReshapeParams) {
        if (!hdrOutput || windowSurface == EGL14.EGL_NO_SURFACE) return
        if (supportsSmpte2086) {
            val scale = EGL_METADATA_SCALING_EXT
            val values = listOf(
                EGL_SMPTE2086_DISPLAY_PRIMARY_RX_EXT to 0.708f, EGL_SMPTE2086_DISPLAY_PRIMARY_RY_EXT to 0.292f,
                EGL_SMPTE2086_DISPLAY_PRIMARY_GX_EXT to 0.170f, EGL_SMPTE2086_DISPLAY_PRIMARY_GY_EXT to 0.797f,
                EGL_SMPTE2086_DISPLAY_PRIMARY_BX_EXT to 0.131f, EGL_SMPTE2086_DISPLAY_PRIMARY_BY_EXT to 0.046f,
                EGL_SMPTE2086_WHITE_POINT_X_EXT to 0.3127f, EGL_SMPTE2086_WHITE_POINT_Y_EXT to 0.3290f,
                EGL_SMPTE2086_MAX_LUMINANCE_EXT to p.sourceMaxNits, EGL_SMPTE2086_MIN_LUMINANCE_EXT to 0.0001f,
            )
            for ((attribute, value) in values) {
                EGL14.eglSurfaceAttrib(display, windowSurface, attribute, (value * scale).toInt())
            }
        }
        if (supportsCta8613 && p.maxCll > 0) {
            EGL14.eglSurfaceAttrib(display, windowSurface, EGL_CTA861_3_MAX_CONTENT_LIGHT_LEVEL_EXT, (p.maxCll * EGL_METADATA_SCALING_EXT).toInt())
            EGL14.eglSurfaceAttrib(display, windowSurface, EGL_CTA861_3_MAX_FRAME_AVERAGE_LEVEL_EXT, (p.maxFall * EGL_METADATA_SCALING_EXT).toInt())
        }
    }

    private var vertexArray = 0

    private fun setUpGeometry() {
        // Full screen triangle strip: position (x, y), texture coordinate (s, t).
        val data = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )
        val buffer = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(data).position(0)
        val arrays = IntArray(1)
        GLES30.glGenVertexArrays(1, arrays, 0)
        vertexArray = arrays[0]
        GLES30.glBindVertexArray(vertexArray)
        val vbo = IntArray(1)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, buffer, GLES30.GL_STATIC_DRAW)
        val position = GLES30.glGetAttribLocation(program, "aPosition")
        val texCoord = GLES30.glGetAttribLocation(program, "aTexCoord")
        GLES30.glEnableVertexAttribArray(position)
        GLES30.glVertexAttribPointer(position, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(texCoord)
        GLES30.glVertexAttribPointer(texCoord, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glBindVertexArray(0)
    }

    private fun buildProgram(): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { "Shader compile failed: " + GLES30.glGetShaderInfoLog(shader) }
            return shader
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, compile(GLES30.GL_VERTEX_SHADER, DoviShaders.VERTEX))
        GLES30.glAttachShader(program, compile(GLES30.GL_FRAGMENT_SHADER, DoviShaders.FRAGMENT))
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "Program link failed: " + GLES30.glGetProgramInfoLog(program) }
        return program
    }

    private companion object {
        const val TAG = "DoviGlRenderer"
        const val EGL_GL_COLORSPACE_KHR = 0x309D
        const val EGL_GL_COLORSPACE_BT2020_PQ_EXT = 0x3340
        const val EGL_SMPTE2086_DISPLAY_PRIMARY_RX_EXT = 0x3341
        const val EGL_SMPTE2086_DISPLAY_PRIMARY_RY_EXT = 0x3342
        const val EGL_SMPTE2086_DISPLAY_PRIMARY_GX_EXT = 0x3343
        const val EGL_SMPTE2086_DISPLAY_PRIMARY_GY_EXT = 0x3344
        const val EGL_SMPTE2086_DISPLAY_PRIMARY_BX_EXT = 0x3345
        const val EGL_SMPTE2086_DISPLAY_PRIMARY_BY_EXT = 0x3346
        const val EGL_SMPTE2086_WHITE_POINT_X_EXT = 0x3347
        const val EGL_SMPTE2086_WHITE_POINT_Y_EXT = 0x3348
        const val EGL_SMPTE2086_MAX_LUMINANCE_EXT = 0x3349
        const val EGL_SMPTE2086_MIN_LUMINANCE_EXT = 0x334A
        const val EGL_CTA861_3_MAX_CONTENT_LIGHT_LEVEL_EXT = 0x3360
        const val EGL_CTA861_3_MAX_FRAME_AVERAGE_LEVEL_EXT = 0x3361
        const val EGL_METADATA_SCALING_EXT = 50000f
    }
}

/** Mastering peak (from the RPU's source max) for the output's static HDR10 metadata. */
internal val DoviReshapeParams.sourceMaxNits: Float get() = if (sourceMaxPq > 0) Pq.code12ToNits(sourceMaxPq).toFloat() else 1000f
