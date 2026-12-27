package ru.raketo4ka.ryadom.net;

import java.io.*;
import java.lang.reflect.Constructor;
import java.net.Socket;
import java.util.Arrays;

/** Реальный разбор в памяти, без сокетов, устройств и декодера. */
public final class VideoBufferCheck implements VideoLink.Sink {
    private final boolean borrow;
    private byte[] first;
    private int frames, tiles;

    private VideoBufferCheck(boolean borrow) { this.borrow = borrow; }
    @Override public boolean borrowFrames() { return borrow; }
    @Override public void onVideoOpen() { }

    @Override public void onFrame(Frame f) {
        if (frames++ == 0) {
            check(f.av1 && f.off == 18 && f.len == 200 && f.ts == 0, "AV1");
            first = f.buf;
        } else {
            check(!f.av1 && f.off == 14 && f.len == 1 && f.ts == -1, "Граница короткого кадра");
            check((first == f.buf) == borrow, "Владение массивом");
            check(f.buf[14] == 7, "Последний байт");
            if (!borrow) check(first[0] == (byte) Frame.AV1, "Перезаписан исходный кадр");
        }
    }

    @Override public void onTiles(Frame.Tiles t) {
        check(t.buf != first && t.buf.length == 24 && t.len[0] == 16, "Плитки должны иметь отдельный массив");
        tiles++;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void send(DataOutputStream wire, byte[] b) throws IOException {
        wire.writeByte(0x82);
        if (b.length < 126) wire.writeByte(b.length);
        else { wire.writeByte(126); wire.writeShort(b.length); }
        wire.write(b);
    }

    private void run() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream wire = new DataOutputStream(bytes);
        byte[] large = new byte[218];
        large[0] = (byte) Frame.AV1;
        large[1] = 3;
        Arrays.fill(large, 18, large.length, (byte) 99);
        send(wire, large);
        byte[] small = new byte[15];
        small[0] = (byte) Frame.H264;
        small[1] = 2; // Метка не помещается. Учитываем длину сообщения, а не ёмкость массива.
        small[14] = 7;
        send(wire, small);
        byte[] jpeg = new byte[24];
        jpeg[0] = (byte) 0xa1;
        jpeg[1] = jpeg[2] = jpeg[4] = jpeg[6] = 1;
        send(wire, jpeg);
        Constructor<Ws> ctor = Ws.class.getDeclaredConstructor(Socket.class, InputStream.class, OutputStream.class);
        ctor.setAccessible(true);
        Ws ws = ctor.newInstance(null, new ByteArrayInputStream(bytes.toByteArray()), new ByteArrayOutputStream());
        VideoLink link = new VideoLink(null, this);
        link.onOpen(ws);
        for (int i = 0; i < 3; i++) link.onMessage(ws, ws.read());
        check(link.acks == 3 && link.bytes == 257 && frames == 2 && tiles == 1, "Счётчики канала");
    }

    public static void main(String[] args) throws Exception {
        new VideoBufferCheck(false).run();
        new VideoBufferCheck(true).run();
        System.out.println("OK H.264 + AV1 + JPEG");
    }
}
