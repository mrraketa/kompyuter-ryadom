package ru.raketo4ka.ryadom;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;

import java.util.List;

import ru.raketo4ka.ryadom.net.MicLink;

/**
 * Микрофон телефона: AudioRecord 16 кГц моно s16, куски по 20 мс (320
 * отсчётов = 640 байт) — прямо в MicLink, без кодера: так меньше задержка
 * и нечего раскодировать на компьютере (docs/mikrofon.md, «Телефон»).
 *
 * «Подавлять эхо» включено — источник VOICE_COMMUNICATION: на нём телефон
 * сам вычитает из микрофона то, что играет его динамик (звук компьютера),
 * иначе компьютер слышал бы сам себя. Сверху — AcousticEchoCanceler и
 * NoiseSuppressor, где они есть. Выключено — источник MIC и без обработки:
 * переключатель затем и нужен, чтобы отдать звук как есть (музыка, инструмент),
 * когда обработка его портит.
 *
 * Т-19: на Android 10+ система при звонке или чужой записи отдаёт вместо голоса тишину,
 * без ошибки. Это ловим (isClientSilenced) и сообщаем через Busy — иначе кнопка горит,
 * а собеседники слышат тишину.
 */
final class MicIn {
    /** Система заглушила запись (true) или вернула (false). Зовётся из системного потока. */
    interface Busy { void changed(MicIn in, boolean silenced); }

    private final MicLink link;
    private final boolean echo;
    private final Busy busy;
    private AudioManager.AudioRecordingCallback recCb;
    /** Сейчас система отдаёт тишину вместо микрофона (Android 10+). */
    volatile boolean silenced;
    private AudioRecord rec;
    private AcousticEchoCanceler aec;
    private NoiseSuppressor ns;
    private Thread th;
    private volatile boolean running;
    volatile long chunks;
    /** Что из обработки реально встало — для статистики. */
    volatile String fx = "";

    MicIn(MicLink link, boolean echo, Busy busy) {
        this.link = link;
        this.echo = echo;
        this.busy = busy;
    }

    /** false — микрофон не открылся (занят другим приложением, нет разрешения). */
    boolean start() {
        try {
            int min = AudioRecord.getMinBufferSize(MicLink.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            // Запас в 200 мс: поток записи иногда не успевает (сборка мусора), а терять голос не хочется.
            int size = Math.max(min, MicLink.FRAME_BYTES * 10);
            rec = new AudioRecord.Builder()
                    .setAudioSource(echo ? MediaRecorder.AudioSource.VOICE_COMMUNICATION : MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(MicLink.RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build())
                    .setBufferSizeInBytes(size)
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                close();
                return false;
            }
            if (echo) attachFx(rec.getAudioSessionId());
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                close();
                return false;
            }
            if (Build.VERSION.SDK_INT >= 29) watchSilence(rec);
        } catch (RuntimeException e) {
            // SecurityException без разрешения, IllegalStateException/Argument на капризных телефонах.
            close();
            return false;
        }
        running = true;
        th = new Thread(this::loop, "ryadom-mic-rec");
        th.start();
        return true;
    }

    private void attachFx(int session) {
        StringBuilder b = new StringBuilder();
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(session);
                if (aec != null) {
                    aec.setEnabled(true);
                    b.append("эхо");
                }
            }
        } catch (RuntimeException ignored) { }
        try {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(session);
                if (ns != null) {
                    ns.setEnabled(true);
                    b.append(b.length() > 0 ? ", шум" : "шум");
                }
            }
        } catch (RuntimeException ignored) { }
        fx = b.toString();
    }

    /** Т-19: следить, не заглушила ли система эту запись (звонок, другое приложение пишет). */
    private void watchSilence(AudioRecord r) {
        AudioManager.AudioRecordingCallback cb = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                checkSilence(r);
            }
        };
        try {
            r.registerAudioRecordingCallback(Runnable::run, cb);
            recCb = cb;
        } catch (RuntimeException ignored) { }
        checkSilence(r);
    }

    private synchronized void checkSilence(AudioRecord r) {
        if (Build.VERSION.SDK_INT < 29 || r != rec) return;
        boolean s;
        try {
            AudioRecordingConfiguration c = r.getActiveRecordingConfiguration();
            s = c != null && c.isClientSilenced();
        } catch (RuntimeException e) {
            return;
        }
        if (s == silenced) return;
        silenced = s;
        if (busy != null) busy.changed(this, s);
    }

    private void loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        byte[] buf = new byte[MicLink.FRAME_BYTES];
        AudioRecord r = rec;
        while (running) {
            // Блокирующее чтение ровно 20 мс; байты — в порядке телефона, а он little-endian, как и ждёт компьютер.
            int got = 0;
            while (running && got < buf.length) {
                int n = r.read(buf, got, buf.length - got, AudioRecord.READ_BLOCKING);
                if (n <= 0) break;
                got += n;
            }
            if (!running) break;
            if (got < buf.length) {
                // Ошибка чтения (микрофон отобрали): не крутимся впустую.
                try { Thread.sleep(20); } catch (InterruptedException e) { break; }
                continue;
            }
            chunks++;
            link.send(buf);
        }
    }

    void stop() {
        running = false;
        AudioRecord r = rec;
        // stop() будит блокирующее read — поток выходит сам.
        if (r != null) {
            try { r.stop(); } catch (RuntimeException ignored) { }
        }
        Thread t = th;
        th = null;
        if (t != null) {
            try { t.join(300); } catch (InterruptedException ignored) { }
        }
        close();
    }

    private void close() {
        if (aec != null) {
            try { aec.release(); } catch (RuntimeException ignored) { }
            aec = null;
        }
        if (ns != null) {
            try { ns.release(); } catch (RuntimeException ignored) { }
            ns = null;
        }
        AudioRecord r;
        synchronized (this) {
            r = rec;
            rec = null;
        }
        AudioManager.AudioRecordingCallback cb = recCb;
        recCb = null;
        if (r != null && cb != null && Build.VERSION.SDK_INT >= 29) {
            try { r.unregisterAudioRecordingCallback(cb); } catch (RuntimeException ignored) { }
        }
        if (r != null) {
            try { r.release(); } catch (RuntimeException ignored) { }
        }
    }
}
