#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#include <math.h>
#include <limits.h>

#include "webp/decode.h"
#include "webp/demux.h"
#include "webp/encode.h"
#include "webp/mux.h"

#define TAG "NetEaseAvatarWebp"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

JNIEXPORT jbyteArray JNICALL
Java_com_example_neteaseavatar_WebpEncoder_encode(
        JNIEnv *env, jclass clazz, jint width, jint height,
        jintArray argbArray, jintArray durationArray,
        jint frameCount, jint quality) {
    (void) clazz;

    if (width <= 0 || height <= 0 || width > WEBP_MAX_DIMENSION ||
        height > WEBP_MAX_DIMENSION || frameCount <= 0 ||
        argbArray == NULL || durationArray == NULL ||
        quality <= 0 || quality > 100) {
        LOGE("invalid input: %dx%d frames=%d quality=%d",
             (int) width, (int) height, (int) frameCount, (int) quality);
        return NULL;
    }

    jint *pixels = (*env)->GetIntArrayElements(env, argbArray, NULL);
    if (pixels == NULL) return NULL;
    jint *durations = (*env)->GetIntArrayElements(env, durationArray, NULL);
    if (durations == NULL) {
        (*env)->ReleaseIntArrayElements(env, argbArray, pixels, JNI_ABORT);
        return NULL;
    }

    jbyteArray result = NULL;
    WebPAnimEncoder *encoder = NULL;
    WebPData webpData;
    WebPDataInit(&webpData);

    WebPAnimEncoderOptions options;
    if (!WebPAnimEncoderOptionsInit(&options)) {
        LOGE("WebPAnimEncoderOptionsInit failed");
        goto cleanup;
    }
    options.minimize_size = 0;
    options.allow_mixed = 0;
    options.anim_params.loop_count = 0;

    encoder = WebPAnimEncoderNew((int) width, (int) height, &options);
    if (encoder == NULL) {
        LOGE("WebPAnimEncoderNew failed");
        goto cleanup;
    }

    WebPConfig config;
    if (!WebPConfigInit(&config)) {
        LOGE("WebPConfigInit failed");
        goto cleanup;
    }
    config.quality = (float) quality;
    config.method = 4;
    if (!WebPValidateConfig(&config)) {
        LOGE("invalid WebP config");
        goto cleanup;
    }

    const size_t framePixels = (size_t) width * (size_t) height;
    int timestamp = 0;
    for (jint i = 0; i < frameCount; ++i) {
        WebPPicture picture;
        if (!WebPPictureInit(&picture)) {
            LOGE("WebPPictureInit failed at frame %d", (int) i);
            goto cleanup;
        }
        picture.width = (int) width;
        picture.height = (int) height;
        // Android Bitmap.getPixels() gives 0xAARRGGBB ints. On a little-endian
        // device the bytes in memory are BGRA, which ImportBGRA expects.
        picture.use_argb = 1;
        const uint8_t *frame = (const uint8_t *) (pixels + (size_t) i * framePixels);
        if (!WebPPictureImportBGRA(&picture, frame, (int) width * 4)) {
            LOGE("WebPPictureImportBGRA failed at frame %d", (int) i);
            WebPPictureFree(&picture);
            goto cleanup;
        }
        if (!WebPAnimEncoderAdd(encoder, &picture, timestamp, &config)) {
            LOGE("WebPAnimEncoderAdd failed: %s",
                 WebPAnimEncoderGetError(encoder));
            WebPPictureFree(&picture);
            goto cleanup;
        }
        WebPPictureFree(&picture);

        jint d = durations[i];
        if (d < 1) d = 20;
        timestamp += d;
    }

    if (!WebPAnimEncoderAdd(encoder, NULL, timestamp, NULL)) {
        LOGE("WebPAnimEncoderAdd final failed: %s",
             WebPAnimEncoderGetError(encoder));
        goto cleanup;
    }
    if (!WebPAnimEncoderAssemble(encoder, &webpData)) {
        LOGE("WebPAnimEncoderAssemble failed: %s",
             WebPAnimEncoderGetError(encoder));
        goto cleanup;
    }

    result = (*env)->NewByteArray(env, (jsize) webpData.size);
    if (result == NULL) {
        LOGE("NewByteArray failed");
        goto cleanup;
    }
    (*env)->SetByteArrayRegion(env, result, 0, (jsize) webpData.size,
                              (const jbyte *) webpData.bytes);

cleanup:
    if (encoder != NULL) WebPAnimEncoderDelete(encoder);
    WebPDataClear(&webpData);
    (*env)->ReleaseIntArrayElements(env, durationArray, durations, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, argbArray, pixels, JNI_ABORT);
    return result;
}

