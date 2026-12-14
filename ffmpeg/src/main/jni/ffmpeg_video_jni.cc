/*
 * Candela: software video decoding with libavcodec, rendered into an ANativeWindow as YV12.
 *
 * Used for formats the device has no hardware decoder for (MPEG-1/2, VC-1, MPEG-4 Part 2,
 * 10-bit H.264). Decoded frames are kept in slots until Java renders or releases them; high bit
 * depth and 4:2:2 / 4:4:4 sources are converted to 8-bit 4:2:0 while copying into the window.
 */
#include <android/data_space.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <mutex>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/mem.h>
#include <libavutil/pixdesc.h>
}

#define LOG_TAG "ffmpeg_video_jni"
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

#define VIDEO_FUNC(RETURN_TYPE, NAME, ...)                                          \
  extern "C" {                                                                      \
  JNIEXPORT RETURN_TYPE Java_dev_forcetower_candela_ffmpeg_FfmpegVideoDecoder_##NAME( \
      JNIEnv* env, jobject thiz, ##__VA_ARGS__);                                    \
  }                                                                                 \
  JNIEXPORT RETURN_TYPE Java_dev_forcetower_candela_ffmpeg_FfmpegVideoDecoder_##NAME( \
      JNIEnv* env, jobject thiz, ##__VA_ARGS__)

namespace {

constexpr int kImageFormatYV12 = 0x32315659;
constexpr int kMaxFrames = 32;
constexpr jint kNoFrame = -1;
constexpr jint kError = -2;

struct VideoContext {
  AVCodecContext* codec = nullptr;
  AVPacket* packet = nullptr;
  AVFrame* scratch = nullptr;

  std::mutex frames_mutex;
  AVFrame* frames[kMaxFrames] = {};
  bool used[kMaxFrames] = {};

  std::mutex window_mutex;
  ANativeWindow* window = nullptr;
  jobject surface = nullptr;
  int window_width = 0;
  int window_height = 0;
  int32_t window_dataspace = -1;
};

void LogError(const char* what, int error) {
  char message[AV_ERROR_MAX_STRING_SIZE] = {};
  av_strerror(error, message, sizeof(message));
  LOGE("%s: %s", what, message);
}

constexpr int AlignTo16(int value) { return (value + 15) & ~15; }

int RetainFrame(VideoContext* context, AVFrame* frame) {
  std::lock_guard<std::mutex> lock(context->frames_mutex);
  for (int i = 0; i < kMaxFrames; i++) {
    if (context->used[i]) continue;
    if (!context->frames[i]) context->frames[i] = av_frame_alloc();
    if (!context->frames[i]) return -1;
    av_frame_move_ref(context->frames[i], frame);
    context->used[i] = true;
    return i;
  }
  return -1;
}

// Receives at most one frame. info = {timeUs, width, height}.
jint ReceiveFrame(JNIEnv* env, VideoContext* context, jlongArray info) {
  int result = avcodec_receive_frame(context->codec, context->scratch);
  if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) return kNoFrame;
  if (result < 0) {
    // A corrupt frame: skip it rather than failing playback.
    LogError("avcodec_receive_frame", result);
    return kNoFrame;
  }
  AVFrame* frame = context->scratch;
  int64_t pts = frame->best_effort_timestamp != AV_NOPTS_VALUE ? frame->best_effort_timestamp
                                                                : frame->pts;
  jlong values[3] = {static_cast<jlong>(pts), frame->width, frame->height};
  int slot = RetainFrame(context, frame);
  if (slot < 0) {
    av_frame_unref(context->scratch);
    LOGE("No free frame slot");
    return kError;
  }
  env->SetLongArrayRegion(info, 0, 3, values);
  return slot;
}

int32_t DataSpaceFor(const AVFrame* frame) {
  int32_t standard;
  switch (frame->colorspace) {
    case AVCOL_SPC_BT709:
      standard = ADATASPACE_STANDARD_BT709;
      break;
    case AVCOL_SPC_BT470BG:
      standard = ADATASPACE_STANDARD_BT601_625;
      break;
    case AVCOL_SPC_SMPTE170M:
    case AVCOL_SPC_SMPTE240M:
      standard = ADATASPACE_STANDARD_BT601_525;
      break;
    case AVCOL_SPC_BT2020_NCL:
      standard = ADATASPACE_STANDARD_BT2020;
      break;
    default:
      // Unspecified: follow the usual convention for the resolution.
      standard = frame->height >= 720   ? ADATASPACE_STANDARD_BT709
                 : frame->height == 576 ? ADATASPACE_STANDARD_BT601_625
                                        : ADATASPACE_STANDARD_BT601_525;
  }
  int32_t range =
      frame->color_range == AVCOL_RANGE_JPEG ? ADATASPACE_RANGE_FULL : ADATASPACE_RANGE_LIMITED;
  return standard | ADATASPACE_TRANSFER_SMPTE_170M | range;
}

