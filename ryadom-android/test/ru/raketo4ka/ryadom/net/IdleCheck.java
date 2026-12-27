package ru.raketo4ka.ryadom.net;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.reflect.*;
import java.net.Socket;
import java.util.Collections;

/** Локальный поток в память. Без сети, Android и системного ввода. */
public final class IdleCheck {
    static void set(Class<?> owner, Object obj, String field, Object value) throws Exception {
        Field f=owner.getDeclaredField(field);
        f.setAccessible(true);
        f.set(obj,value);
    }
    static Thread startWriter(Link link) throws Exception {
        Method loop=link.getClass().getDeclaredMethod("writeLoop");
        loop.setAccessible(true);
        Thread t=new Thread(() -> {
            try {loop.invoke(link);} catch(Exception e) {throw new RuntimeException(e);}
        });
        set(link.getClass(),link,"writer",t);
        t.setDaemon(true);
        t.start();
        return t;
    }
    static void check(boolean ok, String msg){if(!ok)throw new AssertionError(msg);}
    public static void main(String[] args) throws Exception {
        var session=new Session(Collections.singletonList(new Url(false,"127.0.0.1",8796)),"test");
        var link=new InputLink(session);
        var mic=new MicLink(session,null);
        var out=new ByteArrayOutputStream();
        var ctor=Ws.class.getDeclaredConstructor(Socket.class,InputStream.class,OutputStream.class);
        ctor.setAccessible(true);
        var socket=new Socket();
        var w=ctor.newInstance(socket,InputStream.nullInputStream(),out);
        set(Link.class,link,"up",true);
        set(Link.class,link,"openedGeneration",session.generation);
        set(Link.class,link,"ws",w);
        link.cmd("discard-before-reconnect");
        var old=w;
        w=ctor.newInstance(socket,InputStream.nullInputStream(),out);
        set(Link.class,link,"ws",w);
        check(!link.send("wrong-socket",old),"old socket");
        link.diagnostics=true;
        Method eligible=InputLink.class.getDeclaredMethod("fastRoute");
        eligible.setAccessible(true);
        link.setDisplayRate(120);
        check(!(Boolean)eligible.invoke(link),"external route");
        set(InputLink.class,link,"localMoves",true);
        for (float hz:new float[]{0,60,89.98f,120,60,0,Float.NaN,120}) {
            link.setDisplayRate(hz);
            check((Boolean)eligible.invoke(link)==(Math.round(hz)>=90),"screen "+hz);
        }
        Thread t=startWriter(link),m=startWriter(mic);
        Thread.sleep(150);
        var mx=ManagementFactory.getThreadMXBean();
        long a=mx.getThreadInfo(t.getId()).getWaitedCount(),b=mx.getThreadInfo(m.getId()).getWaitedCount();
        Thread.sleep(2000);
        long wakes=mx.getThreadInfo(t.getId()).getWaitedCount()-a, mw=mx.getThreadInfo(m.getId()).getWaitedCount()-b;
        System.out.println("idle 2000ms input="+wakes+" mic="+mw);
        check(link.sent==0,"idle packets");
        link.cursor.move(.2,0);
        Thread.sleep(35);
        check(link.sent==0,"fraction");
        link.cursor.move(.4,0);
        await(link,1);
        for(int i=0;i<800;i++)link.cursor.move(1,0);
        link.cmd("test-queue");
        await(link,2);
        Thread.sleep(100);
        check(link.sent<20,"unbounded drag "+link.sent);
        link.cmd("end");
        Thread.sleep(100);
        String stats=link.takeTiming();
        check(stats.contains("экран 120Гц движений ") && stats.contains("при 8мс "), "motion telemetry");
        check(!stats.isEmpty() && !stats.contains("test-queue") && link.takeTiming().isEmpty(),"diagnostics");
        link.stop();mic.stop();
        t.join(500);m.join(500);
        check(!t.isAlive() && !m.isAlive(),"thread leak");
        int sum=0,count=0;
        StringBuilder msgs=new StringBuilder();
        var in=new DataInputStream(new ByteArrayInputStream(out.toByteArray()));
        while(in.available()>0){
            check(in.readUnsignedByte()==129,"unexpected opcode");
            int n=in.readUnsignedByte()&127;
            if(n==126)n=in.readUnsignedShort();
            byte[] mask=in.readNBytes(4),data=in.readNBytes(n);
            for(int j=0;j<n;j++)data[j]^=mask[j%4];
            String str=new String(data,"UTF-8");
            for(String v:str.split("\n",-1)){
                check(!v.isEmpty(),"empty command");
                if(v.startsWith("c=m&")) {sum+=Integer.parseInt(v.split("&")[1].substring(2));count++;}
                else msgs.append(v).append("/");
            }
        }
        check(sum==801 && msgs.toString().equals("test-queue/end/"),"coalescing or order "+sum+" "+msgs);
        System.out.println("sum="+sum+" moves="+count+" commands OK, stop OK");
        if(args.length==0)check(wakes<=1 && mw<=1,"unnecessary idle polls");
    }
    static void await(InputLink link,int n)throws Exception{
        for(int i=0;i<500 && link.sent<n;i++)Thread.sleep(2);
        check(link.sent>=n,"queue failed to wake");
    }
}