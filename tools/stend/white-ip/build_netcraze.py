"""Локальный стенд. Только интерфейс белого IP и логика Home из app.cs, без хоста удалённого доступа."""
from pathlib import Path
import argparse
import os
import re
import subprocess
import tempfile

here = Path(__file__).resolve().parent
project = here.parents[2]
fw = Path(os.environ["WINDIR"]) / "Microsoft.NET/Framework64/v4.0.30319"


def block(src, marker):
    # В app.cs закрывающая скобка верхнего уровня всегда без отступа.
    start = src.index(marker + "\n{")
    return src[start:src.index("\n}", start) + 2] + "\n"


def once(src, before, after):
    if src.count(before) != 1:
        raise ValueError("Изменился исходник, проверь связку со стендом: " + before[:75])
    return src.replace(before, after)


def source():
    src = (project/"app.cs").read_text(encoding="utf-8-sig")
    base = src[:src.index("// Имя, которое показывает Windows")]
    base += "".join(block(src, name) for name in (
        "static class T", "static class Native", "class Btn : Border", "static class UI",
        "static class WhiteIpAddress"))
    # Обычный живой мастер. Учебные действия вместо реального входа, VPS и внешнего телефона.
    w = block(src, "class WhiteIpWindow : Window")
    w = w[:w.index("    public static void Open(")] + w[w.index("    WhiteIpWindow(bool forShot"):]
    w = once(w, "class WhiteIpWindow", "partial class WhiteIpWindow")
    w = once(w, 'UI.Setup(this, "Белый IP — доступ из дороги"', 'UI.Setup(this, "Компьютер рядом    •    Белый IP    /    Практика"')
    a = w.index('        router = NavBtn(')
    b = w.index('        bar.Children.Add(back);', a)
    w = w[:a] + '        router = RouterButton();\n        bar.Children.Add(router);\n' + w[b:]
    a = w.index('        router.ToolTip = ')
    w = w[:a] + w[w.index('        next.SetEnabled(', a):]
    w = once(w, '        if (step == Steps || step == ReadyAddress) Close();', '        if (step == Steps) Finish();')
    w = once(w, 'next.SetText(n == ReadyAddress || n == Steps ? "Готово" : "Дальше");',
             'next.SetText(n == 1 ? "Начать" : n == Steps ? "Проверить" : "Дальше");')
    w = w[:w.index("    enum Brand")] + w[w.index("    bool addressSaved;"):]
    w = once(w, "        next.SetEnabled((n != 7 && n != ReadyAddress) || addressSaved);", "        UpdateNavigation();")
    a = w.index("    Btn ServerButton()")
    w = w[:a] + w[w.index("    void Go(", a):]
    # В учебной панели шаги следуют за реальными действиями пользователя.
    a = w.index("            case 1:")
    b = w.index("            case 7:", a)
    w = w[:a] + """            case 1:
                title = "Белый IP с Netcraze";
                what = "Нажми «Начать». На каждом шаге кнопка «Роутер» откроет нужный раздел учебной панели.";
                note = "Все изменения останутся в этом упражнении. Настоящий роутер и телефон не понадобятся.";
                result = "В конце проверим, что запрос по учебному адресу дошёл до HOME-PC.";
                example = Examples(Way("имитация", "белый IPv4", "HOME-PC"),
                    Fact(IcServer, "Учебная сеть", "Будем настраивать веб-приложение в CrazeDNS и проверим связь с компьютером."));
                break;
            case 2: case 3: case 4: case 6:
                TrainingGuide(n, out title, out what, out note, out result, out example);
                break;
            case 5:
                TrainingLogin(out title, out what, out note, out result, out example);
                break;
""" + w[b:]
    a = w.index("            case Steps:")
    b = w.index("            default:", a)
    w = w[:a] + """            case Steps:
                TrainingPhone(out title, out what, out note, out result, out example);
                break;
""" + w[b:]
    a = w.index('                what = ', w.index("            case 7:"))
    b = w.index('                if (addressPanel == null)', a)
    w = w[:a] + """                what = "В Netcraze нажми «Копировать адрес». Вставь ссылку в поле справа и нажми «Проверить».";
                note = "Если увидишь ошибку, нажми «Роутер», исправь указанные настройки и снова нажми «Проверить».";
                result = "Когда ПК ответит, нажми «Сохранить». Дождись сообщения «Адрес сохранён» и нажми «Дальше».";
""" + w[b:]
    base = once(base, 'Вставь ссылку на приложение с https:// без кода входа. Снаружи используется порт 443.',
                'Ссылка на веб-приложение начинается с https:// и заканчивается на .test/.')
    base = once(base, "Проверка не меняет адрес. Сохранение заменит прежний адрес в программе.",
                "Вставь адрес с окончанием .test из учебного роутера. Сохранение действует до конца занятия.")
    base = once(base, "Адрес сохранён. Теперь можно проверить вход через мобильную сеть.",
                "Адрес сохранён в стенде. Нажми «Дальше», чтобы проверить связь.")
    base = once(base, "Вводи только адрес своего роутера. Для проверки отправляется одна случайная метка без пароля и кода.",
                "Метка проходит только внутри этого компьютера. Не вводи личные данные.")
    # Сбросить подтверждение при изменении поля или учебного маршрута.
    w = once(w, "WhiteIpAddress.Panel(shot, AddressSaved)", "WhiteIpAddress.Panel(shot, AddressSaved, out routeChanged)")
    base = once(base, "Panel(bool shot, Action<bool> saved)", "Panel(bool shot, Action<bool> saved, out Action changed)")
    base = once(base, "        box.Children.Add(state);", """        box.Children.Add(state);
        changed = delegate {
            saved(false);
            save.SetEnabled(false); test.SetPrimary(true);
            string issue = RouterLab.Read().Validate(field.Text);
            state.Foreground = issue == "" ? T.SubText : T.Err;
            state.Text = issue == "" ? "Настройки изменились. Снова нажми «Проверить»." : issue;
        };""")
    # Учебный порт берём из объявления Srv.Port. Сам стенд слушает только случайные порты петли.
    port = re.search(r"public static int Port = (\d+);", block(src, "static class Srv"))[1]
    base += "static class TrainingPC { public const int Port = " + port + "; }\n"
    home = block(src, "static class Home")
    home = home[:home.index("    static Thread th;")] + home[home.index("    static string File_ "):home.index("    public static void Start()")] + "    public static void Start() { }\n}\n"
    i, j = home.index("    static bool PublicV4("), home.index("    static string DiskAddress()")
    home = home[:i] + home[j:]
    home = once(home, 'last == "test" || ', '')
    home = once(home, 'string issue = Visit(url, n);', 'string issue = RouterLab.Probe(url, n);')
    home = once(home, 'verified = "";\n            try',
                'verified = "";\n            if (!RouterLab.StillValid(url)) return "Настройки изменились. Проверь адрес заново.";\n            try')
    code = base + w + "\nnamespace PhoneCast {\nusing Crypto = System.Security.Cryptography;\nusing System.Threading;\nusing System.Net;\n" + home + "\n}\n"
    for forbidden in ("Dns.", "WebRequest", "TcpClient", "Process.Start", "Chasti.Open", "Srv.Start", "GateWindow", "MasterWindow.Open", "Program.Shot"):
        if forbidden in code:
            raise ValueError(forbidden)
    return code


