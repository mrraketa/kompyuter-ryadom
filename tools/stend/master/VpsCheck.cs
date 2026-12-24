// Проверка реального VPS в мастере ПК. В этой конфигурации точкой входа служит
// MasterWindow, не Program. Не запускает сервер ПК, мастер установки и SSH_ASKPASS.
using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

partial class MasterWindow
{
    // Точный фильтр двух локальных TCP-портов. Без sudo, вывода чужих данных и
    // загрузки файлов на VPS. Не считать обычный код выхода 0 подтверждением.
    internal const string PortCheck =
        "a=$(ss -H -ltn 'sport = :443') || exit 80; " +
        "b=$(ss -H -ltn 'sport = :8443') || exit 80; " +
        "r=84; [ -z \"$a\" ] || r=$((r+1)); [ -z \"$b\" ] || r=$((r+2)); exit $r";

    internal static ProcessStartInfo CheckCommand(string ip, string user, string port)
    {
        IPAddress address;
        int n;
        if (!IPAddress.TryParse(ip, out address) || address.AddressFamily != System.Net.Sockets.AddressFamily.InterNetwork ||
            address.ToString() != ip || IPAddress.IsLoopback(address) || address.GetAddressBytes()[0] == 0 ||
            address.GetAddressBytes()[0] >= 224)
            throw new ArgumentException("Сверь IPv4 с панелью хостера. Имя пользователя укажи отдельно.");
        if (!Regex.IsMatch(user, @"\A[a-zA-Z_][a-zA-Z0-9_.-]{0,31}\z"))
            throw new ArgumentException("Укажи только имя пользователя VPS из панели хостера.");
        if (!Regex.IsMatch(port, @"\A[0-9]{1,5}\z") || !int.TryParse(port, out n) || n < 1 || n > 65535)
            throw new ArgumentException("Порт SSH должен быть числом от 1 до 65535.");
        // Один сеанс. Подтверждение отпечатка и пароль обрабатывает исключительно
        // консоль системного OpenSSH. Не использовать агент, файлы ключей или конфиг.
        var p = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, @"OpenSSH\ssh.exe"),
            "-F none -T -o StrictHostKeyChecking=ask -o UpdateHostKeys=no " +
            "-o ClearAllForwardings=yes -o ForwardAgent=no -o ForwardX11=no " +
            "-o PreferredAuthentications=password -o PubkeyAuthentication=no -o NumberOfPasswordPrompts=1 " +
            "-o ConnectionAttempts=1 -o ConnectTimeout=12 -p " + n + " -l " + user + " " + ip +
            " \"" + PortCheck.Replace("\"", "\\\"") + "\"");
        p.UseShellExecute = false;
        p.CreateNoWindow = false;
        p.WorkingDirectory = Environment.SystemDirectory;
        p.EnvironmentVariables.Remove("SSH_ASKPASS");
        p.EnvironmentVariables.Remove("SSH_AUTH_SOCK");
        p.EnvironmentVariables["SSH_ASKPASS_REQUIRE"] = "never";
        return p;
    }

    TextBox checkUser, checkPort;
    TextBlock checkNote, check443, check8443;
    Process checkProcess;
    readonly Stopwatch checkClock = new Stopwatch();
    // Консоль принадлежит мастеру, поэтому строка ошибки остаётся видна после
    // выхода SSH. Стандартный ввод/вывод SSH не перенаправляем и не читаем.
    [DllImport("kernel32.dll")] static extern bool AllocConsole();
    [DllImport("kernel32.dll")] static extern bool FreeConsole();
    [DllImport("kernel32.dll", CharSet=CharSet.Unicode)] static extern bool SetConsoleTitle(string text);
    bool ownConsole;

    void OpenTerminal()
    {
        CloseTerminal();
        if (!AllocConsole()) throw new ArgumentException("Не удалось открыть консоль. Открой мастер обычным запуском из папки.");
        ownConsole = true;
        SetConsoleTitle("Компьютер рядом · Вход через Windows OpenSSH");
    }

    void CloseTerminal()
    {
        if (ownConsole) { FreeConsole(); ownConsole = false; }
    }

    internal static bool KeepTerminal(int rc)
    {
        return rc != -1 && (rc < 84 || rc > 87);
    }

    [STAThread]
    static int Main(string[] args)
    {
        var app = new Application();
        T.Init();
        var w = new MasterWindow(args.Length == 1 ? args[0] : "");
        w.ShowActivated = false;
        return app.Run(w);
    }

    static TextBox CheckField(StackPanel parent, string caption, string initial, int limit)
    {
        var title = UI.Tx(caption, T.Cap, T.SubText, true);
        title.Margin = new Thickness(0, 13, 0, 0);
        parent.Children.Add(title);
        var box = new TextBox { MaxLength = limit, Text = initial };
        System.Windows.Automation.AutomationProperties.SetName(box, caption);
        TextBlock hint;
        parent.Children.Add(Field(box, "", out hint));
        return box;
    }

    internal MasterWindow(string address)
    {
        UI.Setup(this, "Компьютер рядом · Свой сервер", 882, 540);
        ResizeMode = ResizeMode.CanMinimize;
        var root = new Grid { Background = T.Bg };
        root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(410) });
        root.ColumnDefinitions.Add(new ColumnDefinition());
        var left = new StackPanel { Margin = new Thickness(28, 26, 28, 20) };
        root.Children.Add(new Border { Background = T.Card, Child = FitPanel(left) });
        left.Children.Add(UI.Tx("Проверка VPS", T.Title, T.Text, true));
        var sub = Wrap("Проверим два порта. Программы, настройки сети и способ входа останутся как есть.", T.Body, T.SubText, false);
        sub.Margin = new Thickness(0, 9, 0, 5);
        left.Children.Add(sub);
        ipBox = CheckField(left, "IPv4 сервера", address, 15);
        checkUser = CheckField(left, "Имя пользователя VPS", "root", 32);
        checkPort = CheckField(left, "Порт SSH", "22", 5);
        goBtn = NavBtn("Проверить без установки", true, CheckNow);
        goBtn.Margin = new Thickness(0, 20, 0, 0);
        left.Children.Add(goBtn);
        var note = Note("Входи с разрешения владельца. В локальный отчёт попадёт только итог проверки без адреса и данных входа.");
        note.Margin = new Thickness(0, 12, 0, 0);
        left.Children.Add(note);

        var right = new StackPanel { Margin = new Thickness(26, 28, 26, 18) };
        var sc = FitPanel(right);
        Grid.SetColumn(sc, 1); root.Children.Add(sc);
        right.Children.Add(UI.Tx("Вход через Windows OpenSSH", T.Large, T.Text, true));
        var help = Wrap("1. Сверь адрес и имя пользователя в панели хостера. Нажми «Проверить без установки».\n\n" +
            "2. Если откроется вопрос с отпечатком SHA256, сверь его с владельцем. При совпадении введи yes и нажми Enter. Если сверить не можешь, закрой окно.\n\n" +
            "3. Когда появится password, введи пароль VPS и нажми Enter. При вводе символы не видны.", T.Body, T.SubText, false);
        help.LineHeight = 19;
        help.Margin = new Thickness(0, 12, 0, 20);
        right.Children.Add(help);
        var panel = new StackPanel();
        panel.Children.Add(UI.Tx("Результат проверки", T.Large, T.Text, true));
        check443 = Wrap("", T.Body, T.Text, false);
        check8443 = Wrap("", T.Body, T.Text, false);
        check443.Margin = new Thickness(0, 12, 0, 5);
        checkNote = Wrap("", T.Body, T.SubText, false);
        checkNote.Margin = new Thickness(0, 12, 0, 0);
        panel.Children.Add(check443); panel.Children.Add(check8443); panel.Children.Add(checkNote);
        right.Children.Add(Paper(panel, new Thickness(18, 16, 18, 16)));
        Content = root;
        tmr = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(300) };
        tmr.Tick += delegate { MonitorCheck(); };
        foreach (var field in new[] { ipBox, checkUser, checkPort })
            field.TextChanged += delegate { ResetCheck(); };
        KeyDown += delegate(object s, KeyEventArgs e) { if (e.Key == Key.Escape) Close(); };
        Closed += delegate { if (checkProcess != null) RecordCheck(-1); StopCheck(); CloseTerminal(); };
        ResetCheck();
    }

    void ResetCheck()
    {
        check443.Text = "TCP 443 · для телефона и ноутбука";
        check8443.Text = "TCP 8443 · для домашнего ПК";
        checkNote.Foreground = T.SubText;
        checkNote.Text = "Подготовь пароль VPS до нажатия кнопки. Сервер может ограничивать время на вход.";
    }

    void SetCheckBusy(bool on)
    {
        goBtn.SetText(on ? "Остановить проверку" : "Проверить без установки");
        ipBox.IsEnabled = checkUser.IsEnabled = checkPort.IsEnabled = !on;
    }

    void CheckNow()
    {
        if (checkProcess != null) { StopCheck(); CloseTerminal(); checkNote.Text = "Проверка остановлена."; RecordCheck(-1); return; }
        ResetCheck();
        try
        {
            using (WindowsIdentity id = WindowsIdentity.GetCurrent())
                if (id.IsSystem || new WindowsPrincipal(id).IsInRole(WindowsBuiltInRole.Administrator))
                    throw new ArgumentException("Открой проверку от обычного пользователя Windows.");
            var info = CheckCommand(ipBox.Text.Trim(), checkUser.Text.Trim(), checkPort.Text.Trim());
            if (!File.Exists(info.FileName)) throw new ArgumentException("В Windows нет клиента OpenSSH.");
            OpenTerminal();
            checkProcess = Process.Start(info);
            if (checkProcess == null) throw new InvalidOperationException();
            checkClock.Restart();
            RecordCheck(-2);
            SetCheckBusy(true);
            checkNote.Text = "Жду ответа OpenSSH. Если ключ уже знаком, окно сразу попросит пароль.";
            tmr.Start();
        }
        catch (ArgumentException ex) { StopCheck(); CloseTerminal(); checkNote.Text = ex.Message; checkNote.Foreground = T.Err; }
        catch { StopCheck(); CloseTerminal(); checkNote.Text = "Windows не удалось открыть OpenSSH."; checkNote.Foreground = T.Err; }
    }

    void StopCheck()
    {
        tmr.Stop();
        if (checkProcess == null) return;
        try { if (!checkProcess.HasExited) checkProcess.Kill(); } catch { }
        checkProcess.Dispose(); checkProcess = null;
        SetCheckBusy(false);
    }

    void MonitorCheck()
    {
        if (checkProcess == null) return;
        int rc = -1;
        try
        {
            if (checkProcess.HasExited) rc = checkProcess.ExitCode;
            else if (checkClock.Elapsed.TotalMinutes < 3)
            {
                if (checkClock.Elapsed.TotalSeconds >= 90)
                    checkNote.Text = "Сервер может закрыть соединение. Если ещё сверяешь ключ, закончи сверку перед повторным входом.";
                return;
            }
        }
        catch { }
        StopCheck();
        if (KeepTerminal(rc))
            SetConsoleTitle("Проверка завершена · Текст ошибки OpenSSH · Закрой мастер после проверки");
        else CloseTerminal();
        ShowPortCheck(rc, checkClock.Elapsed.TotalSeconds);
        RecordCheck(rc);
    }

    static void RecordCheck(int rc)
    {
        string result = rc == -2 ? "waiting" : rc == -1 ? "stopped" : rc == 80 ? "unavailable" :
            rc >= 84 && rc <= 87 ? "443=" + (((rc-84) & 1) == 1 ? "busy" : "no-listener") +
            " 8443=" + (((rc-84) & 2) == 2 ? "busy" : "no-listener") : "no-result";
        try { File.WriteAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "vps-check.status"), result); }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    internal void ShowPortCheck(int rc, double elapsedSeconds = 0)
    {
        ResetCheck();
        if (rc < 84 || rc > 87)
        {
            checkNote.Foreground = T.Err;
            checkNote.Text = rc == 80 ? "Не удалось проверить порты на VPS. Установка не запускалась."
                : rc == -1 ? "Мастер не дождался ответа за три минуты и закрыл подключение."
                : rc == 255 && elapsedSeconds >= 120 ? "Возможно, истекло время входа. Если окно закрылось сразу после yes, повтори проверку. Знакомый ключ подтверждать заново не нужно."
                : "Проверка завершилась без результата. Посмотри последнюю строку в окне OpenSSH. Пароль повторно не вводи.";
            return;
        }
        int mask = rc - 84;
        check443.Text = "TCP 443 · " + ((mask & 1) == 1 ? "занят" : "не прослушивается");
        check8443.Text = "TCP 8443 · " + ((mask & 2) == 2 ? "занят" : "не прослушивается");
        checkNote.Text = mask == 0
            ? "Система не показала занятых портов из этих двух. На VPS могут работать другие службы. Обычный установщик здесь применять нельзя."
            : "Есть конфликт портов. Оставь программы владельца как есть. Обычный установщик здесь применять нельзя.";
    }
}
