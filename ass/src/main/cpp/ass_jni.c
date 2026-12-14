/*
 * JNI glue between Candela's ASS renderer (dev.forcetower.candela.ass.LibAss) and libass.
 *
 * One context per subtitle track: a libass library, renderer and track. Events are fed as they
 * are read (Matroska block format), fonts as they're found in the file's attachments. Rendering
 * produces libass's coverage masks; only their bounding box is blended (premultiplied RGBA) into
 * an Android bitmap, which the overlay draws at that position.
 */
#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "ass.h"

#define LOG_TAG "libass"

typedef struct {
    ASS_Library *library;
    ASS_Renderer *renderer;
    ASS_Track *track;
    char *default_font;
    int fonts_dirty;
    int frame_width;
    int frame_height;
    /* The last render, valid until the next one. */
    ASS_Image *images;
    int left, top, width, height;
} Context;

static void on_message(int level, const char *format, va_list args, void *data) {
    (void) data;
    /* libass: 0 fatal, 1 error, 2 warning, 4 info, 6 verbose, 7 debug. */
    if (level > 2) return;
    __android_log_vprint(level <= 1 ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, LOG_TAG, format, args);
}

static void apply_fonts(Context *ctx) {
    /* No system font provider on Android: the track's embedded fonts, then the default font. */
    ass_set_fonts(ctx->renderer, ctx->default_font, "sans-serif", ASS_FONTPROVIDER_NONE, NULL, 1);
    ctx->fonts_dirty = 0;
}

static Context *context(jlong handle) { return (Context *) (intptr_t) handle; }

#define FUNCTION(RETURN, NAME, ...) \
    JNIEXPORT RETURN JNICALL Java_dev_forcetower_candela_ass_LibAss_##NAME(JNIEnv *env, jclass clazz, ##__VA_ARGS__)

FUNCTION(jlong, nativeCreate, jstring default_font) {
    (void) clazz;
    Context *ctx = calloc(1, sizeof(Context));
    if (!ctx) return 0;
    ctx->library = ass_library_init();
    if (!ctx->library) {
        free(ctx);
        return 0;
    }
    ass_set_message_cb(ctx->library, on_message, NULL);
    ass_set_extract_fonts(ctx->library, 1);
    ctx->renderer = ass_renderer_init(ctx->library);
    if (!ctx->renderer) {
        ass_library_done(ctx->library);
        free(ctx);
        return 0;
    }
    ass_set_shaper(ctx->renderer, ASS_SHAPING_COMPLEX);
    ass_set_hinting(ctx->renderer, ASS_HINTING_NONE);
    if (default_font) {
        const char *path = (*env)->GetStringUTFChars(env, default_font, NULL);
        ctx->default_font = strdup(path);
        (*env)->ReleaseStringUTFChars(env, default_font, path);
    }
    ctx->fonts_dirty = 1;
    return (jlong) (intptr_t) ctx;
}

/* The track's header ([Script Info], styles): Matroska CodecPrivate. */
FUNCTION(void, nativeSetHeader, jlong handle, jbyteArray header) {
    (void) clazz;
    Context *ctx = context(handle);
    if (ctx->track) ass_free_track(ctx->track);
    ctx->track = ass_new_track(ctx->library);
    if (!ctx->track) return;
    jsize length = (*env)->GetArrayLength(env, header);
    jbyte *data = (*env)->GetByteArrayElements(env, header, NULL);
    ass_process_codec_private(ctx->track, (char *) data, length);
    (*env)->ReleaseByteArrayElements(env, header, data, JNI_ABORT);
}

/* A whole .ass / .ssa script (sidecar files). */
FUNCTION(void, nativeLoadScript, jlong handle, jbyteArray script) {
    (void) clazz;
    Context *ctx = context(handle);
    if (ctx->track) ass_free_track(ctx->track);
    jsize length = (*env)->GetArrayLength(env, script);
    jbyte *data = (*env)->GetByteArrayElements(env, script, NULL);
    ctx->track = ass_read_memory(ctx->library, (char *) data, length, NULL);
    (*env)->ReleaseByteArrayElements(env, script, data, JNI_ABORT);
}

/* One event in Matroska's block format ("ReadOrder,Layer,Style,Name,...,Text"). */
FUNCTION(void, nativeAddEvent, jlong handle, jbyteArray event, jint offset, jint length, jlong start_ms, jlong duration_ms) {
    (void) clazz;
    Context *ctx = context(handle);
    if (!ctx->track || length <= 0) return;
    jbyte *data = (*env)->GetByteArrayElements(env, event, NULL);
    ass_process_chunk(ctx->track, (char *) data + offset, length, start_ms, duration_ms);
    (*env)->ReleaseByteArrayElements(env, event, data, JNI_ABORT);
}

/* A font attached to the file, which the script's styles name. */
FUNCTION(void, nativeAddFont, jlong handle, jstring name, jbyteArray font) {
    (void) clazz;
    Context *ctx = context(handle);
    const char *font_name = (*env)->GetStringUTFChars(env, name, NULL);
    jsize length = (*env)->GetArrayLength(env, font);
    jbyte *data = (*env)->GetByteArrayElements(env, font, NULL);
    ass_add_font(ctx->library, font_name, (char *) data, length);
    (*env)->ReleaseByteArrayElements(env, font, data, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, name, font_name);
    ctx->fonts_dirty = 1;
}

