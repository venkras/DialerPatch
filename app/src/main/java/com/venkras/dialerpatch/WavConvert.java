package com.venkras.dialerpatch;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Decodes any audio file Android can read into a PCM16 WAV. The soundpad hook
 * needs a predictable format to be able to trim audio for pause/seek.
 */
final class WavConvert {

    private WavConvert() {
    }

    static void convertToWav(File input, File output) throws Exception {
        convertToWav(input, output, false);
    }

    static void convertToWav(File input, File output, boolean editor) throws Exception {
        convertToWav(input, output, editor, Long.MAX_VALUE);
    }

    static void convertToWav(File input, File output, boolean editor, long maxPcmBytes) throws Exception {
        File pcm = File.createTempFile(".decode-", ".pcm", output.getParentFile());
        MediaExtractor extractor = null;
        MediaCodec codec = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(input.getAbsolutePath());
            int track = selectAudioTrack(extractor);
            if (track < 0) {
                throw new Exception("no audio track");
            }
            extractor.selectTrack(track);
            MediaFormat format = extractor.getTrackFormat(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime == null) {
                throw new Exception("no mime type");
            }
            int sampleRate = getInt(format, MediaFormat.KEY_SAMPLE_RATE, 0);
            int channels = getInt(format, MediaFormat.KEY_CHANNEL_COUNT, 0);
            int encoding = getInt(format, MediaFormat.KEY_PCM_ENCODING,
                "audio/raw".equals(mime) ? AudioFormat.ENCODING_INVALID : AudioFormat.ENCODING_PCM_16BIT);

            try (RandomAccessFile raf = new RandomAccessFile(pcm, "rw")) {
                raf.setLength(0);
                if ("audio/raw".equals(mime)) {
                    copyRaw(extractor, raf, encoding, maxPcmBytes);
                } else {
                    codec = MediaCodec.createDecoderByType(mime);
                    codec.configure(format, null, null, 0);
                    codec.start();
                    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                    boolean inputDone = false;
                    boolean outputDone = false;
                    long progress = android.os.SystemClock.elapsedRealtime();
                    boolean warned = false;
                    while (!outputDone) {
                        if (Thread.currentThread().isInterrupted()
                                || (editor && android.os.SystemClock.elapsedRealtime() - progress > 15000))
                            throw new java.io.InterruptedIOException();
                        if (!warned && android.os.SystemClock.elapsedRealtime() - progress > 5000) {
                            warned = true;
                            android.util.Log.w("DialerPatchApp", "decoder stalled");
                        }
                        if (!inputDone) {
                            int inIndex = codec.dequeueInputBuffer(10000);
                            if (inIndex >= 0) {
                                progress = android.os.SystemClock.elapsedRealtime();
                                ByteBuffer in = codec.getInputBuffer(inIndex);
                                if (in == null) {
                                    continue;
                                }
                                in.clear();
                                int size = extractor.readSampleData(in, 0);
                                if (size < 0) {
                                    codec.queueInputBuffer(inIndex, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                    inputDone = true;
                                } else {
                                    codec.queueInputBuffer(inIndex, 0, size,
                                        extractor.getSampleTime(), 0);
                                    extractor.advance();
                                }
                            }
                        }
                        int outIndex = codec.dequeueOutputBuffer(info, 10000);
                        if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            MediaFormat outFormat = codec.getOutputFormat();
                            sampleRate = getInt(outFormat, MediaFormat.KEY_SAMPLE_RATE, sampleRate);
                            channels = getInt(outFormat, MediaFormat.KEY_CHANNEL_COUNT, channels);
                            encoding = getInt(outFormat, MediaFormat.KEY_PCM_ENCODING, encoding);
                        } else if (outIndex >= 0) {
                            progress = android.os.SystemClock.elapsedRealtime();
                            if (info.size > 0) {
                                ByteBuffer out = codec.getOutputBuffer(outIndex);
                                if (out == null) throw new java.io.IOException("No decoded buffer");
                                out.position(info.offset);
                                out.limit(info.offset + info.size);
                                writePcm(raf, out, encoding);
                                if (raf.getFilePointer() > maxPcmBytes) throw new java.io.IOException();
                            }
                            codec.releaseOutputBuffer(outIndex, false);
                            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true;
                            }
                        }
                    }
                }
            }

            if (!WavFile.fitsPcm16(channels, sampleRate, pcm.length())) {
                throw new Exception("empty or unsupported audio stream");
            }
            writeWav(pcm, output, sampleRate, channels);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                if (extractor != null) extractor.release();
            } catch (Throwable ignored) {
            }
            pcm.delete();
        }
    }

    private static int selectAudioTrack(MediaExtractor extractor) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                return i;
            }
        }
        return -1;
    }

    private static void copyRaw(MediaExtractor extractor, RandomAccessFile out, int encoding, long maxPcmBytes) throws Exception {
        ByteBuffer buffer = ByteBuffer.allocateDirect(65536);
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            buffer.clear();
            int size = extractor.readSampleData(buffer, 0);
            if (size < 0) return;
            buffer.position(0);
            buffer.limit(size);
            writePcm(out, buffer, encoding);
            if (out.getFilePointer() > maxPcmBytes) throw new java.io.IOException();
            if (!extractor.advance()) return;
        }
    }

    private static void writePcm(RandomAccessFile out, ByteBuffer buffer, int encoding) throws Exception {
        buffer.order(ByteOrder.nativeOrder());
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            if (buffer.remaining() % 4 != 0) throw new java.io.IOException("Incomplete float");
            while (buffer.remaining() >= 4) {
                float f = buffer.getFloat();
                int v = Math.round(f * 32767f);
                writeLe16(out, Math.max(-32768, Math.min(32767, v)));
            }
            return;
        }
        if (encoding == AudioFormat.ENCODING_PCM_8BIT) {
            while (buffer.remaining() >= 1) {
                int v = ((buffer.get() & 0xFF) - 128) << 8;
                writeLe16(out, v);
            }
            return;
        }
        if (encoding != AudioFormat.ENCODING_PCM_16BIT) {
            throw new java.io.IOException("Unsupported PCM encoding");
        }
        byte[] chunk = new byte[Math.min(buffer.remaining(), 65536)];
        while (buffer.remaining() > 0) {
            int n = Math.min(buffer.remaining(), chunk.length);
            buffer.get(chunk, 0, n);
            out.write(chunk, 0, n);
        }
    }

    private static void writeLe16(RandomAccessFile out, int v) throws Exception {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static int getInt(MediaFormat format, String key, int fallback) {
        try {
            return format.containsKey(key) ? format.getInteger(key) : fallback;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static void writeWav(File pcm, File output, int sampleRate, int channels) throws Exception {
        File parent = output.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        try (FileInputStream in = new FileInputStream(pcm);
             FileOutputStream out = new FileOutputStream(output)) {
            out.write(WavFile.wavHeader(channels, sampleRate, pcm.length()));
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                out.write(buffer, 0, n);
            }
            out.flush();
        }
    }
}
