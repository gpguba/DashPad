package com.gerf.dashpad.tesla;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Talks Tesla's vehicle command protocol over any byte link (BLE on the phone, TCP in tests).
 * All state lives on one executor thread. Mirrors internal/dispatcher in vehicle-command:
 * handshake per domain, AES-GCM commands with encrypted replies, resync and retry on the faults
 * the car marks as temporary.
 */
public final class Client {
    public static final int VCSEC = 2, INFOTAINMENT = 3;
    private static final long FLAG_ENCRYPT_RESPONSE = 1 << 1;
    private static final long EXPIRES_MS = 10_000;
    private static final long REPLY_TIMEOUT_MS = 7_000;
    private static final int MAX_ATTEMPTS = 4;

    public interface Link {
        /** Send one protocol message (the link adds the 2-byte length and splits it up). */
        void write(byte[] message);
    }

    public interface Events {
        void log(String line);

        /** A domain's session came up or went away. */
        void session(int domain, boolean ready);
    }

    public interface Result {
        void done(boolean ok, String message);
    }

    private static final SecureRandom RNG = new SecureRandom();

    private final EcdhKey key;
    private final String vin;
    private final Link link;
    private final Events ev;
    private final ScheduledExecutorService ex;
    private final byte[] infoAddress = random(16); // fixed routing address for infotainment
    private final Session[] sessions = new Session[4];
    private final List<Pending> pending = new ArrayList<>();
    private boolean closed;

    public Client(EcdhKey key, String vin, Link link, Events ev, ScheduledExecutorService ex) {
        this.key = key;
        this.vin = vin;
        this.link = link;
        this.ev = ev;
        this.ex = ex;
    }

    private final class Pending {
        final int domain;
        final boolean handshake;
        final byte[] payload;
        final String label;
        final Result result;
        byte[] address, uuid, requestId;
        int attempts;
        boolean finished;
        ScheduledFuture<?> timer;

        Pending(int domain, boolean handshake, byte[] payload, String label, Result result) {
            this.domain = domain;
            this.handshake = handshake;
            this.payload = payload;
            this.label = label;
            this.result = result;
        }
    }

    // ------------------------------------------------------------------ public API

    public boolean ready(int domain) {
        return sessions[domain] != null;
    }

    /** Starts (or refreshes) the session with one domain. */
    public void handshake(int domain, Result r) {
        ex.execute(() -> start(new Pending(domain, true, null, domainName(domain) + " handshake", r)));
    }

    /** Sends an authenticated command; a session is set up first if needed. */
    public void send(int domain, byte[] payload, String label, Result r) {
        ex.execute(() -> {
            if (sessions[domain] == null) {
                start(new Pending(domain, true, null, domainName(domain) + " handshake", (ok, msg) -> {
                    if (ok) start(new Pending(domain, false, payload, label, r));
                    else finish(r, false, msg);
                }));
            } else {
                start(new Pending(domain, false, payload, label, r));
            }
        });
    }

    /** Asks the car to add this phone's key. The car then wants a key card tap on the console. */
    public void sendAddKeyRequest(int role, Result r) {
        ex.execute(() -> {
            byte[] msg = Cmd.addKeyRequest(key.publicBytes(), role);
            log("TX add-key request (" + msg.length + " bytes)");
            link.write(msg);
            finish(r, true, "Request sent. Tap your key card on the console, then confirm on the screen.");
        });
    }

    /** Link dropped: fail what's waiting and forget sessions. */
    public void reset(String why) {
        ex.execute(() -> {
            for (Pending p : new ArrayList<>(pending)) fail(p, why);
            pending.clear();
            for (int d = 0; d < sessions.length; d++) {
                if (sessions[d] != null) ev.session(d, false);
                sessions[d] = null;
            }
        });
    }

    public void close() {
        ex.execute(() -> closed = true);
        reset("closed");
    }

    /** One complete message from the car. */
    public void onMessage(byte[] bytes) {
        ex.execute(() -> handle(bytes));
    }

    // ------------------------------------------------------------------ sending

    private void start(Pending p) {
        if (closed) {
            finish(p.result, false, "closed");
            return;
        }
        pending.add(p);
        transmit(p);
    }

