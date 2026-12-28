package com.example.neteaseavatar;

import android.content.ContentResolver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import pl.droidsonroids.gif.GifDrawable;

public final class GifConverter {
    static final int MAX_FRAMES = 27;
    private static final int SAFE_BYTES = (int) (4.8 * 1024 * 1024);
    private static final int MAX_INPUT_BYTES = 12 * 1024 * 1024;
    private static final int[] ALLOWED_SIZES = {180, 240, 300};
    private static final int[] ALLOWED_QUALITIES = {55, 65, 75, 85};

    private GifConverter() {
    }

    private static final class Meta {
        final String name;
        final long bytes;

        Meta(String name, long bytes) {
            this.name = name;
            this.bytes = bytes;
        }
    }

    private static Meta readMeta(ContentResolver resolver, Uri uri) {
        String name = null;
        long bytes = -1;
        try (Cursor cursor = resolver.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    name = cursor.getString(nameIndex);
                }
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    bytes = cursor.getLong(sizeIndex);
                }
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
            if (name == null || name.trim().isEmpty()) {
                name = "动图.gif";
            }
        }
        return new Meta(name, bytes);
    }

    static int clampQuality(int quality) {
        for (int allowed : ALLOWED_QUALITIES) {
            if (quality == allowed) return quality;
        }
        return 75;
    }

    static int normalizeSize(int size) {
        for (int allowed : ALLOWED_SIZES) {
            if (size == allowed) return size;
        }
        return 240;
    }

    private static int[] readDurations(GifDrawable gif, int frameCount) {
        int[] durations = new int[frameCount];
        for (int i = 0; i < frameCount; i++) {
            int duration = gif.getFrameDuration(i);
            durations[i] = Math.max(20, duration);
        }
        return durations;
    }

    static int[] keepIndices(int frameCount, int maxFrames) {
        if (frameCount <= maxFrames) {
            int[] indices = new int[frameCount];
            for (int i = 0; i < frameCount; i++) indices[i] = i;
            return indices;
        }
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < maxFrames; i++) {
            int index = (int) Math.round((double) i * (frameCount - 1) / (maxFrames - 1));
            if (list.isEmpty() || list.get(list.size() - 1) != index) {
                list.add(index);
            }
        }
        int[] indices = new int[list.size()];
        for (int i = 0; i < indices.length; i++) indices[i] = list.get(i);
        return indices;
    }

    static int[] foldDurations(int[] source, int[] indices) {
        int[] out = new int[indices.length];
        for (int i = 0; i < indices.length; i++) {
            int start = indices[i];
            int end = (i + 1 < indices.length) ? indices[i + 1] : source.length;
            int total = 0;
            for (int j = start; j < end; j++) total += source[j];
            out[i] = total;
        }
        return out;
    }

    private static int[] extractFrames(GifDrawable gif, int[] indices, int size,
                                       CropSpec crop) throws IOException {
        final int framePixels = size * size;
        int[] all = new int[indices.length * framePixels];
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        RectF dst = new RectF(0, 0, size, size);
        Matrix matrix = new Matrix();

        for (int i = 0; i < indices.length; i++) {
            Bitmap source = gif.seekToFrameAndGet(indices[i]);
            if (source == null) {
                throw new IOException("读取 GIF 第 " + indices[i] + " 帧失败");
            }
            RectF src = crop.sourceRect(source.getWidth(), source.getHeight());

            Bitmap frame = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(frame);
            matrix.setRectToRect(src, dst, Matrix.ScaleToFit.FILL);
            canvas.drawBitmap(source, matrix, paint);
            int[] pixels = new int[framePixels];
            frame.getPixels(pixels, 0, size, 0, 0, size, size);
            System.arraycopy(pixels, 0, all, i * framePixels, framePixels);
            frame.recycle();
        }
        return all;
    }

    /**
     * Convert a GIF, APNG or animated WebP from a content URI into an animated
     * WebP. GIF frames come from android-gif-drawable, APNG is decoded by
     * ApngDecoder and animated WebP by libwebp's WebPAnimDecoder. The final
     * encoding is always done by libwebp's WebPAnimEncoder.
     */
    public static PreparedAvatar prepare(ContentResolver resolver, Uri uri,
                                         int requestedSize, int requestedQuality)
            throws IOException {
        return prepare(resolver, uri, requestedSize, requestedQuality, CropSpec.CENTER);
    }

    public static PreparedAvatar prepare(ContentResolver resolver, Uri uri,
                                         int requestedSize, int requestedQuality,
                                         CropSpec crop) throws IOException {
        int targetSize = normalizeSize(requestedSize);
        int quality = clampQuality(requestedQuality);
        CropSpec actualCrop = crop == null ? CropSpec.CENTER : crop;
        Meta meta = readMeta(resolver, uri);
        String magic = readMagic(resolver, uri);

        if ("GIF".equals(magic)) {
            return prepareGif(resolver, uri, targetSize, quality, meta, actualCrop);
        }
        if ("PNG".equals(magic)) {
            byte[] bytes = readSourceBytes(resolver, uri);
            DecodedAnimation decoded = ApngDecoder.decode(
                    bytes, targetSize, MAX_FRAMES, actualCrop);
            if (decoded == null) {
                throw new IOException("这个 PNG 不是 APNG 动图；请选择 APNG、GIF 或动态 WebP");
            }
            return prepareDecoded(decoded, meta, uri, targetSize, quality);
        }
        if ("WEBP".equals(magic)) {
            byte[] bytes = readSourceBytes(resolver, uri);
            if (!WebpInspector.isAnimatedWebp(bytes)) {
                throw new IOException("这个 WebP 不是动态图片；请选择动态 WebP、APNG 或 GIF");
            }
            DecodedAnimation decoded = WebpEncoder.decodeAnimatedWebp(
                    bytes, targetSize, MAX_FRAMES, actualCrop);
            if (decoded == null) {
                throw new IOException("动态 WebP 解码失败，可能文件损坏或编码不受支持");
            }
            return prepareDecoded(decoded, meta, uri, targetSize, quality);
        }
        if ("JPEG".equals(magic)) {
            throw new IOException("这个 JPG 不是动图；请选择 GIF、APNG 或动态 WebP");
        }
        throw new IOException("不支持的文件类型；请选择 GIF、APNG 或动态 WebP");
    }

    /**
     * First frame at the source aspect ratio, used by the crop editor.
     */
    public static Bitmap previewFrame(ContentResolver resolver, Uri uri, int maxDimension)
            throws IOException {
        String magic = readMagic(resolver, uri);
        if ("GIF".equals(magic)) {
            GifDrawable gif;
            try {
                gif = new GifDrawable(resolver, uri);
            } catch (IOException e) {
                throw new IOException("无法打开这个 GIF：" + e.getMessage(), e);
            }
            int frames = gif.getNumberOfFrames();
            if (frames <= 1) throw new IOException("这个文件只有 1 帧，不是动图");
            Bitmap frame = gif.seekToFrameAndGet(0);
            if (frame == null) throw new IOException("读取 GIF 预览失败");
            return scalePreviewDown(frame, maxDimension);
        }
        if ("PNG".equals(magic)) {
            byte[] bytes = readSourceBytes(resolver, uri);
            Bitmap preview = ApngDecoder.previewFrame(bytes, maxDimension);
            if (preview == null) {
                throw new IOException("这个 PNG 不是 APNG 动图；请选择 APNG、GIF 或动态 WebP");
            }
            return preview;
        }
        if ("WEBP".equals(magic)) {
            byte[] bytes = readSourceBytes(resolver, uri);
            if (!WebpInspector.isAnimatedWebp(bytes)) {
                throw new IOException("这个 WebP 不是动态图片；请选择动态 WebP、APNG 或 GIF");
            }
            int[] arr = WebpEncoder.decodeWebpPreview(bytes, maxDimension);
            if (arr == null || arr.length < 2) {
                throw new IOException("动态 WebP 预览失败");
            }
            int w = arr[0];
            int h = arr[1];
            if (w <= 0 || h <= 0 || arr.length < 2 + w * h) {
                throw new IOException("动态 WebP 预览尺寸异常");
            }
            int[] pixels = Arrays.copyOfRange(arr, 2, 2 + w * h);
            return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);
        }
        if ("JPEG".equals(magic)) {
            throw new IOException("这个 JPG 不是动图；请选择 GIF、APNG 或动态 WebP");
        }
        throw new IOException("不支持的文件类型；请选择 GIF、APNG 或动态 WebP");
    }

    private static Bitmap scalePreviewDown(Bitmap source, int maxDimension) {
        if (source == null || maxDimension <= 0) return source;
        int w = source.getWidth();
        int h = source.getHeight();
        int large = Math.max(w, h);
        if (large <= maxDimension) return source;
        float scale = maxDimension / (float) large;
        int nw = Math.max(1, Math.round(w * scale));
        int nh = Math.max(1, Math.round(h * scale));
        return Bitmap.createScaledBitmap(source, nw, nh, true);
    }

    private static String readMagic(ContentResolver resolver, Uri uri) throws IOException {
        byte[] head = new byte[16];
        int count = 0;
        try (InputStream input = resolver.openInputStream(uri)) {
            if (input == null) throw new IOException("无法读取这个文件");
            while (count < head.length) {
                int read = input.read(head, count, head.length - count);
                if (read < 0) break;
                count += read;
            }
        }
        if (count >= 6 && head[0] == 'G' && head[1] == 'I' && head[2] == 'F'
                && head[3] == '8') return "GIF";
        if (count >= 8 && (head[0] & 0xFF) == 0x89
                && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                && head[4] == 0x0D && head[5] == 0x0A
                && head[6] == 0x1A && head[7] == 0x0A) return "PNG";
        if (count >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F'
                && head[3] == 'F' && head[8] == 'W' && head[9] == 'E'
                && head[10] == 'B' && head[11] == 'P') return "WEBP";
        if (count >= 3 && (head[0] & 0xFF) == 0xFF
                && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) return "JPEG";
        return "OTHER";
    }

    private static byte[] readSourceBytes(ContentResolver resolver, Uri uri)
            throws IOException {
        try (InputStream input = resolver.openInputStream(uri);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (input == null) throw new IOException("无法读取这个文件");
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_INPUT_BYTES) {
                    throw new IOException("文件过大，请选择 5 MB 以下的动图");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static PreparedAvatar prepareDecoded(DecodedAnimation source, Meta meta,
                                                  Uri uri, int targetSize, int quality)
            throws IOException {
        if (source.frameCount() < 2) throw new IOException("这个文件不是多帧动图");
        if (source.targetSize != targetSize) throw new IOException("动图解码尺寸异常");
        int[][] attempts = new int[][]{
                {targetSize, quality, MAX_FRAMES},
                {targetSize, Math.min(quality, 65), MAX_FRAMES},
                {Math.min(targetSize, 180), Math.min(quality, 65), MAX_FRAMES},
                {Math.min(targetSize, 180), Math.min(quality, 55), Math.min(MAX_FRAMES, 18)},
                {Math.min(targetSize, 180), 50, Math.min(MAX_FRAMES, 12)}
        };
        Set<String> seen = new HashSet<>();
        for (int[] attempt : attempts) {
            int size = attempt[0];
            int q = attempt[1];
            int maxFrames = Math.max(2, attempt[2]);
            String key = size + "/" + q + "/" + maxFrames;
            if (!seen.add(key)) continue;

            int[] indices = keepIndices(source.frameCount(), maxFrames);
            int[] durations = foldDurations(source.durations, indices);
            int[] frames = buildFrames(source, indices, size);
            byte[] data = WebpEncoder.encode(size, size, frames, durations,
                    indices.length, q);
            if (data == null) {
                throw new IOException("libwebp 编码失败（可能内存不足）");
            }
            int actualFrames = WebpInspector.countAnimationFrames(data);
            if (actualFrames < 2 || !WebpInspector.isWebp(data)) {
                throw new IOException("生成的 WebP 不是动画，编码器没有产生多个帧");
            }
            if (data.length > SAFE_BYTES) continue;

            boolean sampled = source.sourceFrames > indices.length;
            boolean cropped = source.sourceWidth != source.sourceHeight;
            boolean adjusted = size != targetSize || q != quality || maxFrames != MAX_FRAMES;
            return new PreparedAvatar(uri.toString(), meta.name, source.format,
                    source.sourceWidth, source.sourceHeight, source.sourceFrames,
                    source.sourceDurationMs, meta.bytes,
                    size, size, size, actualFrames, source.sourceDurationMs,
                    data.length, q, maxFrames, sampled, cropped, adjusted, data);
        }
        if ("视频".equals(source.format)) {
            throw new IOException("压缩后仍然超过 5 MB，请缩短视频片段或降低输出尺寸");
        }
        throw new IOException("压缩后仍然超过 5 MB，请换一张帧数更少或更小的动图");
    }

    /**
     * Encode frames extracted from a video using the same attempts and limits
     * as image inputs. The caller supplies already cropped/scaled frames.
     */
    public static PreparedAvatar prepareDecoded(DecodedAnimation source,
                                                String sourceName, long sourceBytes,
                                                Uri sourceUri, int targetSize, int quality)
            throws IOException {
        int size = normalizeSize(targetSize);
        int q = clampQuality(quality);
        if (source.targetSize != size) throw new IOException("动图解码尺寸异常");
        return prepareDecoded(source, new Meta(sourceName, sourceBytes), sourceUri, size, q);
    }

    private static int[] buildFrames(DecodedAnimation source, int[] indices, int size)
            throws IOException {
        int sourceSize = source.targetSize;
        int sourcePixels = sourceSize * sourceSize;
        int pixels = size * size;
        int[] output = new int[indices.length * pixels];
        for (int i = 0; i < indices.length; i++) {
            int offset = indices[i] * sourcePixels;
            if (size == sourceSize) {
                System.arraycopy(source.pixels, offset, output,
                        i * pixels, pixels);
                 continue;
            }
            int[] slice = Arrays.copyOfRange(source.pixels, offset, offset + sourcePixels);
            Bitmap sourceBitmap = Bitmap.createBitmap(slice, sourceSize, sourceSize,
                    Bitmap.Config.ARGB_8888);
            Bitmap scaled = Bitmap.createScaledBitmap(sourceBitmap, size, size, true);
            scaled.getPixels(output, i * pixels, size, 0, 0, size, size);
            sourceBitmap.recycle();
            scaled.recycle();
        }
        return output;
    }

    private static PreparedAvatar prepareGif(ContentResolver resolver, Uri uri,
                                             int targetSize, int quality, Meta meta,
                                             CropSpec crop)
            throws IOException {
        GifDrawable gif;
        try {
            gif = new GifDrawable(resolver, uri);
        } catch (IOException e) {
            throw new IOException("无法打开这个 GIF：" + e.getMessage(), e);
        }

        try {
            int sourceWidth = gif.getIntrinsicWidth();
            int sourceHeight = gif.getIntrinsicHeight();
            int sourceFrames = gif.getNumberOfFrames();
            if (sourceFrames <= 1) {
                throw new IOException("这个文件只有 1 帧，不是动图");
            }
            int[] sourceDurations = readDurations(gif, sourceFrames);
            int sourceDuration = 0;
            for (int d : sourceDurations) sourceDuration += d;

            int[][] attempts = new int[][]{
                    {targetSize, quality, MAX_FRAMES},
                    {targetSize, Math.min(quality, 65), MAX_FRAMES},
                    {Math.min(targetSize, 180), Math.min(quality, 65), MAX_FRAMES},
                    {Math.min(targetSize, 180), Math.min(quality, 55), Math.min(MAX_FRAMES, 18)},
                    {Math.min(targetSize, 180), 50, Math.min(MAX_FRAMES, 12)}
            };
            Set<String> seen = new HashSet<>();

            for (int[] attempt : attempts) {
                int size = attempt[0];
                int q = attempt[1];
                int maxFrames = Math.max(2, attempt[2]);
                String key = size + "/" + q + "/" + maxFrames;
                if (!seen.add(key)) continue;

                int[] indices = keepIndices(sourceFrames, maxFrames);
                int[] outDurations = foldDurations(sourceDurations, indices);
                boolean sampled = sourceFrames > maxFrames;

                int[] frames = extractFrames(gif, indices, size, crop);
                byte[] data = WebpEncoder.encode(size, size, frames, outDurations,
                        outDurations.length, q);
                if (data == null) {
                    throw new IOException("libwebp 编码失败（可能内存不足）");
                }
                int actualFrames = WebpInspector.countAnimationFrames(data);
                if (actualFrames < 2 || !WebpInspector.isWebp(data)) {
                    throw new IOException("生成的 WebP 不是动画，编码器没有产生多个帧");
                }
                if (data.length > SAFE_BYTES) {
                    continue;
                }

                boolean cropped = sourceWidth != sourceHeight;
                boolean adjusted = (size != targetSize) || (q != quality) || (maxFrames != MAX_FRAMES);
                return new PreparedAvatar(uri.toString(), meta.name, "GIF",
                        sourceWidth, sourceHeight, sourceFrames,
                        sourceDuration, meta.bytes, size, size, size, actualFrames,
                        sourceDuration, data.length, q, maxFrames, sampled, cropped,
                        adjusted, data);
            }
            throw new IOException("压缩后仍然超过 5 MB，请换一张帧数更少或更小的动图");
        } finally {
            gif.recycle();
        }
    }
}
