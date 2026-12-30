package com.venkras.dialerpatch;

final class ProtocolSmoke {
    private static PadProtocol.State read(PadProtocol.Receiver hook) {
        return PadProtocol.State.parse(hook.state(123).trim().substring("dp2=".length()));
    }

    static void run() {
        PadProtocol.Receiver hook = new PadProtocol.Receiver();
        assert read(hook).session.equals("-");
        hook.changeCall(true);
        var first = read(hook);
        String session = first.session;
        long playId = PadProtocol.nextId(1000);
        var play = new PadProtocol.Command(session, playId, playId, "__play__:pad_звук.wav");
        var parsed = PadProtocol.Command.parse(play.encode());
        assert parsed != null && parsed.text.equals(play.text) && parsed.id == playId;
        assert hook.begin(parsed, 1050);
        assert read(hook).result.equals("running");
        hook.finish(parsed, true);
        assert !hook.begin(parsed, 1060); // lost acknowledgement
        var state = read(hook);
        assert state.revision > first.revision && state.ack == playId && state.track == playId;
        assert state.result.equals("ok");
        long second = PadProtocol.nextId(1000);
        assert second > playId;
        var replace = new PadProtocol.Command(session, second, second, play.text);
        assert hook.begin(replace, 1100);
        hook.finish(replace, true);
        var oldSeek = new PadProtocol.Command(session, 1200, playId, "__seek__:900");
        assert !hook.begin(oldSeek, 1201);
        assert read(hook).result.equals("rejected") && read(hook).track == second;
        var seek = new PadProtocol.Command(session, 1300, second, "__seek__:900");
        assert hook.begin(seek, 1301);
        hook.finish(seek, true);
        assert !hook.begin(seek, 1302);
        var stop = new PadProtocol.Command(session, 1500, second, "__stop__");
        assert hook.begin(stop, 1520);
        hook.finish(stop, true);
        assert !hook.begin(new PadProtocol.Command(session, 1400, 1400, play.text), 1550);
        assert read(hook).track == 0 && read(hook).ack == stop.id;
        var expired = new PadProtocol.Command(session, 1600, 1600, play.text);
        assert !hook.begin(expired, 1601 + PadProtocol.MAX_NS);
        assert read(hook).result.equals("expired");
        var delayed = new PadProtocol.Command(session, 2000, 2000, play.text);
        hook.changeCall(false);
        assert !hook.begin(delayed, 2050);
        hook.changeCall(true);
        assert !hook.begin(delayed, 2100);
        assert !hook.begin(stop, 2100) && read(hook).ack == 0;
        var restarted = new PadProtocol.Receiver();
        restarted.changeCall(true);
        assert !restarted.begin(delayed, 2200);
        assert PadProtocol.Command.parse("__play__:pad_звук.wav") == null;
        assert PadProtocol.Command.parse("dp2|-|1|0|__stop__") == null;
        assert PadProtocol.State.parse("invalid|2|3|4|5|ok") == null;
        System.out.println("Protocol v2 session, replay, timeout, track and Stop checks passed");
    }
}
