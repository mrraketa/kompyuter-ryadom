package ru.raketo4ka.ryadom.net;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.cert.Certificate;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;

// На время этого процесса все HTTPS-запросы читают файлы проверяемого выпуска.
public final class Channels {
    static Path folder;
    static String prefix;
    static boolean bad;
    static int requests;
    static class Fixture extends HttpsURLConnection {
        Fixture(URL u) { super(u); }
        public void connect() {}
        public void disconnect() {}
        public boolean usingProxy() { return false; }
        public String getCipherSuite() { return ""; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
        public int getResponseCode() {
            if (getInstanceFollowRedirects() || getRequestProperty("Cookie") != null ||
                    getRequestProperty("Authorization") != null) throw new AssertionError("credentials");
            return 200;
        }
        public long getContentLengthLong() { return -1; }
        public InputStream getInputStream() throws IOException {
            requests++;
            if (url.toString().equals(ReleaseFeed.ROOT+"latest/download/clients.json"))
                return Files.newInputStream(folder.resolve("clients.json"));
            if (!url.toString().equals(prefix + "ryadom.apk")) throw new AssertionError("wrong APK URL");
            byte[] bytes = Files.readAllBytes(folder.resolve("ryadom.apk"));
            if (bad) bytes[1] ^= 1;
            return new ByteArrayInputStream(bytes);
        }
    }
    static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        System.out.println("OK Android "+name);
    }
    public static void main(String[] args) throws Exception {
        folder = Paths.get(args[0]);
        prefix = ReleaseFeed.ROOT + "download/pc-" + args[1]+"/";
        URL.setURLStreamHandlerFactory(protocol -> {
            if (!"https".equals(protocol)) return null;
            return new URLStreamHandler() {
                protected URLConnection openConnection(URL u) { return new Fixture(u); }
            };
        });
        for (String u : new String[]{"http://github.com/", "https://github.com/other/",
                "https://objects.githubusercontent.com:999/a", "https://release-assets.githubusercontent.com.invalid/x"})
            check(!ReleaseFeed.allowed(new URL(u)), "reject redirect");
        Url pc = new Url(false,"127.0.0.1",8796);
        Map<String,Object> info = Api.appInfo(pc,"fixture");
        if (args[2].equals("local")) {
            check(!info.containsKey("release") && requests == 0, "no GitHub in local mode");
            check(Json.num(info,"code",0)==Integer.parseInt(args[3]),"local version");
            return;
        }
        check(requests==1 && Json.num(info,"code",0)==Integer.parseInt(args[3]),"public version");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ReleaseFeed.download(info,out,null);
        check(Arrays.equals(out.toByteArray(),Files.readAllBytes(folder.resolve("ryadom.apk"))),"version-pinned APK and digest");
        bad=true;
        try { ReleaseFeed.download(info,new ByteArrayOutputStream(),null); throw new AssertionError("accepted damaged APK"); }
        catch (IOException expected) { check(expected.getMessage().contains("совпал"),"reject changed APK"); }
    }
}
