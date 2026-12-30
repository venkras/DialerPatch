package com.venkras.dialerpatch;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class Smoke {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Path file = Files.createDirectory(dir.resolve("pad")).resolve("Мой_звук.wav");
        byte[] pcm = new byte[44100 * 4];
        new Random(11).nextBytes(pcm);
        try (OutputStream out = Files.newOutputStream(file)) {
            out.write(WavFile.wavHeader(2, 44100, pcm.length));
            out.write(pcm);
        }
        WavFile.Info info = WavFile.read(file.toFile());
        assert info.durationMs() == 1000;
        assert Arrays.stream(WaveClip.peaks(file.toFile(), info)).max().orElse(0) > 0;
        Path cut = dir.resolve("clip.wav");
        try (WaveClip clip = new WaveClip(file.toFile(), info, 250, 750)) {
            clip.write(cut.toFile());
            byte[] data = Files.readAllBytes(cut);
            assert Arrays.equals(Arrays.copyOfRange(data, 44, data.length),
                    Arrays.copyOfRange(pcm, 44100, 132300));
        }

        Map<String, Object> prefs = Map.of("pad_label_Мой_звук.wav", "Мой звук",
                "pad_order", "[\"Мой_звук.wav\"]", "pad_local", true, "unrelated", "ignored");
        Path zip = dir.resolve("backup.zip");
        LibraryArchive.write(dir.toFile(), prefs, Files.newOutputStream(zip));
        Path stage = Files.createDirectory(dir.resolve("restore"));
        Map<String, Object> restored = LibraryArchive.read(zip.toFile(), stage.toFile());
        Map<String, Object> expected = new HashMap<>(prefs);
        expected.remove("unrelated");
        assert expected.equals(restored);
        assert Files.mismatch(file, stage.resolve(dir.relativize(file))) == -1;
        try (FileSystem fs = FileSystems.newFileSystem(zip)) {
            Files.writeString(fs.getPath("/pad/Мой_звук.wav"), "changed");
        }
        try {
            LibraryArchive.read(zip.toFile(), Files.createDirectory(dir.resolve("bad")).toFile());
            throw new AssertionError("Corrupt backup accepted");
        } catch (IOException expectedFailure) { }

        ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        PadCommandQueue queue = new PadCommandQueue(jobs::add);
        List<String> sent = new ArrayList<>();
        for (String op : List.of("__pause__", "__resume__", "__seek__:1", "__seek__:2"))
            queue.submit(op, "a", () -> sent.add(op));
        jobs.remove().run();
        assert sent.equals(List.of("__resume__", "__seek__:2"));
        sent.clear();
        for (String op : List.of("__play__:a", "__pause__", "__stop__", "__play__:b"))
            queue.submit(op, "a", () -> sent.add(op));
        jobs.remove().run();
        assert sent.equals(List.of("__stop__", "__play__:b"));
        assert ReleaseVersion.compare("V3.0.0", "2.3.0") > 0;
        assert ReleaseVersion.compare("v3.0.0-rc.1", "3.0.0") < 0;
        RestoreSmoke.run(dir);
        ProtocolSmoke.run();
        PlaybackSmoke.run(dir, file);
        System.out.println("WAV, ZIP, queue and version checks passed");
    }
}
