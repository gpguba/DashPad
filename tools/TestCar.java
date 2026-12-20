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
        c.close();
        Thread.sleep(200);

        // Same key, wrong VIN: the car's session-info tag must not verify.
        Client bad = connect(key, "5YJ3E1EA7KF999999");
        expect(bad, "handshake with wrong VIN", false, r -> bad.handshake(Client.INFOTAINMENT, r));
        bad.close();

        System.out.println("\nPASSED " + passed + "  FAILED " + failed);
        System.exit(failed == 0 ? 0 : 1);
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
