package ru.raketo4ka.ryadom.net;

import java.io.*;
import java.nio.ByteBuffer;
import javax.net.ssl.*;
import java.security.MessageDigest;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Общая папка. Файлы передаются только по TLS с проверенным ключом ПК.
 * Ответы и запросы ограничены размером блока, файл не собирается в памяти. */
public final class Exchange {
    public static volatile String deviceName="";
    public volatile String waiting="";
    private static final int BLOCK=512*1024;
    private final List<Url> routes;
    private final String token;
    private Url route,router;
    private int nextRoute;
    public volatile boolean cancelled, paused;
    public interface Meter { void update(long transferred,long total); }
    public Meter meter;

    public static final class Entry {
        public final String name;
        public final long size;
        public Entry(String name,long size){this.name=name;this.size=size;}
    }
    public static final class Failure extends IOException {
        private static final long serialVersionUID=1L;
        final boolean refused;
        public Failure(String message){this(message,false);}
        private Failure(String message,boolean refused){super(message);this.refused=refused;}
    }
    public Exchange(List<Url> routes,String token) {
        this.routes=new ArrayList<>(routes);
        this.token=token;
    }
    private Url pin(Url u) throws IOException {
        router=null;
        if(u.tls&&u.key.length()==43)return u;
        if(!u.key.isEmpty())throw new Failure("Проверь ключ компьютера");
        String nonce=Discovery.hex(16);
        String path="/auth?fx="+nonce+"&k="+Discovery.tokId(token)+"&mac="+Discovery.hmac(token,"files-ask\n"+nonce);
        // Если есть резерв, не ждём шесть секунд ответа от старого адреса Wi-Fi.
        int timeout=!u.tls&&u.privateV4()&&routes.size()>1?1000:6000;
        Http.Resp r=Http.get(u,path,null,timeout,null,null,8192);
        Map<String,Object> m=Json.obj(r.text());
        String key=Json.str(m,"files",""),sig=Json.str(m,"fileSig","");
        if(r.code!=200||key.length()!=43||!key.equals(KeyPin.norm(key))||
                !Discovery.same(sig,Discovery.hmac(token,"files-key\n"+nonce+"\n"+key)))
            throw new Failure(u.tls?"Обнови программу на ПК до версии 77 или новее и проверь постоянный HTTPS-адрес":"Нет защищённого обмена. Проверь версию программы на ПК");
        if(u.tls)router=u;
        return new Url(true,u.host,u.port,key);
    }
// HTTPS роутера несёт только WebSocket. SSLEngine работает с его кадрами,
    // не требуя от Android доступа к системному дескриптору второго сокета.
    private static final class Router {
        final Ws ws;
        final SSLEngine engine;
        final ByteBuffer encrypted=ByteBuffer.allocate(98304), outgoing=ByteBuffer.allocate(32768);
        final ByteBuffer plain=ByteBuffer.allocate(32768);
        static final ByteBuffer EMPTY=ByteBuffer.allocate(0);
        long deadline=Net.now()+45000;

