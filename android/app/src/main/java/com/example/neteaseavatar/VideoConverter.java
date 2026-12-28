package com.example.neteaseavatar;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.IOException;
import java.util.Arrays;

/**
 * Extracts a short (1-5 s) video clip, encodes a 320x320/10 fps GIF for saving,
 * and builds the same clip as a <=27-frame animated WebP for avatar upload.
 */
public final class VideoConverter {
    public static final int GIF_SIZE = 320;
    public static final int GIF_FPS = 10;
    public static final int GIF_DELAY_MS = 1000 / GIF_FPS;
    public static final int MIN_CLIP_MS = 1000;
    public static final int MAX_CLIP_MS = 5000;
    public static final int MAX_GIF_FRAMES = MAX_CLIP_MS / GIF_DELAY_MS;

    private VideoConverter() {
    }

    public static final class Info {
        public final long durationMs;
        public final int width;
        public final int height;
        public final int rotation;
        public final String displayName;
        public final long sizeBytes;

        Info(long durationMs, int width, int height, int rotation,
             String displayName, long sizeBytes) {
            this.durationMs = durationMs;
            this.width = width;
            this.height = height;
            this.rotation = rotation;
            this.displayName = displayName;
            this.sizeBytes = sizeBytes;
        }

        public int displayWidth() {
            return (rotation == 90 || rotation == 270) ? height : width;
        }

        public int displayHeight() {
            return (rotation == 90 || rotation == 270) ? width : height;
        }
    }

    public static final class Result {
        public final PreparedAvatar avatar;
        public final byte[] gifData;
        public final int gifFrames;
        public final int clipStartMs;
        public final int clipEndMs;

        Result(PreparedAvatar avatar, byte[] gifData, int gifFrames,
               int clipStartMs, int clipEndMs) {
            this.avatar = avatar;
            this.gifData = gifData;
            this.gifFrames = gifFrames;
            this.clipStartMs = clipStartMs;
            this.clipEndMs = clipEndMs;
        }
    }

    public static Info readInfo(Context context, Uri uri) throws IOException {
        long durationMs;
        int width;
        int height;
        int rotation;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(context, uri);
            durationMs = parseLong(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION));
            width = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            height = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            rotation = parseInt(retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
        } catch (Throwable t) {
            throw new IOException("无法读取这个视频：" + safeMessage(t), t);
        } finally {
            releaseQuietly(retriever);
        }
        if (durationMs <= 0) throw new IOException("无法读取视频时长");
        if (width <= 0 || height <= 0) throw new IOException("无法读取视频尺寸");
        rotation = ((rotation % 360) + 360) % 360;

