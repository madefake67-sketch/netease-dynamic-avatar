package com.example.neteaseavatar;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Decodes APNG frames by rebuilding each frame's compressed image as a
 * standalone PNG (the browser/APNG panel does the same thing conceptually),
 * composing frames according to the APNG dispose/blend rules, then cropping and
 * scaling selected frames to targetSize.
 *
 * Only the color-related ancillary chunks are copied into each rebuilt frame.
 * No external decoder library is required beyond Android's BitmapFactory.
 */
public final class ApngDecoder {
    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final int MAX_DIMENSION = 2048;
    private static final long MAX_CANVAS_PIXELS = 4_194_304L;
    private static final int MAX_SOURCE_FRAMES = 1000;
    private static final Set<String> COLOR_CHUNKS = new HashSet<>(Arrays.asList(
            "PLTE", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP"));

    private ApngDecoder() {
    }

    public static DecodedAnimation decode(byte[] data, int targetSize, int maxFrames)
            throws IOException {
        return decode(data, targetSize, maxFrames, CropSpec.CENTER);
    }

    public static DecodedAnimation decode(byte[] data, int targetSize, int maxFrames,
                                          CropSpec crop) throws IOException {
        if (data == null || data.length < 33 || !startsWith(data, PNG_SIGNATURE) ||
                targetSize < 32 || targetSize > 1024 || maxFrames < 2 || maxFrames > 64) {
            return null;
        }
        try {
            return new Parser(data, targetSize, maxFrames,
                    crop == null ? CropSpec.CENTER : crop).parse();
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("APNG 解析失败: " + t.getMessage(), t);
        }
    }

    /**
     * Decode only the first APNG frame at the source aspect ratio for the crop
     * editor. The result is scaled down to fit maxDimension if necessary.
     */
    public static Bitmap previewFrame(byte[] data, int maxDimension) throws IOException {
        if (data == null || data.length < 33 || !startsWith(data, PNG_SIGNATURE)) return null;
        try {
            return new Parser(data, 32, 2, CropSpec.CENTER).parsePreview(maxDimension);
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("APNG 预览失败: " + t.getMessage(), t);
        }
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data == null || data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) return false;
        }
        return true;
    }

    private static final class Ancillary {
        final String type;
        final byte[] data;

        Ancillary(String type, byte[] data) {
            this.type = type;
            this.data = data;
        }
    }

    private static final class FrameInfo {
        final int width;
        final int height;
        final int x;
        final int y;
        final int delayNum;
        final int delayDen;
        final int dispose;
        final int blend;
        final boolean fromIdat;
        ByteArrayOutputStream data = new ByteArrayOutputStream();

        FrameInfo(int width, int height, int x, int y, int delayNum, int delayDen,
                  int dispose, int blend, boolean fromIdat) {
            this.width = width;
            this.height = height;
            this.x = x;
            this.y = y;
            this.delayNum = delayNum;
            this.delayDen = delayDen;
            this.dispose = dispose;
            this.blend = blend;
            this.fromIdat = fromIdat;
        }
    }

    private static final class Parser {
        private final byte[] data;
        private final int targetSize;
        private final int maxFrames;
        private final CropSpec crop;

        private int canvasWidth;
        private int canvasHeight;
        private int bitDepth;
        private int colorType;
        private int compression;
        private int filter;
        private int interlace;
        private boolean hasIhdr;
        private boolean hasActl;
        private boolean sawIdat;

        private final List<Ancillary> colorChunks = new ArrayList<>();
        private final List<FrameInfo> frames = new ArrayList<>();
        private final ByteArrayOutputStream idat = new ByteArrayOutputStream();
        private FrameInfo currentFrame;

        Parser(byte[] data, int targetSize, int maxFrames, CropSpec crop) {
            this.data = data;
            this.targetSize = targetSize;
            this.maxFrames = maxFrames;
            this.crop = crop;
        }