    private void transmit(Pending p) {
        p.attempts++;
        p.address = p.domain == VCSEC ? random(16) : infoAddress;
        p.uuid = random(16);
        Pb.W m = Pb.w()
                .msg(6, Pb.w().u(1, p.domain))
                .msg(7, Pb.w().bytes(2, p.address));
        if (p.handshake) {
            m.msg(14, Pb.w().bytes(1, key.publicBytes()));
            p.requestId = null;
        } else {
            Session s = sessions[p.domain];
            if (s == null) {
                fail(p, "no session");
                return;
            }
            Session.Sealed sealed;
            try {
                sealed = s.seal(p.payload, FLAG_ENCRYPT_RESPONSE, EXPIRES_MS);
            } catch (Exception e) {
                fail(p, "encrypt failed: " + e);
                return;
            }
            p.requestId = sealed.requestId();
            m.bytes(10, sealed.ciphertext);
            Pb.W gcm = Pb.w()
                    .bytes(1, sealed.epoch)
                    .bytes(2, sealed.nonce)
                    .u(3, sealed.counter)
                    .fixed32(4, sealed.expiresAt)
                    .bytes(5, sealed.tag);
            m.msg(13, Pb.w().msg(1, Pb.w().bytes(1, key.publicBytes())).msg(5, gcm));
        }
        m.bytes(51, p.uuid);
        if (!p.handshake) m.u(52, FLAG_ENCRYPT_RESPONSE);
        byte[] out = m.toBytes();
        log("TX " + p.label + (p.attempts > 1 ? " (try " + p.attempts + ")" : "") + ", " + out.length + " bytes");
        if (p.timer != null) p.timer.cancel(false);
        p.timer = ex.schedule(() -> {
            if (pending.contains(p)) fail(p, "No reply from the car");
        }, REPLY_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        link.write(out);
    }

    private void retry(Pending p, long delayMs, String why) {
        if (p.attempts >= MAX_ATTEMPTS) {
            fail(p, why);
            return;
        }
        log("retrying " + p.label + ": " + why);
        if (p.timer != null) p.timer.cancel(false);
        p.timer = ex.schedule(() -> {
            if (pending.contains(p)) transmit(p);
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------------ receiving

    private void handle(byte[] bytes) {
        Pb.R m;
        try {
            m = Pb.parse(bytes);
        } catch (Exception e) {
            log("RX unreadable (" + bytes.length + " bytes)");
            return;
        }
        Pb.R from = m.msg(7), to = m.msg(6);
        if (from == null || to == null || to.bytes(2) == null) {
            // Not a RoutableMessage: the car answers an add-key request with a bare FromVCSECMessage.
            log("RX bare VCSEC message: " + describeVcsec(m));
            return;
        }
        int domain = (int) from.u(1);
        byte[] addr = to.bytes(2);
        byte[] reqUuid = m.bytes(50);
        Pending p = match(domain, addr, reqUuid);
        if (p == null) {
            log("RX " + domainName(domain) + " message for no waiting request, dropped");
            return;
        }

        // Session info comes back from a handshake, and with faults so we can resync.
        byte[] info = m.bytes(15);
        Pb.R sig = m.msg(13);
        if (info != null) {
            byte[] tag = sig == null || sig.msg(6) == null ? null : sig.msg(6).bytes(1);
            if (tag == null) {
                log("RX session info without a tag, ignored");
            } else {
                try {
                    if (sessions[domain] == null) {
                        Session.Info i = Session.Info.parse(info);
                        if (i.status == 1) {
                            fail(p, "This phone isn't a key for the car yet. Use Add key first.");
                            return;
                        }
                        sessions[domain] = Session.fromSessionInfo(key, domain, vin, p.uuid, info, tag);
                        log(domainName(domain) + " session ready (counter " + sessions[domain].counter + ")");
                        ev.session(domain, true);
                    } else {
                        sessions[domain].update(p.uuid, info, tag);
                        log(domainName(domain) + " session updated");
                    }
                } catch (Exception e) {
                    fail(p, "Bad session info: " + e.getMessage());
                    return;
                }
            }
        }

        Pb.R status = m.msg(12);
        int op = status == null ? 0 : (int) status.u(1);
        int fault = status == null ? 0 : (int) status.u(2);
        if (fault != 0) {
            if (fault == 3) {
                fail(p, "The car doesn't know this phone's key (UNKNOWN_KEY_ID). Use Add key.");
            } else if (isTemporary(fault) && !p.handshake) {
                retry(p, fault == 1 || fault == 2 || fault == 11 ? 1000 : 50, faultName(fault));
            } else if (isTemporary(fault)) {
                retry(p, 1000, faultName(fault));
            } else {
                fail(p, faultName(fault));
            }
            return;
        }
        if (p.handshake) {
            if (sessions[domain] != null) succeed(p, "connected");
            else if (info == null) log("RX handshake reply without session info, waiting");
            return;
        }
        if (op == 1) { // OPERATIONSTATUS_WAIT
            retry(p, 1000, "car busy");
            return;
        }

        byte[] payload = m.bytes(10);
        Pb.R gcm = sig == null ? null : sig.msg(9);
        if (gcm != null) {
            try {
                payload = sessions[domain].open(domain, gcm.u(2), m.u(52), p.requestId, fault, gcm.bytes(1), payload,
                        gcm.bytes(3));
            } catch (Exception e) {
                fail(p, "Couldn't decrypt the car's reply: " + e.getMessage());
                return;
            }
        }
        if (domain == INFOTAINMENT) finishInfotainment(p, payload);
        else finishVcsec(p, payload);
    }

    private void finishInfotainment(Pending p, byte[] payload) {
        if (payload == null || payload.length == 0) {
            succeed(p, "done");
            return;
        }
        Pb.R resp = Pb.parse(payload);
        Pb.R st = resp.msg(1);
        if (st != null && st.u(1) == 1) { // CarServer OPERATIONSTATUS_ERROR = 1
            Pb.R reason = st.msg(2);
            String why = reason == null ? null : reason.str(1);
            fail(p, "Car said no: " + (why == null || why.isEmpty() ? "unspecified" : why));
        } else {
            succeed(p, "done");
        }
    }

    private void finishVcsec(Pending p, byte[] payload) {
        Pb.R v = payload == null ? null : Pb.parse(payload);
        if (v != null && v.has(46)) {
            Pb.R ne = v.msg(46);
            fail(p, "Car said no (VCSEC error " + (ne == null ? "?" : ne.u(1)) + ")");
            return;
        }
        Pb.R cs = v == null ? null : v.msg(4);
        if (cs != null) {
            long op = cs.u(1);
            if (op == 1) {
                retry(p, 1000, "car busy");
            } else {
                // OK / legacy ERROR status: a more specific message follows.
                log("RX " + p.label + " status " + op + ", waiting for result");
            }
            return;
        }
        succeed(p, "done");
    }

    private Pending match(int domain, byte[] addr, byte[] reqUuid) {
        for (Pending p : pending) {
            if (p.domain != domain || !Arrays.equals(p.address, addr)) continue;
            if (domain != VCSEC && reqUuid != null && !Arrays.equals(p.uuid, reqUuid)) continue;
            return p;
        }
        return null;
    }

    private void succeed(Pending p, String msg) {
        pending.remove(p);
        if (p.timer != null) p.timer.cancel(false);
        if (p.finished) return;
        p.finished = true;
        log("OK " + p.label);
        finish(p.result, true, msg);
    }

    private void fail(Pending p, String msg) {
        pending.remove(p);
        if (p.timer != null) p.timer.cancel(false);
        if (p.finished) return;
        p.finished = true;
        log("FAIL " + p.label + ": " + msg);
        finish(p.result, false, msg);
    }

    private void finish(Result r, boolean ok, String msg) {
        if (r != null) {
            try {
                r.done(ok, msg);
            } catch (RuntimeException e) {
                log("callback error: " + e);
            }
        }
    }

    private void log(String s) {
        ev.log(s);
    }

    // ------------------------------------------------------------------ helpers

    private static boolean isTemporary(int fault) {
        switch (fault) {
            case 1: // BUSY
            case 2: // TIMEOUT
            case 5: // INVALID_SIGNATURE
            case 6: // INVALID_TOKEN_OR_COUNTER
            case 11: // INTERNAL
            case 15: // INCORRECT_EPOCH
            case 17: // TIME_EXPIRED
            case 20: // TIME_TO_LIVE_TOO_LONG
                return true;
            default:
                return false;
        }
    }

    static final String[] FAULTS = {"NONE", "BUSY", "TIMEOUT", "UNKNOWN_KEY_ID", "INACTIVE_KEY", "INVALID_SIGNATURE",
            "INVALID_TOKEN_OR_COUNTER", "INSUFFICIENT_PRIVILEGES", "INVALID_DOMAINS", "INVALID_COMMAND", "DECODING",
            "INTERNAL", "WRONG_PERSONALIZATION (wrong VIN?)", "BAD_PARAMETER", "KEYCHAIN_IS_FULL", "INCORRECT_EPOCH",
            "IV_INCORRECT_LENGTH", "TIME_EXPIRED", "NOT_PROVISIONED_WITH_IDENTITY", "COULD_NOT_HASH_METADATA",
            "TIME_TO_LIVE_TOO_LONG", "REMOTE_ACCESS_DISABLED (turn on Mobile access)", "REMOTE_SERVICE_ACCESS_DISABLED",
            "COMMAND_REQUIRES_ACCOUNT_CREDENTIALS", "REQUEST_MTU_EXCEEDED", "RESPONSE_MTU_EXCEEDED",
            "REPEATED_COUNTER", "INVALID_KEY_HANDLE", "REQUIRES_RESPONSE_ENCRYPTION"};

    public static String faultName(int f) {
        return f >= 0 && f < FAULTS.length ? FAULTS[f] : "fault " + f;
    }

    public static String domainName(int d) {
        return d == VCSEC ? "VCSEC" : d == INFOTAINMENT ? "Infotainment" : "domain " + d;
    }

    private static String describeVcsec(Pb.R v) {
        StringBuilder s = new StringBuilder();
        Iterator<Integer> it = v.fields().iterator();
        while (it.hasNext()) {
            int f = it.next();
            if (f == 4) {
                Pb.R cs = v.msg(4);
                s.append("commandStatus op=").append(cs == null ? "?" : cs.u(1));
                Pb.R wl = cs == null ? null : cs.msg(3);
                if (wl != null) s.append(" whitelist=").append(wl.u(1));
            } else if (f == 1) {
                s.append("vehicleStatus");
            } else if (f == 46) {
                s.append("nominalError");
            } else {
                s.append("field ").append(f);
            }
            if (it.hasNext()) s.append(", ");
        }
        return s.length() == 0 ? "empty" : s.toString();
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }
}
