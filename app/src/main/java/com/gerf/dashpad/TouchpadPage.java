package com.gerf.dashpad;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;

/** Touchpad tab: pairing, mode, the pad (or gamepad), buttons, keys, typing and media keys. */
@SuppressLint("ViewConstructor")
final class TouchpadPage extends LinearLayout implements HidPad.Listener {
    private final Activity a;
    private final HidPad hid;
    private final SharedPreferences prefs;
    private final TextView status, modeHelp;
    private final Button[] modeChips = new Button[4];
    private final FrameLayout padHolder;
    private final PadView pad;
    private final GamepadView gamepad;
    private final LinearLayout pointerControls;
    private final Button holdBtn, connectBtn;
    private final LinearLayout help;
    private String lastTyped = "";

    TouchpadPage(Activity a) {
        super(a);
        this.a = a;
        hid = HidPad.get(a);
        prefs = a.getSharedPreferences("pad", Activity.MODE_PRIVATE);
        setOrientation(VERTICAL);
        int p = Ui.dp(a, 12);
        setPadding(p, 0, p, p);

        // --- status + pairing
        LinearLayout top = Ui.card(a, null);
        status = Ui.text(a, "", 15, Ui.TEXT, true);
        top.addView(status);
        Button visible = Ui.button(a, "Make visible", Ui.ACCENT_BG, v -> makeVisible());
        connectBtn = Ui.button(a, "Connect to paired", Ui.CARD2, v -> pickPaired());
        Button howTo = Ui.button(a, "How to pair", Ui.CARD2, v -> toggleHelp());
        top.addView(Ui.buttonRow(a, visible, connectBtn, howTo));
        help = Ui.col(a);
        help.setVisibility(GONE);
        TextView ht = Ui.text(a,
                "1. Tap Make visible.\n"
                        + "2. In the car: Controls › Bluetooth › Add New Device (or the Bluetooth icon › Add New Device). "
                        + "Pick this phone and confirm the code on both screens.\n"
                        + "3. If the phone is already paired with the car as a phone, tap Connect to paired and pick the car.\n"
                        + "4. When it says Connected, slide on the pad and look for a pointer on the car's screen.\n\n"
                        + "Tesla doesn't officially support Bluetooth mice, so this is an experiment. If nothing shows up, "
                        + "forget the phone in the car, pick another mode below, and pair again. Gamepad mode should work "
                        + "in Arcade games, since the car supports Bluetooth controllers. The Log tab shows what the car did.",
                13, Ui.DIM, false);
        ht.setPadding(0, Ui.dp(a, 10), 0, 0);
        help.addView(ht);
        top.addView(help);

        // --- mode chips
        LinearLayout chips = Ui.row(a);
        for (int i = 0; i < 4; i++) {
            final int m = i;
            modeChips[i] = Ui.button(a, Hid.CHIP_NAMES[i], Ui.CARD2, v -> chooseMode(m));
            modeChips[i].setTextSize(13);
            modeChips[i].setSingleLine(true);
            modeChips[i].setPadding(0, 0, 0, 0);
            LinearLayout.LayoutParams lp = Ui.lp(0, Ui.dp(a, 40), 1);
            if (i > 0) lp.leftMargin = Ui.dp(a, 6);
            chips.addView(modeChips[i], lp);
        }
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Ui.dp(a, 10);
        top.addView(chips, cp);
        modeHelp = Ui.text(a, "", 12, Ui.DIM, false);
        modeHelp.setPadding(0, Ui.dp(a, 6), 0, 0);
        top.addView(modeHelp);
        addView(top);

        // --- pad
        padHolder = new FrameLayout(a);
        pad = new PadView(a, hid);
        pad.speed = prefs.getFloat("speed", 1f);
        pad.naturalScroll = prefs.getBoolean("natural", true);
        gamepad = new GamepadView(a, hid);
        addView(padHolder, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // --- pointer controls
        pointerControls = Ui.col(a);
        Button left = Ui.button(a, "Click", Ui.CARD2, v -> pad.click(1));
        holdBtn = Ui.button(a, "Hold", Ui.CARD2, v -> {
            pad.setHold(!pad.hold());
            refreshHold();
        });
        Button right = Ui.button(a, "Right click", Ui.CARD2, v -> pad.click(2));
        pointerControls.addView(Ui.buttonRow(a, left, holdBtn, right));

        LinearLayout speedRow = Ui.row(a);
        TextView sl = Ui.text(a, "Speed", 13, Ui.DIM, false);
        speedRow.addView(sl);
        SeekBar speed = new SeekBar(a);
        speed.setMax(30);
        speed.setProgress(Math.round(pad.speed * 10) - 3);
        speed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int v, boolean user) {
                pad.speed = (v + 3) / 10f;
                prefs.edit().putFloat("speed", pad.speed).apply();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {}

            @Override
            public void onStopTrackingTouch(SeekBar s) {}
        });
        speedRow.addView(speed, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button nat = Ui.button(a, pad.naturalScroll ? "Natural scroll" : "Classic scroll", Ui.CARD2, null);
        nat.setTextSize(12);
        nat.setOnClickListener(v -> {
            pad.naturalScroll = !pad.naturalScroll;
            prefs.edit().putBoolean("natural", pad.naturalScroll).apply();
            nat.setText(pad.naturalScroll ? "Natural scroll" : "Classic scroll");
        });
        speedRow.addView(nat, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(a, 36)));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(a, 6);
        pointerControls.addView(speedRow, sp);

