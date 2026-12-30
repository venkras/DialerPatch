package com.venkras.dialerpatch;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;

/**
 * Minimal RIFF/WAVE reader and trimmer for PCM16 files produced by the app.
 * It is used inside the Dialer process to emulate pause/seek for playback that
 * only accepts a file path.
 */
final class WavFile {

    static final class Info {
        final int sampleRate;
        final int channels;
        final int bitsPerSample;
        final long dataOffset;
        final long dataSize;

        Info(int sampleRate, int channels, int bitsPerSample, long dataOffset, long dataSize) {
            this.sampleRate = sampleRate;
            this.channels = channels;
            this.bitsPerSample = bitsPerSample;
            this.dataOffset = dataOffset;
            this.dataSize = dataSize;
        }

        int frameSize() {
            return channels * (bitsPerSample / 8);
        }

        long frames() {
            return dataSize / frameSize();
        }

        long durationMs() {
            return frames() * 1000L / sampleRate;
        }
    }

    private WavFile() {
    }

    static Info read(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            if (length < 44) {
                return null;
            }
            byte[] header = new byte[12];
            raf.readFully(header);
            if (!isTag(header, 0, "RIFF") || !isTag(header, 8, "WAVE")) {
                return null;
            }
            int sampleRate = 0;
            int channels = 0;
            int bits = 0;
            int format = 0;
            long dataOffset = -1;
            long dataSize = 0;
            long pos = 12;
            while (pos + 8 <= length) {
                raf.seek(pos);
                byte[] chunk = new byte[8];
                raf.readFully(chunk);
                String id = new String(chunk, 0, 4, "ISO-8859-1");
                long size = le32(chunk, 4);
                long body = pos + 8;
                if ("fmt ".equals(id)) {
                    if (size < 16 || body + 16 > length) {
                        return null;
                    }
                    byte[] fmt = new byte[16];
                    raf.readFully(fmt);
                    format = le16(fmt, 0);
                    channels = le16(fmt, 2);
                    sampleRate = le32(fmt, 4) > Integer.MAX_VALUE ? 0 : (int) le32(fmt, 4);
                    bits = le16(fmt, 14);
                } else if ("data".equals(id)) {
                    dataOffset = body;
                    dataSize = size == 0xFFFFFFFFL ? length - body : size;
                    if (dataOffset + dataSize > length) {
                        return null;
                    }
                    break;
                }
                pos = body + size + (size & 1);
            }
            if (format != 1 || channels <= 0 || sampleRate <= 0 || bits != 16 || dataOffset < 0 || dataSize <= 0) {
                return null;
            }
            if (!fitsPcm16(channels, sampleRate, dataSize)) return null;
            return new Info(sampleRate, channels, bits, dataOffset, dataSize);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Writes a new PCM16 WAV containing the source audio starting at startMs.
     * Returns null when the source is not a supported WAV or the position is
     * past the end.
     */
    static File trim(File in, long startMs, File out) {
        Info info = read(in);
        if (info == null) {
            return null;
        }
        long frameSize = info.frameSize();
        long startFrame = Math.max(0, startMs * info.sampleRate / 1000);
        long totalFrames = info.frames();
        if (startFrame >= totalFrames) {
            return null;
        }
        long byteStart = info.dataOffset + startFrame * frameSize;
        long bytes = info.dataSize - (byteStart - info.dataOffset);
        if (bytes <= 0) {
            return null;
        }
        File parent = out.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try (RandomAccessFile source = new RandomAccessFile(in, "r");
             FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(wavHeader(info.channels, info.sampleRate, bytes));
            source.seek(byteStart);
            byte[] buffer = new byte[65536];
            long remaining = bytes;
            while (remaining > 0) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                int read = source.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read <= 0) {
                    throw new java.io.EOFException();
                }
                fos.write(buffer, 0, read);
                remaining -= read;
            }
            fos.flush();
            return out;
        } catch (Throwable t) {
            out.delete();
            return null;
        }
    }

    static long durationMs(File file) {
        Info info = read(file);
        return info == null ? 0 : info.durationMs();
    }

    static boolean fitsPcm16(int channels, int sampleRate, long length) {
        long frame = channels * 2L;
        return frame > 0 && frame <= 0xffff && sampleRate > 0
            && sampleRate * frame <= 0xffffffffL && length > 0
            && length <= 0xffffffffL - 36 && length % frame == 0;
    }

    static byte[] wavHeader(int channels, int sampleRate, long dataSize) {
        if (!fitsPcm16(channels, sampleRate, dataSize)) throw new IllegalArgumentException("Invalid PCM");
        int byteRate = sampleRate * channels * 2;
        int blockAlign = channels * 2;
        long riffSize = 36 + dataSize;
        byte[] h = new byte[44];
        putTag(h, 0, "RIFF");
        put32(h, 4, riffSize);
        putTag(h, 8, "WAVE");
        putTag(h, 12, "fmt ");
        put32(h, 16, 16);
        put16(h, 20, 1);
        put16(h, 22, channels);
        put32(h, 24, sampleRate);
        put32(h, 28, byteRate);
        put16(h, 32, blockAlign);
        put16(h, 34, 16);
        putTag(h, 36, "data");
        put32(h, 40, dataSize);
        return h;
    }

    private static boolean isTag(byte[] b, int off, String tag) {
        for (int i = 0; i < 4; i++) {
            if (b[off + i] != (byte) tag.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static void putTag(byte[] b, int off, String tag) {
        for (int i = 0; i < 4; i++) {
            b[off + i] = (byte) tag.charAt(i);
        }
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long le32(byte[] b, int off) {
        return (b[off] & 0xFFL)
            | ((b[off + 1] & 0xFFL) << 8)
            | ((b[off + 2] & 0xFFL) << 16)
            | ((b[off + 3] & 0xFFL) << 24);
    }

    private static void put16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    private static void put32(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }
}
