// Установщик работает с правами вошедшего пользователя. Точка входа
// отдельная от Program.Main. Аргументы командной строки режим не меняют.
using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using PhoneCast;

internal static class SetupFiles
{
    internal static readonly string[] Clients = { "ryadom.apk", "ryadom.json", "ryadom-pc.exe",
        "ryadom-pc.exe.man", "ryadom-pc.exe.sig", "ryadom-pc.json" };

    static void Extract(string resource, string path)
    {
        using (var input = typeof(SetupFiles).Assembly.GetManifestResourceStream(resource))
        {
            if (input == null) throw new IOException("Установочный файл неполный. Скачай его ещё раз.");
            using (var file = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                input.CopyTo(file);
        }
    }

    // Список берём из уже проверенного файла ПК. Внешний установщик не источник хэшей.
    static void VerifyClients(string exe, string stage)
    {
        var pending = new System.Collections.Generic.HashSet<string>(Clients, StringComparer.Ordinal);
        using (Stream list = Assembly.Load(File.ReadAllBytes(exe)).GetManifestResourceStream("setup.clients"))
        {
            if (list == null) throw new IOException("В программе нет списка файлов для других устройств.");
            using (var reader = new StreamReader(list))
            using (var sha = System.Security.Cryptography.SHA256.Create())
            {
                while (!reader.EndOfStream)
                {
                    string[] item = reader.ReadLine().Split('|');
                    if (item.Length != 2 || !pending.Remove(item[0]))
                        throw new IOException("Неверный список файлов для других устройств.");
                    using (var stream = File.OpenRead(Path.Combine(stage, item[0])))
                    {
                        string hash = BitConverter.ToString(sha.ComputeHash(stream)).Replace("-", "");
                        if (!String.Equals(hash, item[1], StringComparison.OrdinalIgnoreCase))
                            throw new IOException("Файл " + item[0] + " повреждён. Скачай установщик ещё раз.");
                    }
                }
            }
        }
        if (pending.Count != 0) throw new IOException("Неполный список файлов для других устройств.");
    }

    // Резервные копии лежат на том же томе до создания ярлыка.
    static void Move(string from, string to, System.Collections.Generic.Stack<Action> undo)
    {
        if (File.Exists(to))
        {
            if ((File.GetAttributes(to) & FileAttributes.ReparsePoint) != 0)
                throw new IOException("В папке установки обнаружена ссылка.");
            string backup = from + ".previous";
            File.Replace(from, to, backup);
            undo.Push(delegate { File.Replace(backup, to, null); });
        }
        else
        {
            File.Move(from, to);
            undo.Push(delegate { File.Move(to, from); });
        }
    }

    // Копируем только файлы выпуска. Настройки, ключи и загрузки пользователя не заменяем.
    internal static void Install(string root, Action<string> shortcut)
    {
        UserSetup.NoLinks(root);
        UserSetup.NoLinks(Path.Combine(root, "app"));
        UserSetup.NoLinks(Path.Combine(root, "txt"));
        UserSetup.NoLinks(Path.Combine(root, "program"));
        string main = Path.Combine(root, UserSetup.FileName);
        string floor = Path.Combine(root, "txt", "upd-max.txt");
        int seen;
        if (File.Exists(floor) && int.TryParse(File.ReadAllText(floor).Trim(), out seen) && seen > Upd.Version)
            throw new IOException("На этом ПК уже есть более новая версия. Скачай свежий установщик.");
        Directory.CreateDirectory(root);
        string stage = Path.Combine(root, ".install-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(stage);
        var undo = new System.Collections.Generic.Stack<Action>(Clients.Length + 5);
        bool keepStage = false;
        try
        {
            string exe = Path.Combine(stage, UserSetup.FileName);
            Extract("setup.pc", exe);
            Extract("setup.sig", exe + ".sig");
            Extract("setup.man", exe + ".man");
            if (!Upd.ThisVersion(exe) || !Upd.Signed(exe))
                throw new IOException("Не удалось подтвердить подпись программы. Скачай установщик ещё раз.");
            foreach (string file in Clients) Extract("setup." + file, Path.Combine(stage, file));
            VerifyClients(exe, stage);
            Extract("setup.license", Path.Combine(stage, "LICENSE"));
            Extract("setup.notices", Path.Combine(stage, "THIRD-PARTY-NOTICES.md"));
            string app = Path.Combine(root, "app");
            Directory.CreateDirectory(app);
            // Занятый exe обнаруживаем до замены файлов уже работающей версии.
            Move(exe, main, undo);
            Move(exe + ".man", main + ".man", undo);
            Move(exe + ".sig", main + ".sig", undo);
            foreach (string file in Clients) Move(Path.Combine(stage, file), Path.Combine(app, file), undo);
            foreach (string file in new[] { "LICENSE", "THIRD-PARTY-NOTICES.md" })
                Move(Path.Combine(stage, file), Path.Combine(root, file), undo);
            shortcut(main);
        }
        catch (Exception error)
        {
            while (undo.Count > 0)
            {
                try { undo.Pop()(); }
                catch (Exception) { keepStage = true; }
            }
            if (keepStage)
                throw new IOException("Не удалось вернуть все файлы. Закрой программу и повтори установку. Сохранены файлы в " + stage, error);
            throw;
        }
        finally
        {
            if (!keepStage) try
            {
                UserSetup.NoLinks(stage);
                foreach (string file in Directory.GetFiles(stage)) File.Delete(file);
                Directory.Delete(stage);
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }

    // WScript.Shell зависит от системной кодовой страницы. Имя ярлыка
    // и путь к программе должны сохраняться и в Windows без кириллицы в ANSI.
    [ComImport, Guid("000214F9-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IShellLinkW
    {
        void GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] System.Text.StringBuilder path, int length, IntPtr data, uint flags);
        void GetIDList(out IntPtr id);
        void SetIDList(IntPtr id);
        void GetDescription(IntPtr text, int size);
        void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string text);
        void GetWorkingDirectory(IntPtr path, int size);
        void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string path);
        void GetArguments(IntPtr text, int size);
        void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string text);
        void GetHotkey(out short key);
        void SetHotkey(short key);
        void GetShowCmd(out int cmd);
        void SetShowCmd(int cmd);
        void GetIconLocation(IntPtr path, int size, out int index);
        void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string path, int index);
        void SetRelativePath([MarshalAs(UnmanagedType.LPWStr)] string path, uint reserved);
        void Resolve(IntPtr hwnd, uint flags);
        void SetPath([MarshalAs(UnmanagedType.LPWStr)] string path);
    }