static int clamp_u8(float value) {
    int v = (int) (value + 0.5f);
    if (v < 0) return 0;
    if (v > 255) return 255;
    return v;
}

// Bilinearly scale an arbitrary RGBA crop rectangle into dstW x dstH.
// WebPAnimDecoder produces straight RGBA pixels (MODE_RGBA).
static void rgba_to_argb_scaled_crop(const uint8_t *rgba, int srcW, int srcH,
                                     float cropX, float cropY,
                                     float cropW, float cropH,
                                     int dstW, int dstH, jint *dst) {
    if (rgba == NULL || dst == NULL || srcW <= 0 || srcH <= 0 ||
        cropW <= 0.0f || cropH <= 0.0f || dstW <= 0 || dstH <= 0) {
        return;
    }
    const float scaleX = cropW / (float) dstW;
    const float scaleY = cropH / (float) dstH;

    for (int y = 0; y < dstH; ++y) {
        float sy = cropY + ((float) y + 0.5f) * scaleY - 0.5f;
        int y0 = (int) floorf(sy);
        int y1 = y0 + 1;
        float fy = sy - (float) y0;
        if (y0 < 0) y0 = 0;
        if (y0 >= srcH) y0 = srcH - 1;
        if (y1 < 0) y1 = 0;
        if (y1 >= srcH) y1 = srcH - 1;

        for (int x = 0; x < dstW; ++x) {
            float sx = cropX + ((float) x + 0.5f) * scaleX - 0.5f;
            int x0 = (int) floorf(sx);
            int x1 = x0 + 1;
            float fx = sx - (float) x0;
            if (x0 < 0) x0 = 0;
            if (x0 >= srcW) x0 = srcW - 1;
            if (x1 < 0) x1 = 0;
            if (x1 >= srcW) x1 = srcW - 1;

            const uint8_t *p00 = rgba + ((size_t) y0 * (size_t) srcW + (size_t) x0) * 4;
            const uint8_t *p10 = rgba + ((size_t) y0 * (size_t) srcW + (size_t) x1) * 4;
            const uint8_t *p01 = rgba + ((size_t) y1 * (size_t) srcW + (size_t) x0) * 4;
            const uint8_t *p11 = rgba + ((size_t) y1 * (size_t) srcW + (size_t) x1) * 4;

            float top_r = p00[0] * (1.0f - fx) + p10[0] * fx;
            float top_g = p00[1] * (1.0f - fx) + p10[1] * fx;
            float top_b = p00[2] * (1.0f - fx) + p10[2] * fx;
            float top_a = p00[3] * (1.0f - fx) + p10[3] * fx;
            float bot_r = p01[0] * (1.0f - fx) + p11[0] * fx;
            float bot_g = p01[1] * (1.0f - fx) + p11[1] * fx;
            float bot_b = p01[2] * (1.0f - fx) + p11[2] * fx;
            float bot_a = p01[3] * (1.0f - fx) + p11[3] * fx;

            int r = clamp_u8(top_r * (1.0f - fy) + bot_r * fy);
            int g = clamp_u8(top_g * (1.0f - fy) + bot_g * fy);
            int b = clamp_u8(top_b * (1.0f - fy) + bot_b * fy);
            int a = clamp_u8(top_a * (1.0f - fy) + bot_a * fy);
            dst[(size_t) y * (size_t) dstW + (size_t) x] =
                    (jint) (((uint32_t) a << 24) | ((uint32_t) r << 16) |
                            ((uint32_t) g << 8) | (uint32_t) b);
        }
    }
}

// Convert normalized CropSpec (center fractions + side fraction of the shorter
// side) to a source-pixel square.
static void square_crop_from_spec(int srcW, int srcH,
                                  float centerX, float centerY, float sideRatio,
                                  float *outX, float *outY, float *outSide) {
    if (!isfinite(centerX)) centerX = 0.5f;
    if (!isfinite(centerY)) centerY = 0.5f;
    if (!isfinite(sideRatio) || sideRatio <= 0.0f) sideRatio = 1.0f;
    if (sideRatio < 0.02f) sideRatio = 0.02f;
    if (sideRatio > 1.0f) sideRatio = 1.0f;
    const float minSide = (float) (srcW < srcH ? srcW : srcH);
    float side = sideRatio * minSide;
    if (side < 1.0f) side = 1.0f;
    if (side > minSide) side = minSide;
    float left = centerX * (float) srcW - side / 2.0f;
    float top = centerY * (float) srcH - side / 2.0f;
    if (left < 0.0f) left = 0.0f;
    if (left > (float) srcW - side) left = (float) srcW - side;
    if (top < 0.0f) top = 0.0f;
    if (top > (float) srcH - side) top = (float) srcH - side;
    *outX = left;
    *outY = top;
    *outSide = side;
}

