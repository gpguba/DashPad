package com.gerf.dashpad.tesla;

/**
 * What the car is playing, from GetVehicleData { getMediaState, getMediaDetailState }
 * (CarServer.VehicleData.media_state = 20, media_detail_state = 21 in vehicle.proto).
 */
public final class MediaInfo {
    public static final int STOPPED = 0, PLAYING = 1, PAUSED = 2;
    public static final String[] SOURCES = {"", "AM", "FM", "SiriusXM", "", "Slacker", "USB", "iPod", "Bluetooth",
            "Aux", "DAB", "Rdio", "Spotify", "Radio", "Radio", "", "Media file", "TuneIn", "Stingray"};

    public String title = "", artist = "", album = "", station = "", source = "";
    public int status = STOPPED;
    public boolean hasStatus;
    public long durationMs = -1, elapsedMs = -1;
    public float volume = -1, volumeMax = -1;
    public long rawDuration, rawElapsed;

    /** CarServer.Action that asks for media state and media detail state. */
    public static byte[] request() {
        Pb.W gvd = Pb.w().msg(15, Pb.w()).msg(16, Pb.w());
        return Pb.w().msg(2, Pb.w().msg(1, gvd)).toBytes();
    }

    /** Parses a CarServer.Response; null if it has no media data. */
    public static MediaInfo parse(byte[] response) {
        if (response == null) return null;
        try {
            Pb.R resp = Pb.parse(response);
            Pb.R vd = resp.msg(2);
            if (vd == null) return null;
            Pb.R ms = vd.msg(20), md = vd.msg(21);
            if (ms == null && md == null) return null;
            MediaInfo m = new MediaInfo();
            if (ms != null) {
                m.artist = nz(ms.str(3));
                m.title = nz(ms.str(4));
                if (ms.has(5)) m.volume = Float.intBitsToFloat((int) ms.u(5));
                if (ms.has(7)) m.volumeMax = Float.intBitsToFloat((int) ms.u(7));
                int src = (int) ms.u(8);
                m.source = src >= 0 && src < SOURCES.length ? SOURCES[src] : "";
                m.hasStatus = ms.has(9);
                m.status = (int) ms.u(9);
            }
            if (md != null) {
                if (md.has(2)) m.rawDuration = (int) md.u(2);
                if (md.has(3)) m.rawElapsed = (int) md.u(3);
                // The car reports milliseconds (Fleet API media_info). Guard against seconds just in case.
                boolean seconds = m.rawDuration > 0 && m.rawDuration < 50_000;
                if (md.has(2)) m.durationMs = seconds ? m.rawDuration * 1000 : m.rawDuration;
                if (md.has(3)) m.elapsedMs = seconds ? m.rawElapsed * 1000 : m.rawElapsed;
                String srcName = nz(md.str(4));
                if (!srcName.isEmpty()) m.source = srcName;
                m.album = nz(md.str(5));
                m.station = nz(md.str(6));
            }
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    public boolean playing() {
        return status == PLAYING;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