    [ComImport, Guid("00021401-0000-0000-C000-000000000046")]
    class ShellLink { }

    internal static string ShortcutTarget(string link)
    {
        var item = (IShellLinkW)new ShellLink();
        try
        {
            ((System.Runtime.InteropServices.ComTypes.IPersistFile)item).Load(link, 0);
            var path = new System.Text.StringBuilder(32768);
            item.GetPath(path, path.Capacity, IntPtr.Zero, 4); // SLGP_RAWPATH, без поиска цели
            return path.ToString();
        }
        catch (COMException) { return ""; } // Чужой или повреждённый ярлык оставляем.
        finally { Marshal.ReleaseComObject(item); }
    }

    internal static void Shortcut(string exe, string menu)
    {
        if (String.IsNullOrEmpty(menu)) throw new IOException("Нет доступа к меню «Пуск».");
        Directory.CreateDirectory(menu);
        foreach (var suffix in new[] { "", " (этот пользователь)" })
        {
            string link = Path.Combine(menu, UserSetup.Product + suffix + ".lnk");
            bool exists = File.Exists(link);
            if (exists && ((File.GetAttributes(link) & FileAttributes.ReparsePoint) != 0 ||
                !String.Equals(ShortcutTarget(link), exe, StringComparison.OrdinalIgnoreCase))) continue;
            var item = (IShellLinkW)new ShellLink();
            try
            {
                item.SetPath(exe);
                item.SetWorkingDirectory(Path.GetDirectoryName(exe));
                item.SetDescription(UserSetup.Product);
                item.SetIconLocation(exe, 0);
                ((System.Runtime.InteropServices.ComTypes.IPersistFile)item).Save(link, true);
                return;
            }
            catch (COMException e) { throw new IOException("Не удалось создать ярлык в меню «Пуск».", e); }
            finally { Marshal.ReleaseComObject(item); }
        }
        throw new IOException("Ярлыки в меню «Пуск» уже заняты. Они сохранены.");
    }