/* The overlay's size in pixels (the picture as "fit" shows it) and the video's own size. */
FUNCTION(void, nativeSetFrameSize, jlong handle, jint width, jint height, jint video_width, jint video_height) {
    (void) env;
    (void) clazz;
    Context *ctx = context(handle);
    ctx->frame_width = width;
    ctx->frame_height = height;
    ass_set_frame_size(ctx->renderer, width, height);
    if (video_width > 0 && video_height > 0) ass_set_storage_size(ctx->renderer, video_width, video_height);
}

/* Lifts plain bottom subtitles (0 = where the script puts them, 100 = top), e.g. above controls. */
FUNCTION(void, nativeSetLinePosition, jlong handle, jdouble position) {
    (void) env;
    (void) clazz;
    ass_set_line_position(context(handle)->renderer, position);
}

/*
 * Renders the frame at time_ms. Writes the bounding box of what's drawn to rect (left, top, width,
 * height; width 0 when nothing is) and returns libass's change flag (0 same, 1 moved, 2 new), or
 * -1 when there's nothing to render yet.
 */
FUNCTION(jint, nativeRender, jlong handle, jlong time_ms, jintArray rect) {
    (void) clazz;
    Context *ctx = context(handle);
    jint box[4] = {0, 0, 0, 0};
    if (!ctx->track || ctx->frame_width <= 0 || ctx->frame_height <= 0) {
        (*env)->SetIntArrayRegion(env, rect, 0, 4, box);
        return -1;
    }
    if (ctx->fonts_dirty) apply_fonts(ctx);
    int change = 0;
    ASS_Image *images = ass_render_frame(ctx->renderer, ctx->track, time_ms, &change);
    ctx->images = images;
    int left = ctx->frame_width, top = ctx->frame_height, right = 0, bottom = 0;
    for (ASS_Image *image = images; image; image = image->next) {
        if (image->w <= 0 || image->h <= 0 || (image->color & 0xFF) == 0xFF) continue;
        if (image->dst_x < left) left = image->dst_x;
        if (image->dst_y < top) top = image->dst_y;
        if (image->dst_x + image->w > right) right = image->dst_x + image->w;
        if (image->dst_y + image->h > bottom) bottom = image->dst_y + image->h;
    }
    if (left < 0) left = 0;
    if (top < 0) top = 0;
    if (right > ctx->frame_width) right = ctx->frame_width;
    if (bottom > ctx->frame_height) bottom = ctx->frame_height;
    if (right > left && bottom > top) {
        box[0] = left;
        box[1] = top;
        box[2] = right - left;
        box[3] = bottom - top;
    }
    ctx->left = box[0];
    ctx->top = box[1];
    ctx->width = box[2];
    ctx->height = box[3];
    (*env)->SetIntArrayRegion(env, rect, 0, 4, box);
    return change;
}

static inline uint32_t div255(uint32_t value) { return (value + 128 + ((value + 128) >> 8)) >> 8; }

/* Blends the last render's masks into bitmap (at least width x height, RGBA_8888, premultiplied). */
FUNCTION(jboolean, nativeBlend, jlong handle, jobject bitmap) {
    (void) clazz;
    Context *ctx = context(handle);
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || (int) info.width < ctx->width || (int) info.height < ctx->height) {
        return JNI_FALSE;
    }
    void *pixels;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    uint8_t *canvas = pixels;
    for (int y = 0; y < ctx->height; y++) memset(canvas + (size_t) y * info.stride, 0, (size_t) ctx->width * 4);
    for (ASS_Image *image = ctx->images; image; image = image->next) {
        uint32_t color = image->color;
        uint32_t opacity = 255 - (color & 0xFF);
        if (opacity == 0 || image->w <= 0 || image->h <= 0) continue;
        uint32_t r = color >> 24, g = (color >> 16) & 0xFF, b = (color >> 8) & 0xFF;
        int x0 = image->dst_x > ctx->left ? image->dst_x : ctx->left;
        int y0 = image->dst_y > ctx->top ? image->dst_y : ctx->top;
        int x1 = image->dst_x + image->w < ctx->left + ctx->width ? image->dst_x + image->w : ctx->left + ctx->width;
        int y1 = image->dst_y + image->h < ctx->top + ctx->height ? image->dst_y + image->h : ctx->top + ctx->height;
        for (int y = y0; y < y1; y++) {
            const uint8_t *mask = image->bitmap + (size_t) (y - image->dst_y) * image->stride - image->dst_x;
            uint8_t *row = canvas + (size_t) (y - ctx->top) * info.stride - (size_t) ctx->left * 4;
            for (int x = x0; x < x1; x++) {
                uint32_t coverage = mask[x];
                if (coverage == 0) continue;
                uint32_t a = div255(coverage * opacity);
                uint32_t inverse = 255 - a;
                uint8_t *p = row + (size_t) x * 4;
                p[0] = (uint8_t) (div255(r * a) + div255(p[0] * inverse));
                p[1] = (uint8_t) (div255(g * a) + div255(p[1] * inverse));
                p[2] = (uint8_t) (div255(b * a) + div255(p[2] * inverse));
                p[3] = (uint8_t) (a + div255(p[3] * inverse));
            }
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return JNI_TRUE;
}

FUNCTION(void, nativeRelease, jlong handle) {
    (void) env;
    (void) clazz;
    Context *ctx = context(handle);
    if (!ctx) return;
    if (ctx->track) ass_free_track(ctx->track);
    ass_renderer_done(ctx->renderer);
    ass_library_done(ctx->library);
    free(ctx->default_font);
    free(ctx);
}
