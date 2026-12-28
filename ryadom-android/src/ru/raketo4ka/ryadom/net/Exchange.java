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
        Entry(String name,long size){this.name=name;this.size=size;}
    }
    public static final class Failure extends IOException {
        private static final long serialVersionUID=1L;
        public Failure(String message){super(message);}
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
        Http.Resp r=Http.get(u,path,null,6000,null,null,8192);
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
        final long deadline=Net.now()+45000;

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
    private Http.Resp post(byte[] bytes,boolean stop)throws IOException{
        Net.Dial dial=new Net.Dial();
        long until=Net.now()+(stop?5000:45000);
        TimerTask task=new TimerTask(){
            @Override public void run(){
                if((!stop&&cancelled)||Net.now()>=until){cancel();dial.cancel();}
            }
        };
        watchdog.schedule(task,250,250);
        try{return postBlock(bytes,dial);}
        finally{task.cancel();}
    }
    private Http.Resp postBlock(byte[] bytes,Net.Dial dial)throws IOException{
        if(router==null)return Http.postRead(route,"/exchange",token,bytes,15000,1024*1024,dial);
        if(!router.tls||!router.key.isEmpty()||!router.host.equals(route.host)||router.port!=route.port)
            throw new Failure("Неверный адрес обмена");
        String nonce=Discovery.hex(16);
        String path="/exchange-ws?fx="+nonce+"&k="+Discovery.tokId(token)+"&mac="+Discovery.hmac(token,"files-ws\n"+nonce);
        try(Ws w=Ws.open(router,path,null,15000,dial)){
            Router tunnel=new Router(w,route);
            return Http.postStreams(route,"/exchange",token,bytes,1024*1024,tunnel.in,tunnel.out);
        }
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
                Http.Resp r=post(bytes,stop);
                if(r.code==401||r.code==403) throw new Failure("Доступ закрыт. Подключись к ПК заново");
                if(r.code!=200) throw new Failure("Обнови программу на ПК");
                if(r.body.length>0&&r.body[0]==1) return r.body;
                String answer=text(r.body);
                if(answer.equals("busy")) {message="Компьютер занят передачей файлов";continue;}
                if(answer.startsWith("err\t")) throw new Failure(answer.substring(4));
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
    public String send(InputStream in,String name,long size) throws IOException {
        return copy(in,null,name,size);
    }
    public void receive(Entry entry,OutputStream out) throws IOException {
        copy(null,out,entry.name,entry.size);
    }
    private String copy(InputStream in,OutputStream out,String filename,long length) throws IOException {
        boolean send=in!=null;
        if(length<0||length>(32L<<30))throw new Failure("Размер файла неизвестен или больше 32 ГБ");
        String id=Discovery.hex(16);
        MessageDigest hash;
        try {hash=MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
        String field=Base64.getEncoder().encodeToString(filename.getBytes(UTF_8));
        check();
        String header=(send?"send":"get")+"\t"+id+"\t"+field+"\t"+length;
        String start=request(header);
        if(!start.equals("at\t0")) throw new Failure("Не удалось начать передачу");
        boolean complete=false;activeHeader=header;
        try {
            byte[] data=send?new byte[BLOCK]:null;
            long done=0;
            while(done<length){
                check();
                int n=(int)Math.min(BLOCK,length-done);
                if(send){
                    for(int off=0;off<n;){
                        int got=in.read(data,off,n-off);
                        if(got<=0)throw new EOFException();
                        off+=got;
                    }
                    if(!text(call("put\t"+id+"\t"+done,data,n)).equals("at\t"+(done+n)))throw new Failure("Не совпадает размер данных");
                    hash.update(data,0,n);
                }else{
                    byte[] b=call("read\t"+id+"\t"+done,null,0);
                    if(b.length!=n+1||b[0]!=1)throw new Failure("Файл получен не полностью");
                    out.write(b,1,n);hash.update(b,1,n);
                }
                done+=n;
                if(meter!=null) meter.update(done,length);
            }
            check();
            if(send&&in.read()!=-1)throw new Failure("Файл изменился во время передачи");
            StringBuilder digest=new StringBuilder();
            for(byte b:hash.digest())digest.append(Integer.toHexString((b&255)+256).substring(1));
            String ok=request("done\t"+id+"\t"+digest);
            if(!ok.startsWith("done\t")) throw new Failure("Получение не подтверждено");
            complete=true;
            return name(ok.substring(5));
        }finally{
            activeHeader=null;
            if(!complete) try{request("cancel\t"+id);}catch(IOException ignored){}
        }
    }
}
