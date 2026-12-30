package com.venkras.dialerpatch;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;

/** The preview decoder and the exporter read the exact same PCM frames. */
final class WaveClip implements java.io.Closeable {
    private final RandomAccessFile source;
    private final byte[] header;
    private final long offset;
    final long length;

    WaveClip(File file, WavFile.Info info, long start, long end) throws IOException {
        if (start < 0 || start >= end || end > info.durationMs()) throw new IOException();
        long first = start * info.sampleRate / 1000;
        long last = end == info.durationMs() ? info.frames() : end * info.sampleRate / 1000;
        // At 44.1 kHz a 1 ms slice may otherwise round down to a zero-ms WAV.
        if ((last - first) * 1000 < info.sampleRate)
            last = Math.min(info.frames(), first + (info.sampleRate + 999L) / 1000);
        long size = (last - first) * info.frameSize();
        if (size <= 0) throw new IOException();
        header = WavFile.wavHeader(info.channels, info.sampleRate, size);
        offset = info.dataOffset + first * info.frameSize();
        length = header.length + size;
        source = new RandomAccessFile(file, "r");
    }

    synchronized int read(long position, byte[] out, int from, int count) throws IOException {
        if (count == 0) return 0;
        if (position < 0 || position >= length) return -1;
        int n = (int) Math.min(length - position, count);
        int prefix = (int) Math.max(0, Math.min(n, header.length - position));
        if (prefix > 0) System.arraycopy(header, (int) position, out, from, prefix);
        if (n > prefix) {
            source.seek(offset + position + prefix - header.length);
            source.readFully(out, from + prefix, n - prefix);
        }
        return n;
    }

    void write(File output) throws IOException {
        try (FileOutputStream stream = new FileOutputStream(output)) {
            byte[] buffer = new byte[65536];
            for (long position = 0; position < length;) {
                int n = read(position, buffer, 0, buffer.length);
                stream.write(buffer, 0, n);
                position += n;
            }
            stream.getFD().sync();
        }
        WavFile.Info check = WavFile.read(output);
        if (check == null || output.length() != length || check.dataSize != length - header.length)
            throw new IOException();
    }

    @Override public synchronized void close() throws IOException { source.close(); }

    // One bounded peak envelope, including both polarities and every channel.
    static int[] peaks(File file, WavFile.Info info) throws IOException {
        long frames = info.frames();
        int[] peaks = new int[(int) Math.min(frames, 65536)];
        int step = info.frameSize();
        byte[] buffer = new byte[65536 / step * step];
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            in.seek(info.dataOffset);
            long frame = 0;
            while (frame < frames) {
                if (Thread.currentThread().isInterrupted()) throw new IOException();
                int n = (int) Math.min(buffer.length, (frames - frame) * step);
                in.readFully(buffer, 0, n);
                for (int i = 0; i < n; i += step, frame++) {
                    int bin = (int) (frame * peaks.length / frames);
                    int high = peaks[bin];
                    for (int j = i; j < i + step; j += 2) {
                        high = Math.max(high, Math.abs((buffer[j] & 255) | (buffer[j + 1] << 8)));
                    }
                    peaks[bin] = high;
                }
            }
        }
        return peaks;
    }
}
