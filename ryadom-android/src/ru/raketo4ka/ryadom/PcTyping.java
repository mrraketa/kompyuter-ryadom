package ru.raketo4ka.ryadom;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.EditorInfo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/** Android 13+. No window inspection, clipboard, key filtering or network listener. */
public final class PcTyping extends AccessibilityService {
    private static PcTyping instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Link link;
    private int serial, editor;
    private int prior = -1, applied = -1;
    private boolean active;

    // Explicit broadcast restricted to the already authorised ADB shell by the manifest.
    public static final class Start extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent intent) {
            if (instance == null || !isOrderedBroadcast() || !"ru.raketo4ka.ryadom.TYPE".equals(intent.getAction())) return;
            try {
                String name = "ryadom.keys." + UUID.randomUUID();
                instance.listen(name);
                setResultData(name);
            } catch (IOException ignored) { }
        }
    }

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { end(); }
    @Override public void onDestroy() {
        if (instance == this) instance = null;
        end();
        super.onDestroy();
    }
    @Override public InputMethod onCreateInputMethod() {
        return new InputMethod(this) {
            @Override public void onStartInput(EditorInfo info, boolean restarting) {
                super.onStartInput(info, restarting);
                if (active) focus(info, restarting);
            }
            @Override public void onFinishInput() {
                if (active) focus(null, false);
                super.onFinishInput();
            }
        };
    }

    private void focus(EditorInfo info, boolean restart) {
        boolean edit = info != null && info.inputType != 0;
        if (restart && edit && editor != 0) return;
        editor = edit ? ++serial : 0;
        mode(SHOW_MODE_HIDDEN);
        link.send("E" + editor);
    }
    private void mode(int value) {
        SoftKeyboardController controller = getSoftKeyboardController();
        int now = controller.getShowMode();
        if (prior < 0) prior = now;
        if (now != value && controller.setShowMode(value)) applied = value;
    }
    private void pause() {
        if (!active) return;
        active = false;
        editor = 0;
        SoftKeyboardController controller = getSoftKeyboardController();
        if (applied >= 0 && prior >= 0 && controller.getShowMode() == applied)
            controller.setShowMode(prior);
        prior = applied = -1;
        link.send("E0");
    }
    private void end() {
        if (link == null) return;
        pause();
        link.close();
        link = null;
    }
    private void listen(String name) throws IOException {
        Link next = new Link(new LocalServerSocket(name));
        end();
        link = next;
        main.postDelayed(() -> { if (link == next && !next.ready) end(); }, 6000);
        new Thread(next, "pc-input").start();
    }
    private void receive(String line) {
        if ("-".equals(line) || getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            pause();
            return;
        }
        InputMethod ime = getInputMethod();
        if (ime == null) return;
        if ("+".equals(line) && !active) {
            active = true;
            focus(ime.getCurrentInputEditorInfo(), false);
            return;
        }
        if (!active || editor == 0) return;
        String[] args = line.split(" ", 3);
        if (args.length < 2 || !Integer.toString(editor).equals(args[1])) return;
        if ("A".equals(args[0])) {
            mode(SHOW_MODE_IGNORE_HARD_KEYBOARD);
            return;
        }
        InputMethod.AccessibilityInputConnection field = ime.getCurrentInputConnection();
        if (field == null || args.length != 3) return;
        try {
            if ("T".equals(args[0])) {
                field.commitText(new String(Base64.decode(args[2], Base64.NO_WRAP), StandardCharsets.UTF_8), 1, null);
            } else if ("K".equals(args[0])) {
                int packed = Integer.parseInt(args[2]);
                int key = packed & 255;
                if (key < 19 || key > 124) return;
                long t = SystemClock.uptimeMillis();
                int meta = (packed >>> 8) & (KeyEvent.META_SHIFT_ON | KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON);
                KeyEvent down = new KeyEvent(t, t, KeyEvent.ACTION_DOWN, key, 0, meta);
                field.sendKeyEvent(down);
                field.sendKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP));
            }
        } catch (IllegalArgumentException badMessage) { end(); }
    }

    private final class Link implements Runnable {
        final LocalServerSocket server;
        final LinkedBlockingQueue<String> output = new LinkedBlockingQueue<>(64);
        final AtomicBoolean closed = new AtomicBoolean();
        volatile LocalSocket peer;
        volatile boolean ready;
        Link(LocalServerSocket socket) { server = socket; }
        void send(String line) { if (!output.offer(line)) close(); }
        void close() {
            if (!closed.compareAndSet(false, true)) return;
            try { server.close(); } catch (IOException ignored) { }
            try { if (peer != null) peer.close(); } catch (IOException ignored) { }
            output.clear();
            output.offer("");
        }
        @Override public void run() {
            try (LocalSocket socket = server.accept()) {
                peer = socket;
                int uid = socket.getPeerCredentials().getUid();
                if (closed.get() || (uid != 2000 && uid != 0)) return;
                server.close();
                socket.setSoTimeout(4500);
                ready = true;
                new Thread(() -> {
                    try {
                        while (!closed.get()) {
                            String line = output.take();
                            if (line.isEmpty()) return;
                            socket.getOutputStream().write((line + "\n").getBytes(StandardCharsets.US_ASCII));
                        }
                    } catch (InterruptedException | IOException e) { close(); }
                }, "pc-input-status").start();
                BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                while (!closed.get()) {
                    String line = input.readLine();
                    if (line == null || line.length() > 8192) break;
                    if ("?".equals(line)) send("!");
                    else main.post(() -> { if (link == this && !closed.get()) receive(line); });
                }
            } catch (IOException ignored) {
                // Connection lost or mirror closed.
            } finally {
                close();
                main.post(() -> { if (link == this) end(); });
            }
        }
    }
}