// Copies one plane into an 8-bit destination, resampling by integer steps and reducing depth.
void CopyPlane(const AVFrame* frame, int plane, int depth, int step_x, int step_y, uint8_t* dst,
               int dst_stride, int dst_width, int dst_height) {
  const uint8_t* src = frame->data[plane];
  const int src_stride = frame->linesize[plane];
  if (depth == 8 && step_x == 1) {
    for (int y = 0; y < dst_height; y++) {
      memcpy(dst + y * dst_stride, src + static_cast<ptrdiff_t>(y * step_y) * src_stride,
             dst_width);
    }
    return;
  }
  const int shift = depth - 8;
  for (int y = 0; y < dst_height; y++) {
    uint8_t* out = dst + y * dst_stride;
    const uint8_t* row = src + static_cast<ptrdiff_t>(y * step_y) * src_stride;
    if (depth == 8) {
      for (int x = 0; x < dst_width; x++) out[x] = row[x * step_x];
    } else {
      const uint16_t* row16 = reinterpret_cast<const uint16_t*>(row);
      for (int x = 0; x < dst_width; x++) {
        out[x] = static_cast<uint8_t>(std::min(255, row16[x * step_x] >> shift));
      }
    }
  }
}

bool AcquireWindow(JNIEnv* env, VideoContext* context, jobject surface) {
  if (context->surface && env->IsSameObject(context->surface, surface)) return true;
  if (context->window) ANativeWindow_release(context->window);
  if (context->surface) env->DeleteGlobalRef(context->surface);
  context->window = nullptr;
  context->surface = nullptr;
  context->window_width = 0;
  context->window_height = 0;
  context->window_dataspace = -1;
  if (!surface) return false;
  context->window = ANativeWindow_fromSurface(env, surface);
  if (!context->window) return false;
  context->surface = env->NewGlobalRef(surface);
  return true;
}

}  // namespace

VIDEO_FUNC(jlong, ffmpegVideoInit, jstring codec_name, jbyteArray extra_data, jint threads) {
  const char* name = env->GetStringUTFChars(codec_name, nullptr);
  const AVCodec* codec = avcodec_find_decoder_by_name(name);
  if (!codec) LOGE("Decoder %s not found", name);
  env->ReleaseStringUTFChars(codec_name, name);
  if (!codec) return 0;

  auto* context = new VideoContext();
  context->codec = avcodec_alloc_context3(codec);
  context->packet = av_packet_alloc();
  context->scratch = av_frame_alloc();
  if (!context->codec || !context->packet || !context->scratch) {
    LOGE("Out of memory");
    avcodec_free_context(&context->codec);
    av_packet_free(&context->packet);
    av_frame_free(&context->scratch);
    delete context;
    return 0;
  }
  // Timestamps are passed through in microseconds.
  context->codec->pkt_timebase = AVRational{1, 1000000};
  context->codec->thread_count = threads;
  context->codec->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
  if (codec->id == AV_CODEC_ID_VC1 || codec->id == AV_CODEC_ID_WMV3) {
    // VC-1 decodes on a single thread: skip deblocking of non-reference (B) frames, which
    // nothing predicts from, to keep 1080p real time on slower cores.
    context->codec->skip_loop_filter = AVDISCARD_NONREF;
  }
  if (extra_data) {
    jsize size = env->GetArrayLength(extra_data);
    context->codec->extradata =
        static_cast<uint8_t*>(av_mallocz(size + AV_INPUT_BUFFER_PADDING_SIZE));
    if (context->codec->extradata) {
      context->codec->extradata_size = size;
      env->GetByteArrayRegion(extra_data, 0, size,
                              reinterpret_cast<jbyte*>(context->codec->extradata));
    }
  }
  int result = avcodec_open2(context->codec, codec, nullptr);
  if (result < 0) {
    LogError("avcodec_open2", result);
    avcodec_free_context(&context->codec);
    av_packet_free(&context->packet);
    av_frame_free(&context->scratch);
    delete context;
    return 0;
  }
  return reinterpret_cast<jlong>(context);
}

VIDEO_FUNC(jint, ffmpegVideoDecode, jlong jcontext, jobject data, jint size, jlong time_us,
           jlongArray info) {
  auto* context = reinterpret_cast<VideoContext*>(jcontext);
  auto* bytes = static_cast<uint8_t*>(env->GetDirectBufferAddress(data));
  AVPacket* packet = context->packet;
  packet->data = bytes;
  packet->size = size;
  packet->pts = time_us;
  packet->dts = AV_NOPTS_VALUE;

  jint slot = kNoFrame;
  int result = avcodec_send_packet(context->codec, packet);
  if (result == AVERROR(EAGAIN)) {
    // The decoder holds frames: take one out, then the packet fits.
    slot = ReceiveFrame(env, context, info);
    result = avcodec_send_packet(context->codec, packet);
  }
  av_packet_unref(packet);
  if (result < 0 && result != AVERROR(EAGAIN)) {
    // Corrupt or unsupported packet: drop it and keep going.
    LogError("avcodec_send_packet", result);
  }
  if (slot == kNoFrame) slot = ReceiveFrame(env, context, info);
  return slot;
}

