package com.gerf.dashpad.tesla;

/**
 * Command payloads. Infotainment payloads are CarServer.Action messages, VCSEC payloads are
 * VCSEC.UnsignedMessage messages (field numbers from car_server.proto and vcsec.proto).
 */
public final class Cmd {
    private Cmd() {}

    // ---- Infotainment (CarServer.Action { vehicleAction = 2 }) ----

    private static byte[] action(int field, Pb.W inner) {
        return Pb.w().msg(2, Pb.w().msg(field, inner)).toBytes();
    }

    private static Pb.W empty() {
        return Pb.w();
    }

    public static byte[] ping() {
        return action(46, Pb.w().u(1, 1));
    }

    public static byte[] mediaTogglePlayback() {
        return action(15, empty());
    }

    public static byte[] mediaNextTrack() {
        return action(19, empty());
    }

    public static byte[] mediaPreviousTrack() {
        return action(20, empty());
    }

    public static byte[] mediaNextFavorite() {
        return action(17, empty());
    }

    public static byte[] mediaPreviousFavorite() {
        return action(18, empty());
    }

    /** Volume one step up (+1) or down (-1). Only the sign matters to the car. */
    public static byte[] volumeStep(int delta) {
        return action(16, Pb.w().s32(1, delta));
    }

    /** Volume 0..10. */
    public static byte[] volumeSet(float v) {
        return action(16, Pb.w().f32Always(3, Math.max(0f, Math.min(10f, v))));
    }

    public static byte[] climate(boolean on) {
        return action(10, Pb.w().bool(1, on));
    }

    /** Same shape as vehicle.ChangeClimateTemp: driver and passenger °C, with level TEMP_MAX. */
    public static byte[] temps(float driverC, float passengerC) {
        Pb.W t = Pb.w()
                .msg(5, Pb.w().msg(3, empty()))
                .f32(6, driverC)
                .f32(7, passengerC);
        return action(14, t);
    }

    public static byte[] defrost(boolean on) {
        return action(12, Pb.w().bool(1, on));
    }

    public static byte[] steeringHeater(boolean on) {
        return action(13, Pb.w().bool(1, on));
    }

    public static final int SEAT_FRONT_LEFT = 7, SEAT_FRONT_RIGHT = 8, SEAT_REAR_LEFT = 9, SEAT_REAR_CENTER = 11,
            SEAT_REAR_RIGHT = 12;

    /** Seat heater level 0 (off) .. 3 (high) for one seat. */
    public static byte[] seatHeater(int seat, int level) {
        int levelField = 2 + Math.max(0, Math.min(3, level)); // OFF=2, LOW=3, MED=4, HIGH=5
        Pb.W one = Pb.w().msg(levelField, empty()).msg(seat, empty());
        return action(36, Pb.w().msg(1, one));
    }

    public static byte[] chargePortOpen() {
        return action(62, empty());
    }

    /** ChargingStartStopAction { stop = 5 }. */
    public static byte[] chargeStop() {
        return action(6, Pb.w().msg(5, empty()));
    }

    public static byte[] chargePortClose() {
        return action(61, empty());
    }

    public static byte[] sentry(boolean on) {
        return action(30, Pb.w().bool(1, on));
    }

    public static byte[] flashLights() {
        return action(26, empty());
    }

    public static byte[] honk() {
        return action(27, empty());
    }

    // ---- VCSEC (VCSEC.UnsignedMessage) ----

    public static final int RKE_UNLOCK = 0, RKE_LOCK = 1, RKE_WAKE = 30;

    /** RKEAction is a oneof enum, so UNLOCK (0) must still be written. */
    public static byte[] rke(int action) {
        return Pb.w().uAlways(2, action).toBytes();
    }

    /** Opens/moves the rear trunk or the frunk (closureMoveRequest, CLOSURE_MOVE_TYPE_MOVE). */
    public static byte[] closure(boolean frunk) {
        return Pb.w().msg(4, Pb.w().u(frunk ? 6 : 5, 1)).toBytes();
    }

    /** Opens the trunk, like vehicle.OpenTrunk (MOVE). */
    public static byte[] trunkOpen() {
        return closure(false);
    }

    /** Closes the trunk (CLOSURE_MOVE_TYPE_CLOSE); only cars with a powered tailgate do this. */
    public static byte[] trunkClose() {
        return Pb.w().msg(4, Pb.w().u(5, 4)).toBytes();
    }

    /** Opens the frunk (there's no remote frunk close). */
    public static byte[] frunkOpen() {
        return closure(true);
    }

    /** VCSEC GET_STATUS information request (sent unsigned, like vehicle-command's BodyControllerState). */
    public static byte[] vcsecStatus() {
        return Pb.w().msg(1, Pb.w()).toBytes();
    }

    // VCSEC.ClosureState_E
    public static final int CLOSURE_CLOSED = 0, CLOSURE_OPEN = 1, CLOSURE_AJAR = 2, CLOSURE_UNKNOWN = 3,
            CLOSURE_FAILED_UNLATCH = 4, CLOSURE_OPENING = 5, CLOSURE_CLOSING = 6;

    /** Charge port state from a FromVCSECMessage with vehicleStatus, or -1 if it has none. */
    public static int chargePortState(byte[] fromVcsec) {
        if (fromVcsec == null) return -1;
        try {
            Pb.R v = Pb.parse(fromVcsec);
            Pb.R vs = v.msg(1);
            if (vs == null) return -1;
            Pb.R closures = vs.msg(1);
            return closures == null ? CLOSURE_CLOSED : (int) closures.u(7);
        } catch (Exception e) {
            return -1;
        }
    }

    public static final int ROLE_OWNER = 2, ROLE_DRIVER = 3;
    public static final int FORM_ANDROID = 7, FORM_CLOUD_KEY = 9;

    /**
     * Add-key request, sent bare over BLE (a VCSEC.ToVCSECMessage, not a RoutableMessage), as
     * tesla-control's add-key-request does. The car then asks for a key card tap. Form factor
     * cloud_key, as in Tesla's own add-key-request example.
     */
    public static byte[] addKeyRequest(byte[] publicKey, int role) {
        Pb.W perm = Pb.w().msg(1, Pb.w().bytes(1, publicKey)).u(4, role);
        Pb.W wl = Pb.w().msg(5, perm).msg(6, Pb.w().u(1, FORM_CLOUD_KEY));
        byte[] unsigned = Pb.w().msg(16, wl).toBytes();
        Pb.W signed = Pb.w().bytes(2, unsigned).u(3, 2); // SIGNATURE_TYPE_PRESENT_KEY
        return Pb.w().msg(1, signed).toBytes();
    }
}
