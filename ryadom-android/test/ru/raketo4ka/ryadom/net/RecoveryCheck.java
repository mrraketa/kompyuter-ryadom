package ru.raketo4ka.ryadom.net;

import java.io.*;
import java.net.*;
import java.util.Collections;
import java.nio.charset.StandardCharsets;

/** Только петля. Канал жив, но после 32 кадров продолжаются только ответы на ping. */
public class RecoveryCheck {
    static void check(boolean ok, String msg){if(!ok)throw new AssertionError(msg);}
    static final VideoLink.Sink sink=new VideoLink.Sink(){
        public void onFrame(Frame f){}
        public void onTiles(Frame.Tiles t){}
        public void onVideoOpen(){}
    };
    static Session session(int port){
        return new Session(Collections.singletonList(new Url(false,"127.0.0.1",port)),"localtest",true);
    }
    static ServerSocket server() throws IOException {
        ServerSocket s = new ServerSocket(0,5,InetAddress.getByName("127.0.0.1"));
        s.setSoTimeout(4000);
        return s;
    }
    static String request(Socket s)throws Exception{
        s.setSoTimeout(8000);
        BufferedReader r=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.US_ASCII));
        String key=null,line;
        while((line=r.readLine())!=null && !line.isEmpty())
            if(line.startsWith("Sec-WebSocket-Key: "))key=line.substring(19);
        check(key!=null,"handshake");return key;
    }
    static void handshake(Socket s)throws Exception{
        String key=request(s);
        s.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "+Ws.accept(key)+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }
    static long stalledConnect()throws Exception{
        try(ServerSocket ss=server()){
            Session ses=session(ss.getLocalPort());
            ses.add(new VideoLink(ses,sink));ses.start();
            try(Socket s=ss.accept()){
                request(s);
                long begin=Net.now();
                ses.stop();
                check(s.getInputStream().read()<0,"request still running");
                return Net.now()-begin;
            } finally {ses.stop();}
        }
    }
    static long freeze(boolean fallback)throws Exception{
        try(ServerSocket ss=server()){
            Session ses=session(ss.getLocalPort());
            VideoLink link=new VideoLink(ses,sink);
            ses.add(link);ses.start();
            byte[] frame={(byte)130,15,(byte)0xa6,1,0,0,0,0,0,8,0,8,0,8,0,8,1};
            try(Socket s=ss.accept()){
                handshake(s);
                OutputStream o=s.getOutputStream();
                for(int i=0;i<32;i++)o.write(frame);
                for(int i=0;i<200&&link.acks<32;i++)Thread.sleep(10);
                check(link.frames==32 && link.acks==32,"initial stream");
                long begin=Net.now();
                // Контрольные сообщения не означают, что картинка продолжает идти.
                InputStream in=s.getInputStream();
                s.setSoTimeout(500);
                byte[] buf=new byte[512];
                while(Net.now()-begin<(fallback ? 9500 : 26000)){
                    try {o.write(new byte[]{(byte)138,0}); if(in.read(buf)<0)break;}
                    catch(SocketTimeoutException timeout){continue;}
                    catch(SocketException end){break;}
                }
                if(fallback){
                    // Обнаружение тишины 2,5 с + выход старого потока 1,5 с +
                    // до 5 с первого кадра, ещё полсекунды на доставку.
                    check(Net.now()-begin>=9500 && link.starves==0, "early restart before server fallback");
                    o.write(new byte[]{(byte)130,9,(byte)0xa1,1,1,0,8,0,8,0,1});
                    for(int i=0;i<200 && link.acks<33;i++)Thread.sleep(10);
                    check(link.acks==33 && link.opens==1 && link.starves==0, "JPEG fallback interrupted");
                    return Net.now()-begin;
                }
                try(Socket fresh=ss.accept()){
                    handshake(fresh);fresh.getOutputStream().write(frame);
                    for(int i=0;i<200&&link.acks<33;i++)Thread.sleep(10);
                    check(link.acks==33&&link.starves==1&&link.opens==2,"no recovery");
                    long time=Net.now()-begin;
                    link.hold(true);check(link.starved(Net.now()+125000)==null,"paused");
                    link.hold(false); check(link.starved(Net.now()+9000)==null,"startup");
                    byte[] tile={(byte)130,9,(byte)0xa1,1,1,0,8,0,8,0,1};
                    fresh.getOutputStream().write(tile);
                    for(int i=0;i<200&&link.acks<34;i++)Thread.sleep(10);
                    check(link.acks==34&&link.starved(Net.now()+119000)==null,"static JPEG");
                    return time;
                }
            } finally {ses.stop();}
        }
    }
    public static void main(String[] args)throws Exception{
        long cancel=stalledConnect();System.out.println("cancel ms="+cancel);
        long recover=freeze(false); System.out.println("frozen to new frame ms="+recover);
        System.out.println("server JPEG ms="+freeze(true));
        if(args.length==0)check(cancel<1000 && recover>=12000 && recover<14800,"deadlines");
    }
}