    // Контракт обоих режимов. Сначала готова обычная копия. Ошибка второго
    // шага не отменяет первый, запуск службы возможен только по выбору в окне.
    internal static string Run(bool full, Action install, Func<string> prepare, Func<string> request)
    {
        install();
        if (!full) return "";
        try
        {
            string error = prepare();
            return error.Length > 0 ? error : request();
        }
        catch (Exception) { return "Полный доступ не включён. Повтори попытку в программе."; }
    }
}

internal sealed class SetupWindow : Window
{
    internal readonly RadioButton Normal = new RadioButton();
    internal readonly RadioButton Full = new RadioButton();
    internal readonly Button Next = new Button();
    readonly Button cancel = new Button();
    readonly TextBlock status, subtitle, modeDescription;
    readonly StackPanel options = new StackPanel();
    readonly ProgressBar progress = new ProgressBar();
    readonly string root;
    bool busy, finished, service;
    volatile Chasti.Job job;

    static TextBlock Text(string text, double size, Brush color, bool bold)
    {
        return new TextBlock { Text = text, FontSize = size, Foreground = color, TextWrapping = TextWrapping.Wrap,
            FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal };
    }
    // Остаются настоящие RadioButton. Подпись переносится, а всю строку можно выбрать мышью.
    static ControlTemplate ChoiceTemplate()
    {
        return (ControlTemplate)System.Windows.Markup.XamlReader.Parse(
            "<ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml' TargetType='RadioButton'>" +
            "<Border x:Name='row' Padding='7,7' BorderThickness='1' CornerRadius='8' Background='Transparent'><DockPanel>" +
            // Один центр для кольца и точки. Вложенная рамка с дробной толщиной смещала точку после округления.
            "<Grid Width='18' Height='18' Margin='0,0,10,0' VerticalAlignment='Center' UseLayoutRounding='False' SnapsToDevicePixels='False'>" +
            "<Ellipse x:Name='ring' Stroke='{TemplateBinding BorderBrush}' StrokeThickness='2'/>" +
            "<Ellipse x:Name='dot' Width='8' Height='8' HorizontalAlignment='Center' VerticalAlignment='Center' Fill='Transparent'/></Grid>" +
            "<TextBlock Text='{TemplateBinding Content}' TextWrapping='Wrap'/></DockPanel></Border>" +
            "<ControlTemplate.Triggers><Trigger Property='IsMouseOver' Value='True'><Setter TargetName='row' Property='Background' Value='#F5F7FA'/></Trigger>" +
            "<Trigger Property='IsChecked' Value='True'><Setter TargetName='row' Property='Background' Value='#E6F1FD'/><Setter TargetName='ring' Property='Stroke' Value='#1D6BBE'/><Setter TargetName='dot' Property='Fill' Value='#1D6BBE'/></Trigger>" +
            "<Trigger Property='IsKeyboardFocused' Value='True'><Setter TargetName='row' Property='BorderBrush' Value='#1D6BBE'/></Trigger>" +
            "<Trigger Property='IsEnabled' Value='False'><Setter TargetName='row' Property='Opacity' Value='0.7'/></Trigger></ControlTemplate.Triggers></ControlTemplate>");
    }
    public SetupWindow(string target)
    {
        root = target;
        Title = "Установка · Компьютер рядом";
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        ResizeMode = ResizeMode.CanMinimize;
        UI.Setup(this, Title, 524, 460);
        var pane = new StackPanel();
        var header = new DockPanel();
        var version = Text("ПК " + Upd.Version, 12, T.SubText, false);
        version.VerticalAlignment = VerticalAlignment.Center;
        DockPanel.SetDock(version, Dock.Right); header.Children.Add(version);
        header.Children.Add(Text(UserSetup.Product, 26, T.Text, true));
        pane.Children.Add(header);
        subtitle = Text("Выбери один вариант установки", 14, T.SubText, false);
        subtitle.Margin = new Thickness(0, 3, 0, 18); pane.Children.Add(subtitle);
        var box = new Border { Background = T.Card, CornerRadius = new CornerRadius(13), Padding = new Thickness(14), Child = options };
        foreach (RadioButton choice in new[] { Normal, Full })
        {
            choice.GroupName = "InstallMode";
            choice.FontSize = 16;
            choice.FontWeight = FontWeights.SemiBold;
            choice.VerticalContentAlignment = VerticalAlignment.Center;
            choice.Foreground = T.Text;
            choice.Cursor = System.Windows.Input.Cursors.Hand;
            choice.HorizontalContentAlignment = HorizontalAlignment.Stretch;
            choice.Template = ChoiceTemplate();
            choice.BorderBrush = T.Outline;
        }
        Normal.Content = "Обычная установка";
        Normal.IsChecked = true;
        options.Children.Add(Normal);
        var detail = Text("Без прав администратора. Подключаться к ПК можно после входа в Windows.", 14, T.SubText, false);
        detail.Margin = new Thickness(36, 4, 7, 13);
        options.Children.Add(detail);
        options.Children.Add(new Border { Background = T.Line, Height = 1 });
        Full.Content = "Полная установка с правами администратора";
        Full.Margin = new Thickness(0, 13, 0, 0);
        options.Children.Add(Full);
        modeDescription = Text("Доступ до входа в Windows. Брандмауэр разрешит поиск и вход из своей подсети в частных сетях.", 14, T.SubText, false);
        modeDescription.Margin = new Thickness(36, 4, 7, 0);
        options.Children.Add(modeDescription);
        Normal.Checked += delegate { Choice(); };
        Full.Checked += delegate { Choice(); };
        pane.Children.Add(box);
        status = Text("", 13, T.SubText, false); status.Margin = new Thickness(1,14,1,0);
        status.MinHeight = 36; pane.Children.Add(status);
        progress.Height = 5; progress.Margin = new Thickness(0,12,0,0); progress.Foreground = T.Link;
        progress.Visibility = Visibility.Collapsed; pane.Children.Add(progress);
        var actions = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        PcDialog.StyleButton(cancel, "Отмена", false); cancel.Margin = new Thickness(0,0,10,0);
        PcDialog.StyleButton(Next, "Установить", true);
        Next.IsDefault = true; cancel.IsCancel = true;
        cancel.Click += delegate { var current = job; if (current != null) current.Cancel(); else if (!busy) Close(); };
        Next.Click += delegate { if (!busy) { if (finished) OpenApp(); else Begin(); } };
        actions.Children.Add(cancel); actions.Children.Add(Next);
        Closing += delegate(object s, CancelEventArgs e) { if (busy) { e.Cancel = true; var current = job; if (current != null) current.Cancel(); } };
        PcDialog.Frame(this, pane, actions);
        Choice();
    }

