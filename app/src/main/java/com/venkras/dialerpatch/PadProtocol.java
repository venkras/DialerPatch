package com.venkras.dialerpatch;

import java.util.UUID;

/** v2 lives alongside the v1 state fields. Never resend a command on timeout. */
final class PadProtocol {
    static final String PREFIX = "dp2|";
    static final long MAX_NS = 5_000_000_000L;
    static final String STOP = "__stop__", PLAY = "__play__:";
    private static long lastId;

    static synchronized long nextId(long nowNs) {
        return lastId = Math.max(lastId + 1, nowNs);
    }

    // One random process identity plus a counter for each new active call interval.
    static final class Receiver {
        private final String process = UUID.randomUUID().toString();
        private long generation, revision;
        String session = "-";
        long track, ack;
        String result = "idle";

        void changeCall(boolean connected) {
            session = connected ? process + "." + (++generation) : "-";
            track = ack = 0;
            result = "idle";
        }

        boolean begin(Command c, long nowNs) {
            if (!session.equals(c.session) || c.id <= ack || c.id > nowNs) return false;
            ack = c.id;
            if (nowNs - c.id > MAX_NS) {
                result = "expired";
                return false;
            }
            // Stop fences all older Play requests in this call, including an
            // unpublished replacement Play that the queue may have dropped.
            if (!c.text.startsWith(PLAY) && !STOP.equals(c.text)
                    && (track == 0 || track != c.track)) {
                result = "rejected";
                return false;
            }
            result = "running";
            return true;
        }

        void finish(Command c, boolean ok) {
            if (!session.equals(c.session) || ack != c.id) return;
            if (ok && c.text.startsWith(PLAY)) track = c.id;
            if (ok && STOP.equals(c.text)) track = 0;
            result = ok ? "ok" : "rejected";
        }

        String state(long elapsed) {
            return "dp2=" + session + "|" + (++revision) + "|" + elapsed + "|" + track
                    + "|" + ack + "|" + result + "\n";
        }
    }

    private static boolean session(String value) {
        int dot = value.indexOf('.');
        if (dot != 36 || value.length() > 56) return false;
        String uuid = value.substring(0, dot);
        return UUID.fromString(uuid).toString().equals(uuid) && Long.parseLong(value.substring(dot + 1)) > 0;
    }

    static final class Command {
        final String session, text;
        final long id, track;
        Command(String session, long id, long track, String text) {
            this.session = session;
            this.id = id;
            this.track = track;
            this.text = text;
        }

        String encode() { return PREFIX + session + "|" + id + "|" + track + "|" + text; }

        static Command parse(String line) {
            if (line == null || !line.startsWith(PREFIX) || line.length() > 512) return null;
            try {
                String[] parts = line.substring(PREFIX.length()).split("[|]", 4);
                if (parts.length != 4 || !session(parts[0])) return null;
                long id = Long.parseLong(parts[1]), track = Long.parseLong(parts[2]);
                if (id <= 0 || track < 0) return null;
                return new Command(parts[0], id, track, parts[3]);
            } catch (IllegalArgumentException invalid) { return null; }
        }
    }

    static final class State {
        final String session, result;
        final long revision, elapsed, track, ack;

        private State(String[] parts) {
            session = parts[0];
            revision = Long.parseLong(parts[1]);
            elapsed = Long.parseLong(parts[2]);
            track = Long.parseLong(parts[3]);
            ack = Long.parseLong(parts[4]);
            result = parts[5];
        }

        static State parse(String value) {
            try {
                String[] parts = value.split("[|]", -1);
                if (parts.length != 6 || (!"-".equals(parts[0]) && !session(parts[0]))) return null;
                State state = new State(parts);
                if (state.revision <= 0 || state.elapsed < 0 || state.track < 0 || state.ack < 0
                        || !state.result.matches("idle|running|ok|expired|rejected")) return null;
                return state;
            } catch (IllegalArgumentException invalid) { return null; }
        }
    }
}