        Router(Ws socket,Url target) throws IOException {
            ws=socket;
            KeyPin pin=new KeyPin(target.key);
            try {
                SSLContext ctx=SSLContext.getInstance("TLS");
                ctx.init(null,new TrustManager[]{pin},null);
                engine=ctx.createSSLEngine(target.host,target.port);
                engine.setUseClientMode(true);
                engine.setEnabledProtocols(new String[]{"TLSv1.2"});
            } catch(java.security.GeneralSecurityException e) {throw new IOException("Не удалось запустить TLS",e);}
            encrypted.flip();plain.flip();
            long limit=Net.now()+15000;
            engine.beginHandshake();
            while(engine.getHandshakeStatus()!=SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING){
                ws.setReadTimeout(Net.timeLeft(limit));
                switch(engine.getHandshakeStatus()){
                case NEED_TASK:
                    Runnable task=engine.getDelegatedTask();
                    if(task==null)throw bad();
                    task.run();break;
                case NEED_WRAP:
                    wrap(EMPTY.duplicate());break;
                case NEED_UNWRAP:
                    if(!unwrap(limit)||plain.hasRemaining())throw bad();
                    break;
                default:throw bad();
                }
            }
            if(pin.got==null||!KeyPin.same(pin.got,target.key)) throw new IOException("Не совпал ключ ПК");
            VpsProof.send(ws.transport(),target.key,limit,in,out);
            ws.setReadTimeout(15000);
        }
        static IOException bad(){return new IOException("Прерван защищённый обмен с ПК");}
        void wrap(ByteBuffer src)throws IOException{
            outgoing.clear();
            SSLEngineResult r=engine.wrap(src,outgoing);
            if(r.getStatus()!=SSLEngineResult.Status.OK||r.bytesProduced()+r.bytesConsumed()==0)throw bad();
            if(outgoing.position()>0)ws.sendBinary(Arrays.copyOf(outgoing.array(),outgoing.position()));
        }
        boolean unwrap(long limit)throws IOException{
            for(;;){
                plain.clear();
                SSLEngineResult r=engine.unwrap(encrypted,plain);
                plain.flip();
                if(r.getStatus()==SSLEngineResult.Status.CLOSED)return false;
                if(r.getStatus()==SSLEngineResult.Status.OK){
                    if(r.bytesConsumed()+r.bytesProduced()==0 &&
                       r.getHandshakeStatus()==SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING)throw bad();
                    return true;
                }
                if(r.getStatus()!=SSLEngineResult.Status.BUFFER_UNDERFLOW)throw bad();
                ws.setReadTimeout(Math.min(15000,Net.timeLeft(limit)));
                Ws.Msg m=ws.read();
                encrypted.compact();
                if(m==null||m.text||m.length<=0||m.length>65535||m.length>encrypted.remaining())throw bad();
                encrypted.put(m.data,0,m.length).flip();
            }
        }
        final InputStream in=new InputStream(){
            @Override public int read() throws IOException{
                byte[] b=new byte[1];return read(b,0,1)<0?-1:(b[0]&255);
            }
            @Override public int read(byte[] b,int offset,int length)throws IOException{
                if(length==0)return 0;
                while(!plain.hasRemaining()){
                    if(!unwrap(deadline))return -1;
                    if(engine.getHandshakeStatus()!=SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING)throw bad();
                }
                int n=Math.min(length,plain.remaining());plain.get(b,offset,n);return n;
            }
        };
        final OutputStream out=new OutputStream(){
            @Override public void write(int n)throws IOException{write(new byte[]{(byte)n});}
            @Override public void write(byte[] b,int offset,int length)throws IOException{
                ByteBuffer src=ByteBuffer.wrap(b,offset,length);
                while(src.hasRemaining()){
                    Net.timeLeft(deadline);
                    wrap(src);
                    if(engine.getHandshakeStatus()!=SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING)throw bad();
                }
            }
        };
    }

