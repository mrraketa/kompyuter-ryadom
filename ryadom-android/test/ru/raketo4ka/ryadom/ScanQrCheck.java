package ru.raketo4ka.ryadom;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import javax.imageio.ImageIO;

public final class ScanQrCheck {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    // Квадрат QR в середине широкого предварительного просмотра, с отступом у строк.
    static String frame(BufferedImage source, int turn) {
        int w = 1280, h = 720, stride = 1344;
        ByteBuffer y = ByteBuffer.allocateDirect(h * stride + 5);
        for (int i=0;i<y.capacity();i++) y.put(i,(byte)235);
        int n = source.getWidth();
        for (int j=0;j<n;j++) for (int i=0;i<n;i++) {
            int x=i, v=j;
            for(int k=0;k<turn;k++) { int t=x; x=n-1-v; v=t; }
            int b=source.getRGB(i,j)&255;
            y.put(5 + ((h-n)/2+v)*stride + (w-n)/2+x,(byte)(20+b*4/5));
        }
        y.position(5);
        return new ScanQr().decode(y,w,h,stride);
    }
    public static void main(String[] args) throws Exception {
        String key = "A".repeat(43);
        String raw = "ryadom://open?u=https%3A%2F%2F192.168.1.9%3A34567%2F%23k%3D"+key;
        String[] link=ScanQr.parse(raw);
        check(link!=null && link[0].endsWith("#k="+key));
        for (String text : new String[]{raw,"http://192.168.1.5:8787/?pin=123456","https://pc.example.org/"}) {
            BitMatrix qr=new QRCodeWriter().encode(text,BarcodeFormat.QR_CODE,412,412);
            BufferedImage pic=new BufferedImage(412,412,BufferedImage.TYPE_INT_RGB);
            for(int y=0;y<412;y++) for(int x=0;x<412;x++) pic.setRGB(x,y,qr.get(x,y)?0:0xffffff);
            for(int i=0;i<4;i++) check(text.equals(frame(pic,i)));
        }
        check(ScanQr.parse("http://192.168.1.5:8787/?pin=123456")[2].equals("123456"));
        for (String bad:new String[]{"WIFI:T:ADB;S:test;;", "otpauth://totp/example", "file:///data", "intent://open",
                "https://pc.example.org/not-a-pc", "https://other@pc.example.org/", "https://127.0.0.1/",
                "ryadom://open?u=https%3A%2F%2Fexample.com%23k%3Dbad", "ryadom://open?u=%zz", "https://pc.example.org/?pin=no"})
            check(ScanQr.parse(bad)==null);
        System.out.println("OK: 3 code types x 4 rotations, stride, pin, public key, rejected unrelated codes");
        if(args.length>0) {
            BufferedImage pic=ImageIO.read(new File(args[0]));
            for(int i=0;i<4;i++) {
                String[] lab=ScanQr.parse(frame(pic,i));
                check(lab!=null && lab[0].contains("#k=") && lab[0].startsWith("https://"));
            }
            System.out.println("OK: actual wizard QR x 4 rotations");
        }
    }
}