        DecodedAnimation parse() throws IOException {
            parseChunks();
            if (!hasActl) return null;
            if (!hasIhdr) throw new IOException("APNG 缺少 IHDR");
            if (frames.isEmpty()) return null;

            FrameInfo first = frames.get(0);
            if (first.fromIdat) {
                first.data = idat;
            }
            if (frames.size() < 2) return null;
            if (frames.size() > MAX_SOURCE_FRAMES) {
                throw new IOException("动画帧数过多（最多 " + MAX_SOURCE_FRAMES + " 帧）");
            }
            if (canvasWidth <= 0 || canvasHeight <= 0 ||
                    canvasWidth > MAX_DIMENSION || canvasHeight > MAX_DIMENSION ||
                    (long) canvasWidth * canvasHeight > MAX_CANVAS_PIXELS) {
                throw new IOException("APNG 尺寸过大，无法在手机上安全解码");
            }

            int[] allDurations = new int[frames.size()];
            long sourceDuration = 0;
            for (int i = 0; i < frames.size(); i++) {
                FrameInfo f = frames.get(i);
                if (f.width <= 0 || f.height <= 0 ||
                        f.x < 0 || f.y < 0 ||
                        (long) f.x + f.width > canvasWidth ||
                        (long) f.y + f.height > canvasHeight) {
                    throw new IOException("APNG 帧范围超出画布");
                }
                if (f.data == null || f.data.size() == 0) {
                    throw new IOException("APNG 第 " + (i + 1) + " 帧没有数据");
                }
                int ms = f.delayDen == 0 ? 100 : Math.max(1, f.delayNum * 1000 / f.delayDen);
                allDurations[i] = Math.max(20, ms);
                sourceDuration += allDurations[i];
                if (sourceDuration > Integer.MAX_VALUE) sourceDuration = Integer.MAX_VALUE;
            }

            int[] selected = keepIndices(frames.size(), maxFrames);
            int[] selectedDurations = foldDurations(allDurations, selected);
            long pixelsLong = (long) selected.length * targetSize * targetSize;
            if (pixelsLong > 67_108_864L) throw new IOException("APNG 解码数据过大");
            int[] outPixels = new int[(int) pixelsLong];

            composeFrames(selected, outPixels);

            return new DecodedAnimation("APNG", canvasWidth, canvasHeight,
                    frames.size(), (int) sourceDuration, targetSize,
                    selectedDurations, outPixels);
        }

        Bitmap parsePreview(int maxDimension) throws IOException {
            parseChunks();
            if (!hasActl || !hasIhdr || frames.isEmpty()) return null;
            if (canvasWidth <= 0 || canvasHeight <= 0 ||
                    canvasWidth > MAX_DIMENSION || canvasHeight > MAX_DIMENSION ||
                    (long) canvasWidth * canvasHeight > MAX_CANVAS_PIXELS) {
                throw new IOException("APNG 尺寸过大，无法在手机上安全预览");
            }
            FrameInfo first = frames.get(0);
            if (first.fromIdat) first.data = idat;
            if (first.width <= 0 || first.height <= 0 ||
                    first.x < 0 || first.y < 0 ||
                    (long) first.x + first.width > canvasWidth ||
                    (long) first.y + first.height > canvasHeight ||
                    first.data == null || first.data.size() == 0) {
                throw new IOException("APNG 第一帧范围无效");
            }

            Bitmap frameBitmap = decodeFrame(first);
            Bitmap canvas;
            try {
                canvas = Bitmap.createBitmap(canvasWidth, canvasHeight,
                        Bitmap.Config.ARGB_8888);
                Canvas canvasDraw = new Canvas(canvas);
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                if (first.blend == 0) {
                    paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
                }
                Rect dst = new Rect(first.x, first.y,
                        first.x + first.width, first.y + first.height);
                canvasDraw.drawBitmap(frameBitmap, null, dst, paint);
                paint.setXfermode(null);
            } finally {
                frameBitmap.recycle();
            }

            if (maxDimension <= 0) return canvas;
            int w = canvas.getWidth();
            int h = canvas.getHeight();
            int large = Math.max(w, h);
            if (large <= maxDimension) return canvas;
            float scale = maxDimension / (float) large;
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            Bitmap scaled = Bitmap.createScaledBitmap(canvas, nw, nh, true);
            if (scaled != canvas) canvas.recycle();
            return scaled;
        }

