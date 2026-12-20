package com.gerf.dashpad;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Runs a car action from a Home screen shortcut in a small pop-up, then closes. */
public class ShortcutActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView status;
    private ProgressBar spinner;
    private Button close;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent in = getIntent();
        String cmd = in.getStringExtra("cmd");
        int idx = Shortcuts.index(cmd == null ? "" : cmd);
        if (!Shortcuts.ACTION.equals(in.getAction()) || idx < 0
                || !Shortcuts.token(this).equals(in.getStringExtra("token"))) {
            finish(); // not one of our shortcuts
            return;
        }
        setFinishOnTouchOutside(true);
        getWindow().setBackgroundDrawable(Ui.round(Ui.CARD, Ui.dp(this, 24)));

        LinearLayout l = Ui.col(this);
        int p = Ui.dp(this, 22);
        l.setPadding(p, p, p, p);
        l.setMinimumWidth(Ui.dp(this, 280));
        LinearLayout top = Ui.row(this);
        spinner = new ProgressBar(this);
        top.addView(spinner, new LinearLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28)));
        TextView title = Ui.text(this, Shortcuts.LABELS[idx], 18, Ui.TEXT, true);
        title.setPadding(Ui.dp(this, 12), 0, 0, 0);
        top.addView(title);
        l.addView(top);
        status = Ui.text(this, "Connecting…", 15, Ui.DIM, false);
        status.setPadding(0, Ui.dp(this, 12), 0, 0);
        l.addView(status);
        close = Ui.button(this, "Close", Ui.CARD2, v -> finish());
        close.setVisibility(android.view.View.GONE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44));
        cp.topMargin = Ui.dp(this, 14);
        cp.gravity = Gravity.END;
        l.addView(close, cp);
        setContentView(l);

        if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            done(false, "Open DashPad once and allow Nearby devices and Location.");
            return;
        }
        int what = idx == 1 ? Car.CP_OPEN : idx == 2 ? Car.CP_CLOSE : Car.CP_TOGGLE;
        AppLog.add("app", "shortcut: " + Shortcuts.LABELS[idx]);
        Car.get(this).chargePort(what, s -> {
            if (!isFinishing()) status.setText(s);
        }, this::done);
    }

    private void done(boolean ok, String msg) {
        if (isFinishing() || isDestroyed()) return;
        spinner.setVisibility(android.view.View.GONE);
        status.setText(ok ? "✓ " + msg : msg);
        status.setTextColor(ok ? Ui.GOOD : Ui.BAD);
        if (ok) {
            h.postDelayed(this::finish, 1500);
        } else {
            close.setVisibility(android.view.View.VISIBLE);
            h.postDelayed(this::finish, 12_000);
        }
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
