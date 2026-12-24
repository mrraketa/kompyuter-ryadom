package ru.raketo4ka.ryadom.net;

import java.io.IOException;

/**
 * Звук: /wsa. Первым приходит [0xA4][частота][каналы], дальше пакеты Opus
 * по 20 мс: [0xA3][время мс][пакет]. Текст «off» — звук на компьютере
 * выключен: канал закрывается, и стучаться снова незачем.
 */
public final class AudioLink extends Link {
    public interface Sink {
        void onConfig(int rate, int channels);

        void onOpus(long tsMs, byte[] b, int off, int len);

        void onOff();
    }

    private final Sink sink;
    public volatile long packets, bytes;
    public volatile int rate, channels;
    public volatile boolean off;

    public AudioLink(Session s, Sink sink) {
        super(s, "audio");
        this.sink = sink;
    }

    @Override protected String path() { return "/wsa"; }

    @Override protected void onMessage(Ws w, Ws.Msg m) throws IOException {
        if (m.text) {
            if ("off".equals(m.str())) {
                off = true;
                noRetry();
                sink.onOff();
            }
            return;
        }
        byte[] b = m.data;
        int[] cfg = Frame.audioConfig(b);
        if (cfg != null) {
            rate = cfg[0];
            channels = cfg[1];
            sink.onConfig(cfg[0], cfg[1]);
            return;
        }
        int o = Frame.audioOffset(b);
        if (o < 0) return;
        packets++;
        bytes += b.length;
        sink.onOpus(Frame.audioTs(b), b, o, b.length - o);
    }
}
