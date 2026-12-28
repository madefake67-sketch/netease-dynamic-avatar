package com.example.neteaseavatar;

public final class WebpEncoder {
    static {
        System.loadLibrary("webpcodec");
    }

    private WebpEncoder() {
    }

    /**
     * @param width canvas width
     * @param height canvas height
     * @param argb flattened ARGB frames (Bitmap.getPixels format)
     * @param durations one duration per frame, in milliseconds
     * @param frameCount number of frames in argb/durations
     * @param quality 1..100
     */
    public static native byte[] encode(int width, int height, int[] argb,
                                       int[] durations, int frameCount, int quality);

    /**
     * Decode an animated WebP into frames that are center-cropped and scaled to
     * targetSize. Frames are selected (up to maxFrames) with durations folded to
     * preserve the total timing. Returns null if the file is not an animated WebP.
     */
    private static native DecodedAnimation decodeAnimatedWebp(byte[] data,
                                                              int targetSize,
                                                              int maxFrames);

    private static native DecodedAnimation decodeAnimatedWebpCropped(
            byte[] data, int targetSize, int maxFrames,
            float centerX, float centerY, float sideRatio);

    public static DecodedAnimation decodeAnimatedWebp(byte[] data, int targetSize,
                                                      int maxFrames, CropSpec crop) {
        if (crop == null) {
            return decodeAnimatedWebp(data, targetSize, maxFrames);
        }
        return decodeAnimatedWebpCropped(data, targetSize, maxFrames,
                crop.centerX, crop.centerY, crop.side);
    }

    /**
     * Decode only the first animated WebP frame with the source aspect ratio.
     * Returns [width, height, ARGB pixels...] or null on failure.
     */
    public static native int[] decodeWebpPreview(byte[] data, int maxDimension);
}
