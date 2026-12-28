package ru.raketo4ka.ryadom.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAKeyGenParameterSpec;
import java.util.HashMap;
import java.util.Map;
import javax.net.ssl.SSLSocket;

/** Подтверждение приложения для ПК 19. Вызывается только после проверки ключа ПК в TLS. */
public final class VpsProof {
    private VpsProof() { }

    public interface Keys {
        KeyPair forPc(String pin) throws GeneralSecurityException, IOException;
    }

    private static volatile Keys androidKeys;

    public static void useAndroidKeys(Keys keys) {
        if (keys == null) throw new IllegalArgumentException();
        androidKeys = keys;
    }

    static void send(SSLSocket socket, String pin, long deadline) throws IOException {
        send(socket,pin,deadline,socket.getInputStream(),socket.getOutputStream());
    }
    static void send(java.net.Socket socket,String pin,long deadline,InputStream in,OutputStream out) throws IOException {
        Keys keys = androidKeys;
        if (keys == null) {
            if (!localTest(socket)) throw new IOException("Ключ приложения недоступен");
            keys = TestKeys::forPc;
        }
        Net.timeLeft(deadline);
        out.write(new byte[] { 0, 82, 89, 65, 80, 80, 49, 10 });
        out.flush();

        // Не забираем из TLS ни одного байта следующего ответа. Срок общий для всех частей.
        byte[] challenge = new byte[32];
        for (int pos = 0; pos < challenge.length; ) {
            socket.setSoTimeout(Net.timeLeft(deadline));
            int n = in.read(challenge, pos, challenge.length - pos);
            if (n <= 0) throw new IOException("Компьютер прервал проверку приложения");
            pos += n;
        }
        Net.timeLeft(deadline);
        byte[] proof;
        try {
            proof = sign(keys.forPc(pin), pin, challenge);
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            // Ошибка хранилища может содержать имя ключа. Не передаём её в журнал.
            throw new IOException("Не удалось подписать ответ ключом приложения");
        }
        Net.timeLeft(deadline);
        out.write(proof);
        out.flush();
        // Подтверждения от ПК нет. Следующая запись в этот же поток — HTTP или WebSocket.
    }

    private static byte[] sign(KeyPair pair, String pin, byte[] challenge) throws GeneralSecurityException {
        RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();
        if (publicKey.getModulus().bitLength() != 2048
                || !RSAKeyGenParameterSpec.F4.equals(publicKey.getPublicExponent()))
            throw new GeneralSecurityException();

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(pair.getPrivate());
        signer.update(("Ryadom/VPS/1\n" + pin + "\n").getBytes(StandardCharsets.US_ASCII));
        signer.update(challenge);
        byte[] signature = signer.sign();
        // BigInteger добавляет к положительному 2048-битному модулю нулевой байт знака.
        byte[] modulus = publicKey.getModulus().toByteArray();
        if (modulus.length != 257 || modulus[0] != 0 || signature.length != 256)
            throw new GeneralSecurityException();
        byte[] proof = new byte[512];
        System.arraycopy(modulus, 1, proof, 0, 256);
        System.arraycopy(signature, 0, proof, 256, 256);
        return proof;
    }

    // Только обычная JVM и фактический адрес соединения на петле. Даже до запуска
    // Application на Android отсутствие поставщика ключей должно приводить к отказу.
    private static boolean localTest(java.net.Socket socket) {
        if (!Boolean.getBoolean("ryadom.test.ephemeral")
                || !socket.getInetAddress().isLoopbackAddress() || !socket.getLocalAddress().isLoopbackAddress()
                || "Dalvik".equals(System.getProperty("java.vm.name"))) return false;
        try {
            Class.forName("android.os.Build", false, null);
            return false;
        } catch (ClassNotFoundException ordinaryJvm) {
            return true;
        }
    }

    private static final class TestKeys {
        private static final Map<String, KeyPair> pairs = new HashMap<>();

        static synchronized KeyPair forPc(String pin) throws GeneralSecurityException {
            if (Thread.currentThread().isInterrupted()) throw new GeneralSecurityException();
            KeyPair pair = pairs.get(pin);
            if (pair == null) {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4));
                pair = generator.generateKeyPair();
                pairs.put(pin, pair);
            }
            return pair;
        }
    }
}
