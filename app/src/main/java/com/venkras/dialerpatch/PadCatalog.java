package com.venkras.dialerpatch;

import android.media.MediaMetadataRetriever;

import java.io.File;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** Built on the catalog worker. Published snapshots are only read by the UI. */
final class PadCatalog {
    private static final class Track {
        final String label, query;
        final long modified, size, duration;
        final boolean seekable;

        Track(File file, String label, Track old) {
            this.label = label;
            query = label.toLowerCase(Locale.ROOT);
            modified = file.lastModified();
            size = file.length();
            if (old != null && old.modified == modified && old.size == size) {
                duration = old.duration;
                seekable = old.seekable;
            } else {
                WavFile.Info info = WavFile.read(file);
                seekable = info != null;
                long ms = seekable ? info.durationMs() : 0;
                duration = ms > 0 ? ms : probe(file);
            }
        }

        private static long probe(File file) {
            MediaMetadataRetriever reader = null;
            try {
                reader = new MediaMetadataRetriever();
                reader.setDataSource(file.getAbsolutePath());
                return Long.parseLong(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            } catch (Exception ignored) {
                return 0;
            } finally {
                if (reader != null) {
                    try { reader.release(); } catch (Exception ignored) {}
                }
            }
        }
    }

    private final Map<String, Track> tracks = new HashMap<>();
    final List<String> byName = new ArrayList<>();
    final List<String> newest, oldest, shortest;

    PadCatalog(File dir, List<String> files, Function<String, String> labels,
               Collator collator, PadCatalog previous) throws InterruptedException {
        for (String file : files) {
            if (Thread.interrupted()) throw new InterruptedException();
            tracks.put(file, new Track(new File(dir, file), labels.apply(file),
                previous == null ? null : previous.tracks.get(file)));
        }
        byName.addAll(files);
        byName.sort((a, b) -> {
            int result = collator.compare(tracks.get(a).label, tracks.get(b).label);
            return result != 0 ? result : a.compareToIgnoreCase(b);
        });
        // Stable sorts retain alphabetical order for equal timestamps or durations.
        Comparator<String> byDate = Comparator.comparingLong(name -> tracks.get(name).modified);
        newest = sorted(byDate.reversed());
        oldest = sorted(byDate);
        shortest = sorted(Comparator.comparingLong(this::duration));
    }

    private List<String> sorted(Comparator<String> comparator) {
        List<String> result = new ArrayList<>(byName);
        result.sort(comparator);
        return result;
    }

    long duration(String name) {
        Track track = tracks.get(name);
        return track == null ? 0 : track.duration;
    }

    boolean seekable(String name) {
        Track track = tracks.get(name);
        return track != null && track.seekable;
    }

    boolean matches(String name, String query) {
        Track track = tracks.get(name);
        return track != null && track.query.contains(query);
    }
}
