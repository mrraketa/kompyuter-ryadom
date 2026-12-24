package ru.raketo4ka.ryadom;

import android.app.Application;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.spec.RSAKeyGenParameterSpec;

import ru.raketo4ka.ryadom.net.VpsProof;

/** Все точки входа приложения используют одно хранилище ключей. */
public final class RyadomApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        VpsProof.useAndroidKeys(RyadomApp::keyFor);
    }

    // Каналы открываются параллельно. Проверка и создание должны идти под одним замком:
    // повторная генерация с тем же именем заменила бы уже зарегистрированный на ПК ключ.
    private static synchronized KeyPair keyFor(String pin) throws GeneralSecurityException, IOException {
        // Срок мог истечь, пока другой канал создавал ключ.
        if (Thread.currentThread().isInterrupted()) throw new IOException();
        String alias = "ryadom.vps.1." + pin;
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(alias)) {
            KeyStore.Entry entry = store.getEntry(alias, null);
            if (!(entry instanceof KeyStore.PrivateKeyEntry)) throw new GeneralSecurityException();
            KeyStore.PrivateKeyEntry key = (KeyStore.PrivateKeyEntry) entry;
            // Закрытая часть остаётся в AndroidKeyStore. Для подписи достаточно ссылки на неё.
            return new KeyPair(key.getCertificate().getPublicKey(), key.getPrivateKey());
        }

        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build());
        return generator.generateKeyPair();
    }
}
