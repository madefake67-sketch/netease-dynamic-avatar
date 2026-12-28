package com.example.neteaseavatar;

/**
 * Decoded input animation, already center-cropped and scaled to targetSize.
 * Frames are stored as flattened ARGB pixels (Bitmap.getPixels format).
 */
public final class DecodedAnimation {
    public final String format;
    public final int sourceWidth;
    public final int sourceHeight;
    public final int sourceFrames;
    public final int sourceDurationMs;
    public final int targetSize;
    public final int[] durations;
    public final int[] pixels;

    public DecodedAnimation(String format,
                            int sourceWidth, int sourceHeight,
                            int sourceFrames, int sourceDurationMs,
                            int targetSize, int[] durations, int[] pixels) {
        this.format = format;
        this.sourceWidth = sourceWidth;
        this.sourceHeight = sourceHeight;
        this.sourceFrames = sourceFrames;
        this.sourceDurationMs = sourceDurationMs;
        this.targetSize = targetSize;
        this.durations = durations;
        this.pixels = pixels;
    }

    public int frameCount() {
        return durations == null ? 0 : durations.length;
    }
}