VIDEO_FUNC(void, ffmpegVideoFlush, jlong jcontext) {
  auto* context = reinterpret_cast<VideoContext*>(jcontext);
  avcodec_flush_buffers(context->codec);
}

VIDEO_FUNC(void, ffmpegVideoReleaseFrame, jlong jcontext, jint slot) {
  auto* context = reinterpret_cast<VideoContext*>(jcontext);
  std::lock_guard<std::mutex> lock(context->frames_mutex);
  if (slot < 0 || slot >= kMaxFrames || !context->used[slot]) return;
  av_frame_unref(context->frames[slot]);
  context->used[slot] = false;
}

VIDEO_FUNC(jint, ffmpegVideoRender, jlong jcontext, jobject surface, jint slot) {
  auto* context = reinterpret_cast<VideoContext*>(jcontext);
  std::lock_guard<std::mutex> window_lock(context->window_mutex);
  if (!AcquireWindow(env, context, surface)) {
    LOGE("Failed to acquire native window");
    return kError;
  }

  AVFrame* frame;
  {
    std::lock_guard<std::mutex> lock(context->frames_mutex);
    if (slot < 0 || slot >= kMaxFrames || !context->used[slot]) return kError;
    frame = context->frames[slot];  // Stays valid until Java releases the slot after rendering.
  }

  const AVPixFmtDescriptor* desc = av_pix_fmt_desc_get(static_cast<AVPixelFormat>(frame->format));
  const bool gray = desc && desc->nb_components == 1;
  if (!desc || (desc->flags & (AV_PIX_FMT_FLAG_RGB | AV_PIX_FMT_FLAG_HWACCEL | AV_PIX_FMT_FLAG_PAL)) ||
      !(desc->flags & AV_PIX_FMT_FLAG_PLANAR) || desc->log2_chroma_w > 1 ||
      desc->log2_chroma_h > 1 || desc->comp[0].depth > 16) {
    LOGE("Unsupported pixel format %s", desc ? desc->name : "?");
    return kError;
  }

  const int width = frame->width;
  const int height = frame->height;
  if (context->window_width != width || context->window_height != height) {
    if (ANativeWindow_setBuffersGeometry(context->window, width, height, kImageFormatYV12)) {
      LOGE("Failed to set buffers geometry");
      return kError;
    }
    context->window_width = width;
    context->window_height = height;
  }
  const int32_t dataspace = DataSpaceFor(frame);
  if (dataspace != context->window_dataspace) {
    ANativeWindow_setBuffersDataSpace(context->window, dataspace);
    context->window_dataspace = dataspace;
  }

  ANativeWindow_Buffer buffer;
  if (ANativeWindow_lock(context->window, &buffer, nullptr) || !buffer.bits) {
    LOGE("Failed to lock native window");
    return kError;
  }

  const int depth = desc->comp[0].depth;
  auto* bits = static_cast<uint8_t*>(buffer.bits);
  const int copy_width = std::min(width, buffer.width);
  const int copy_height = std::min(height, buffer.height);

  // YV12: Y, then V (Cr), then U (Cb); chroma stride is half the luma stride rounded to 16.
  CopyPlane(frame, 0, depth, 1, 1, bits, buffer.stride, copy_width, copy_height);
  const int y_size = buffer.stride * buffer.height;
  const int c_stride = AlignTo16(buffer.stride / 2);
  const int c_height = (buffer.height + 1) / 2;
  uint8_t* v_plane = bits + y_size;
  uint8_t* u_plane = v_plane + c_stride * c_height;
  const int c_copy_width = (copy_width + 1) / 2;
  const int c_copy_height = (copy_height + 1) / 2;
  if (gray) {
    for (int y = 0; y < c_height; y++) {
      memset(v_plane + y * c_stride, 128, c_stride);
      memset(u_plane + y * c_stride, 128, c_stride);
    }
  } else {
    const int step_x = 1 << (1 - desc->log2_chroma_w);
    const int step_y = 1 << (1 - desc->log2_chroma_h);
    CopyPlane(frame, 2, depth, step_x, step_y, v_plane, c_stride, c_copy_width, c_copy_height);
    CopyPlane(frame, 1, depth, step_x, step_y, u_plane, c_stride, c_copy_width, c_copy_height);
  }

  if (ANativeWindow_unlockAndPost(context->window)) {
    LOGE("Failed to post native window buffer");
    return kError;
  }
  return 0;
}

VIDEO_FUNC(void, ffmpegVideoRelease, jlong jcontext) {
  auto* context = reinterpret_cast<VideoContext*>(jcontext);
  if (!context) return;
  {
    std::lock_guard<std::mutex> lock(context->frames_mutex);
    for (auto& frame : context->frames) av_frame_free(&frame);
  }
  {
    std::lock_guard<std::mutex> lock(context->window_mutex);
    if (context->window) ANativeWindow_release(context->window);
    if (context->surface) env->DeleteGlobalRef(context->surface);
  }
  avcodec_free_context(&context->codec);
  av_packet_free(&context->packet);
  av_frame_free(&context->scratch);
  delete context;
}