        // keys
        pointerControls.addView(Ui.buttonRow(a,
                key("Esc", Hid.K_ESC), key("Tab", Hid.K_TAB), key("←", Hid.K_LEFT), key("↑", Hid.K_UP),
                key("↓", Hid.K_DOWN), key("→", Hid.K_RIGHT), key("⌫", Hid.K_BACKSPACE), key("⏎", Hid.K_ENTER)));

        EditText typer = new EditText(a);
        typer.setHint("Type here to send keystrokes to the car");
        typer.setHintTextColor(Ui.DIM);
        typer.setTextColor(Ui.TEXT);
        typer.setSingleLine(true);
        typer.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        typer.setImeOptions(EditorInfo.IME_ACTION_SEND);
        typer.setBackground(Ui.round(Ui.CARD, Ui.dp(a, 12), Ui.LINE, Ui.dp(a, 1)));
        int tp = Ui.dp(a, 12);
        typer.setPadding(tp, tp, tp, tp);
        typer.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int af) {}

            @Override
            public void onTextChanged(CharSequence s, int st, int b, int c) {}

            @Override
            public void afterTextChanged(Editable e) {
                String now = e.toString();
                int common = 0;
                while (common < now.length() && common < lastTyped.length()
                        && now.charAt(common) == lastTyped.charAt(common)) common++;
                for (int i = common; i < lastTyped.length(); i++) hid.key(Hid.K_BACKSPACE);
                hid.type(now.substring(common));
                lastTyped = now;
            }
        });
        typer.setOnEditorActionListener((v, id, ev) -> {
            hid.key(Hid.K_ENTER);
            lastTyped = "";
            typer.setText("");
            return true;
        });
        typer.setOnKeyListener((v, code, ev) -> {
            if (code == KeyEvent.KEYCODE_DEL && ev.getAction() == KeyEvent.ACTION_DOWN && typer.length() == 0) {
                hid.key(Hid.K_BACKSPACE);
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(a, 8);
        pointerControls.addView(typer, tlp);

        pointerControls.addView(Ui.buttonRow(a,
                media("Vol −", Hid.CC_VOL_DOWN), media("Mute", Hid.CC_MUTE), media("Vol +", Hid.CC_VOL_UP),
                media("⏮", Hid.CC_PREV), media("⏯", Hid.CC_PLAY), media("⏭", Hid.CC_NEXT)));
        LinearLayout.LayoutParams pcl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pcl.topMargin = Ui.dp(a, 4);
        addView(pointerControls, pcl);

        applyMode();
    }

    private Button key(String label, int usage) {
        Button b = Ui.button(a, label, Ui.CARD2, v -> hid.key(usage));
        b.setTextSize(14);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    private Button media(String label, int usage) {
        Button b = Ui.button(a, label, Ui.CARD2, v -> hid.consumer(usage));
        b.setTextSize(14);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    private void toggleHelp() {
        help.setVisibility(help.getVisibility() == VISIBLE ? GONE : VISIBLE);
    }

    private void chooseMode(int m) {
        if (m == hid.mode()) return;
        if (hid.connected()) {
            new AlertDialog.Builder(a)
                    .setTitle("Switch to " + Hid.MODE_NAMES[m] + "?")
                    .setMessage("The car remembers what kind of device this was when it paired. After switching, "
                            + "forget this phone in the car's Bluetooth settings and pair again.")
                    .setPositiveButton("Switch", (d, w) -> {
                        hid.setMode(m);
                        applyMode();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            hid.setMode(m);
            applyMode();
        }
    }

    private void applyMode() {
        int m = hid.mode();
        for (int i = 0; i < 4; i++) {
            modeChips[i].setBackground(Ui.ripple(Ui.round(i == m ? Ui.ACCENT_BG : Ui.CARD2, Ui.dp(a, 12),
                    i == m ? Ui.ACCENT : Ui.CARD2, Ui.dp(a, 1))));
        }
        modeHelp.setText(Hid.MODE_HELP[m]);
        padHolder.removeAllViews();
        if (m == Hid.MODE_GAMEPAD) {
            Ui.detach(gamepad);
            padHolder.addView(gamepad);
            pointerControls.setVisibility(GONE);
        } else {
            pad.setMode(m);
            Ui.detach(pad);
            padHolder.addView(pad);
            pointerControls.setVisibility(VISIBLE);
            holdBtn.setVisibility(m == Hid.MODE_TOUCHSCREEN ? INVISIBLE : VISIBLE);
        }
        refreshHold();
    }

    private void refreshHold() {
        holdBtn.setBackground(Ui.ripple(Ui.round(pad.hold() ? Ui.ACCENT_BG : Ui.CARD2, Ui.dp(a, 12),
                pad.hold() ? Ui.ACCENT : Ui.CARD2, Ui.dp(a, 1))));
        holdBtn.setText(pad.hold() ? "Holding" : "Hold");
    }

    private void makeVisible() {
        hid.start();
        Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300);
        try {
            a.startActivity(i);
            AppLog.add("hid", "asked to be visible for 5 minutes");
        } catch (Exception e) {
            AppLog.add("hid", "couldn't ask to be visible: " + e);
        }
    }

    private void pickPaired() {
        if (hid.connected()) {
            hid.disconnect();
            return;
        }
        hid.start();
        List<BluetoothDevice> list;
        try {
            list = hid.pairedDevices();
        } catch (SecurityException e) {
            AppLog.add("hid", "no Bluetooth permission");
            return;
        }
        if (list.isEmpty()) {
            new AlertDialog.Builder(a).setTitle("No paired devices")
                    .setMessage("Pair the phone with the car first: tap Make visible, then add it from the car's Bluetooth settings.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) names[i] = HidPad.label(list.get(i));
        new AlertDialog.Builder(a).setTitle("Connect the touchpad to…")
                .setItems(names, (d, w) -> hid.connectTo(list.get(w)))
                .setNegativeButton("Cancel", null).show();
    }

    @Override
    public void onHidState() {
        boolean c = hid.connected();
        status.setText(hid.state);
        status.setTextColor(c ? Ui.GOOD : hid.registered() ? Ui.TEXT : Ui.WARN);
        connectBtn.setText(c ? "Disconnect" : "Connect to paired");
        pad.invalidate();
        gamepad.invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        hid.listen(this);
        hid.start();
        onHidState();
        setKeepScreenOn(true);
    }

    @Override
    protected void onDetachedFromWindow() {
        hid.stop();
        hid.unlisten(this);
        super.onDetachedFromWindow();
    }
}
