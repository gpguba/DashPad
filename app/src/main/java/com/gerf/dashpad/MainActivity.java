package com.gerf.dashpad;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Three tabs: Touchpad (Bluetooth HID), Remote (Tesla BLE protocol), Log. */
public class MainActivity extends Activity {
    private static final String[] PERMS = {Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION};
    private static final String[] TABS = {"Touchpad", "Remote", "Log"};

    private FrameLayout body;
    private final Button[] tabs = new Button[3];
    private final View[] pages = new View[3];
    private int current = -1;
    private TextView permNote;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            Insets i = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsets.CONSUMED;
        });

        LinearLayout bar = Ui.row(this);
        int p = Ui.dp(this, 12);
        bar.setPadding(p, p, p, p);
        TextView title = Ui.text(this, "DashPad", 20, Ui.TEXT, true);
        bar.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        for (int i = 0; i < 3; i++) {
            final int t = i;
            tabs[i] = Ui.button(this, TABS[i], Ui.CARD2, v -> show(t));
            tabs[i].setTextSize(14);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    Ui.dp(this, 40));
            lp.leftMargin = Ui.dp(this, 6);
            bar.addView(tabs[i], lp);
        }
        root.addView(bar);

        permNote = Ui.text(this, "DashPad needs Nearby devices permission to use Bluetooth. Tap to allow.", 13,
                Ui.WARN, false);
        permNote.setPadding(p, 0, p, p);
        permNote.setOnClickListener(v -> askPermissions());
        permNote.setVisibility(View.GONE);
        root.addView(permNote);

        body = new FrameLayout(this);
        root.addView(body, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);

        Shortcuts.publish(this); // long-press the app icon: charge port shortcuts
        if (missingPermissions().isEmpty()) start();
        else askPermissions();
        show(getPreferences(MODE_PRIVATE).getInt("tab", 1)); // Remote first; the touchpad only runs on its own tab
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Android drops the HID registration when the app goes to the background; take it back,
        // but only while the Touchpad tab is open.
        if (current == 0 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            HidPad.get(this).start();
        }
    }

    private List<String> missingPermissions() {
        List<String> m = new ArrayList<>();
        for (String s : PERMS) if (checkSelfPermission(s) != PackageManager.PERMISSION_GRANTED) m.add(s);
        return m;
    }

    private void askPermissions() {
        List<String> m = missingPermissions();
        if (!m.isEmpty()) requestPermissions(m.toArray(new String[0]), 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        boolean bt = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        permNote.setVisibility(bt ? View.GONE : View.VISIBLE);
        if (bt) start();
        AppLog.add("app", "permissions: " + (missingPermissions().isEmpty() ? "all granted" : "missing " + missingPermissions()));
    }

    private void start() {
        permNote.setVisibility(View.GONE);
        if (current == 0) HidPad.get(this).start();
    }

    private void show(int t) {
        if (t < 0 || t > 2) t = 0;
        if (t == current) return;
        current = t;
        getPreferences(MODE_PRIVATE).edit().putInt("tab", t).apply();
        for (int i = 0; i < 3; i++) {
            tabs[i].setBackground(Ui.ripple(Ui.round(i == t ? Ui.ACCENT_BG : Ui.CARD2, Ui.dp(this, 12),
                    i == t ? Ui.ACCENT : Ui.CARD2, Ui.dp(this, 1))));
        }
        if (pages[t] == null) {
            pages[t] = t == 0 ? new TouchpadPage(this) : t == 1 ? new RemotePage(this) : new LogPage(this);
        }
        body.removeAllViews();
        Ui.detach(pages[t]);
        body.addView(pages[t], new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }
}
