package com.venkras.dialerpatch;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Controllable clock, preparation worker and Dialer playback handles. */
final class PlaybackSmoke implements PadPlayback.Backend {
    private static final String TRACK = "pad_тест.wav";
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private final List<Object> stopped = new ArrayList<>();
    private final List<File> started = new ArrayList<>();
    private CompletableFuture<Object> next;
    private boolean connected = true;
    private boolean emoji;
    private boolean stopWorks = true;

    private CountDownLatch metadata;
    private final CountDownLatch release = new CountDownLatch(1);
    @Override public long duration(File source) {
        if (metadata != null) {
            metadata.countDown();
            // Model a decoder that returns late despite cancellation.
            while (release.getCount() != 0) {
                try { release.await(); } catch (InterruptedException ignored) {}
            }
        }
        return WavFile.durationMs(source);
    }
    @Override public void wake() {}
    @Override public boolean current() { return connected; }
    @Override public boolean interruptEmoji() {
        boolean result = emoji;
        emoji = false;
        return result;
    }
    @Override public Future<?> start(File source) {
        assert source.isFile();
        started.add(source);
        return next;
    }
    @Override public boolean stopHandle(Object handle) { stopped.add(handle); return stopWorks; }

    static void run(Path root, Path wav) throws Exception {
        PlaybackSmoke device = new PlaybackSmoke();
        Path library = Files.createDirectory(root.resolve("playback"));
        Files.copy(wav, library.resolve(TRACK));
        File temp = Files.createDirectory(library.resolve("tmp")).toFile();
        PadPlayback pad = new PadPlayback(device, device.jobs::add, library.toFile(), temp);
        assert !pad.play(TRACK, 1);
        pad.reset(true, 2);
        assert pad.play(TRACK, 3);
        pad.stop(4);
        device.jobs.remove().run();
        pad.advance(5, 5);
        assert !pad.active() && device.started.isEmpty();

        device.next = new CompletableFuture<Object>() {
            @Override public Object get() { throw new AssertionError("blocking get"); }
            @Override public Object get(long timeout, TimeUnit unit) {
                assert timeout == 0 && isDone();
                return join();
            }
            @Override public boolean cancel(boolean interrupt) { return false; }
        };
        assert pad.play(TRACK, 10);
        device.jobs.remove().run();
        pad.advance(11, 11);
        assert pad.phase() == PadPlayback.Phase.STARTING;
        pad.stop(12);
        pad.advance(13, 13);
        assert pad.phase() == PadPlayback.Phase.STOPPING;
        assert pad.play(TRACK, 20);
        device.jobs.remove().run();
        pad.advance(400, 400);
        assert device.started.size() == 1;
        device.next.complete("late");
        device.next = CompletableFuture.completedFuture("second");
        pad.advance(401, 401);
        assert device.stopped.equals(List.of("late"));
        pad.advance(522, 522);
        assert device.started.size() == 2 && pad.phase() == PadPlayback.Phase.PLAYING;
        assert pad.pause(722) && pad.position(723) == 200;
        assert pad.seek(400, 724) && pad.paused() && pad.position(725) == 400;
        pad.advance(726, 726);
        assert device.stopped.equals(List.of("late", "second"));
        assert pad.resume(730);
        device.jobs.remove().run();
        assert temp.list().length == 1;
        pad.stop(731);
        pad.advance(850, 850);
        assert device.started.size() == 2 && temp.list().length == 0;

        device.emoji = true;
        assert pad.play(TRACK, 900);
        device.jobs.remove().run();
        pad.advance(901, 901);
        pad.reset(false, 902);
        pad.advance(1300, 1300);
        assert device.started.size() == 2 && pad.phase() == PadPlayback.Phase.DISCONNECTED;

        pad.reset(true, 1400);
        device.next = CompletableFuture.completedFuture("third");
        assert pad.play(TRACK, 1401);
        device.jobs.remove().run();
        pad.advance(1402, 1402);
        assert pad.seek(500, 1403);
        device.jobs.remove().run();
        device.next = CompletableFuture.completedFuture("trimmed");
        pad.advance(1404, 1404);
        pad.advance(1524, 1524);
        assert pad.position(1525) == 501 && temp.list().length == 1;
        pad.advance(2024, 2024);
        assert !pad.active() && temp.list().length == 0;

        assert pad.play(TRACK, 3000);
        device.connected = false;
        device.jobs.remove().run();
        pad.advance(3001, 3001);
        assert pad.phase() == PadPlayback.Phase.ERROR && device.started.size() == 4;
        device.connected = true;
        device.next = new CompletableFuture<>();
        assert pad.play(TRACK, 4000);
        device.jobs.remove().run();
        pad.advance(4000, 4000);
        pad.advance(9001, 9001);
        assert pad.phase() == PadPlayback.Phase.ERROR;
        pad.advance(9400, 9400);
        assert device.next.isCancelled();
        device.metadata = new CountDownLatch(1);
        assert pad.play(TRACK, 10000);
        Thread decoder = new Thread(device.jobs.remove());
        decoder.setDaemon(true);
        decoder.start();
        try {
            assert device.metadata.await(2, TimeUnit.SECONDS);
            pad.stop(10001);
            pad.reset(false, 10002);
            pad.reset(true, 10003);
        } finally { device.release.countDown(); }
        decoder.join(2000);
        assert !decoder.isAlive();
        pad.advance(10004, 10004);
        assert device.started.size() == 5 && pad.phase() == PadPlayback.Phase.READY;

        device.next = CompletableFuture.completedFuture("final");
        assert pad.play(TRACK, 11000);
        device.jobs.remove().run();
        pad.advance(11001, 11001);
        pad.reset(false, 11002);
        pad.advance(11003, 11003);
        assert device.stopped.get(device.stopped.size()-1).equals("final");
        assert pad.phase() == PadPlayback.Phase.DISCONNECTED;
        // A failed Stop must not launch another track over the previous one.
        pad.reset(true, 12000);
        device.next = CompletableFuture.completedFuture("cannot-stop");
        assert pad.play(TRACK, 12001);
        device.jobs.remove().run();
        pad.advance(12002, 12002);
        assert pad.phase() == PadPlayback.Phase.PLAYING;
        int starts = device.started.size();
        device.stopWorks = false;
        assert pad.play(TRACK, 12003);
        device.jobs.remove().run();
        pad.advance(12004, 12004);
        assert pad.phase() == PadPlayback.Phase.ERROR && device.started.size() == starts;
        device.stopWorks = true;
        assert pad.play(TRACK, 12005);
        device.jobs.remove().run();
        pad.advance(12006, 12006);
        assert pad.phase() == PadPlayback.Phase.PLAYING && device.started.size() == starts + 1;
        System.out.println("Playback preparation, late handle, Stop, seek, disconnect and timeout checks passed");
    }
}
