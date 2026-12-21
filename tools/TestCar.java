import com.gerf.dashpad.tesla.*;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** End-to-end test of the Java client against fakecar (Tesla's own Verifier). */
public class TestCar {
    static int passed = 0, failed = 0;
    static final java.util.List<String> notices = new java.util.concurrent.CopyOnWriteArrayList<>();
    static final java.util.List<String> lates = new java.util.concurrent.CopyOnWriteArrayList<>();
    static Socket last;

    public static void main(String[] a) throws Exception {
        String vin = "5YJ3E1EA7KF000001";
        SoftKey key = SoftKey.generate();
        Client c = connect(key, vin);

        expect(c, "VCSEC handshake before key added", false, r -> c.handshake(Client.VCSEC, r), "KEY_NOT_ON_WHITELIST");
        expect(c, "Infotainment handshake before key added", false, r -> c.handshake(Client.INFOTAINMENT, r), "UNKNOWN_KEY_ID");
        expect(c, "add key request", true, r -> c.sendAddKeyRequest(Cmd.ROLE_DRIVER, r));
        Thread.sleep(400);
        check("car reported it was waiting for the card", notices.stream().anyMatch(n -> n.contains("waiting")));
        check("car reported the key was added", notices.stream().anyMatch(n -> n.startsWith("ok-done") && n.contains("Key added")));
        notices.clear();
        expect(c, "add key again", true, r -> c.sendAddKeyRequest(Cmd.ROLE_DRIVER, r));
        Thread.sleep(400);
        check("car reported the key was already there", notices.stream().anyMatch(n -> n.contains("ALREADY_ON_THE_WHITELIST")));
        expect(c, "VCSEC handshake", true, r -> c.handshake(Client.VCSEC, r));
        expect(c, "Infotainment handshake", true, r -> c.handshake(Client.INFOTAINMENT, r));
        info(c, "ping", Cmd.ping(), true);
        info(c, "media toggle", Cmd.mediaTogglePlayback(), true);
        info(c, "next track (car reboots epoch here)", Cmd.mediaNextTrack(), true);
        info(c, "previous track", Cmd.mediaPreviousTrack(), true);
        info(c, "volume up", Cmd.volumeStep(1), true);
        info(c, "volume down", Cmd.volumeStep(-1), true);
        info(c, "volume 5.5", Cmd.volumeSet(5.5f), true);
        info(c, "climate on", Cmd.climate(true), true);
        info(c, "climate off", Cmd.climate(false), true);
        info(c, "temps 21.5 / 22", Cmd.temps(21.5f, 22f), true);
        info(c, "seat heater FL high", Cmd.seatHeater(Cmd.SEAT_FRONT_LEFT, 3), true);
        info(c, "seat heater FR off", Cmd.seatHeater(Cmd.SEAT_FRONT_RIGHT, 0), true);
        info(c, "steering heater on", Cmd.steeringHeater(true), true);
        info(c, "defrost on", Cmd.defrost(true), true);
        info(c, "next favourite", Cmd.mediaNextFavorite(), true);
        info(c, "flash lights", Cmd.flashLights(), true);
        info(c, "honk (car refuses)", Cmd.honk(), false);
        vcsec(c, "wake", Cmd.rke(Cmd.RKE_WAKE), true);
        vcsec(c, "lock", Cmd.rke(Cmd.RKE_LOCK), true);
        vcsec(c, "unlock", Cmd.rke(Cmd.RKE_UNLOCK), true);
        vcsec(c, "trunk", Cmd.closure(false), true);
        vcsec(c, "frunk", Cmd.closure(true), true);

        // Widget status: body state from unsigned VCSEC, battery from infotainment.
        CarState.Body b0 = body(c);
        check("status: unlocked after unlock, trunk + frunk open", b0 != null && b0.lock == CarState.UNLOCKED
                && CarState.isOpen(b0.trunk) && CarState.isOpen(b0.frunk) && b0.sleep == CarState.SLEEP_UNKNOWN);
        vcsec(c, "lock (widget)", Cmd.rke(Cmd.RKE_LOCK), true);
        vcsec(c, "close trunk (widget)", Cmd.trunkClose(), true);
        CarState.Body b1 = body(c);
        check("status: locked, trunk closed", b1 != null && b1.locked() && !CarState.isOpen(b1.trunk));
        vcsec(c, "open trunk (widget)", Cmd.trunkOpen(), true);
        check("status: trunk open again", CarState.isOpen(body(c).trunk));
        CarState.Charge ch = charge(c);
        check("battery 78%, charging, 256.3 mi", ch != null && ch.battery == 78 && ch.charging
                && Math.abs(ch.rangeMiles - 256.3f) < 0.01);
        check("sentry starts off", ch != null && ch.sentry == 0);
        check("cable plugged in (charging), port door open", ch != null && ch.plugged == 1 && ch.portDoorOpen == 1);
        check("location -37.8136, 144.9631", ch != null && Math.abs(ch.lat + 37.8136) < 1e-4
                && Math.abs(ch.lon - 144.9631) < 1e-4);
        CarState.Charge lOnly = charge(c, CarState.locationRequest());
        check("location-only request", lOnly != null && !Double.isNaN(lOnly.lat) && lOnly.battery == -1);
        info(c, "sentry on", Cmd.sentry(true), true);
        check("sentry now on", charge(c).sentry == 1);
        CarState.Charge sOnly = charge(c, CarState.closuresRequest());
        check("closures-only request: sentry on, no battery", sOnly != null && sOnly.sentry == 1 && sOnly.battery == -1);
        CarState.Charge bOnly = charge(c, CarState.chargeOnlyRequest());
        check("charge-only request: battery, sentry unknown", bOnly != null && bOnly.battery == 78 && bOnly.sentry == -1);
        info(c, "sentry off", Cmd.sentry(false), true);
        check("sentry off again", charge(c).sentry == 0);

        // Now playing, for the play slider.
        MediaInfo m1 = media(c), m2;
        Thread.sleep(1200);
        m2 = media(c);
        check("media: title/artist/source", m1 != null && m1.title.equals("Test Song") && m1.artist.equals("Test Artist")
                && m1.source.equals("Spotify") && m1.album.equals("Test Album"));
        check("media: playing, 3:35 long", m1 != null && m1.playing() && m1.durationMs == 215000);
        check("media: elapsed moves", m1 != null && m2 != null && m1.elapsedMs >= 83000 && m2.elapsedMs > m1.elapsedMs);
        check("media: volume 4.5 of 10.33", m1 != null && Math.abs(m1.volume - 4.5f) < 0.01 && m1.volumeMax > 10.3f);

        // Charge port toggle: read the state over unsigned VCSEC, then open/close over infotainment.
        check("charge port starts closed", portState(c) == Cmd.CLOSURE_CLOSED);
        info(c, "open charge port", Cmd.chargePortOpen(), true);
        check("charge port now open", portState(c) == Cmd.CLOSURE_OPEN);
        info(c, "close charge port", Cmd.chargePortClose(), true);
        check("charge port closed again", portState(c) == Cmd.CLOSURE_CLOSED);
        // Slow car: accepted now, result 9 s later -> success (not "No reply").
        vcsec(c, "slow closure (accepted, result in 9 s)", Pb.w().msg(4, Pb.w().u(8, 1)).toBytes(), true);
        // Late car: no answer within 10 s -> fails, then the real result arrives and is reported.
        info(c, "flash lights (car answers in 12 s)", Cmd.flashLights(), false);
        Thread.sleep(3500);
        check("late reply reported as success", lates.stream().anyMatch(x -> x.startsWith("flash lights") && x.endsWith("true")));

        c.close();
        Thread.sleep(200);

        // Same key, wrong VIN: the car's session-info tag must not verify.
        Client bad = connect(key, "5YJ3E1EA7KF999999");
        expect(bad, "handshake with wrong VIN", false, r -> bad.handshake(Client.INFOTAINMENT, r));
        bad.close();

        System.out.println("\nPASSED " + passed + "  FAILED " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    static CarState.Body body(Client c) throws Exception {
        CountDownLatch l = new CountDownLatch(1);
        CarState.Body[] out = {null};
        c.queryVcsec(Cmd.vcsecStatus(), "car status", (ok, msg, payload) -> {
            out[0] = ok ? CarState.body(payload) : null;
            l.countDown();
        });
        l.await(15, TimeUnit.SECONDS);
        CarState.Body b = out[0];
        System.out.println("      [test] body " + (b == null ? "null" : "lock=" + b.lock + " trunk=" + b.trunk
                + " frunk=" + b.frunk + " port=" + b.chargePort + " sleep=" + b.sleep));
        return b;
    }

    static CarState.Charge charge(Client c) throws Exception {
        return charge(c, CarState.chargeRequest());
    }

    static CarState.Charge charge(Client c, byte[] req) throws Exception {
        CountDownLatch l = new CountDownLatch(1);
        CarState.Charge[] out = {null};
        c.request(Client.INFOTAINMENT, req, "charge state", true, (ok, msg, payload) -> {
            out[0] = ok ? CarState.charge(payload) : null;
            l.countDown();
        });
        l.await(15, TimeUnit.SECONDS);
        CarState.Charge ch = out[0];
        System.out.println("      [test] charge " + (ch == null ? "null" : ch.battery + "% charging=" + ch.charging
                + " range=" + ch.rangeMiles + " sentry=" + ch.sentry + " at " + ch.lat + "," + ch.lon));
        return ch;
    }

    static MediaInfo media(Client c) throws Exception {
        CountDownLatch l = new CountDownLatch(1);
        MediaInfo[] out = {null};
        c.request(Client.INFOTAINMENT, MediaInfo.request(), "media state", true, (ok, msg, payload) -> {
            out[0] = ok ? MediaInfo.parse(payload) : null;
            l.countDown();
        });
        l.await(15, TimeUnit.SECONDS);
        MediaInfo m = out[0];
        System.out.println("      [test] media " + (m == null ? "null" : m.title + " / " + m.artist + " / " + m.source
                + " status " + m.status + " " + m.elapsedMs + "/" + m.durationMs + " vol " + m.volume));
        return m;
    }

    static int portState(Client c) throws Exception {
        CountDownLatch l = new CountDownLatch(1);
        int[] st = {-2};
        c.queryVcsec(Cmd.vcsecStatus(), "car status", (ok, msg, payload) -> {
            st[0] = ok ? Cmd.chargePortState(payload) : -2;
            l.countDown();
        });
        l.await(15, TimeUnit.SECONDS);
        System.out.println("      [test] charge port state " + st[0]);
        return st[0];
    }

    interface Call {
        void run(Client.Result r);
    }

    static void info(Client c, String label, byte[] p, boolean want) throws Exception {
        expect(c, label, want, r -> c.send(Client.INFOTAINMENT, p, label, r));
    }

    static void vcsec(Client c, String label, byte[] p, boolean want) throws Exception {
        expect(c, label, want, r -> c.send(Client.VCSEC, p, label, r));
    }

    static void check(String label, boolean ok) {
        if (ok) passed++;
        else failed++;
        System.out.println((ok ? "  PASS " : "  **FAIL** ") + label);
    }

    static void expect(Client c, String label, boolean want, Call call, String mustContain) throws Exception {
        expect(c, label, want, call);
        check(label + " says " + mustContain, lastMsg != null && lastMsg.contains(mustContain));
    }

    static String lastMsg;

    static void expect(Client c, String label, boolean want, Call call) throws Exception {
        CountDownLatch l = new CountDownLatch(1);
        AtomicReference<String> msg = new AtomicReference<>();
        boolean[] ok = new boolean[1];
        call.run((o, m) -> {
            ok[0] = o;
            msg.set(m);
            l.countDown();
        });
        if (!l.await(20, TimeUnit.SECONDS)) {
            msg.set("TIMEOUT");
            ok[0] = !want;
        }
        lastMsg = msg.get();
        boolean pass = ok[0] == want;
        if (pass) passed++;
        else failed++;
        System.out.println((pass ? "  PASS " : "  **FAIL** ") + label + " -> " + (ok[0] ? "ok" : "error") + ": " + msg.get());
    }

    static Client connect(SoftKey key, String vin) throws Exception {
        if (last != null) last.close();
        Socket s = new Socket("127.0.0.1", 9911);
        last = s;
        OutputStream os = s.getOutputStream();
        InputStream is = s.getInputStream();
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        Client.Link link = msg -> {
            try {
                // Like BLE writes with the default MTU: 20-byte pieces.
                for (byte[] chunk : Framer.chunks(Framer.frame(msg), 20)) os.write(chunk);
                os.flush();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        Client c = new Client(key, vin, link, new Client.Events() {
            public void log(String line) {
                System.out.println("      [client] " + line);
            }

            public void notice(boolean ok, boolean done, String message) {
                System.out.println("      [notice] " + message);
                notices.add((ok ? "ok" : "bad") + (done ? "-done " : " ") + message);
            }

            public void late(boolean ok, String label, String detail) {
                System.out.println("      [late] " + label + " ok=" + ok + " " + detail);
                lates.add(label + " " + ok);
            }

            public void session(int domain, boolean ready) {
                System.out.println("      [client] session " + Client.domainName(domain) + " ready=" + ready);
            }
        }, ex);
        Framer framer = new Framer();
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            Random rnd = new Random(1);
            try {
                int n;
                while ((n = is.read(buf, 0, 1 + rnd.nextInt(40))) > 0) {
                    byte[] chunk = java.util.Arrays.copyOf(buf, n);
                    for (byte[] m : framer.add(chunk, System.currentTimeMillis())) c.onMessage(m);
                }
            } catch (Exception ignored) {
            }
        });
        t.setDaemon(true);
        t.start();
        return c;
    }
}
