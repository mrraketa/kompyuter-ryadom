package ru.raketo4ka.ryadom.net;

import java.io.IOException;

/** Компьютер не пустил: код неверный, пропуск устарел или слишком много попыток. */
public final class AuthException extends IOException {
    private static final long serialVersionUID = 1L;
    public final boolean locked;

    public AuthException(String msg, boolean locked) {
        super(msg);
        this.locked = locked;
    }
}
