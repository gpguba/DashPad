package com.gerf.dashpad.tesla;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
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
    private static final long REPLY_TIMEOUT_MS = 7_000; // handshakes: "no reply" means the screen sleeps
    private static final long COMMAND_TIMEOUT_MS = 10_000;
    private static final long ACCEPTED_WAIT_MS = 15_000; // after the car says it's working on it
    private static final int MAX_ATTEMPTS = 4;

    public interface Link {
        /** Send one protocol message (the link adds the 2-byte length and splits it up). */
        void write(byte[] message);
    }

    public interface Events {
        void log(String line);

        /** A domain's session came up or went away. */
        void session(int domain, boolean ready);

        /** Progress the car reports outside a request, e.g. while adding a key. */
        void notice(boolean ok, boolean done, String message);

        /** The car answered a command after DashPad had stopped waiting: the real outcome. */
        default void late(boolean ok, String label, String detail) {}
    }

    public interface Result {
        void done(boolean ok, String message);
    }

    /** Like Result, with the car's (decrypted) reply payload. */
    public interface Reply {
        void done(boolean ok, String message, byte[] payload);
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
    private final java.util.ArrayDeque<Pending> recent = new java.util.ArrayDeque<>(); // for late replies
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
        boolean plain; // unsigned VCSEC query
        boolean quiet; // polling: don't fill the log
        Reply reply;
        byte[] out;
        final byte[] payload;
        final String label;
        final Result result;
        byte[] address, uuid, requestId;
        int attempts;
        boolean finished;
        boolean accepted; // the car sent an OK status: it's doing it, the final word may be slow
        boolean failedNoReply;
        long finishedAt;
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

    /** Authenticated command whose reply payload is wanted (e.g. GetVehicleData). */
    public void request(int domain, byte[] payload, String label, boolean quiet, Reply r) {
        ex.execute(() -> {
            Pending cmd = new Pending(domain, false, payload, label, null);
            cmd.reply = r;
            cmd.quiet = quiet;
            if (sessions[domain] == null) {
                Pending hs = new Pending(domain, true, null, domainName(domain) + " handshake", (ok, msg) -> {
                    if (ok) start(cmd);
                    else r.done(false, msg, null);
                });
                hs.quiet = quiet;
                start(hs);
            } else {
                start(cmd);
            }
        });
    }

    /** Unsigned VCSEC query (e.g. vehicle status); works even while infotainment sleeps. */
    public void queryVcsec(byte[] unsigned, String label, Reply r) {
        ex.execute(() -> {
            Pending p = new Pending(VCSEC, false, unsigned, label, null);
            p.plain = true;
            p.reply = r;
            start(p);
        });
    }

    /** Asks the car to add this phone's key. The car then wants a key card tap on the console. */
    public void sendAddKeyRequest(int role, Result r) {
        ex.execute(() -> {
            byte[] msg = Cmd.addKeyRequest(key.publicBytes(), role);
            log("TX add-key request (" + msg.length + " bytes)");
            link.write(msg);
            finish(r, true, "Request sent. Tap your key card on the console reader, then tap Confirm on the car's screen.");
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
        } else if (p.plain) {
            m.bytes(10, p.payload);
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
        if (!p.handshake && !p.plain) m.u(52, FLAG_ENCRYPT_RESPONSE);
        byte[] out = m.toBytes();
        if (!p.quiet) log("TX " + p.label + (p.attempts > 1 ? " (try " + p.attempts + ")" : "") + ", " + out.length + " bytes");
        if (p.timer != null) p.timer.cancel(false);
        p.timer = ex.schedule(() -> {
            if (!pending.contains(p)) return;
            if (p.accepted) succeed(p, "done");
            else fail(p, "No reply from the car");
        }, p.handshake ? REPLY_TIMEOUT_MS : COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS);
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
        if (from == null && to == null) {
            // A bare FromVCSECMessage (the car sends status updates this way).
            unaddressed(m);
            return;
        }
        if (to == null || to.bytes(2) == null) {
            // Routed to a domain, not to us: the car's answers to the add-key request look like this.
            byte[] inner = m.bytes(10);
            if (inner == null) {
                log("RX message without an address or payload (fields " + m.fields() + ")");
                return;
            }
            try {
                unaddressed(Pb.parse(inner));
            } catch (Exception e) {
                log("RX unreadable VCSEC payload (" + inner.length + " bytes)");
            }
            return;
        }
        int domain = from == null ? 0 : (int) from.u(1);
        byte[] addr = to.bytes(2);
        byte[] reqUuid = m.bytes(50);
        Pending p = match(domain, addr, reqUuid);
        if (p == null) {
            byte[] inner = m.bytes(10);
            Pb.R sd = m.msg(13);
            if (domain == VCSEC && inner != null && (sd == null || !sd.has(9))) {
                try {
                    unaddressed(Pb.parse(inner)); // late or unsolicited, but readable: show it
                    return;
                } catch (Exception ignored) {
                }
            }
            Pending old = recentMatch(domain, addr, reqUuid);
            if (old != null) {
                lateReply(old, m, domain);
                return;
            }
            log("RX " + domainName(domain) + " message for no waiting request, dropped (fields " + m.fields() + ")");
            return;
        }

        // Session info comes back from a handshake, and with faults so we can resync.
        byte[] info = m.bytes(15);
        Pb.R sig = m.msg(13);
        if (info != null) {
            byte[] tag = sig == null || sig.msg(6) == null ? null : sig.msg(6).bytes(1);
            if (tag == null) {
                // The car doesn't tag session info for a key it doesn't know; the status says why.
                int st = -1;
                try {
                    st = Session.Info.parse(info).status;
                } catch (Exception ignored) {
                }
                log("RX untagged session info, status " + st);
                if (st == 1) {
                    fail(p, "The car doesn't know DashPad's key yet (KEY_NOT_ON_WHITELIST). Use Add key.");
                    return;
                }
                if (p.handshake && sessions[domain] == null) {
                    fail(p, "The car sent session info it didn't sign (status " + st + ")");
                    return;
                }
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
        p.out = payload;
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
        if (p.plain) {
            p.out = payload;
            if (v != null && v.has(46)) fail(p, "Car refused the query");
            else succeed(p, "done");
            return;
        }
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
                // OK / legacy ERROR status: a more specific message follows. On OK the car has
                // taken the command; give it time (a trunk moving, a car waking) before calling it done.
                if (op == 0) {
                    p.accepted = true;
                    if (p.timer != null) p.timer.cancel(false);
                    p.timer = ex.schedule(() -> {
                        if (pending.contains(p)) succeed(p, "done");
                    }, ACCEPTED_WAIT_MS, TimeUnit.MILLISECONDS);
                }
                log("RX " + p.label + " status " + opName(op) + ", waiting for the result");
            }
            return;
        }
        succeed(p, "done");
    }

    private Pending recentMatch(int domain, byte[] addr, byte[] reqUuid) {
        long now = System.currentTimeMillis();
        for (Pending p : recent) {
            if (now - p.finishedAt > 60_000) continue;
            if (p.domain != domain || !Arrays.equals(p.address, addr)) continue;
            if (domain != VCSEC && reqUuid != null && !Arrays.equals(p.uuid, reqUuid)) continue;
            return p;
        }
        return null;
    }

    /** Decodes a reply that came after we stopped waiting, logs it, and reports the real outcome. */
    private void lateReply(Pending p, Pb.R m, int domain) {
        String detail;
        Boolean ok = null;
        try {
            Pb.R st = m.msg(12);
            int fault = st == null ? 0 : (int) st.u(2);
            byte[] payload = m.bytes(10);
            Pb.R sig = m.msg(13);
            Pb.R gcm = sig == null ? null : sig.msg(9);
            if (fault != 0) {
                detail = faultName(fault);
                ok = false;
            } else {
                if (gcm != null && sessions[domain] != null && p.requestId != null) {
                    payload = sessions[domain].open(domain, gcm.u(2), m.u(52), p.requestId, 0, gcm.bytes(1), payload,
                            gcm.bytes(3));
                }
                if (domain == INFOTAINMENT) {
                    Pb.R resp = payload == null || payload.length == 0 ? null : Pb.parse(payload);
                    Pb.R as = resp == null ? null : resp.msg(1);
                    if (as != null && as.u(1) == 1) {
                        Pb.R reason = as.msg(2);
                        String why = reason == null ? null : reason.str(1);
                        detail = "car said no: " + (why == null || why.isEmpty() ? "unspecified" : why);
                        ok = false;
                    } else {
                        detail = "done";
                        ok = true;
                    }
                } else {
                    Pb.R v = payload == null || payload.length == 0 ? null : Pb.parse(payload);
                    Pb.R cs = v == null ? null : v.msg(4);
                    if (v != null && v.has(46)) {
                        detail = "car said no (VCSEC error " + genericName((int) v.msg(46).u(1)) + ")";
                        ok = false;
                    } else if (cs != null) {
                        detail = "status " + opName(cs.u(1));
                        if (cs.u(1) == 0) ok = true;
                    } else {
                        detail = "done";
                        ok = true;
                    }
                }
            }
        } catch (Exception e) {
            detail = "unreadable (" + e.getMessage() + ")";
        }
        log("RX late reply for " + p.label + ": " + detail);
        if (ok != null && p.failedNoReply && !p.quiet) ev.late(ok, p.label, detail);
    }

    private void remember(Pending p) {
        p.finishedAt = System.currentTimeMillis();
        recent.addLast(p);
        while (recent.size() > 12) recent.removeFirst();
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
        remember(p);
        if (!p.quiet) log("OK " + p.label);
        finish(p.result, true, msg);
        if (p.reply != null) p.reply.done(true, msg, p.out);
    }

    private void fail(Pending p, String msg) {
        pending.remove(p);
        if (p.timer != null) p.timer.cancel(false);
        if (p.finished) return;
        p.finished = true;
        p.failedNoReply = msg != null && msg.startsWith("No reply");
        remember(p);
        if (!p.quiet) log("FAIL " + p.label + ": " + msg);
        finish(p.result, false, msg);
        if (p.reply != null) p.reply.done(false, msg, null);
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

    /** A FromVCSECMessage that isn't the answer to a waiting request: add-key progress or status. */
    private void unaddressed(Pb.R v) {
        Pb.R cs = v.msg(4);
        if (cs != null) {
            long op = cs.u(1);
            if (cs.has(3)) {
                Pb.R wl = cs.msg(3);
                int info = wl == null ? 0 : (int) wl.u(1);
                log("RX add-key result: " + whitelistName(info));
                if (info == 0) ev.notice(true, true, "Key added. Checking it now…");
                else ev.notice(false, true, "Car didn't add the key: " + whitelistName(info));
                return;
            }
            if (cs.has(2)) {
                Pb.R sm = cs.msg(2);
                log("RX VCSEC signed-message status " + (sm == null ? "?" : sm.u(2)));
                return;
            }
            log("RX VCSEC command status " + opName(op));
            if (op == 1) ev.notice(true, false, "The car is waiting: tap your key card on the console reader now.");
            return;
        }
        if (v.has(46)) {
            Pb.R ne = v.msg(46);
            int g = ne == null ? 0 : (int) ne.u(1);
            log("RX VCSEC error " + genericName(g));
            ev.notice(false, true, "Car refused: " + genericName(g));
            return;
        }
        if (v.has(1)) {
            Pb.R vs = v.msg(1);
            log("RX vehicle status: " + (vs == null ? "?" : "locked=" + vs.u(2) + " sleep=" + vs.u(3) + " user=" + vs.u(4)));
            return;
        }
        log("RX VCSEC message (fields " + v.fields() + ")");
    }

    static String opName(long op) {
        return op == 0 ? "OK" : op == 1 ? "WAIT" : op == 2 ? "ERROR" : "op " + op;
    }

    static final String[] WHITELIST = {"OK", "UNDOCUMENTED_ERROR", "NO_PERMISSION_TO_REMOVE_ONESELF",
            "KEYFOB_SLOTS_FULL", "WHITELIST_FULL (too many keys: remove one in Controls › Locks)",
            "NO_PERMISSION_TO_ADD", "INVALID_PUBLIC_KEY", "NO_PERMISSION_TO_REMOVE",
            "NO_PERMISSION_TO_CHANGE_PERMISSIONS", "ATTEMPTING_TO_ELEVATE_OTHER_ABOVE_ONESELF",
            "ATTEMPTING_TO_DEMOTE_SUPERIOR_TO_ONESELF", "ATTEMPTING_TO_REMOVE_OWN_PERMISSIONS",
            "PUBLIC_KEY_NOT_ON_WHITELIST", "ALREADY_ON_THE_WHITELIST (key already added: tap Check key)",
            "NOT_ALLOWED_TO_ADD_UNLESS_ON_READER (hold the card on the reader)", "FM_MODIFYING_OUTSIDE_OF_F_MODE",
            "FM_ATTEMPTING_TO_ADD_PERMANENT_KEY", "FM_ATTEMPTING_TO_REMOVE_PERMANENT_KEY", "KEYCHAIN_WHILE_FS_FULL",
            "ATTEMPTING_TO_ADD_KEY_WITHOUT_ROLE", "ATTEMPTING_TO_ADD_KEY_WITH_SERVICE_ROLE",
            "NON_SERVICE_KEY_ATTEMPTING_TO_ADD_SERVICE_TECH", "SERVICE_KEY_ATTEMPTING_TO_ADD_SERVICE_TECH_OUTSIDE_SERVICE_MODE",
            "COULD_NOT_START_LOCAL_ENTITY_AUTH", "DENIED on the car's screen",
            "TIMED OUT waiting for the key card tap", "TIMED OUT waiting for Confirm on the car's screen",
            "VALET_MODE is on", "CANCELLED"};

    public static String whitelistName(int i) {
        return i >= 0 && i < WHITELIST.length ? WHITELIST[i] : "code " + i;
    }

    static String genericName(int g) {
        String[] n = {"NONE", "UNKNOWN", "CLOSURES_OPEN", "ALREADY_ON", "DISABLED_FOR_USER_COMMAND",
                "VEHICLE_NOT_IN_PARK", "UNAUTHORIZED", "NOT_ALLOWED_OVER_TRANSPORT"};
        return g >= 0 && g < n.length ? n[g] : "error " + g;
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RNG.nextBytes(b);
        return b;
    }
}
