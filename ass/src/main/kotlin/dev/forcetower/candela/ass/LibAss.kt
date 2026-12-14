package dev.forcetower.candela.ass

import android.graphics.Bitmap

/** JNI bindings to libass (libcandelaass.so, built from source by this module's CMake). */
object LibAss {
    /** False when the native library couldn't load (ASS then falls back to Media3's own parser). */
    val isAvailable: Boolean by lazy { runCatching { System.loadLibrary("candelaass") }.isSuccess }

    @JvmStatic external fun nativeCreate(defaultFont: String?): Long

    @JvmStatic external fun nativeSetHeader(handle: Long, header: ByteArray)

    @JvmStatic external fun nativeLoadScript(handle: Long, script: ByteArray)

    @JvmStatic external fun nativeAddEvent(handle: Long, event: ByteArray, offset: Int, length: Int, startMs: Long, durationMs: Long)

    @JvmStatic external fun nativeAddFont(handle: Long, name: String, font: ByteArray)

    @JvmStatic external fun nativeSetFrameSize(handle: Long, width: Int, height: Int, videoWidth: Int, videoHeight: Int)

    @JvmStatic external fun nativeSetLinePosition(handle: Long, position: Double)

    @JvmStatic external fun nativeRender(handle: Long, timeMs: Long, rect: IntArray): Int

    @JvmStatic external fun nativeBlend(handle: Long, bitmap: Bitmap): Boolean

    @JvmStatic external fun nativeRelease(handle: Long)
}