    void Choice()
    {
        bool full = Full.IsChecked == true;
        status.Text = full ? "После загрузки компонентов подтверди запрос Windows. Если отменишь его, останется обычная версия." :
            "При первом запуске понадобится интернет для загрузки компонентов. Полный доступ можно включить позже.";
    }

    void ShowStatus(string message)
    {
        Dispatcher.BeginInvoke(new Action(delegate { status.Text = message; }));
    }

    string Prepare()
    {
        Core.Root = root; Core.ProgDir = Path.Combine(root, "program");
        Jr.Dir = Path.Combine(root, "txt");
        UserSetup.NoLinks(Core.ProgDir);
        job = new Chasti.Job();
        Dispatcher.BeginInvoke(new Action(delegate { cancel.IsEnabled = true; cancel.Content = "Пропустить"; }));
        try
        {
            foreach (Chasti.Part part in Chasti.Missing())
            {
                string err = Chasti.One(part, job, delegate(string step, long n, long all)
                {
                    ShowStatus(part.Title + " · " + (step ?? ("загружено " + n / 1048576 + " из " + all / 1048576 + " МБ")));
                });
                if (job.Stop || err.Length > 0)
                    return "Загрузка компонентов не завершена. Полный доступ можно включить позже в программе.";
            }
            Chasti.Finished(true);
            bool stopped = false;
            Dispatcher.Invoke(new Action(delegate { cancel.IsEnabled = false; stopped = job.Stop; job = null; }));
            return stopped ? "Полная установка отменена." : "";
        }
        finally
        {
            Dispatcher.Invoke(new Action(delegate { cancel.IsEnabled = false; job = null; }));
        }
    }

