// Только синтетические карточки WPF. Не открывает окно, не запускает Main программы,
// не читает параметры входа, не трогает системный буфер и не посылает команды.
using System;
using System.IO;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;

class MasterPages
{
    const BindingFlags Hidden = BindingFlags.Instance | BindingFlags.NonPublic;
    static Type wizard;
    static Window Sample(string name)
    {
        return (Window)wizard.GetMethod("Sample", BindingFlags.NonPublic | BindingFlags.Static)
            .Invoke(null, new object[] { name });
    }

    static T Field<T>(Window w, string name)
    {
        return (T)wizard.GetField(name, Hidden).GetValue(w);
    }

    static object Call(Window w, string name, params object[] args)
    {
        return wizard.GetMethod(name, Hidden).Invoke(w, args);
    }

    static void Need(bool ok, string label)
    {
        if (!ok) throw new InvalidOperationException(label);
    }

    static void Navigation()
    {
        var w = Sample("1");
        Call(w, "OpenAddress", 1, false);
        Need(Field<int>(w,"step") == 4 && Field<int>(w,"backFromAddress") == 1, "Маршрут с арендованным VPS");
        var address = Field<TextBox>(w, "ipBox");
        foreach (string value in new[] {"ssh ubuntu@vps.example.org -p 2222", "ssh -p 2222 ubuntu@vps.example.org", "ubuntu@vps.example.org:2222"})
        {
            Field<TextBox>(w,"userBox").Text = "root";
            Field<TextBox>(w,"portBox").Text = "22";
            address.Text = value;
            Call(w, "SplitEndpoint");
            Need(address.Text == "vps.example.org" && Field<TextBox>(w, "userBox").Text == "ubuntu" &&
                 Field<TextBox>(w, "portBox").Text == "2222", "Поля подключения из строки SSH");
        }
        foreach (string invalid in new[] {"ssh -p 22 user@host.example:99", "ssh root@host.example; echo", "ssh -i file user@host.example", "a@b@host.example"})
        {
            address.Text = invalid;
            Call(w, "SplitEndpoint");
            Need(address.Text == invalid, "Лишние аргументы SSH отклонены");
        }
        address.Text = "203.0.113.25:root";
        Call(w,"SplitEndpoint");
        Need(address.Text == "203.0.113.25" && Field<TextBox>(w, "userBox").Text == "root", "Адрес с :root");
        Field<TextBox>(w, "portBox").Text = "22";
        const string host = "user@vps.example.org";
        Field<TextBox>(w,"ipBox").Text = host;
        Call(w,"ToggleAuth");
        Need(Field<TextBox>(w,"ipBox").Text == host, "Адрес при переходе к паролю");
        var pw = Field<PasswordBox>(w,"pwBox");
        pw.Password = "fixture";
        Field<TextBox>(w,"portBox").Text = "2222";
        Need(pw.SecurePassword.Length == 0, "При изменении порта пароль надо стереть");
        pw.Password = "fixture";
        Field<TextBox>(w,"userBox").Text = "user";
        Need(pw.SecurePassword.Length == 0, "При изменении пользователя пароль надо стереть");
        pw.Password = "fixture";
        Call(w,"ToggleAuth");
        Need(Field<TextBox>(w,"portBox").Text == "2222" && Field<TextBox>(w,"userBox").Text == "user", "Параметры SSH");
        Need(pw.SecurePassword.Length == 0 && Field<TextBox>(w,"ipBox").Text == host, "Возврат к ключу");
        Call(w,"ToggleAuth");
        pw = Field<PasswordBox>(w,"pwBox");
        Need(pw.SecurePassword.Length == 0, "Повторное открытие");
        pw.Password = "fixture";
        Field<TextBox>(w,"ipBox").Text = "new.example.org";
        Need(pw.SecurePassword.Length == 0, "Смена адреса не очищает пароль");
        Call(w,"ShowKey");
        Call(w,"BackFromKey");
        Need(Field<TextBox>(w,"ipBox").Text == "new.example.org", "Адрес после подсказки с ключом");
        Call(w,"BackFromInput");
        Need(Field<int>(w,"step") == 1, "Возврат на первый шаг");
        Call(w,"OpenAddress",2,true);
        Need(Field<PasswordBox>(w,"pwBox") != null, "Пароль сразу с шага аренды");
        Call(w,"BackFromInput");
        Need(Field<int>(w,"step") == 2, "Возврат к аренде после входа по паролю");
        Call(w,"OpenAddress",3,false);
        Call(w,"ShowKey");
        Call(w,"BackFromKey");
        Call(w,"BackFromInput");
        Call(w,"BackFromKey");
        Need(Field<int>(w,"step") == 2, "После подсказки нет цикла 3–4");
        Call(w,"OpenAddress",5,false);
        Field<TextBox>(w,"ipBox").Text = host;
        Call(w,"BackFromInput");
        Call(w,"OpenAddress",5,false);
        Need(Field<TextBox>(w,"ipBox").Text == host, "Черновик после возврата через шаг 5");
        w.Close();
        Console.WriteLine("Выбор пути, адрес, смена входа и очистка пароля OK");
    }

