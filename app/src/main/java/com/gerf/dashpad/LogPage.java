package com.gerf.dashpad;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Log tab: everything the HID and BLE sides did, to see how the car reacted. */
@SuppressLint("ViewConstructor")
final class LogPage extends LinearLayout implements AppLog.Listener {
    private final TextView text;
    private final ScrollView scroll;

    LogPage(Activity a) {
        super(a);
        setOrientation(VERTICAL);
        int p = Ui.dp(a, 12);
        setPadding(p, 0, p, p);
        Button copy = Ui.button(a, "Copy log", Ui.CARD2, v -> {
            ClipboardManager cm = a.getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("DashPad log", AppLog.all()));
            Toast.makeText(a, "Log copied", Toast.LENGTH_SHORT).show();
        });
        Button clear = Ui.button(a, "Clear", Ui.CARD2, v -> {
            AppLog.clear();
            refresh();
        });
        addView(Ui.buttonRow(a, copy, clear));
        scroll = new ScrollView(a);
        text = Ui.text(a, "", 11, Ui.TEXT, false);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextIsSelectable(true);
        int tp = Ui.dp(a, 10);
        text.setPadding(tp, tp, tp, tp);
        scroll.addView(text);
        scroll.setBackground(Ui.round(Ui.CARD, Ui.dp(a, 14)));
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        lp.topMargin = Ui.dp(a, 10);
        addView(scroll, lp);
    }

    private void refresh() {
        String all = AppLog.all();
        text.setText(all.isEmpty() ? "Nothing yet." : all);
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    @Override
    public void onLine(String line) {
        if (text.getText().toString().equals("Nothing yet.")) text.setText("");
        text.append(line + "\n");
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refresh();
        AppLog.listen(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        AppLog.unlisten(this);
        super.onDetachedFromWindow();
    }
}