    string Enable()
    {
        ShowStatus("Подтверди полную установку в окне Windows.");
        string result = Svc.Request(Path.Combine(root, UserSetup.FileName), true, Svc.RunConfirmed);
        if (result.Length > 0 && result != Svc.LanWarning) return result;
        service = true;
        Core.DropOwnAutostart(Path.Combine(root, UserSetup.FileName));
        ShowStatus("Полный доступ включён. Жду запуска программы…");
        for (int i = 0; i < 80 && !Svc.AgentAlive(); i++) Thread.Sleep(250);
        return Svc.AgentAlive() ? result : "Полная установка завершена. Программа пока не ответила.";
    }

    void Begin()
    {
        bool full = Full.IsChecked == true;
        busy = true; options.IsEnabled = false; cancel.IsEnabled = false;
        Next.IsEnabled = false; Next.Opacity = .6; progress.Visibility = Visibility.Visible; progress.IsIndeterminate = true;
        status.Foreground = T.SubText; status.Text = "Устанавливаю программу…";
        var thread = new Thread(delegate()
        {
            bool normal = false;
            string message;
            try
            {
                if (MainInstance.Exists() || Svc.AgentAlive() || Svc.Installed())
                    throw new InvalidOperationException("Программа уже работает или настроен полный доступ. Сменить режим можно в «Настройки» → «Запуск с Windows».");
                message = SetupFiles.Run(full, delegate
                {
                    SetupFiles.Install(root, delegate(string exe)
                    {
                        SetupFiles.Shortcut(exe, Environment.GetFolderPath(Environment.SpecialFolder.Programs));
                    });
                    normal = true;
                }, Prepare, Enable);
            }
            catch (InvalidOperationException ex) { message = ex.Message; }
            catch (UnauthorizedAccessException) { message = "Windows не разрешила запись в папку пользователя. Проверь ограничения этой учётной записи."; }
            catch (IOException ex) { message = "Не удалось завершить установку. " + ex.Message; }
            catch (Exception) { message = "Установка не завершена. Проверь доступ к папке пользователя и меню «Пуск»."; }
            Dispatcher.BeginInvoke(new Action(delegate { Result(normal, service, message); }));
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
    }

    internal void Result(bool installed, bool enabled, string message)
    {
        finished = installed; service = enabled; busy = false;
        progress.Visibility = Visibility.Collapsed; progress.IsIndeterminate = false;
        options.IsEnabled = !installed;
        cancel.Content = installed ? "Закрыть" : "Отмена"; cancel.IsEnabled = true;
        Next.IsEnabled = true; Next.Opacity = 1;
        Next.Content = installed ? "Открыть" : "Повторить";
        if (installed)
        {
            options.Children.Clear();
            subtitle.Text = "Установка завершена";
            options.Children.Add(Text(enabled ? (message.Length == 0 ? "Полная установка завершена" : "Проверь полный доступ") : "Обычная версия установлена", 18, T.Text, true));
            var info = Text(enabled ? "Программа будет запускаться до входа в Windows. Для подключения потребуется войти в программу." :
                "Для доступа до входа в Windows открой «Настройки» → «Запуск с Windows» → «Полный доступ».", 14, T.SubText, false);
            info.Margin = new Thickness(0,6,0,0); options.Children.Add(info);
        }
        status.Text = message.Length > 0 ? message : "Программу можно открыть из меню «Пуск».";
        status.Foreground = message.Length > 0 && (!installed || enabled) ? T.Err : T.SubText;
    }

    void OpenApp()
    {
        try
        {
            if (service && Svc.AgentAlive()) Svc.AskShow();
            else Process.Start(new ProcessStartInfo(Path.Combine(root, UserSetup.FileName)) { UseShellExecute = false, WorkingDirectory = root }).Dispose();
            Close();
        }
        catch (Exception) { status.Text = "Программа установлена. Попробуй открыть её через меню «Пуск»."; }
    }

    [STAThread]
    public static void Main()
    {
        bool own;
        using (var gate = new Mutex(true, @"Local\Ryadom.Setup", out own))
        {
            T.Init();
            if (!own) { PcDialog.Info(null, "Продолжи установку в уже открытом окне.", "Установщик уже открыт"); return; }
            var app = new Application();
            app.Run(new SetupWindow(UserSetup.Folder(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData))));
        }
    }
}
