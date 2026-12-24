package ru.raketo4ka.ryadom.net;

import java.io.IOException;

/**
 * Адрес своего сервера несёт отпечаток ключа ПК (#k= из QR), а ответил ключ с другим
 * отпечатком: на том конце не этот компьютер (подмена на сервере или по дороге) или ПК
 * переустановили и ключ у него новый. Соединение закрыто ещё в рукопожатии TLS — ни пропуск,
 * ни код, ни один байт запроса туда не ушли (Net.pinned). Текст — для человека как есть.
 */
public final class KeyMismatchException extends IOException {
    private static final long serialVersionUID = 1L;

    public static final String TEXT = "Ключ компьютера не совпал — это не твой компьютер или его переустановили. Отсканируй QR заново";

    /** Отпечаток, который прислал тот конец (для журнала; пусто — сертификат не разобрался). */
    public final String got;

    public KeyMismatchException(String got) {
        super(TEXT);
        this.got = got == null ? "" : got;
    }

    /** Эта ошибка или её причина — несовпадение ключа. */
    public static boolean in(Throwable e) {
        for (Throwable x = e; x != null; x = x.getCause()) if (x instanceof KeyMismatchException) return true;
        return false;
    }
}
