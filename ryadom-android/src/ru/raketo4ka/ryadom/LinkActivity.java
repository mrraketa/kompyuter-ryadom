package ru.raketo4ka.ryadom;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Ссылка ryadom://open со страницы компьютера или из «am start» — сюда, а не прямо в список (Т-15).
 * Список раньше был singleTask: тогда и нажатие на значок приложения закрывало открытый
 * просмотр — вместо картинки список, приближение и панели потеряны. Теперь список
 * singleTop (значок просто возвращает задачу как была), а ссылку этот переходник отдаёт
 * списку в его задаче с CLEAR_TOP: открытый просмотр закрывается, как и раньше при ссылке, —
 * новое подключение не ложится вторым просмотром поверх старого. Сам ничего не показывает.
 */
public final class LinkActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent in = getIntent();
        if (in != null && in.getData() != null) {
            Intent i = new Intent(this, MainActivity.class);
            i.setAction(Intent.ACTION_VIEW);
            i.setData(in.getData());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            try { startActivity(i); } catch (RuntimeException ignored) { }
        }
        finish();
    }
}
