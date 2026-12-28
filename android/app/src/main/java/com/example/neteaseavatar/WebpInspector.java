package com.example.neteaseavatar;

public final class WebpInspector {
    private WebpInspector() {
    }

    public static boolean isWebp(byte[] data) {
        if (data == null || data.length < 12) return false;
        return data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
    }

    public static int countAnimationFrames(byte[] data) {
        return countChunk(data, "ANMF");
    }

    public static boolean hasAnimationHeader(byte[] data) {
        return countChunk(data, "ANIM") > 0;
    }

    public static boolean isAnimatedWebp(byte[] data) {
        return isWebp(data) && hasAnimationHeader(data) && countAnimationFrames(data) > 1;
    }

    private static int countChunk(byte[] data, String fourcc) {
        if (!isWebp(data)) return 0;
        int count = 0;
        int offset = 12;
        while (offset + 8 <= data.length) {
            String id = new String(data, offset, 4, java.nio.charset.StandardCharsets.US_ASCII);
            long size = ((long) data[offset + 4] & 0xffL)
                    | (((long) data[offset + 5] & 0xffL) << 8)
                    | (((long) data[offset + 6] & 0xffL) << 16)
                    | (((long) data[offset + 7] & 0xffL) << 24);
            if (id.equals(fourcc)) count++;
            long next = offset + 8L + size + (size & 1L);
            if (next <= offset || next > data.length) break;
            offset = (int) next;
        }
        return count;
    }
}