    // SO_TIMEOUT ограничивает чтение. При зависшей записи прерываем только
    // сокет текущего блока. Команду отмены всё равно даём передать.
    private static final Timer watchdog=new Timer("ryadom-files",true);
// Одно проверенное TLS-соединение на файл. Старый ПК отвечает 200 и
    // продолжает принимать блоки по прежнему протоколу.
    static final class Pipe implements Closeable {
        static final String PROTOCOL="ryadom-files/1";
        final Net.Dial dial=new Net.Dial();
        int files;
        volatile long until;
        TimerTask task;
        Closeable transport;
        Router tunnel;
        DataInputStream reader;
        OutputStream writer;
        byte[] buffer;
        void start(boolean stop,Exchange owner){
            until=Net.now()+(stop?5000:45000);
            task=new TimerTask(){
                @Override public void run(){
                    if((!stop&&owner.cancelled)||Net.now()>=until){cancel();dial.cancel();}
                }
            };
            watchdog.schedule(task,250,250);
        }
        void next(){
            until=Net.now()+45000;
            if(tunnel!=null)tunnel.deadline=until;
        }
        @Override public void close(){
            if(task!=null)task.cancel();
            if(transport!=null)try{transport.close();}catch(IOException ignored){}
        }
        void open(Http.Resp r, InputStream in,OutputStream out)throws IOException{
            if(!PROTOCOL.equals(r.header("upgrade"))||!"Upgrade".equalsIgnoreCase(r.header("connection")))
                throw new IOException("Неверный протокол передачи");
            reader=new DataInputStream(in);writer=out;
            r.body=read();r.code=200;
        }
        void write(String command,byte[] data,int n)throws IOException{
            next();
            byte[] line=(command+"\n").getBytes(UTF_8);
            byte[] head=new byte[line.length+4];
            ByteBuffer.wrap(head).putInt(n+line.length).put(line);
            writer.write(head);
            if(n>0)writer.write(data,0,n);
            writer.flush();
        }
        byte[] read()throws IOException{
            next();
            int n=reader.readInt();
            if(n<1||n>BLOCK+1)throw new IOException("Неверный размер блока");
            if(n==BLOCK+1&&buffer==null)buffer=new byte[n];
            byte[] bytes=n==BLOCK+1?buffer:new byte[n];
            reader.readFully(bytes);
            return bytes;
        }
    }
    private Pipe pipe;
    private boolean opening;
    private long prepared;
    private int reconnects;
    // Только для открытой панели. Старая версия ПК ответит обычным списком.
    public List<Entry> openFolder() throws IOException {
        disconnect();
        opening=true;
        long started=Net.now();
        try {
            List<Entry> entries=list();
            if(pipe!=null)prepared=Net.now();
            Zhurnal.w("обмен: открытие "+(Net.now()-started)+" мс, "+pathName()+
                    (pipe==null?", обычное соединение":", канал готов"));
            return entries;
        } catch(IOException|RuntimeException e) { disconnect();throw e; }
        finally {opening=false;}
    }
    public void releaseFolder(){ disconnect(); }
    private String pathName(){
        if(router!=null)return "HTTPS";
        for(Url u:routes)if(route!=null&&u.host.equals(route.host)&&u.port==route.port&&!u.tls)return "локально";
        return "закреплённый TLS";
    }
    private int remaining;
    public void beginBatch(int count){remaining=Math.min(100,count);}
    public void endBatch(){remaining=0;disconnect();}
    private void disconnect(){
        prepared=0;
        if(pipe!=null){pipe.close();pipe=null;}
    }
    private Http.Resp post(byte[] bytes,boolean stop,boolean offer)throws IOException{
        Pipe attempt=new Pipe();
        attempt.files=opening?0:Math.max(1,remaining);
        attempt.start(stop,this);
        try{
            InputStream input;
            OutputStream output;
            if(router==null){
                java.net.Socket sock=Net.open(route,15000,attempt.dial);
                attempt.transport=sock;
                input=sock.getInputStream();output=sock.getOutputStream();
            }else{
                if(!router.tls||!router.key.isEmpty()||!router.host.equals(route.host)||router.port!=route.port)
                    throw new Failure("Неверный адрес обмена");
                String nonce=Discovery.hex(16);
                String path="/exchange-ws?fx="+nonce+"&k="+Discovery.tokId(token)+"&mac="+Discovery.hmac(token,"files-ws\n"+nonce);
                Ws w=Ws.open(router,path,null,15000,attempt.dial);
                attempt.transport=w;
                Router tunnel=new Router(w,route);
                attempt.tunnel=tunnel;input=tunnel.in;output=tunnel.out;
            }
            Http.Resp result=Http.postStreams(route,"/exchange",token,bytes,1024*1024,input,output,offer?attempt:null);
            if(attempt.reader!=null)pipe=attempt;
            return result;
        }finally{if(pipe!=attempt)attempt.close();}
    }
    private String activeHeader;
    private boolean checkingPause;
    private void check() throws IOException {
        long at=System.nanoTime();
        while(paused&&!cancelled&&!checkingPause){
            delay(80);
            if(activeHeader==null||cancelled||System.nanoTime()-at<60000000000L)continue;
            checkingPause=true;
            try{
                if(!request(activeHeader).startsWith("at\t"))throw new Failure("Передача на ПК завершена. Попробуй ещё раз.");
            }finally{checkingPause=false;}
            at=System.nanoTime();
        }
        if(cancelled) throw new InterruptedIOException("Передача отменена");
    }
    private static void delay(int ms) throws InterruptedIOException {
        try {Thread.sleep(ms);}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
    }
    private static String text(byte[] b) throws Failure {
        if(b.length<1||b[b.length-1]!=10) throw new Failure("Неверный ответ компьютера");
        return new String(b,0,b.length-1,UTF_8);
    }
    private static String name(String encoded) throws Failure {
        String n;
        try { n=new String(Base64.getDecoder().decode(encoded),UTF_8); }
        catch(IllegalArgumentException e){ throw new Failure("Повреждённое имя файла"); }
        if(n.isEmpty()||n.length()>180||n.startsWith(".")||n.contains("/")||n.contains("\\")||
                n.contains(":")||!n.equals(n.trim())||n.endsWith(".")) throw new Failure("Недопустимое имя файла");
        for(char c:n.toCharArray()) if(Character.isISOControl(c)||Character.getType(c)==Character.FORMAT)
            throw new Failure("Недопустимое имя файла");
        return n;
    }
    private String request(String cmd) throws IOException {return text(call(cmd,null,0));}
    private byte[] call(String cmd,byte[] block,int count) throws IOException {
        if(token==null||token.isEmpty()) throw new Failure("Сначала подключись к компьютеру");
        byte[] line=(cmd+"\n").getBytes(UTF_8);
        byte[] bytes=count==0?line:Arrays.copyOf(line,line.length+count);
        if(count>0) System.arraycopy(block,0,bytes,line.length,count);
        boolean stop=cmd.startsWith("cancel\t");
        String message="Нет связи с ПК. Проверь подключение";
        for(int attempt=0;attempt<(stop?1:7);attempt++) {
            if(!stop) check();
            if(attempt>0) {
                reconnects++;
                int wait=Math.min(3000,250<<(attempt-1));
                for(int i=0;i<wait;i+=50){check();delay(50);}
                check();
            }
            // Для VPS ключ известен до запроса. При сбое связи пробуем
            // следующий сохранённый адрес, даже если ключ VPS остался в карточке.
            if(route==null) for(int i=0;i<routes.size();i++) {
                Url candidate=routes.get(nextRoute);
                nextRoute=(nextRoute+1)%routes.size();
                try {route=pin(candidate);break;}
                catch(Failure e){message=e.getMessage();}
                catch(IOException ignored){}
            }
            if(route==null){if(attempt==0||stop) break;continue;}
            try {
                if(!route.tls||route.key.length()!=43) throw new Failure("Не удалось проверить ключ ПК");
                Http.Resp r=post(bytes,stop,!stop&&!checkingPause&&(opening||!cmd.equals("list"))&&!cmd.startsWith("done\t"));
                if(r.code==401||r.code==403) throw new Failure("Доступ закрыт. Подключись к ПК заново");
                if(r.code!=200) throw new Failure("Обнови программу на ПК");
                if(r.body.length>0&&r.body[0]==1) return r.body;
                String answer=text(r.body);
                if(answer.equals("busy")) {message="Компьютер занят передачей файлов";continue;}
                if(answer.startsWith("err\t")) throw new Failure(answer.substring(4),true);
                if(answer.startsWith("wait\t")){
                    waiting=answer.substring(5);
                    throw new Failure("Сверь номер "+waiting+" и нажми «Доверять» на самом ПК. Запрос также есть в настройках обмена. Папка откроется сама.");
                }
                return r.body;
            }
            catch(Failure e){throw e;}
            catch(IOException e){if(KeyMismatchException.in(e))throw new Failure(KeyMismatchException.TEXT);if(attempt>0||routes.size()>1)route=null;message="Нет связи с ПК. Проверь подключение";}
        }
        throw new Failure(message);
    }
    public List<Entry> list() throws IOException {
        waiting="";
        String[] rows=request("list").split("\n");
        if(rows.length==0||!rows[0].equals("list")||rows.length>1001) throw new Failure("Не удалось получить список файлов");
        List<Entry> result=new ArrayList<>();
        for(int i=1;i<rows.length;i++){
            String[] f=rows[i].split("\t");
            if(f.length!=2) throw new Failure("Неверный список файлов");
            long size;
            try{size=Long.parseLong(f[0]);}catch(NumberFormatException e){throw new Failure("Неверный размер файла");}
            if(size<0)throw new Failure("Неверный размер файла");
            result.add(new Entry(name(f[1]),size));
        }
        result.sort((a,b)->a.name.compareToIgnoreCase(b.name));
        return result;
    }
    // Если ответ на done потерян, можно повторить только запрос квитанции.
    // Не начинаем новую загрузку с другим номером для такого файла.
    private String unconfirmed;
    public String takeUnconfirmed(){
        String value=unconfirmed;unconfirmed=null;return value;
    }
    public String confirm(String ticket)throws IOException{
        if(ticket==null||!ticket.matches("done\\t[0-9a-fA-F]{32}\\t[0-9a-fA-F]{64}"))throw new IOException();
        disconnect();
        String ok=request(ticket);
        if(!ok.startsWith("done\t"))throw new Failure("Проверь получение на ПК");
        return name(ok.substring(5));
    }
    public String send(InputStream in,String name,long size) throws IOException {
        return copy(in,null,name,size);
    }
    public void receive(Entry entry,OutputStream out) throws IOException {
        copy(null,out,entry.name,entry.size);
    }
private static final class Chunk {
        String command;
        byte[] data;
        int count;
    }
    private static byte[] checkedReply(byte[] answer)throws IOException{
        if(answer.length>0&&answer[0]==1)return answer;
        String value=text(answer);
        if(value.startsWith("err\t"))throw new Failure(value.substring(4),true);
        return answer;
    }
    private byte[] control(String cmd)throws IOException{
        if(pipe!=null){
            try{pipe.write(cmd,null,0);return checkedReply(pipe.read());}
            catch(Failure denied){throw denied;}
            catch(IOException broken){reconnects++;disconnect();}
        }
        return call(cmd,null,0);
    }
    private void blocks(InputStream in,OutputStream out,String id,long length,MessageDigest hash)throws IOException{
        boolean send=in!=null;
        final int window=8;
        Chunk[] ring=new Chunk[window];
        int first=0,pending=0,issued=0;
        long done=0,queued=0;
        while(done<length){
            check();
            byte[] answer=null;
            boolean lost=false;
            long until=Net.now()+75;
            while(issued<window&&(issued<pending||queued<length)){
                check();
                int i=(first+issued)%window;
                Chunk part=ring[i];
                if(part==null)ring[i]=part=new Chunk();
                if(issued==pending){
                    part.count=(int)Math.min(BLOCK,length-queued);
                    part.command=(send?"put\t":"read\t")+id+"\t"+queued;
                    if(send){
                        if(part.data==null)part.data=new byte[part.count];
                        for(int off=0;off<part.count;){
                            int n=in.read(part.data,off,part.count-off);
                            if(n<=0)throw new EOFException();
                            off+=n;
                        }
                    }
                    pending++;queued+=part.count;
                }
                if(pipe==null)break;
                try{pipe.write(part.command,part.data,send?part.count:0);}
                catch(IOException e){lost=true;break;}
                issued++;
                if(send&&issued>=2&&Net.now()>=until)break;
            }
            Chunk current=ring[first];
            if(!lost&&pipe!=null){
                try{answer=pipe.read();issued--;}
                catch(IOException e){lost=true;}
            }
            if(lost){reconnects++;disconnect();issued=0;}
            if(answer==null)answer=call(current.command,current.data,send?current.count:0);
            else checkedReply(answer);
            check();
            int n=current.count;
            if(send){
                if(!text(answer).equals("at\t"+(done+n)))throw new Failure("Не совпадает размер данных");
                hash.update(current.data,0,n);
            }else{
                if(answer.length!=n+1||answer[0]!=1)throw new Failure("Файл получен не полностью");
                out.write(answer,1,n);hash.update(answer,1,n);
            }
            pending--;done+=n;
            if(pipe!=null||pending!=0)first=(first+1)%window;
            if(meter!=null)meter.update(done,length);
        }
    }
    private String copy(InputStream in,OutputStream out,String filename,long length) throws IOException {
        boolean send=in!=null;
        unconfirmed=null;
        if(length<0||length>(32L<<30))throw new Failure("Размер файла неизвестен или больше 32 ГБ");
        String id=Discovery.hex(16);
        MessageDigest hash;
        try {hash=MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
        String field=Base64.getEncoder().encodeToString(filename.getBytes(UTF_8));
        check();
        String header=(send?"send":"get")+"\t"+id+"\t"+field+"\t"+length;
        boolean opened=false,complete=false;
        long started=Net.now();
        reconnects=0;
        // На ПК предел ожидания команды 20 с. Не тратим время на устаревший канал.
        if(prepared!=0&&started-prepared>=15000)disconnect();
        prepared=0;
        boolean warm=pipe!=null;
        try {
            String start=text(control(header));
            if(!start.equals("at\t0")) throw new Failure("Не удалось начать передачу");
            opened=true;activeHeader=header;
            long ready=Net.now();
            boolean stream=pipe!=null;
            blocks(in,out,id,length,hash);
            long copied=Net.now();
            check();
            if(send&&in.read()!=-1)throw new Failure("Файл изменился во время передачи");
            StringBuilder digest=new StringBuilder();
            for(byte b:hash.digest())digest.append(Integer.toHexString((b&255)+256).substring(1));
            String ticket="done\t"+id+"\t"+digest;
            if(send)unconfirmed=ticket;
            String ok;
            try{ok=text(control(ticket));}
            catch(Failure error){
                // Явный отказ записи отличается от обрыва с неизвестным результатом.
                if(error.refused&&!error.getMessage().startsWith("Передача закончилась"))unconfirmed=null;
                throw error;
            }
            if(!ok.startsWith("done\t")) throw new Failure("Получение не подтверждено");
            String saved=name(ok.substring(5));
            complete=true;unconfirmed=null;
            Zhurnal.w("обмен: "+(send?"отправка":"получение")+", "+pathName()+
                    (stream?", поток":", совместимость")+(warm?", готовый канал":"")+
                    ", КБ "+((length+1023)/1024)+", старт "+(ready-started)+" мс, данные "+(copied-ready)+
                    " мс, подтверждение "+(Net.now()-copied)+" мс, повторы "+reconnects);
            return saved;
        }finally{
            if(!complete)Zhurnal.w("обмен: "+(cancelled?"отмена":"прервано")+", "+(Net.now()-started)+" мс, повторы "+reconnects);
            if(complete&&remaining>0)remaining--;
            if(!complete||!send||remaining<1)disconnect();
            activeHeader=null;
            if(opened&&!complete&&unconfirmed==null) try{request("cancel\t"+id);}catch(IOException ignored){}
        }
    }
}
