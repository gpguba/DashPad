package com.gerf.dashpad;

import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** In-app log shown on the Log tab, so what the car did can be read (and copied) on the phone. */
final class AppLog {
    interface Listener {
        void onLine(String line);
    }

    private static final int MAX = 600;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final List<Listener> listeners = new ArrayList<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private AppLog() {}

    static void add(String tag, String msg) {
        String line;
        synchronized (fmt) {
            line = fmt.format(new Date()) + "  " + tag + "  " + msg;
        }
        android.util.Log.i("DashPad", tag + ": " + msg);
        main.post(() -> {
            lines.addLast(line);
            while (lines.size() > MAX) lines.removeFirst();
            for (Listener l : new ArrayList<>(listeners)) l.onLine(line);
        });
    }

    static String all() {
        StringBuilder b = new StringBuilder();
        for (String s : lines) b.append(s).append('\n');
        return b.toString();
    }

    static void clear() {
        lines.clear();
    }

    static void listen(Listener l) {
        listeners.add(l);
    }

    static void unlisten(Listener l) {
        listeners.remove(l);
    }
}
