package ru.raketo4ka.ryadom.net;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Журнал шагов телефона (Т-6; правило владельца — «всегда вести журнал»): запуск, поиск,
 * вход, каналы связи и их обрывы с причиной, сторож картинки, кабель, декодер, качество,
 * обновление, падения. Файл zhurnal.txt в папке приложения (getFilesDir); перевалил за
 * 1 МБ — уходит в zhurnal.old.txt (прежний старый стирается), так что вместе не больше
 * двух мегабайт. Ошибка записи программу не роняет — строка просто пропадает.
 *
 * Секретов сюда не пишем: ни кодов, ни пропусков, ни ключей кабеля. Каждая строка ещё
 * проходит через clean() — значения t=, k=, pin=, token= и заголовка Cookie вырезаются —
 * на случай, если текст чужой ошибки их всё же принесёт.
 *
 * Без android.*: пакет net проверяется на настольной Java (KlientCheck). Папку ставит
 * приложение (ZhurnalApp.init); пока её нет — запись молча пропускается.
 */
public final class Zhurnal {
    private Zhurnal() { }

    public static final String FILE = "zhurnal.txt", OLD = "zhurnal.old.txt";
    /** До какого размера растёт файл, прежде чем уйти в .old. Проверка ставит меньше. */
    public static volatile long max = 1L << 20;
    /** Частое событие (often) — не чаще раза в минуту на ключ, пропущенные считаются. */
    public static final long OFTEN_MS = 60_000;

    private static volatile File dir;
    private static final Object lk = new Object();
    private static final SimpleDateFormat TS = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
    // Ключ частого события → {когда записали, сколько пропустили с тех пор}.
    private static final Map<String, long[]> seen = new HashMap<>();

    private static final Pattern COOKIE = Pattern.compile("(?i)(\\b(?:cookie|set-cookie|authorization|proxy-authorization):[ \\t]*)[^\\r\\n]*");
    private static final Pattern PARAM = Pattern.compile("(?i)(^|[?#&;,\\s])(t|k|pin|code|token|key|pass|p|password|once|access_token|refresh_token|secret)=[^&\\s;,\"'<>]*");

    /** Куда писать (getFilesDir приложения). null — никуда. */
    public static void open(File d) { dir = d; }

    public static File dir() { return dir; }

    public static void w(String s) { write(s, null); }

    /** Сбой с трассой. */
    public static void w(String s, Throwable e) { write(s, e); }

    /**
     * Частое событие: первое пишется сразу, следующие с тем же ключом — не чаще раза в
     * минуту, с числом пропущенных («и ещё N»). Ключ — что за событие, без меняющихся
     * мелочей (номер порта, миллисекунды), иначе ограничение не сработает.
     */
    public static void often(String key, String s) { often(key, s, null, System.currentTimeMillis()); }

    public static void often(String key, String s, Throwable e) { often(key, s, e, System.currentTimeMillis()); }

    /** now — для проверки на настольной Java: свои часы. */
    public static void often(String key, String s, Throwable e, long now) {
        long skipped;
        synchronized (seen) {
            long[] v = seen.get(key);
            if (v != null && now - v[0] < OFTEN_MS) {
                v[1]++;
                return;
            }
            skipped = v == null ? 0 : v[1];
            if (seen.size() > 300) seen.values().removeIf(x -> now - x[0] >= OFTEN_MS);
            seen.put(key, new long[] { now, 0 });
        }
        write(skipped > 0 ? s + " (и ещё " + skipped + " таких с прошлой записи)" : s, e);
    }

    private static void write(String s, Throwable e) {
        File d = dir;
        if (d == null) return;
        try {
            StringBuilder b = new StringBuilder();
            synchronized (TS) { b.append(TS.format(new Date())); }
            b.append(' ').append(s);
            if (e != null) {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                b.append('\n').append(sw.toString().trim());
            }
            byte[] bytes = (clean(b.toString()) + "\n").getBytes(StandardCharsets.UTF_8);
            synchronized (lk) {
                File f = new File(d, FILE);
                if (f.length() + bytes.length > max) {
                    File o = new File(d, OLD);
                    if (o.exists() && !o.delete()) return;
                    if (!f.renameTo(o) && !f.delete()) return;
                }
                try (FileOutputStream out = new FileOutputStream(f, true)) { out.write(bytes); }
            }
        } catch (IOException | RuntimeException ignored) {
            // Журнал — не повод уронить программу.
        }
    }

    /** Вырезать значения пропусков, кодов и ключей: «t=abc» → «t=…», «Cookie: t=abc» → «Cookie: …». */
    public static String clean(String s) {
        if (s == null) return "null";
        s = COOKIE.matcher(s).replaceAll("$1…");
        return PARAM.matcher(s).replaceAll("$1$2=…");
    }

    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)\\b(?:https?|wss?|ryadom|socks5)://[^\\s<>\"»]+"
            + "|\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b(?::\\d{1,5})?"
            + "|\\[[0-9a-f:.%]+:[0-9a-f:.%]+\\](?::\\d{1,5})?"
            + "|(?<![\\w.+%-])[\\w.+%-]+@[\\w.-]+\\.[a-z]{2,}\\b"
            + "|«[^»\\r\\n]*»");
    private static final Pattern EXPORT = Pattern.compile("report-[a-f0-9]{32}\\.txt");

    /** Видимый фрагмент — единственный источник содержимого вложения. */
    public static String preview() {
        return PRIVATE.matcher(clean(text(60_000))).replaceAll("…");
    }

    public static boolean exportName(String name) {
        return name != null && EXPORT.matcher(name).matches();
    }

    public static boolean recent(File file) {
        long age = System.currentTimeMillis() - file.lastModified();
        return age >= 0 && age < 86_400_000L;
    }

    public static File snapshot(File cache, String shown) throws IOException {
        File[] old = cache.listFiles();
        if (old != null) for (File f : old) {
            if (exportName(f.getName()) && !recent(f)) f.delete();
        }
        File f = new File(cache, "report-" + java.util.UUID.randomUUID().toString().replace("-", "") + ".txt");
        if (!f.createNewFile()) throw new IOException();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(shown.getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            f.delete();
            throw e;
        }
        return f;
    }

    /** Старый и текущий файл подряд, не длиннее maxChars с конца (с целой строки). */
    public static String text(int maxChars) {
        File d = dir;
        if (d == null) return "";
        StringBuilder b = new StringBuilder();
        synchronized (lk) {
            for (String n : new String[] { OLD, FILE }) {
                File f = new File(d, n);
                if (!f.exists()) continue;
                try { b.append(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)); }
                catch (IOException | RuntimeException ignored) { }
            }
        }
        if (b.length() <= maxChars) return b.toString();
        int from = b.length() - maxChars;
        if (from <= 0 || b.charAt(from - 1) == '\n') return b.substring(from);
        int nl = b.indexOf("\n", from);
        return nl < 0 ? "" : b.substring(nl + 1);
    }
}
