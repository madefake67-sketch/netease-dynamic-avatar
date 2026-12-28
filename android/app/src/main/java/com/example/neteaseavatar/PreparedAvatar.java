package com.example.neteaseavatar;

public final class PreparedAvatar {
    public final String sourcePath;
    public final String sourceName;
    public final String sourceFormat;
    public final int sourceWidth;
    public final int sourceHeight;
    public final int sourceFrames;
    public final int sourceDurationMs;
    public final long sourceBytes;

    public final int targetSize;
    public final int outWidth;
    public final int outHeight;
    public final int outFrames;
    public final int outDurationMs;
    public final int outBytes;
    public final int quality;
    public final int maxFrames;
    public final boolean sampled;
    public final boolean cropped;
    public final boolean adjusted;
    public final byte[] data;

    public PreparedAvatar(String sourcePath, String sourceName, String sourceFormat,
                          int sourceWidth, int sourceHeight,
                          int sourceFrames, int sourceDurationMs, long sourceBytes,
                          int targetSize, int outWidth, int outHeight, int outFrames,
                          int outDurationMs, int outBytes, int quality, int maxFrames,
                          boolean sampled, boolean cropped, boolean adjusted, byte[] data) {
        this.sourcePath = sourcePath;
        this.sourceName = sourceName;
        this.sourceFormat = sourceFormat;
        this.sourceWidth = sourceWidth;
        this.sourceHeight = sourceHeight;
        this.sourceFrames = sourceFrames;
        this.sourceDurationMs = sourceDurationMs;
        this.sourceBytes = sourceBytes;
        this.targetSize = targetSize;
        this.outWidth = outWidth;
        this.outHeight = outHeight;
        this.outFrames = outFrames;
        this.outDurationMs = outDurationMs;
        this.outBytes = outBytes;
        this.quality = quality;
        this.maxFrames = maxFrames;
        this.sampled = sampled;
        this.cropped = cropped;
        this.adjusted = adjusted;
        this.data = data;
    }

    public String describe() {
        return "动图转换成功"
                + "\n源格式：" + sourceFormat
                + "\n源：" + sourceWidth + "×" + sourceHeight
                + "，" + sourceFrames + " 帧，"
                + (sourceDurationMs / 1000.0) + " 秒，"
                + (sourceBytes >= 0 ? sourceBytes + " 字节" : "大小未知")
                + "\n输出：" + outWidth + "×" + outHeight
                + "，" + outFrames + " 帧，"
                + outBytes + " 字节，画质 " + quality
                + "\n采样=" + sampled + "，裁切=" + cropped + "，自动调整=" + adjusted;
    }
}
