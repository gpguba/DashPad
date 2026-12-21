package com.gerf.dashpad.tesla;

/**
 * Car status for the widget: closures and locks from VCSEC's VehicleStatus (answers even while
 * the car sleeps), battery from infotainment's ChargeState (needs the car awake).
 */
public final class CarState {
    private CarState() {}

    // VCSEC.VehicleLockState_E
    public static final int UNLOCKED = 0, LOCKED = 1, INTERNAL_LOCKED = 2, SELECTIVE_UNLOCKED = 3;
    // VCSEC.VehicleSleepStatus_E
    public static final int SLEEP_UNKNOWN = 0, AWAKE = 1, ASLEEP = 2;

    /** VCSEC.VehicleStatus. Closure values are VCSEC.ClosureState_E (see Cmd.CLOSURE_*). */
    public static final class Body {
        public int lock = -1, sleep, user;
        public int frontDriverDoor, frontPassengerDoor, rearDriverDoor, rearPassengerDoor;
        public int trunk, frunk, chargePort;

        public boolean locked() {
            return lock == LOCKED || lock == INTERNAL_LOCKED;
        }

        public boolean anyDoorOpen() {
            return isOpen(frontDriverDoor) || isOpen(frontPassengerDoor) || isOpen(rearDriverDoor)
                    || isOpen(rearPassengerDoor);
        }
    }

    public static boolean isOpen(int closure) {
        return closure == Cmd.CLOSURE_OPEN || closure == Cmd.CLOSURE_AJAR || closure == Cmd.CLOSURE_OPENING
                || closure == Cmd.CLOSURE_FAILED_UNLATCH;
    }

    /** From a FromVCSECMessage; null if it has no vehicleStatus. */
    public static Body body(byte[] fromVcsec) {
        if (fromVcsec == null) return null;
        try {
            Pb.R v = Pb.parse(fromVcsec);
            Pb.R vs = v.msg(1);
            if (vs == null) return null;
            Body b = new Body();
            Pb.R c = vs.msg(1);
            if (c != null) {
                b.frontDriverDoor = (int) c.u(1);
                b.frontPassengerDoor = (int) c.u(2);
                b.rearDriverDoor = (int) c.u(3);
                b.rearPassengerDoor = (int) c.u(4);
                b.trunk = (int) c.u(5);
                b.frunk = (int) c.u(6);
                b.chargePort = (int) c.u(7);
            }
            b.lock = (int) vs.u(2);
            b.sleep = (int) vs.u(3);
            b.user = (int) vs.u(4);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    /** CarServer.ChargeState (battery, charging, rated range) + Sentry Mode from ClosuresState. */
    public static final class Charge {
        public int battery = -1;
        public boolean charging;
        public float rangeMiles = -1;
        public int sentry = -1; // -1 unknown, 0 off, 1 on
        public int plugged = -1; // -1 unknown, 0 no cable, 1 cable in (NoPower/Starting/Charging/Complete/Stopped)
        public int portDoorOpen = -1; // -1 unknown, 0 closed, 1 open
        public double lat = Double.NaN, lon = Double.NaN; // car's GPS position
    }

    /** CarServer.Action asking for charge, location and closures state (Sentry Mode). */
    public static byte[] chargeRequest() {
        return vehicleData(Pb.w().msg(2, Pb.w()).msg(7, Pb.w()).msg(8, Pb.w()));
    }

    /** Location state only (fallback). */
    public static byte[] locationRequest() {
        return vehicleData(Pb.w().msg(7, Pb.w()));
    }

    /** Charge state only (fallback if the car won't answer the combined request). */
    public static byte[] chargeOnlyRequest() {
        return vehicleData(Pb.w().msg(2, Pb.w()));
    }

    /** Closures state only: Sentry Mode (fallback). */
    public static byte[] closuresRequest() {
        return vehicleData(Pb.w().msg(8, Pb.w()));
    }

    private static byte[] vehicleData(Pb.W gvd) {
        return Pb.w().msg(2, Pb.w().msg(1, gvd)).toBytes();
    }

    /** From a CarServer.Response; null if it has no charge state. */
    public static Charge charge(byte[] response) {
        if (response == null) return null;
        try {
            Pb.R vd = Pb.parse(response).msg(2);
            if (vd == null) return null;
            Pb.R cs = vd.msg(3);
            Charge c = new Charge();
            Pb.R loc = vd.msg(8);
            if (loc != null && loc.has(101) && loc.has(102)) {
                float la = Float.intBitsToFloat((int) loc.u(101)), lo = Float.intBitsToFloat((int) loc.u(102));
                if (la != 0f || lo != 0f) {
                    c.lat = la;
                    c.lon = lo;
                }
            }
            Pb.R closures = vd.msg(9);
            Pb.R sentry = closures == null ? null : closures.msg(19);
            if (sentry != null) c.sentry = sentry.has(1) ? 0 : 1; // Off, else Idle/Armed/Aware/Panic/Quiet
            if (cs != null) {
                if (cs.has(114)) c.battery = (int) cs.u(114);
                Pb.R st = cs.msg(1);
                c.charging = st != null && (st.has(5) || st.has(4)); // Charging or Starting
                if (st != null && (st.has(2) || st.has(3) || st.has(4) || st.has(5) || st.has(6) || st.has(7)))
                    c.plugged = st.has(2) ? 0 : 1; // Disconnected = no cable
                if (cs.has(127)) c.portDoorOpen = cs.u(127) != 0 ? 1 : 0;
                if (cs.has(111)) c.rangeMiles = Float.intBitsToFloat((int) cs.u(111));
            }
            return c;
        } catch (Exception e) {
            return null;
        }
    }
}
