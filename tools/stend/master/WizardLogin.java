import java.io.BufferedReader;
import java.io.InputStreamReader;
import ru.raketo4ka.ryadom.net.AuthException;
import java.nio.file.Path;
import java.nio.file.Files;
import ru.raketo4ka.ryadom.net.Api;
import ru.raketo4ka.ryadom.net.Pc;
import ru.raketo4ka.ryadom.net.VpsProof;

/** Только для локального стенда проверки мастера. */
public class WizardLogin {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of("").toRealPath();
        if (!dir.getFileName().toString().startsWith("wizard-") ||
                !dir.getParent().getFileName().toString().equals("ryadom-stend")) throw new IllegalArgumentException();
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        String key = input.readLine();
        if (!key.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException();
        String address = "127.0.0.1:9443";
        if (args.length==1 && !args[0].equals("--pin")) {
            String[] parts=args[0].split(":");
            if (parts.length!=2 || !parts[0].matches("[0-9.]+") || !parts[1].matches("[0-9]{1,5}"))
                throw new IllegalArgumentException();
            java.net.InetAddress host=java.net.InetAddress.getByName(parts[0]);
            if (!host.isSiteLocalAddress() || java.net.NetworkInterface.getByInetAddress(host)==null)
                throw new IllegalArgumentException();
            address=args[0];
            // Тестовый клиент для собственного адреса ПК. Обычный поставщик
            // ключей приложения, одна пара на сеанс, только для указанного ПК.
            java.security.KeyPairGenerator generator=java.security.KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            java.security.KeyPair client=generator.generateKeyPair();
            VpsProof.useAndroidKeys(pin->{
                if(!key.equals(pin)) throw new java.security.GeneralSecurityException();
                return client;
            });
        }
        String url = "https://"+address+"/#k=" + key;
        Api.LoginTarget chosen = Api.findLogin(Pc.addresses("", url, "", false));
        boolean pin = args.length==1 && "--pin".equals(args[0]);
        if (args.length==1 && !pin && !chosen.info.training) throw new IllegalStateException("Нет метки учебного VPS");
        if (chosen.info.home || chosen.info.totp()==pin || chosen.info.password()) throw new IllegalStateException();
        String code = pin ? Files.readAllLines(dir.resolve("txt/pin.txt")).get(0).trim().replace("\uFEFF", "") : input.readLine();
        if (code == null || !code.matches("[0-9]{6}")) throw new IllegalStateException();
        String token = Api.login(chosen.url, code, "Android fixture", null);
        if (!Api.stat(chosen.url, token).containsKey("clients")) throw new IllegalStateException();
        if (!pin) try {
            Api.login(chosen.url, code, "Android fixture", null);
            throw new IllegalStateException("Повторный вход по использованному коду");
        } catch (AuthException expected) {
            if (!expected.getMessage().contains("уже использован")) throw expected;
        }
        System.out.println("accepted");
    }
}