def build(out):
    out.mkdir(parents=True, exist_ok=True)
    refs = ('System', 'System.Core', 'System.Xaml', 'WPF/PresentationFramework',
            'WPF/PresentationCore', 'WPF/WindowsBase', 'System.Drawing')
    with tempfile.TemporaryDirectory(prefix="ryadom-nc-") as name:
        src = Path(name)/"Wizard.cs"
        src.write_text(source(), encoding="utf-8-sig")
        cmd = [fw/"csc.exe", "/nologo", "/codepage:65001", "/platform:x64", "/optimize+",
               "/main:Lab", f"/win32icon:{project/'app.ico'}",
               *(f"/r:{fw/(ref+'.dll')}" for ref in refs)]
        sources = [src, here/"RouterLab.cs", here/"Netcraze.cs", here/"RouterWindow.cs"]
        check = Path(name)/"Check.exe"
        subprocess.run(cmd+['/target:exe',f'/out:{check}']+sources, check=True)
        subprocess.run([check,'--check'],cwd=name,check=True,timeout=35)
        exe = out / "Белый IP — Netcraze.exe"
        subprocess.run(cmd+['/target:winexe', f'/out:{exe}']+sources, check=True)
        subprocess.run([exe,'--check'],cwd=name,check=True,timeout=35)
        print(exe)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("out", type=Path, nargs="?",default=project/"_workspace"/"netcraze")
    build(p.parse_args().out.resolve())
