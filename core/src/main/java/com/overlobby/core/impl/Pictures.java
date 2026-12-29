package com.overlobby.core.impl;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** A picture from outside, made small. Read and scaled without a {@code Graphics}, which could start a window system. */
final class Pictures {
    private static final int MAX_SIDE = 2048;

    private Pictures() {}

    /** PNG of {@code size} by {@code size}, the picture in its middle; null if it can't be read or is too large. */
    static byte[] small(byte[] picture, int size) {
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(picture))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                // Before anything is made for its pixels.
                if (w < 1 || h < 1 || w > MAX_SIDE || h > MAX_SIDE) return null;
                return png(scaled(reader.read(0), size));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(image, "png", out)) return null;
        }
        return bytes.toByteArray();
    }

    /** Each new pixel is the mean of those it covers, by how opaque they are. */
    private static BufferedImage scaled(BufferedImage from, int size) {
        int w = from.getWidth();
        int h = from.getHeight();
        int side = Math.max(w, h);
        int left = (side - w) / 2;
        int top = (side - h) / 2;
        int[] all = from.getRGB(0, 0, w, h, null, 0, w);
        BufferedImage to = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < size; y++) {
            int y0 = y * side / size;
            int y1 = Math.max(y0 + 1, (y + 1) * side / size);
            for (int x = 0; x < size; x++) {
                int x0 = x * side / size;
                int x1 = Math.max(x0 + 1, (x + 1) * side / size);
                long a = 0, r = 0, g = 0, b = 0;
                for (int v = Math.max(y0 - top, 0); v < Math.min(y1 - top, h); v++) {
                    for (int u = Math.max(x0 - left, 0); u < Math.min(x1 - left, w); u++) {
                        int p = all[v * w + u];
                        int o = p >>> 24;
                        a += o;
                        r += (long) o * (p >> 16 & 255);
                        g += (long) o * (p >> 8 & 255);
                        b += (long) o * (p & 255);
                    }
                }
                if (a == 0) continue;
                long n = (long) (y1 - y0) * (x1 - x0);
                to.setRGB(x, y, (int) (a / n) << 24 | (int) (r / a) << 16 | (int) (g / a) << 8 | (int) (b / a));
            }
        }
        return to;
    }
}
