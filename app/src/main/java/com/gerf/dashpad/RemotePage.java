package com.gerf.dashpad;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import com.gerf.dashpad.tesla.Client;
import com.gerf.dashpad.tesla.Cmd;
import com.gerf.dashpad.tesla.EcdhKey;
import com.gerf.dashpad.tesla.MediaInfo;

import java.util.Locale;

/** Remote tab: Tesla's own BLE command protocol (needs this phone added as a key once). */
@SuppressLint("ViewConstructor")
final class RemotePage extends ScrollView implements Car.Listener {
    private final Activity a;
    private final Car car;
    private final SharedPreferences prefs;
    private final TextView linkStatus, result, keyInfo;
    private final EditText vinField;
    private final Button connectBtn;
    private float driverT, passT;
    private TextView driverLabel, passLabel;
    // now playing
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private TextView npTitle, npSub, npElapsed, npDuration;
    private SeekBar npBar, vol;
    private TextView volLabel;
    private Button playBtn;
    private MediaInfo np;
    private long npAt;
    private boolean polling, volDragging;
    private Button bgLoc;

    RemotePage(Activity a) {
        super(a);
        this.a = a;
        car = Car.get(a);
        prefs = a.getSharedPreferences("remote", Activity.MODE_PRIVATE);
        driverT = prefs.getFloat("driverT", 21f);
        passT = prefs.getFloat("passT", 21f);
        LinearLayout c = Ui.col(a);
        int p = Ui.dp(a, 12);
        c.setPadding(p, 0, p, p);
        addView(c);

        // ---- setup
        LinearLayout setup = Ui.card(a, "CAR");
        linkStatus = Ui.text(a, "", 15, Ui.TEXT, true);
        setup.addView(linkStatus);
        result = Ui.text(a, "", 13, Ui.DIM, false);
        result.setPadding(0, Ui.dp(a, 4), 0, 0);
        setup.addView(result);

        LinearLayout vinRow = Ui.row(a);
        vinField = new EditText(a);
        vinField.setHint("VIN (17 characters)");
        vinField.setHintTextColor(Ui.DIM);
        vinField.setTextColor(Ui.TEXT);
        vinField.setSingleLine(true);
        vinField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        vinField.setFilters(new InputFilter[] {new InputFilter.AllCaps(), new InputFilter.LengthFilter(17)});
        vinField.setText(car.vin());
        vinField.setBackground(Ui.round(Ui.CARD2, Ui.dp(a, 10)));
        int vp = Ui.dp(a, 10);
        vinField.setPadding(vp, vp, vp, vp);
        vinRow.addView(vinField, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button save = Ui.button(a, "Save", Ui.CARD2, v -> saveVin());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(a, 44));
        slp.leftMargin = Ui.dp(a, 8);
        vinRow.addView(save, slp);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = Ui.dp(a, 10);
        setup.addView(vinRow, vlp);

        connectBtn = Ui.button(a, "Connect", Ui.ACCENT_BG, v -> {
            if (car.connected()) car.disconnect();
            else car.checkKey(this::show);
        });
        Button addKey = Ui.button(a, "Add key", Ui.CARD2, v -> addKey());
        Button check = Ui.button(a, "Check key", Ui.CARD2, v -> car.checkKey(this::show));
        setup.addView(Ui.buttonRow(a, connectBtn, addKey, check));
        keyInfo = Ui.text(a, "", 12, Ui.DIM, false);
        keyInfo.setPadding(0, Ui.dp(a, 8), 0, 0);
        setup.addView(keyInfo);
        bgLoc = Ui.button(a, "Widget address: allow location all the time", Ui.CARD2, v -> askBackgroundLocation());
        bgLoc.setTextSize(13);
        LinearLayout.LayoutParams bl2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 44));
        bl2.topMargin = Ui.dp(a, 8);
        setup.addView(bgLoc, bl2);
        c.addView(setup);

        // ---- media
        LinearLayout media = Ui.card(a, "MEDIA");
        npTitle = Ui.text(a, "Nothing playing", 17, Ui.TEXT, true);
        npTitle.setSingleLine(true);
        npTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        media.addView(npTitle);
        npSub = Ui.text(a, "Connect to see what the car is playing", 13, Ui.DIM, false);
        npSub.setSingleLine(true);
        npSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        npSub.setPadding(0, Ui.dp(a, 2), 0, 0);
        media.addView(npSub);
        npBar = new SeekBar(a);
        npBar.setMax(1000);
        npBar.setProgress(0);
        // The car's command protocol has no seek, so the slider shows progress only.
        npBar.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN)
                show(false, "The car can't jump within a track (Tesla's protocol has no seek). Use ⏮ ⏭.");
            return true;
        });
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bl.topMargin = Ui.dp(a, 10);
        media.addView(npBar, bl);
        LinearLayout times = Ui.row(a);
        npElapsed = Ui.text(a, "0:00", 12, Ui.DIM, false);
        npDuration = Ui.text(a, "0:00", 12, Ui.DIM, false);
        times.addView(npElapsed, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        times.addView(npDuration);
        times.setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0);
        media.addView(times);
        playBtn = info("⏯", Cmd.mediaTogglePlayback(), "play/pause");
        playBtn.setTextSize(20);
        Button prev = info("⏮", Cmd.mediaPreviousTrack(), "previous track");
        Button next = info("⏭", Cmd.mediaNextTrack(), "next track");
        prev.setTextSize(20);
        next.setTextSize(20);
        media.addView(Ui.buttonRow(a, prev, playBtn, next));
        media.addView(Ui.buttonRow(a,
                info("Vol −", Cmd.volumeStep(-1), "volume down"),
                info("Vol +", Cmd.volumeStep(1), "volume up"),
                info("★ ‹", Cmd.mediaPreviousFavorite(), "previous favourite"),
                info("★ ›", Cmd.mediaNextFavorite(), "next favourite")));
        LinearLayout volRow = Ui.row(a);
        volLabel = Ui.text(a, "Volume", 13, Ui.DIM, false);
        volLabel.setMinWidth(Ui.dp(a, 92));
        volRow.addView(volLabel);
        vol = new SeekBar(a);
        vol.setMax(20);
        vol.setProgress(prefs.getInt("vol", 10));
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int v, boolean user) {
                volLabel.setText(String.format(Locale.US, "Volume %.1f", v / 2f));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                volDragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                volDragging = false;
                prefs.edit().putInt("vol", s.getProgress()).apply();
                send(Client.INFOTAINMENT, Cmd.volumeSet(s.getProgress() / 2f), "volume " + s.getProgress() / 2f);
            }
        });
        volLabel.setText(String.format(Locale.US, "Volume %.1f", vol.getProgress() / 2f));
        volRow.addView(vol, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams vrl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vrl.topMargin = Ui.dp(a, 10);
        media.addView(volRow, vrl);
        c.addView(media);

        // ---- climate
        LinearLayout climate = Ui.card(a, "CLIMATE");
        climate.addView(Ui.buttonRow(a,
                info("Climate on", Cmd.climate(true), "climate on"),
                info("Climate off", Cmd.climate(false), "climate off")));
        driverLabel = Ui.text(a, "", 15, Ui.TEXT, true);
        passLabel = Ui.text(a, "", 15, Ui.TEXT, true);
        climate.addView(tempRow("Driver", driverLabel, true));
        climate.addView(tempRow("Passenger", passLabel, false));
        climate.addView(Ui.buttonRow(a,
                info("Defrost on", Cmd.defrost(true), "defrost on"),
                info("Defrost off", Cmd.defrost(false), "defrost off")));
        climate.addView(Ui.buttonRow(a,
                info("Wheel heat on", Cmd.steeringHeater(true), "steering wheel heat on"),
                info("Wheel heat off", Cmd.steeringHeater(false), "steering wheel heat off")));
        refreshTemps();
        c.addView(climate);

        // ---- charge port
        LinearLayout charge = Ui.card(a, "CHARGE PORT");
        charge.addView(Ui.buttonRow(a,
                Ui.button(a, "Open", Ui.CARD2, v -> chargePort(Car.CP_OPEN)),
                Ui.button(a, "Close", Ui.CARD2, v -> chargePort(Car.CP_CLOSE)),
                Ui.button(a, "Toggle", Ui.CARD2, v -> chargePort(Car.CP_TOGGLE))));
        charge.addView(Ui.buttonRow(a, Ui.button(a, "Add to Home screen", Ui.ACCENT_BG, v -> pinShortcut())));
        TextView cn = Ui.text(a, "Long-press the DashPad icon for the same shortcuts.", 12, Ui.DIM, false);
        cn.setPadding(0, Ui.dp(a, 8), 0, 0);
        charge.addView(cn);
        c.addView(charge);

        // ---- seats
        LinearLayout seats = Ui.card(a, "SEAT HEATERS");
        seats.addView(seatRow("Driver", Cmd.SEAT_FRONT_LEFT));
        seats.addView(seatRow("Passenger", Cmd.SEAT_FRONT_RIGHT));
        seats.addView(seatRow("Rear left", Cmd.SEAT_REAR_LEFT));
        seats.addView(seatRow("Rear centre", Cmd.SEAT_REAR_CENTER));
        seats.addView(seatRow("Rear right", Cmd.SEAT_REAR_RIGHT));
        c.addView(seats);

        // ---- car
        LinearLayout carCard = Ui.card(a, "CAR");
        carCard.addView(Ui.buttonRow(a,
                vcsec("Wake", Cmd.rke(Cmd.RKE_WAKE), "wake"),
                vcsec("Lock", Cmd.rke(Cmd.RKE_LOCK), "lock"),
                vcsec("Unlock", Cmd.rke(Cmd.RKE_UNLOCK), "unlock")));
        carCard.addView(Ui.buttonRow(a,
                confirm("Trunk", "Open or close the boot?", Client.VCSEC, Cmd.closure(false), "trunk"),
                confirm("Frunk", "Open the front boot?", Client.VCSEC, Cmd.closure(true), "frunk"),
                info("Flash", Cmd.flashLights(), "flash lights"),
                info("Honk", Cmd.honk(), "honk")));
        carCard.addView(Ui.buttonRow(a,
                info("Sentry on", Cmd.sentry(true), "sentry on"),
                info("Sentry off", Cmd.sentry(false), "sentry off")));
        c.addView(carCard);

        TextView foot = Ui.text(a,
                "The Remote tab uses Tesla's own Bluetooth key protocol, the same one as the Tesla app's phone key, "
                        + "so it works without internet. If the car answers REMOTE_ACCESS_DISABLED, turn on "
                        + "Controls › Safety › Allow Mobile Access.",
                12, Ui.DIM, false);
        foot.setPadding(Ui.dp(a, 4), 0, Ui.dp(a, 4), Ui.dp(a, 8));
        c.addView(foot);
    }

    private LinearLayout tempRow(String name, TextView value, boolean driver) {
        LinearLayout r = Ui.row(a);
        TextView n = Ui.text(a, name, 14, Ui.DIM, false);
        r.addView(n, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button minus = Ui.button(a, "−", Ui.CARD2, v -> stepTemp(driver, -0.5f));
        Button plus = Ui.button(a, "+", Ui.CARD2, v -> stepTemp(driver, 0.5f));
        r.addView(minus, new LinearLayout.LayoutParams(Ui.dp(a, 56), Ui.dp(a, 44)));
        value.setGravity(Gravity.CENTER);
        r.addView(value, new LinearLayout.LayoutParams(Ui.dp(a, 76), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(plus, new LinearLayout.LayoutParams(Ui.dp(a, 56), Ui.dp(a, 44)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(a, 8);
        r.setLayoutParams(lp);
        return r;
    }

    private void stepTemp(boolean driver, float d) {
        if (driver) driverT = Ui.clamp(driverT + d, 15f, 28f);
        else passT = Ui.clamp(passT + d, 15f, 28f);
        prefs.edit().putFloat("driverT", driverT).putFloat("passT", passT).apply();
        refreshTemps();
        send(Client.INFOTAINMENT, Cmd.temps(driverT, passT),
                String.format(Locale.US, "temperature %.1f / %.1f °C", driverT, passT));
    }

    private void refreshTemps() {
        driverLabel.setText(String.format(Locale.US, "%.1f°", driverT));
        passLabel.setText(String.format(Locale.US, "%.1f°", passT));
    }

    private LinearLayout seatRow(String name, int seat) {
        LinearLayout r = Ui.row(a);
        TextView n = Ui.text(a, name, 14, Ui.DIM, false);
        n.setMinWidth(Ui.dp(a, 96));
        r.addView(n);
        String[] levels = {"Off", "1", "2", "3"};
        for (int i = 0; i < 4; i++) {
            final int lvl = i;
            Button b = Ui.button(a, levels[i], Ui.CARD2,
                    v -> send(Client.INFOTAINMENT, Cmd.seatHeater(seat, lvl), name + " seat heat " + levels[lvl]));
            LinearLayout.LayoutParams lp = Ui.lp(0, Ui.dp(a, 44), 1);
            lp.leftMargin = Ui.dp(a, 6);
            r.addView(b, lp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(a, 8);
        r.setLayoutParams(lp);
        return r;
    }

    private Button info(String label, byte[] payload, String what) {
        return Ui.button(a, label, Ui.CARD2, v -> send(Client.INFOTAINMENT, payload, what));
    }

    private Button vcsec(String label, byte[] payload, String what) {
        return Ui.button(a, label, Ui.CARD2, v -> send(Client.VCSEC, payload, what));
    }

    private Button confirm(String label, String question, int domain, byte[] payload, String what) {
        return Ui.button(a, label, Ui.CARD2, v -> new AlertDialog.Builder(a).setTitle(question)
                .setPositiveButton(label, (d, w) -> send(domain, payload, what))
                .setNegativeButton("Cancel", null).show());
    }

    /**
     * If the car doesn't share its GPS position, the widget uses this phone's (it's within
     * Bluetooth range of the car). From the widget that runs in the background, which Android
     * only allows with "Allow all the time".
     */
    private void askBackgroundLocation() {
        new AlertDialog.Builder(a).setTitle("Car address on the widget")
                .setMessage("If your car doesn't share its GPS position over Bluetooth, DashPad uses this phone's "
                        + "position while it's next to the car (within about 9 m) to show the street address.\n\n"
                        + "Widget taps run in the background, so Android needs location set to \"Allow all the time\". "
                        + "It's only read when the phone is talking to the car, never on its own.")
                .setPositiveButton("Open setting", (d, w) -> a.requestPermissions(
                        new String[] {android.Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 7))
                .setNegativeButton("Not now", null).show();
    }

    private void chargePort(int what) {
        if (!Car.validVin(car.vin())) {
            show(false, "Enter and save the car's VIN first.");
            return;
        }
        result.setTextColor(Ui.DIM);
        car.chargePort(what, s -> result.setText(s), (ok, msg) -> show(ok, ok ? "✓ " + msg : msg));
    }

    private void pinShortcut() {
        new AlertDialog.Builder(a).setTitle("Add a Home screen shortcut")
                .setItems(new String[] {"Charge port (opens or closes)", "Open charge port", "Close charge port"},
                        (d, w) -> {
                            if (!Shortcuts.pin(a, w))
                                show(false, "Your launcher doesn't accept pinned shortcuts. Long-press the DashPad "
                                        + "icon and drag the shortcut out instead.");
                        })
                .setNegativeButton("Cancel", null).show();
    }

    // ---- now playing: poll every 2 s while visible and connected, tick the slider in between

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!polling) return;
            if (!car.connected()) {
                applyMedia(null, "Connect to see what the car is playing");
                h.postDelayed(this, 2000);
                return;
            }
            car.media((ok, msg, payload) -> {
                MediaInfo m = ok ? MediaInfo.parse(payload) : null;
                applyMedia(m, ok ? "The car didn't say what's playing" : "Car's screen is asleep or busy");
                if (polling) {
                    h.removeCallbacks(poll);
                    h.postDelayed(poll, m != null ? 2000 : 8000);
                }
            });
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!polling) return;
            drawProgress();
            h.postDelayed(this, 500);
        }
    };

    private void pollSoon() {
        if (!polling) return;
        h.removeCallbacks(poll);
        h.postDelayed(poll, 400);
    }

    private void applyMedia(MediaInfo m, String why) {
        np = m;
        npAt = android.os.SystemClock.elapsedRealtime();
        if (m == null || (m.title.isEmpty() && m.artist.isEmpty() && m.station.isEmpty() && m.durationMs <= 0)) {
            npTitle.setText("Nothing playing");
            npSub.setText(m == null ? why : (m.source.isEmpty() ? "" : m.source));
            npBar.setProgress(0);
            npElapsed.setText("0:00");
            npDuration.setText("0:00");
            playBtn.setText(m != null && m.playing() ? "⏸" : "▶");
            return;
        }
        npTitle.setText(!m.title.isEmpty() ? m.title : !m.station.isEmpty() ? m.station : m.source);
        StringBuilder sub = new StringBuilder(m.artist);
        if (!m.album.isEmpty()) sub.append(sub.length() > 0 ? " · " : "").append(m.album);
        if (!m.source.isEmpty()) sub.append(sub.length() > 0 ? " · " : "").append(m.source);
        if (m.hasStatus && !m.playing()) sub.append(sub.length() > 0 ? " · " : "").append(
                m.status == MediaInfo.PAUSED ? "paused" : "stopped");
        npSub.setText(sub);
        playBtn.setText(m.playing() ? "⏸" : "▶");
        if (m.volume >= 0 && !volDragging) {
            int v = Math.round(Ui.clamp(m.volume, 0, 10) * 2);
            if (v != vol.getProgress()) vol.setProgress(v);
        }
        drawProgress();
    }

    private void drawProgress() {
        MediaInfo m = np;
        if (m == null || m.durationMs <= 0) return;
        long el = Math.max(0, m.elapsedMs);
        if (m.playing()) el += android.os.SystemClock.elapsedRealtime() - npAt;
        el = Math.min(el, m.durationMs);
        npBar.setProgress((int) (el * 1000 / m.durationMs));
        npElapsed.setText(mmss(el));
        npDuration.setText(mmss(m.durationMs));
    }

    private static String mmss(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        boolean want = visibility == VISIBLE;
        if (want == polling) return;
        polling = want;
        h.removeCallbacks(poll);
        h.removeCallbacks(tick);
        if (want) {
            h.post(poll);
            h.post(tick);
        }
    }

    private void send(int domain, byte[] payload, String what) {
        if (!Car.validVin(car.vin())) {
            show(false, "Enter and save the car's VIN first.");
            return;
        }
        result.setTextColor(Ui.DIM);
        result.setText("Sending " + what + "…");
        car.send(domain, payload, what, (ok, msg) -> {
            show(ok, ok ? "✓ " + what : what + ": " + msg);
            if (ok && domain == Client.INFOTAINMENT) pollSoon();
        });
    }

    private void show(boolean ok, String msg) {
        result.setTextColor(ok ? Ui.GOOD : Ui.BAD);
        result.setText(msg);
    }

    private void saveVin() {
        String v = vinField.getText().toString().trim().toUpperCase(Locale.US);
        if (!Car.validVin(v)) {
            show(false, "A VIN is 17 letters and digits (no I, O or Q). It's in the Tesla app and on the "
                    + "car's screen under Controls › Software.");
            return;
        }
        car.setVin(v);
        show(true, "VIN saved");
    }

    private void addKey() {
        if (!Car.validVin(car.vin())) {
            show(false, "Enter and save the car's VIN first.");
            return;
        }
        new AlertDialog.Builder(a).setTitle("Add this phone as a key")
                .setMessage("DashPad needs its own key: the Tesla app's phone key belongs to the Tesla app, "
                        + "and Android doesn't let other apps use it.\n\n"
                        + "Sit in the car with your key card.\n\n"
                        + "1. Tap Send request.\n"
                        + "2. Tap the key card on the centre console card reader (behind the cup holders).\n"
                        + "3. Confirm on the car's screen.\n"
                        + "DashPad shows what the car says at each step and checks the key when it's added.\n\n"
                        + "The phone is added with the Driver role: it can't add or remove other keys. "
                        + "You can remove it any time in the car under Controls › Locks.")
                .setPositiveButton("Send request", (d, w) -> {
                    result.setTextColor(Ui.DIM);
                    result.setText("Connecting…");
                    car.addKey((ok, msg) -> show(ok, msg));
                })
                .setNegativeButton("Cancel", null).show();
    }

    @Override
    public void onNotice(boolean ok, String message) {
        show(ok, message);
    }

    @Override
    public void onCarState() {
        linkStatus.setText(car.linkState);
        linkStatus.setTextColor(car.connected() ? Ui.GOOD : Ui.TEXT);
        connectBtn.setText(car.connected() ? "Disconnect" : "Connect");
        EcdhKey k = car.key();
        String sessions = car.connected()
                ? " · security " + (car.vcsecReady ? "✓" : "–") + " · infotainment " + (car.infoReady ? "✓" : "–")
                : "";
        keyInfo.setText("Phone key " + KeyHolder.fingerprint(k) + " in " + k.where() + sessions);
        boolean bg = a.checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        bgLoc.setVisibility(bg || !CarWidget.hasWidgets(a) ? GONE : VISIBLE);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        car.listen(this);
        onCarState();
    }

    @Override
    protected void onDetachedFromWindow() {
        polling = false;
        h.removeCallbacks(poll);
        h.removeCallbacks(tick);
        car.unlisten(this);
        super.onDetachedFromWindow();
    }
}
