package ru.raketo4ka.ryadom.net;

public final class StreamCheck {
    static void eq(long actual, long expected) {
        if (actual != expected) throw new AssertionError(actual + " instead of " + expected);
    }
    public static void main(String[] args) throws Exception {
        Url remote = new Url(true, "example.test", 443);
        Url local = new Url(false, "192.168.1.5", 8787);
        StreamPolicy.AudioHistory h = new StreamPolicy.AudioHistory();
        h.remember(remote, 0, 0, 100, 250);
        eq(h.initial(remote,0,0,102,60),250);
        eq(h.initial(local,0,0,102,60),60);
        eq(h.initial(remote,1,0,102,60),60);
        eq(h.initial(remote,0,2,102,60),60);
        eq(h.initial(remote,0,0,60100,60),60);
        eq(StreamPolicy.calmMs(0,300,14999,15000),15000);
        eq(StreamPolicy.calmMs(0,300,15000,15000),5000);
        eq(StreamPolicy.calmMs(1,300,15000,15000),15000);
        eq(StreamPolicy.calmMs(0,90,90000,15000),15000);
        StreamPolicy.Motion m = new StreamPolicy.Motion();
        long ms=1_000_000;
        for(int i=1;i<=3;i++) {
            long now=i*12*ms;
            eq(m.interval(now,true),12*ms);
            m.sent(i,now);m.ack(i,now+4*ms);
        }
        eq(m.interval(41*ms,true),8*ms);
        eq(m.interval(41*ms,false),12*ms);
        eq(m.interval(66*ms,true),12*ms);
        m.sent(4,68*ms);m.ack(4,82*ms);
        eq(m.interval(83*ms,true),12*ms);
        m.reset();eq(m.interval(90*ms,true),12*ms);
        System.out.println("audio route, TTL, motion cadence and backoff OK");
    }
}
