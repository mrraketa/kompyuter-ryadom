package ru.raketo4ka.ryadom;

import java.util.Arrays;
import java.util.Random;
import java.lang.reflect.Method;
import ru.raketo4ka.ryadom.net.Frame;

/** Часы вывода. Реальный планировщик без экрана, Android и сети. */
public class TimingCheck {
    static final Frame f = new Frame();
    static final VideoDec dec = new VideoDec(null);
    static Method show;
    static long ts = 0xffff_ff00L;
    static long step(int gap, int road) throws Exception {
        ts += gap;
        f.ts = ts & 0xffff_ffffL;
        f.recvNs = (ts + road) * 1_000_000L;
        long result = (Long)show.invoke(dec, f);
        return Math.max(0, (result - f.recvNs) / 1_000_000L);
    }
    public static void main(String[] args) throws Exception {
        show = VideoDec.class.getDeclaredMethod("showAt", Frame.class);
        show.setAccessible(true);
        for (int i=0;i<150;i++) step(17, (i%12)*10+10);
        try { VideoDec.class.getDeclaredMethod("resetTiming").invoke(dec); }
        catch (NoSuchMethodException baseline) {}
        long first = step(17,10);
        int n= first > 4 ? 1 : 0;
        for (int i=1;i<160;i++) if(step(17,10)>4)n++;
        for (int i=0;i<150;i++) step(17,10+i%9*10);
        long pause=step(2500,10);
        VideoDec.smooth=1;
        long smooth=step(17,10);
        VideoDec.smooth=2;
        long direct=step(17,10);
        VideoDec.smooth=0;
        long back=step(17,10);
        System.out.println("new-link="+first+"ms delayed="+n+" pause="+pause+" smooth="+smooth+" immediate="+direct+" back="+back);
        if(first!=4 || n!=0 || pause!=4 || smooth!=40 || direct!=0 || back!=4) throw new AssertionError("stale playout");
        int[] window=new int[150], ref=new int[150];
        Random rnd=new Random(59);
        for(int m=0;m<=1;m++){
            VideoDec.smooth=m;
            for(int i=0;i<60000;i++){
                int sample=i%300<150 ? 42 : rnd.nextInt(200);
                window[i%150]=sample;
                step(i==0 ? 2000 : 200,sample);
                int size=Math.min(i+1,150);
                System.arraycopy(window,0,ref,0,size);
                Arrays.sort(ref,0,size);
                int expected=Math.max(m==0?0:40,Math.min(m==0?150:300,ref[size*95/100]-ref[0]+4));
                if(dec.smoothMs!=expected)throw new AssertionError(i+" expected "+expected+" got "+dec.smoothMs);
            }
        }
        System.out.println("p95 equality OK 120000");
        VideoDec.smooth=1;
        dec.homeAuto=true;
        dec.resetTiming();
        for(int i=0;i<300;i++)step(33,8);
        step(33,32);
        if(dec.smoothMs!=40)throw new AssertionError("manual smooth");
        VideoDec.smooth=0;
        for(int i=0;i<300;i++)step(33,8);
        if(dec.smoothMs!=4)throw new AssertionError("stable auto");
        step(33,32);
        if(dec.smoothMs!=28)throw new AssertionError("late packet");
        for(int i=0;i<175;i++)step(33,8);
        if(dec.smoothMs!=28)throw new AssertionError("protection period");
        for(int i=0;i<160;i++)step(33,8);
        if(dec.smoothMs!=4)throw new AssertionError("calm again");
        dec.homeAuto=false;
        step(33,32);
        if(dec.smoothMs!=4)throw new AssertionError("remote unaffected");
        for (boolean home : new boolean[]{false,true}) {
            dec.resetTiming();
            dec.homeAuto = home;
            long prev = Long.MIN_VALUE;
            for(int i=-150;i<600;i++){
                int gap = (i==12 || i==13) ? 33 : 17;
                int extra = i<0 ? 0 : i<12 ? 55 : i==12 ? 25 : 0;
                long wait = step(gap, 10+extra);
                long deadline = ts + 10 + extra + wait;
                if(deadline<=prev)throw new AssertionError("backwards "+i);
                prev = deadline;
            }
            if(dec.smoothMs!=4)throw new AssertionError("did not recover");
        }
        System.out.println("auto stable, spike, hold, reset and manual OK");
    }
}