    static int Count(DependencyObject parent, Type t)
    {
        int sum = t.IsInstanceOfType(parent) ? 1 : 0;
        for (int i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
            sum += Count(VisualTreeHelper.GetChild(parent, i), t);
        return sum;
    }

    static void Page(string name, string dir)
    {
        Window window = Sample(name == "5-local" ? "5" : name);
        bool local = name == "5-local";
        if (local)
        {
            wizard.GetField("shotHost", Hidden).SetValue(window, "127.0.0.1");
            Call(window, "Go", 5);
        }
        var root = (Grid)window.Content;
        Size size = new Size(914,571);
        // VisualBrush берёт границы нарисованного содержимого. Сохраняем и отступы окна.
        root.Background = window.Background;
        root.Measure(size);
        root.Arrange(new Rect(size));
        root.UpdateLayout();
        var left = (ScrollViewer)((Border)root.Children[0]).Child;
        var right = (ScrollViewer)((Grid)root.Children[1]).Children[0];
        Console.WriteLine("Шаг {0}, прокрутка {1}/{2}", name, left.ScrollableHeight, right.ScrollableHeight);
        Need(left.ScrollableWidth == 0 && right.ScrollableWidth == 0, "Горизонтальная прокрутка");
        if (name.StartsWith("5"))
        {
            bool ready = name == "5" || name == "5-otvet";
            if (local) Need(Field<bool>(window, "showingReady"), "Готов локальный сервер");
            object probe = Field<object>(window, "probeBtn");
            Need((bool)probe.GetType().GetField("Enabled").GetValue(probe) ==
                 (name != "5-off" && name != "5-hod"), "Доступность проверки");
            string url = (string)Call(window, "AppAddress");
            Need(ready ? url.StartsWith("https://203.0.113.25:7443/#k=") && url.Split('=')[1].Length == 43
                       : url == "", "Адрес приложения до/после проверки");
            Need(Count(root, typeof(Image)) == (ready ? 1 : 0), "Видимость QR");
        }
        foreach (double scale in new[] { 1.0, 1.5 })
        {
            var bmp = new RenderTargetBitmap((int)Math.Ceiling(size.Width * scale), (int)Math.Ceiling(size.Height * scale),
                96 * scale, 96 * scale, PixelFormats.Pbgra32);
            var visual = new DrawingVisual();
            using (DrawingContext dc = visual.RenderOpen())
            {
                dc.DrawRectangle(window.Background,null,new Rect(size));
                dc.DrawRectangle(new VisualBrush(root),null,new Rect(size));
            }
            bmp.Render(visual);
            var png = new PngBitmapEncoder();
            png.Frames.Add(BitmapFrame.Create(bmp));
            string file = "master-" + name + "-" + (int)(100 * scale) + ".png";
            using (FileStream stream = File.Create(Path.Combine(dir, file))) png.Save(stream);
        }
        window.Close();
    }

    [STAThread]
    static int Main(string[] args)
    {
        try
        {
            var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
            Assembly a = Assembly.LoadFile(Path.GetFullPath(args[0]));
            a.GetType("Core").GetField("Shot").SetValue(null, true);
            a.GetType("T").GetMethod("Init").Invoke(null,null);
            wizard = a.GetType("MasterWindow");
            Navigation();
            Directory.CreateDirectory(args[1]);
            foreach (string s in new[] {"1","2","3","4","4-parol","4-key","4-plan","4-packages","4-hod","4-oshibka","4-oshibka-svyaz",
                                        "4-gotovo","5-do","5-hod","5-oshibka","5-off","5-otvet","5","5-local"}) Page(s,args[1]);
            app.Shutdown();
            return 0;
        }
        catch (Exception e)
        {
            Console.WriteLine("Ошибка проверки: " + e.GetBaseException().Message);
            return 1;
        }
    }
}
