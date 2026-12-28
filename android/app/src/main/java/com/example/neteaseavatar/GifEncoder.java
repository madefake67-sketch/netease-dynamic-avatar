package com.example.neteaseavatar;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Small self-contained GIF89a encoder for a short, square, opaque video clip.
 * Each frame uses a local 256-color table obtained by median-cut quantization
 * (4 bits per RGB channel) and is LZW-compressed.
 */
public final class GifEncoder {
    private static final int LZW_MIN_CODE_SIZE = 8;
    private static final int CLEAR_CODE = 1 << LZW_MIN_CODE_SIZE;
    private static final int EOI_CODE = CLEAR_CODE + 1;

    private final int width;
    private final int height;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
    private boolean headerWritten;
    private boolean finished;
    private int frameCount;

    public GifEncoder(int width, int height) {
        if (width <= 0 || height <= 0 || width > 65535 || height > 65535) {
            throw new IllegalArgumentException("Invalid GIF size");
        }
        this.width = width;
        this.height = height;
    }

    public int getFrameCount() {
        return frameCount;
    }

    public void addFrame(int[] argb, int delayMs) {
        if (finished) throw new IllegalStateException("GIF already finished");
        if (argb == null || argb.length != width * height) {
            throw new IllegalArgumentException("Frame size mismatch");
        }
        if (!headerWritten) {
            writeHeader();
            headerWritten = true;
        }

        QuantizedFrame q = quantize(argb);
        int delay = Math.max(2, Math.round(delayMs / 10.0f));

        // Graphic Control Extension: disposal = do not dispose, no transparency.
        out.write(0x21);
        out.write(0xF9);
        out.write(0x04);
        out.write(0x04);
        writeLe16(delay);
        out.write(0x00);
        out.write(0x00);

        // Image descriptor with a local 256-entry color table.
        out.write(0x2C);
        writeLe16(0);
        writeLe16(0);
        writeLe16(width);
        writeLe16(height);
        out.write(0x87);

        for (int i = 0; i < 256; i++) {
            int color = i < q.palette.length ? q.palette[i] : 0;
            out.write((color >> 16) & 0xFF);
            out.write((color >> 8) & 0xFF);
            out.write(color & 0xFF);
        }

        out.write(LZW_MIN_CODE_SIZE);
        writeLzw(q.indices, out);
        frameCount++;
    }

    public byte[] finish() {
        if (!headerWritten) {
            writeHeader();
            headerWritten = true;
        }
        if (!finished) {
            out.write(0x3B);
            finished = true;
        }
        return out.toByteArray();
    }

    private void writeHeader() {
        writeAscii("GIF89a");
        writeLe16(width);
        writeLe16(height);
        // No global color table; 8-bit color resolution.
        out.write(0x70);
        out.write(0x00);
        out.write(0x00);

        // NETSCAPE2.0 application extension, loop forever.
        out.write(0x21);
        out.write(0xFF);
        out.write(0x0B);
        writeAscii("NETSCAPE2.0");
        out.write(0x03);
        out.write(0x01);
        writeLe16(0);
        out.write(0x00);
    }

    private void writeAscii(String text) {
        for (int i = 0; i < text.length(); i++) out.write(text.charAt(i));
    }

    private void writeLe16(int value) {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
    }

    private static final class ColorBin {
        final int bin;
        final int count;
        final int sumR;
        final int sumG;
        final int sumB;
        final int r;
        final int g;
        final int b;

        ColorBin(int bin, int count, int sumR, int sumG, int sumB) {
            this.bin = bin;
            this.count = count;
            this.sumR = sumR;
            this.sumG = sumG;
            this.sumB = sumB;
            this.r = sumR / count;
            this.g = sumG / count;
            this.b = sumB / count;
        }
    }

    private static final class ColorBox {
        final List<ColorBin> colors;
        final int count;
        final int sumR;
        final int sumG;
        final int sumB;
        int minR = 255;
        int maxR = 0;
        int minG = 255;
        int maxG = 0;
        int minB = 255;
        int maxB = 0;