        String name = null;
        long size = -1;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    name = cursor.getString(nameIndex);
                }
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    size = cursor.getLong(sizeIndex);
                }
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
            if (name == null || name.trim().isEmpty()) name = "短视频.mp4";
        }
        return new Info(durationMs, width, height, rotation, name, size);
    }

    public static Result convert(Context context, ContentResolver resolver, Uri uri,
                                 int startMs, int endMs, int targetSize, int quality)
            throws IOException {
        return convert(context, resolver, uri, startMs, endMs, targetSize, quality,
                CropSpec.CENTER);
    }

    public static Result convert(Context context, ContentResolver resolver, Uri uri,
                                 int startMs, int endMs, int targetSize, int quality,
                                 CropSpec crop) throws IOException {
        return process(context, resolver, uri, startMs, endMs, targetSize, quality,
                true, crop == null ? CropSpec.CENTER : crop);
    }

    /**
     * Rebuild only the avatar WebP for an already selected video clip.
     */
    public static PreparedAvatar prepareAvatar(Context context, ContentResolver resolver, Uri uri,
                                               int startMs, int endMs, int targetSize, int quality)
            throws IOException {
        return prepareAvatar(context, resolver, uri, startMs, endMs, targetSize,
                quality, CropSpec.CENTER);
    }

    public static PreparedAvatar prepareAvatar(Context context, ContentResolver resolver, Uri uri,
                                               int startMs, int endMs, int targetSize, int quality,
                                               CropSpec crop) throws IOException {
        return process(context, resolver, uri, startMs, endMs, targetSize, quality,
                false, crop == null ? CropSpec.CENTER : crop).avatar;
    }

    public static Bitmap previewFrame(Context context, Uri uri, Info info,
                                      long timeMs, int maxSize) throws IOException {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Bitmap frame = null;
        try {
            retriever.setDataSource(context, uri);
            frame = retriever.getFrameAtTime(timeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST);
            if (frame == null) {
                frame = retriever.getFrameAtTime(timeMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            }
            if (frame == null) throw new IOException("无法取得视频画面");
            frame = normalizeRotation(frame, info);
            if (maxSize > 0) {
                int w = frame.getWidth();
                int h = frame.getHeight();
                int large = Math.max(w, h);
                if (large > maxSize) {
                    float scale = maxSize / (float) large;
                    int nw = Math.max(1, Math.round(w * scale));
                    int nh = Math.max(1, Math.round(h * scale));
                    Bitmap scaled = Bitmap.createScaledBitmap(frame, nw, nh, true);
                    if (scaled != frame) frame.recycle();
                    frame = scaled;
                }
            }
            return frame;
        } catch (IOException e) {
            if (frame != null && !frame.isRecycled()) frame.recycle();
            throw e;
        } catch (Throwable t) {
            if (frame != null && !frame.isRecycled()) frame.recycle();
            throw new IOException("无法读取视频画面：" + safeMessage(t), t);
        } finally {
            releaseQuietly(retriever);
        }
    }

    private static Result process(Context context, ContentResolver resolver, Uri uri,
                                  int startMs, int endMs, int targetSize, int quality,
                                  boolean makeGif, CropSpec crop) throws IOException {
        Info info = readInfo(context, uri);
        int start = Math.max(0, startMs);
        int end = (int) Math.min(info.durationMs, endMs);
        if (start >= end) throw new IOException("选择的视频片段无效");
        if (end - start < MIN_CLIP_MS) throw new IOException("视频片段至少需要 1 秒");
        if (end - start > MAX_CLIP_MS) throw new IOException("视频片段最多 5 秒");
        if (start > info.durationMs - MIN_CLIP_MS) {
            start = (int) Math.max(0, info.durationMs - MIN_CLIP_MS);
        }

        int size = GifConverter.normalizeSize(targetSize);
        int q = GifConverter.clampQuality(quality);
        int frameCount = (int) Math.round((end - start) / (double) GIF_DELAY_MS);
        frameCount = Math.max(2, Math.min(MAX_GIF_FRAMES, frameCount));

        int[] sourceDurations = new int[frameCount];
        Arrays.fill(sourceDurations, GIF_DELAY_MS);
        int[] selectedIndices = GifConverter.keepIndices(frameCount, GifConverter.MAX_FRAMES);
        int[] selectedDurations = GifConverter.foldDurations(sourceDurations, selectedIndices);

        int avatarSide = size;
        int avatarPixels = avatarSide * avatarSide;
        int[] avatarFrames = new int[selectedIndices.length * avatarPixels];
        int selectedCursor = 0;

        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Bitmap gifBitmap = null;
        Bitmap avatarBitmap = null;
        int sourceWidth = info.width;
        int sourceHeight = info.height;
        try {
            retriever.setDataSource(context, uri);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            RectF gifDst = new RectF(0, 0, GIF_SIZE, GIF_SIZE);
            RectF avatarDst = new RectF(0, 0, avatarSide, avatarSide);
            Canvas gifCanvas = null;
            GifEncoder gif = null;
            int[] gifPixels = new int[GIF_SIZE * GIF_SIZE];
            if (makeGif) {
                gifBitmap = Bitmap.createBitmap(GIF_SIZE, GIF_SIZE, Bitmap.Config.ARGB_8888);
                gifCanvas = new Canvas(gifBitmap);
                gif = new GifEncoder(GIF_SIZE, GIF_SIZE);
            }
            avatarBitmap = Bitmap.createBitmap(avatarSide, avatarSide,
                    Bitmap.Config.ARGB_8888);
            Canvas avatarCanvas = new Canvas(avatarBitmap);

            for (int i = 0; i < frameCount; i++) {
                long timeMs = start + (long) i * GIF_DELAY_MS;
                Bitmap frame = retriever.getFrameAtTime(timeMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST);
                if (frame == null) {
                    frame = retriever.getFrameAtTime(timeMs * 1000L,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                }
                if (frame == null) {
                    throw new IOException("读取视频第 " + (i + 1) + " 帧失败");
                }
                frame = normalizeRotation(frame, info);
                if (i == 0) {
                    sourceWidth = frame.getWidth();
                    sourceHeight = frame.getHeight();
                }

                RectF cropRect = crop.sourceRect(frame.getWidth(), frame.getHeight());
                Matrix matrix = new Matrix();
                if (makeGif) {
                    matrix.setRectToRect(cropRect, gifDst, Matrix.ScaleToFit.FILL);
                    gifCanvas.drawBitmap(frame, matrix, paint);
                    gifBitmap.getPixels(gifPixels, 0, GIF_SIZE, 0, 0,
                            GIF_SIZE, GIF_SIZE);
                    gif.addFrame(gifPixels, GIF_DELAY_MS);
                }

                if (selectedCursor < selectedIndices.length
                        && selectedIndices[selectedCursor] == i) {
                    matrix.setRectToRect(cropRect, avatarDst, Matrix.ScaleToFit.FILL);
                    avatarCanvas.drawBitmap(frame, matrix, paint);
                    avatarBitmap.getPixels(avatarFrames, selectedCursor * avatarPixels,
                            avatarSide, 0, 0, avatarSide, avatarSide);
                    selectedCursor++;
                }
                if (!frame.isRecycled()) frame.recycle();
            }
            if (selectedCursor != selectedIndices.length) {
                throw new IOException("视频抽帧不完整");
            }
            byte[] gifData = makeGif ? gif.finish() : null;

            DecodedAnimation decoded = new DecodedAnimation(
                    "视频", sourceWidth, sourceHeight, frameCount,
                    frameCount * GIF_DELAY_MS, avatarSide, selectedDurations,
                    avatarFrames);
            PreparedAvatar avatar = GifConverter.prepareDecoded(decoded,
                    info.displayName, info.sizeBytes, uri, size, q);
            return new Result(avatar, gifData, makeGif ? frameCount : 0, start, end);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("处理视频失败：" + safeMessage(t), t);
        } finally {
            releaseQuietly(retriever);
            if (gifBitmap != null && !gifBitmap.isRecycled()) gifBitmap.recycle();
            if (avatarBitmap != null && !avatarBitmap.isRecycled()) avatarBitmap.recycle();
        }
    }

    /**
     * MediaMetadataRetriever may or may not apply display rotation depending on
     * the platform. If the bitmap still has the unrotated dimensions, rotate it.
     */
    private static Bitmap normalizeRotation(Bitmap frame, Info info) {
        int rotation = info.rotation;
        if (rotation == 0) return frame;
        int bw = frame.getWidth();
        int bh = frame.getHeight();
        if ((rotation == 90 || rotation == 270)
                && info.width != info.height
                && bw == info.height && bh == info.width) {
            // The retriever already applied the rotation.
            return frame;
        }
        Matrix matrix = new Matrix();
        matrix.postRotate(rotation);
        Bitmap rotated = Bitmap.createBitmap(frame, 0, 0, bw, bh, matrix, true);
        if (rotated != frame) frame.recycle();
        return rotated;
    }

    private static long parseLong(String value) {
        try {
            return value == null ? -1 : Long.parseLong(value);
        } catch (Exception e) {
            return -1;
        }
    }

    private static int parseInt(String value) {
        try {
            return value == null ? 0 : Integer.parseInt(value);
        } catch (Exception e) {
            return 0;
        }
    }

    private static String safeMessage(Throwable t) {
        String message = t.getMessage();
        if (message == null || message.trim().isEmpty()) message = t.getClass().getSimpleName();
        return message;
    }

    private static void releaseQuietly(MediaMetadataRetriever retriever) {
        try {
            retriever.release();
        } catch (Throwable ignored) {
        }
    }
}