        private void parseChunks() throws IOException {
            int pos = 8;
            while (pos + 12 <= data.length) {
                long lengthLong = readUInt32(pos);
                if (lengthLong > Integer.MAX_VALUE - 12) throw new IOException("PNG 块长度异常");
                int length = (int) lengthLong;
                String type = new String(data, pos + 4, 4, StandardCharsets.US_ASCII);
                int dataStart = pos + 8;
                int dataEnd = dataStart + length;
                if (dataEnd < dataStart || dataEnd + 4 > data.length) {
                    throw new IOException("PNG 块数据不完整");
                }
                int next = dataEnd + 4;

                if ("IHDR".equals(type)) {
                    if (length != 13) throw new IOException("IHDR 长度异常");
                    canvasWidth = readInt(dataStart);
                    canvasHeight = readInt(dataStart + 4);
                    bitDepth = data[dataStart + 8] & 0xFF;
                    colorType = data[dataStart + 9] & 0xFF;
                    compression = data[dataStart + 10] & 0xFF;
                    filter = data[dataStart + 11] & 0xFF;
                    interlace = data[dataStart + 12] & 0xFF;
                    hasIhdr = true;
                } else if ("acTL".equals(type)) {
                    if (length != 8) throw new IOException("acTL 长度异常");
                    hasActl = true;
                } else if ("fcTL".equals(type)) {
                    if (length != 26) throw new IOException("fcTL 长度异常");
                    int width = readInt(dataStart + 4);
                    int height = readInt(dataStart + 8);
                    int x = readInt(dataStart + 12);
                    int y = readInt(dataStart + 16);
                    int delayNum = readUInt16(dataStart + 20);
                    int delayDen = readUInt16(dataStart + 22);
                    int dispose = data[dataStart + 24] & 0xFF;
                    int blend = data[dataStart + 25] & 0xFF;
                    FrameInfo frame = new FrameInfo(width, height, x, y,
                            delayNum, delayDen, dispose, blend,
                            !sawIdat && frames.isEmpty());
                    frames.add(frame);
                    currentFrame = frame;
                } else if ("IDAT".equals(type)) {
                    sawIdat = true;
                    if (!frames.isEmpty() && frames.get(0).fromIdat) {
                        idat.write(data, dataStart, length);
                    }
                } else if ("fdAT".equals(type)) {
                    if (currentFrame == null || length < 4) {
                        throw new IOException("fdAT 数据无效");
                    }
                    currentFrame.data.write(data, dataStart + 4, length - 4);
                } else if (COLOR_CHUNKS.contains(type)) {
                    colorChunks.add(new Ancillary(type,
                            Arrays.copyOfRange(data, dataStart, dataEnd)));
                } else if ("IEND".equals(type)) {
                    break;
                }
                pos = next;
            }
        }

        private void composeFrames(int[] selected, int[] outPixels) throws IOException {
            Bitmap canvas = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888);
            Canvas canvasDraw = new Canvas(canvas);
            Bitmap previousSnapshot = null;
            FrameInfo previous = null;
            int selectedPtr = 0;
            int framePixels = targetSize * targetSize;

            try {
                for (int i = 0; i < frames.size(); i++) {
                    FrameInfo frame = frames.get(i);
                    if (previous != null) {
                        if (previous.dispose == 2) {
                            if (previousSnapshot != null) {
                                Paint restore = new Paint();
                                restore.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
                                canvasDraw.drawBitmap(previousSnapshot, 0, 0, restore);
                                restore.setXfermode(null);
                            }
                        } else if (previous.dispose == 1) {
                            Paint clear = new Paint();
                            clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
                            canvasDraw.drawRect(previous.x, previous.y,
                                    previous.x + previous.width,
                                    previous.y + previous.height, clear);
                        }
                    }

                    if (previousSnapshot != null) {
                        previousSnapshot.recycle();
                        previousSnapshot = null;
                    }

                    Bitmap snapshot = null;
                    if (frame.dispose == 2) {
                        snapshot = canvas.copy(Bitmap.Config.ARGB_8888, true);
                    }

                    Bitmap frameBitmap = decodeFrame(frame);
                    Paint framePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
                    if (frame.blend == 0) {
                        framePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
                    }
                    Rect dst = new Rect(frame.x, frame.y,
                            frame.x + frame.width, frame.y + frame.height);
                    canvasDraw.drawBitmap(frameBitmap, null, dst, framePaint);
                    framePaint.setXfermode(null);
                    frameBitmap.recycle();

                    if (selectedPtr < selected.length && selected[selectedPtr] == i) {
                        int[] target = new int[framePixels];
                        copyTarget(canvas, target);
                        System.arraycopy(target, 0, outPixels,
                                selectedPtr * framePixels, framePixels);
                        selectedPtr++;
                    }

                    previousSnapshot = snapshot;
                    previous = frame;
                }
            } finally {
                if (previousSnapshot != null) previousSnapshot.recycle();
                canvas.recycle();
            }