        ColorBox(List<ColorBin> colors) {
            this.colors = colors;
            int c = 0;
            int sr = 0;
            int sg = 0;
            int sb = 0;
            for (ColorBin color : colors) {
                c += color.count;
                sr += color.sumR;
                sg += color.sumG;
                sb += color.sumB;
                if (color.r < minR) minR = color.r;
                if (color.r > maxR) maxR = color.r;
                if (color.g < minG) minG = color.g;
                if (color.g > maxG) maxG = color.g;
                if (color.b < minB) minB = color.b;
                if (color.b > maxB) maxB = color.b;
            }
            this.count = c;
            this.sumR = sr;
            this.sumG = sg;
            this.sumB = sb;
        }

        int axis() {
            int rr = maxR - minR;
            int rg = maxG - minG;
            int rb = maxB - minB;
            if (rr >= rg && rr >= rb) return 0;
            if (rg >= rb) return 1;
            return 2;
        }

        int range() {
            int rr = maxR - minR;
            int rg = maxG - minG;
            int rb = maxB - minB;
            return Math.max(rr, Math.max(rg, rb));
        }
    }

    private static final Comparator<ColorBin> BY_R =
            (a, b) -> Integer.compare(a.r, b.r);
    private static final Comparator<ColorBin> BY_G =
            (a, b) -> Integer.compare(a.g, b.g);
    private static final Comparator<ColorBin> BY_B =
            (a, b) -> Integer.compare(a.b, b.b);

    private static final class QuantizedFrame {
        final int[] palette;
        final byte[] indices;

        QuantizedFrame(int[] palette, byte[] indices) {
            this.palette = palette;
            this.indices = indices;
        }
    }