static uint32_t select_frame_index(uint32_t i, uint32_t sourceCount,
                                   uint32_t selectedCount) {
    if (sourceCount <= selectedCount) return i;
    return (uint32_t) llround((double) i * (double) (sourceCount - 1) /
                             (double) (selectedCount - 1));
}

static void add_duration_checked(int64_t *total, int duration) {
    if (*total >= INT_MAX) return;
    *total += duration;
    if (*total > INT_MAX) *total = INT_MAX;
}

static jobject decode_animated_webp_impl(
        JNIEnv *env, jclass clazz, jbyteArray dataArray,
        jint targetSize, jint maxFrames,
        jfloat centerX, jfloat centerY, jfloat sideRatio) {
    (void) clazz;
    if (env == NULL || dataArray == NULL || targetSize < 32 ||
        targetSize > 1024 || maxFrames < 2 || maxFrames > 64) {
        return NULL;
    }

    jbyte *raw = NULL;
    WebPAnimDecoder *decoder = NULL;
    int *durations = NULL;
    uint32_t *selected = NULL;
    int *selectedDurations = NULL;
    jint *frameBuffer = NULL;
    jintArray jDurations = NULL;
    jintArray jPixels = NULL;
    jobject result = NULL;
    int iteratorActive = 0;
    WebPIterator iterator;

    jsize dataSize = (*env)->GetArrayLength(env, dataArray);
    if (dataSize < 12) return NULL;
    raw = (*env)->GetByteArrayElements(env, dataArray, NULL);
    if (raw == NULL) return NULL;

    WebPData webpData;
    WebPDataInit(&webpData);
    webpData.bytes = (const uint8_t *) raw;
    webpData.size = (size_t) dataSize;

    WebPAnimDecoderOptions options;
    if (!WebPAnimDecoderOptionsInit(&options)) {
        LOGE("WebPAnimDecoderOptionsInit failed");
        goto cleanup;
    }
    options.color_mode = MODE_RGBA;
    options.use_threads = 1;

    decoder = WebPAnimDecoderNew(&webpData, &options);
    if (decoder == NULL) {
        LOGE("WebPAnimDecoderNew failed");
        goto cleanup;
    }

    WebPAnimInfo info;
    if (!WebPAnimDecoderGetInfo(decoder, &info)) {
        LOGE("WebPAnimDecoderGetInfo failed");
        goto cleanup;
    }
    if (info.frame_count < 2 || info.frame_count > 4000) {
        LOGE("unsupported frame count: %u", (unsigned) info.frame_count);
        goto cleanup;
    }
    const int srcW = (int) info.canvas_width;
    const int srcH = (int) info.canvas_height;
    if (srcW <= 0 || srcH <= 0 || srcW > 8192 || srcH > 8192) {
        LOGE("unsupported canvas: %dx%d", srcW, srcH);
        goto cleanup;
    }
    const uint32_t frameCount = info.frame_count;

    const WebPDemuxer *demux = WebPAnimDecoderGetDemuxer(decoder);
    if (demux == NULL) {
        LOGE("WebPAnimDecoderGetDemuxer failed");
        goto cleanup;
    }
    durations = (int *) malloc((size_t) frameCount * sizeof(int));
    if (durations == NULL) goto cleanup;
    int got = 0;
    if (WebPDemuxGetFrame(demux, 1, &iterator)) {
        iteratorActive = 1;
        do {
            if (got >= (int) frameCount) break;
            int d = iterator.duration;
            durations[got++] = d < 20 ? 20 : d;
        } while (WebPDemuxNextFrame(&iterator));
    }
    if (iteratorActive) {
        WebPDemuxReleaseIterator(&iterator);
        iteratorActive = 0;
    }
    if (got != (int) frameCount) {
        LOGE("demux frame count mismatch: got %d expected %u", got,
             (unsigned) frameCount);
        goto cleanup;
    }

    uint32_t selectedCount = frameCount;
    if (selectedCount > (uint32_t) maxFrames) selectedCount = (uint32_t) maxFrames;
    if (selectedCount < 2) goto cleanup;

    selected = (uint32_t *) malloc((size_t) selectedCount * sizeof(uint32_t));
    selectedDurations = (int *) malloc((size_t) selectedCount * sizeof(int));
    if (selected == NULL || selectedDurations == NULL) goto cleanup;

    int64_t sourceDuration = 0;
    for (uint32_t i = 0; i < frameCount; ++i) {
        add_duration_checked(&sourceDuration, durations[i]);
    }

    for (uint32_t i = 0; i < selectedCount; ++i) {
        selected[i] = select_frame_index(i, frameCount, selectedCount);
    }
    for (uint32_t i = 0; i < selectedCount; ++i) {
        uint32_t start = selected[i];
        uint32_t end = (i + 1 < selectedCount) ? selected[i + 1] : frameCount;
        int64_t sum = 0;
        for (uint32_t j = start; j < end; ++j) sum += durations[j];
        if (sum > INT_MAX) sum = INT_MAX;
        selectedDurations[i] = (int) sum;
    }

    const uint64_t targetPixels = (uint64_t) targetSize * (uint64_t) targetSize;
    const uint64_t totalPixels = targetPixels * (uint64_t) selectedCount;
    if (totalPixels > 67108864ULL) {
        LOGE("decoded pixel count too large: %llu", (unsigned long long) totalPixels);
        goto cleanup;
    }

    jDurations = (*env)->NewIntArray(env, (jsize) selectedCount);
    jPixels = (*env)->NewIntArray(env, (jsize) totalPixels);
    if (jDurations == NULL || jPixels == NULL) {
        LOGE("NewIntArray failed");
        goto cleanup;
    }
    (*env)->SetIntArrayRegion(env, jDurations, 0, (jsize) selectedCount,
                              selectedDurations);

    frameBuffer = (jint *) malloc((size_t) targetPixels * sizeof(jint));
    if (frameBuffer == NULL) goto cleanup;

    uint32_t nextSelected = 0;
    uint8_t *frame = NULL;
    int timestamp = 0;
    for (uint32_t i = 0; i < frameCount; ++i) {
        if (!WebPAnimDecoderGetNext(decoder, &frame, &timestamp)) {
            LOGE("WebPAnimDecoderGetNext failed at frame %u", (unsigned) i);
            goto cleanup;
        }
        if (nextSelected < selectedCount && selected[nextSelected] == i) {
            float cropX, cropY, cropSide;
            square_crop_from_spec(srcW, srcH, centerX, centerY, sideRatio,
                                  &cropX, &cropY, &cropSide);
            rgba_to_argb_scaled_crop(frame, srcW, srcH, cropX, cropY,
                                     cropSide, cropSide,
                                     (int) targetSize, (int) targetSize,
                                     frameBuffer);
            const jsize offset = (jsize) ((uint64_t) nextSelected * targetPixels);
            (*env)->SetIntArrayRegion(env, jPixels, offset,
                                      (jsize) targetPixels, frameBuffer);
            ++nextSelected;
        }
    }
    if (nextSelected != selectedCount) {
        LOGE("not all selected frames decoded: %u/%u", (unsigned) nextSelected,
             (unsigned) selectedCount);
        goto cleanup;
    }

    jclass cls = (*env)->FindClass(env, "com/example/neteaseavatar/DecodedAnimation");
    if (cls == NULL) {
        LOGE("DecodedAnimation class not found");
        goto cleanup;
    }
    jmethodID ctor = (*env)->GetMethodID(env, cls, "<init>",
            "(Ljava/lang/String;IIIII[I[I)V");
    if (ctor == NULL) {
        LOGE("DecodedAnimation constructor not found");
        goto cleanup;
    }
    jstring format = (*env)->NewStringUTF(env, "WebP");
    if (format == NULL) goto cleanup;
    result = (*env)->NewObject(env, cls, ctor, format,
                               (jint) srcW, (jint) srcH, (jint) frameCount,
                               (jint) sourceDuration, (jint) targetSize,
                               jDurations, jPixels);
    if (result == NULL) goto cleanup;

cleanup:
    if (iteratorActive) WebPDemuxReleaseIterator(&iterator);
    if (frameBuffer != NULL) free(frameBuffer);
    if (selectedDurations != NULL) free(selectedDurations);
    if (selected != NULL) free(selected);
    if (durations != NULL) free(durations);
    if (decoder != NULL) WebPAnimDecoderDelete(decoder);
    if (raw != NULL) (*env)->ReleaseByteArrayElements(env, dataArray, raw, JNI_ABORT);
    return result;
}