            if (selectedPtr != selected.length) {
                throw new IOException("APNG 解码帧数不足");
            }
        }

        private Bitmap decodeFrame(FrameInfo frame) throws IOException {
            ByteArrayOutputStream png = new ByteArrayOutputStream(
                    128 + frame.data.size());
            try {
                png.write(PNG_SIGNATURE);
                byte[] ihdr = new byte[13];
                putInt(ihdr, 0, frame.width);
                putInt(ihdr, 4, frame.height);
                ihdr[8] = (byte) bitDepth;
                ihdr[9] = (byte) colorType;
                ihdr[10] = (byte) compression;
                ihdr[11] = (byte) filter;
                ihdr[12] = (byte) interlace;
                writeChunk(png, "IHDR", ihdr, 0, ihdr.length);
                for (Ancillary chunk : colorChunks) {
                    writeChunk(png, chunk.type, chunk.data, 0, chunk.data.length);
                }
                byte[] frameData = frame.data.toByteArray();
                writeChunk(png, "IDAT", frameData, 0, frameData.length);
                writeChunk(png, "IEND", null, 0, 0);
            } catch (IOException e) {
                throw e;
            } catch (Throwable t) {
                throw new IOException("APNG 帧重建失败: " + t.getMessage(), t);
            }

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            options.inScaled = false;
            byte[] bytes = png.toByteArray();
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (bitmap == null) throw new IOException("APNG 帧解码失败");
            if (bitmap.getWidth() != frame.width || bitmap.getHeight() != frame.height) {
                bitmap.recycle();
                throw new IOException("APNG 帧尺寸不一致");
            }
            return bitmap;
        }

        private void copyTarget(Bitmap source, int[] target) {
            int w = source.getWidth();
            int h = source.getHeight();
            RectF cropRect = crop.sourceRect(w, h);
            Bitmap output = Bitmap.createBitmap(targetSize, targetSize,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(output);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            RectF dst = new RectF(0, 0, targetSize, targetSize);
            Matrix matrix = new Matrix();
            matrix.setRectToRect(cropRect, dst, Matrix.ScaleToFit.FILL);
            canvas.drawBitmap(source, matrix, paint);
            output.getPixels(target, 0, targetSize, 0, 0, targetSize, targetSize);
            output.recycle();
        }

        private int readUInt16(int offset) {
            return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
        }

        private int readInt(int offset) {
            return ((data[offset] & 0xFF) << 24)
                    | ((data[offset + 1] & 0xFF) << 16)
                    | ((data[offset + 2] & 0xFF) << 8)
                    | (data[offset + 3] & 0xFF);
        }

        private long readUInt32(int offset) {
            return ((long) (data[offset] & 0xFF) << 24)
                    | ((long) (data[offset + 1] & 0xFF) << 16)
                    | ((long) (data[offset + 2] & 0xFF) << 8)
                    | (data[offset + 3] & 0xFF);
        }
    }

    private static void putInt(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >>> 24);
        target[offset + 1] = (byte) (value >>> 16);
        target[offset + 2] = (byte) (value >>> 8);
        target[offset + 3] = (byte) value;
    }

    private static void writeChunk(ByteArrayOutputStream out, String type,
                                   byte[] data, int offset, int length) throws IOException {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        out.write((length >>> 24) & 0xFF);
        out.write((length >>> 16) & 0xFF);
        out.write((length >>> 8) & 0xFF);
        out.write(length & 0xFF);
        out.write(typeBytes);
        if (length > 0) out.write(data, offset, length);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        if (length > 0) crc.update(data, offset, length);
        int value = (int) crc.getValue();
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static int[] keepIndices(int frameCount, int maxFrames) {
        if (frameCount <= maxFrames) {
            int[] indices = new int[frameCount];
            for (int i = 0; i < frameCount; i++) indices[i] = i;
            return indices;
        }
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < maxFrames; i++) {
            int index = (int) Math.round((double) i * (frameCount - 1) / (maxFrames - 1));
            if (list.isEmpty() || list.get(list.size() - 1) != index) list.add(index);
        }
        int[] indices = new int[list.size()];
        for (int i = 0; i < indices.length; i++) indices[i] = list.get(i);
        return indices;
    }

    private static int[] foldDurations(int[] source, int[] indices) {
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
}