    private QuantizedFrame quantize(int[] argb) {
        final int bins = 16 * 16 * 16;
        int[] counts = new int[bins];
        int[] sumR = new int[bins];
        int[] sumG = new int[bins];
        int[] sumB = new int[bins];

        for (int color : argb) {
            int r = (color >> 16) & 0xFF;
            int g = (color >> 8) & 0xFF;
            int b = color & 0xFF;
            int bin = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
            counts[bin]++;
            sumR[bin] += r;
            sumG[bin] += g;
            sumB[bin] += b;
        }

        List<ColorBin> colors = new ArrayList<>();
        for (int bin = 0; bin < bins; bin++) {
            if (counts[bin] > 0) {
                colors.add(new ColorBin(bin, counts[bin], sumR[bin], sumG[bin], sumB[bin]));
            }
        }
        if (colors.isEmpty()) {
            return new QuantizedFrame(new int[1], new byte[argb.length]);
        }

        List<ColorBox> boxes = new ArrayList<>();
        boxes.add(new ColorBox(colors));
        while (boxes.size() < 256) {
            ColorBox best = null;
            int bestScore = -1;
            int bestAxis = 0;
            for (ColorBox box : boxes) {
                if (box.colors.size() < 2) continue;
                int range = box.range();
                if (range <= 0) continue;
                int score = range * box.count;
                if (score > bestScore) {
                    best = box;
                    bestScore = score;
                    bestAxis = box.axis();
                }
            }
            if (best == null) break;

            Comparator<ColorBin> comparator = bestAxis == 0 ? BY_R :
                    (bestAxis == 1 ? BY_G : BY_B);
            Collections.sort(best.colors, comparator);
            int half = best.count / 2;
            int accumulated = 0;
            int split = best.colors.size() / 2;
            for (int i = 0; i < best.colors.size() - 1; i++) {
                accumulated += best.colors.get(i).count;
                if (accumulated >= half) {
                    split = i + 1;
                    break;
                }
            }
            if (split <= 0) split = 1;
            if (split >= best.colors.size()) split = best.colors.size() - 1;
            boxes.remove(best);
            boxes.add(new ColorBox(new ArrayList<>(best.colors.subList(0, split))));
            boxes.add(new ColorBox(new ArrayList<>(best.colors.subList(split, best.colors.size()))));
        }

        int[] palette = new int[Math.max(1, boxes.size())];
        int[] lut = new int[bins];
        for (int i = 0; i < boxes.size(); i++) {
            ColorBox box = boxes.get(i);
            int r = clamp((int) Math.round((double) box.sumR / box.count));
            int g = clamp((int) Math.round((double) box.sumG / box.count));
            int b = clamp((int) Math.round((double) box.sumB / box.count));
            palette[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
            for (ColorBin color : box.colors) {
                lut[color.bin] = i;
            }
        }

        byte[] indices = new byte[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int color = argb[i];
            int r = (color >> 16) & 0xFF;
            int g = (color >> 8) & 0xFF;
            int b = color & 0xFF;
            int bin = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
            indices[i] = (byte) lut[bin];
        }
        return new QuantizedFrame(palette, indices);
    }

    private static int clamp(int value) {
        return value < 0 ? 0 : (value > 255 ? 255 : value);
    }

    private static void writeLzw(byte[] indices, ByteArrayOutputStream out) {
        BitWriter writer = new BitWriter();
        int[] hashKeys = new int[8192];
        int[] hashValues = new int[8192];
        java.util.Arrays.fill(hashKeys, -1);

        int codeSize = LZW_MIN_CODE_SIZE + 1;
        int nextCode = EOI_CODE + 1;
        writer.write(CLEAR_CODE, codeSize);

        int prefix = indices[0] & 0xFF;
        for (int i = 1; i < indices.length; i++) {
            int pixel = indices[i] & 0xFF;
            int key = (prefix << 8) | pixel;
            int found = findHash(hashKeys, hashValues, key);
            if (found != -1) {
                prefix = found;
                continue;
            }

            writer.write(prefix, codeSize);
            if (nextCode < 4096) {
                insertHash(hashKeys, hashValues, key, nextCode++);
                // Grow the code size one code later than the dictionary count,
                // matching the GIF LZW decoder's one-code lag.
                if (nextCode > (1 << codeSize) && codeSize < 12) {
                    codeSize++;
                }
            } else {
                writer.write(CLEAR_CODE, codeSize);
                java.util.Arrays.fill(hashKeys, -1);
                codeSize = LZW_MIN_CODE_SIZE + 1;
                nextCode = EOI_CODE + 1;
            }
            prefix = pixel;
        }
        writer.write(prefix, codeSize);
        writer.write(EOI_CODE, codeSize);
        byte[] bytes = writer.finish();
        for (int offset = 0; offset < bytes.length; offset += 255) {
            int length = Math.min(255, bytes.length - offset);
            out.write(length);
            out.write(bytes, offset, length);
        }
        out.write(0);
    }

    private static int findHash(int[] keys, int[] values, int key) {
        int index = (key * 0x9E3779B1) >>> 19;
        while (keys[index] != -1) {
            if (keys[index] == key) return values[index];
            index = (index + 1) & (keys.length - 1);
        }
        return -1;
    }

    private static void insertHash(int[] keys, int[] values, int key, int value) {
        int index = (key * 0x9E3779B1) >>> 19;
        while (keys[index] != -1) index = (index + 1) & (keys.length - 1);
        keys[index] = key;
        values[index] = value;
    }

    private static final class BitWriter {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private int bitBuffer;
        private int bitCount;

        void write(int code, int codeSize) {
            bitBuffer |= code << bitCount;
            bitCount += codeSize;
            while (bitCount >= 8) {
                out.write(bitBuffer & 0xFF);
                bitBuffer >>>= 8;
                bitCount -= 8;
            }
        }

        byte[] finish() {
            if (bitCount > 0) {
                out.write(bitBuffer & 0xFF);
                bitBuffer = 0;
                bitCount = 0;
            }
            return out.toByteArray();
        }
    }
}