JNIEXPORT jobject JNICALL
Java_com_example_neteaseavatar_WebpEncoder_decodeAnimatedWebp(
        JNIEnv *env, jclass clazz, jbyteArray dataArray,
        jint targetSize, jint maxFrames) {
    return decode_animated_webp_impl(env, clazz, dataArray, targetSize, maxFrames,
                                     0.5f, 0.5f, 1.0f);
}

JNIEXPORT jobject JNICALL
Java_com_example_neteaseavatar_WebpEncoder_decodeAnimatedWebpCropped(
        JNIEnv *env, jclass clazz, jbyteArray dataArray,
        jint targetSize, jint maxFrames,
        jfloat centerX, jfloat centerY, jfloat sideRatio) {
    return decode_animated_webp_impl(env, clazz, dataArray, targetSize, maxFrames,
                                     centerX, centerY, sideRatio);
}

// Returns [width, height, ARGB pixels...] for the first animated WebP frame.
JNIEXPORT jintArray JNICALL
Java_com_example_neteaseavatar_WebpEncoder_decodeWebpPreview(
        JNIEnv *env, jclass clazz, jbyteArray dataArray, jint maxDimension) {
    (void) clazz;
    if (env == NULL || dataArray == NULL || maxDimension < 16 || maxDimension > 4096) {
        return NULL;
    }

    jsize dataSize = (*env)->GetArrayLength(env, dataArray);
    if (dataSize < 12) return NULL;
    jbyte *raw = (*env)->GetByteArrayElements(env, dataArray, NULL);
    if (raw == NULL) return NULL;

    WebPData webpData;
    WebPDataInit(&webpData);
    webpData.bytes = (const uint8_t *) raw;
    webpData.size = (size_t) dataSize;

    WebPAnimDecoderOptions options;
    WebPAnimDecoder *decoder = NULL;
    jintArray result = NULL;
    jint *buffer = NULL;
    uint8_t *frame = NULL;
    int timestamp = 0;

    if (!WebPAnimDecoderOptionsInit(&options)) {
        LOGE("preview: WebPAnimDecoderOptionsInit failed");
        goto cleanup_preview;
    }
    options.color_mode = MODE_RGBA;
    options.use_threads = 1;

    decoder = WebPAnimDecoderNew(&webpData, &options);
    if (decoder == NULL) {
        LOGE("preview: WebPAnimDecoderNew failed");
        goto cleanup_preview;
    }

    WebPAnimInfo info;
    if (!WebPAnimDecoderGetInfo(decoder, &info) || info.frame_count < 1) {
        LOGE("preview: WebPAnimDecoderGetInfo failed");
        goto cleanup_preview;
    }
    const int srcW = (int) info.canvas_width;
    const int srcH = (int) info.canvas_height;
    if (srcW <= 0 || srcH <= 0 || srcW > 8192 || srcH > 8192) {
        LOGE("preview: unsupported canvas %dx%d", srcW, srcH);
        goto cleanup_preview;
    }
    if (!WebPAnimDecoderGetNext(decoder, &frame, &timestamp)) {
        LOGE("preview: WebPAnimDecoderGetNext failed");
        goto cleanup_preview;
    }

    int maxSide = srcW > srcH ? srcW : srcH;
    float scale = 1.0f;
    if (maxSide > maxDimension) {
        scale = (float) maxDimension / (float) maxSide;
    }
    int dstW = (int) llround((float) srcW * scale);
    int dstH = (int) llround((float) srcH * scale);
    if (dstW < 1) dstW = 1;
    if (dstH < 1) dstH = 1;
    const uint64_t total = (uint64_t) dstW * (uint64_t) dstH;
    if (total > 16777216ULL) {
        LOGE("preview: too large %dx%d", dstW, dstH);
        goto cleanup_preview;
    }

    result = (*env)->NewIntArray(env, (jsize) (total + 2));
    if (result == NULL) {
        LOGE("preview: NewIntArray failed");
        goto cleanup_preview;
    }
    jint dimensions[2] = {(jint) dstW, (jint) dstH};
    (*env)->SetIntArrayRegion(env, result, 0, 2, dimensions);

    buffer = (jint *) malloc((size_t) total * sizeof(jint));
    if (buffer == NULL) {
        result = NULL;
        goto cleanup_preview;
    }
    rgba_to_argb_scaled_crop(frame, srcW, srcH, 0.0f, 0.0f,
                             (float) srcW, (float) srcH,
                             dstW, dstH, buffer);
    (*env)->SetIntArrayRegion(env, result, 2, (jsize) total, buffer);

cleanup_preview:
    if (buffer != NULL) free(buffer);
    if (decoder != NULL) WebPAnimDecoderDelete(decoder);
    if (raw != NULL) (*env)->ReleaseByteArrayElements(env, dataArray, raw, JNI_ABORT);
    return result;
}
