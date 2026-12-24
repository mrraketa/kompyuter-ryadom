// Открывает настоящий MasterWindow из подписанного exe. Только локальный стенд.
using System;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;
using System.Security.Cryptography;

class FirstRun
{
    const BindingFlags Instance = BindingFlags.NonPublic | BindingFlags.Instance;
    const BindingFlags Static = BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Static;
    static Assembly pc;
    static Window window;
    static TextBlock status;
    static Grid panel;
    static string password;
    static string[] keys;
    static string state = "";
    static Grid previous;
    static int step;
    static bool check;
    static bool checkAuto;
    static bool hosting,verify;

    static object Read(string field) { return window.GetType().GetField(field,Instance).GetValue(window); }
    static void Report(string value)
    {
        if (state == value) return;
        state = value;
        File.AppendAllText("progress.txt",DateTime.Now.ToString("HH:mm:ss")+" "+value+Environment.NewLine);
    }
    static TextBlock Label(string caption, int size)
    {
        return new TextBlock { Text = caption, FontSize=size, Foreground=Brushes.White,
            VerticalAlignment=VerticalAlignment.Center, TextWrapping=TextWrapping.Wrap };
    }
    static void Fill()
    {
        TextBox address = Read("ipBox") as TextBox;
        if (address == null || !address.IsEnabled) return;
        address.Text = "ssh ubuntu@127.0.0.1 -p 22";
        window.GetType().GetMethod("SplitEndpoint",Instance).Invoke(window,null);
        PasswordBox pw = Read("pwBox") as PasswordBox;
        if (pw != null) pw.Password = password;
        status.Text = "Сверь адрес, имя и порт. Теперь нажми «Проверить VPS».";
    }
    static string Fingerprint(string key)
    {
        using(var h=SHA256.Create())
            return "SHA256:"+Convert.ToBase64String(h.ComputeHash(Convert.FromBase64String(key.Split(' ')[1]))).TrimEnd('=');
    }
    static void Update()
    {
        var grid = window.Content as Grid;
        if (grid==null) return;
        if(hosting)
        {
            if(!verify && File.Exists("open.wizard"))
            {
                File.Delete("open.wizard");
                if(window.WindowState==WindowState.Minimized) window.WindowState=WindowState.Normal;
                window.Activate();
            }
            if(verify && step==1 && File.Exists("verify.done"))
                window.GetType().GetMethod("Go",Instance).Invoke(window,new object[]{5});
            int current=(int)Read("step");
            if(step!=current){step=current; Report("step "+step);}
            if(step==5 && File.Exists("wifi.retry"))
            {
                File.Delete("wifi.retry");
                Report("retry");
                Report("step 5");
            }
            if(step==4)
            {
                var review=Read("review");
                bool working=(bool)pc.GetType("PhoneCast.Master").GetField("Busy",Static).GetValue(null);
                Report(review!=null?"question "+review.GetType().GetField("Action",Instance|BindingFlags.Public).GetValue(review):working?"working":"idle");
            }
            if(verify && step==5 && !File.Exists("qr.png"))
            {
                var qr=Read("labQr") as Image;
                if(qr!=null && qr.Source!=null)
                {
                    var remaining=Read("labTime") as TextBlock;
                    if(remaining==null || !remaining.Text.StartsWith("До конца сеанса ") || remaining.Text.EndsWith(" 0:00"))
                        throw new InvalidOperationException("Нет времени сеанса рядом с QR");
                    bool video=(bool)pc.GetType("PhoneCast.Enc").GetProperty("Ready",Static).GetValue(null,null);
                    if(video!=(new FileInfo(Path.Combine("program","ffmpeg.exe")).Length>0))
                        throw new InvalidOperationException("Неверный выбор кодировщика");
                    Report("timer OK, video "+(video?"ffmpeg":"JPEG"));
                    var png=new System.Windows.Media.Imaging.PngBitmapEncoder();
                    var raster=new System.Windows.Media.Imaging.RenderTargetBitmap(220,220,96,96,PixelFormats.Pbgra32);
                    var visual=new DrawingVisual();
                    RenderOptions.SetBitmapScalingMode(visual,BitmapScalingMode.NearestNeighbor);
                    using(var drawing=visual.RenderOpen())
                    {
                        drawing.DrawRectangle(Brushes.White,null,new Rect(0,0,220,220));
                        drawing.DrawImage(qr.Source,new Rect(0,0,220,220));
                    }
                    raster.Render(visual);
                    png.Frames.Add(System.Windows.Media.Imaging.BitmapFrame.Create(raster));
                    using(var output=File.Create("qr.png")) png.Save(output);
                    Report("QR OK");
                    Application.Current.Shutdown();
                }
            }
            return;
        }
        if (grid!=previous)
        {
            previous=grid;
            step=(int)Read("step");
            grid.RowDefinitions.Add(new RowDefinition {Height=GridLength.Auto});
            grid.RowDefinitions.Add(new RowDefinition());
            foreach(UIElement e in grid.Children) Grid.SetRow(e,1);
            panel=new Grid { Background=new SolidColorBrush(Color.FromRgb(32,54,78)) };
            Grid.SetColumnSpan(panel,2);
            panel.ColumnDefinitions.Add(new ColumnDefinition());
            panel.ColumnDefinitions.Add(new ColumnDefinition {Width=GridLength.Auto});
            {
            var text=new StackPanel {Margin=new Thickness(20,10,12,10)};
            var head=Label("Локальная Ubuntu 24.04     /     Только на этом ПК     /     Бесплатно",14);
            head.FontWeight=FontWeights.SemiBold;
            text.Children.Add(head);
            status=Label(step==1 ? "Сервер уже создан. Выбери «VPS уже есть»." :
                step==4 ? "Данные сервера     127.0.0.1     •     ubuntu     •     порт 22     •     пароль или ключ" :
                step==5 ? "Вход проверяется здесь. Твой личный код не нужен." :
                "Для этой проверки ничего покупать не нужно. Вернись к «VPS уже есть».",13);
            status.Margin=new Thickness(0,4,0,0);
            text.Children.Add(status);
            panel.Children.Add(text);
            if(step==4)
            {
                var fill=new Button { Content="Вставить данные", Padding=new Thickness(14,6,14,6),
                    FontSize=14, Margin=new Thickness(0,8,20,8),VerticalAlignment=VerticalAlignment.Center };
                fill.Click+=delegate { Fill(); };
                Grid.SetColumn(fill,1);
                panel.Children.Add(fill);
            }
            }
            grid.Children.Add(panel);
            Report("step "+step);
        }
        if(step==5)
        {
            if(File.Exists("android.ok")) status.Text="Android вошёл по тестовому одноразовому коду. Повторное использование кода отклонено.";
            else if(File.Exists("android.failed")) status.Text="Связь с ПК есть, но вход тестового клиента ещё не подтверждён.";
            else status.Text="Проверяю вход клиента Android с временным аутентификатором. Личный код не нужен.";
            return;
        }
        if (step!=4) return;
        Type master=pc.GetType("PhoneCast.Master",true);
        object q=Read("review");
        bool busy=(bool)master.GetField("Busy",Static).GetValue(null);
        if(panel.Children.Count>1) panel.Children[1].Visibility=busy?Visibility.Collapsed:Visibility.Visible;
        if(q!=null)
        {
            string action=(string)q.GetType().GetField("Action",Instance|BindingFlags.Public).GetValue(q);
            if(action=="Ключ совпадает")
            {
                string file=Directory.GetFiles(@"txt\vps","verify-*").SingleOrDefault();
                string entry=file==null?"":File.ReadAllText(file).Trim();
                string key=keys.FirstOrDefault(k=>entry=="127.0.0.1 "+k);
                status.Text=key==null?"Ключ отличается от консоли Ubuntu. Нажми «Отмена».":"Ключ из консоли Ubuntu     "+Fingerprint(key);
                if(key==null) { Report("key mismatch"); return; }
            }
            else status.Text="Изменения применятся только к временной Ubuntu и проверочной копии ПК.";
            Report("question "+action);
        }
        else if(busy)
        {
            status.Text="Мастер работает с локальной Ubuntu. Первое подключение может занять минуту.";
            Report("working");
        }
        else if(state=="working" || state.StartsWith("question "))
        {
            status.Text="Для повтора нажми «Вставить данные». Для этого стенда используй только 127.0.0.1.";
            Report("idle");
        }
    }
    // Проверяем данные учебного хостера настоящим SSH-клиентом мастера.
    // Доверяем только ключам консоли ВМ. Первый вход пользователя остаётся чистым.
    static void CheckLogin()
    {
        string known=Path.GetFullPath("fixture-hosts");
        char[] pass=password.ToCharArray();
        try
        {
            File.WriteAllLines(known,keys.Select(k=>"127.0.0.1 "+k),new System.Text.UTF8Encoding(false));
            Type master=pc.GetType("PhoneCast.Master",true);
            string script=(string)master.GetMethod("WizardScript",Static).Invoke(null,new object[] {
                Guid.NewGuid().ToString("N"),"check","","","" });
            object result=master.GetMethod("Ssh",Static).Invoke(null,new object[] {
                "ubuntu","127.0.0.1","sudo -n bash -s",script,pass,true,60000,null,known,false });
            int code=(int)result.GetType().GetField("Code").GetValue(result);
            Report("fixture login "+code);
            if(code!=0)
            {
                string error=(string)result.GetType().GetField("Err").GetValue(result);
                string reason=new[]{"Permission denied","Host key verification failed","askpass","Connection refused","timed out"}
                    .FirstOrDefault(s=>error.IndexOf(s,StringComparison.OrdinalIgnoreCase)>=0);
                Report("fixture failure "+(reason??"SSH or guest check"));
                throw new InvalidOperationException();
            }
            string output=(string)result.GetType().GetField("Out").GetValue(result);
            if(!output.Split('\r','\n').Contains("RYADOM_PORT=9443")) throw new InvalidOperationException();
            Report("fixture port 9443 OK");
        }
        finally { Array.Clear(pass,0,pass.Length); File.Delete(known); }
    }
    static void Open()
    {
        try
        {
            if(!(bool)pc.GetType("Core").GetField("Test",Static).GetValue(null)) throw new InvalidOperationException();
            if(!check) CheckLogin();
            if(hosting) password=null;
            Type type=pc.GetType("MasterWindow",true);
            window=(Window)Activator.CreateInstance(type,Instance,null,new object[] {false,0},null);
            if(checkAuto)
            {
                if ((int)Read("step")!=5) throw new InvalidOperationException();
                var watch = new DispatcherTimer {Interval=TimeSpan.FromMilliseconds(200)};
                watch.Tick+=delegate {
                    if(!(bool)Read("showingReady")) return;
                    watch.Stop();
                    Report("auto-check OK");
                    Application.Current.Shutdown();
                };
                watch.Start();
                return;
            }
            window.Title=hosting?"Учебный VPS · Компьютер рядом":"Компьютер рядом · Проверка на локальной Ubuntu";
            window.Height=Math.Min(698,SystemParameters.WorkArea.Height);
            window.Width=Math.Min(920,SystemParameters.WorkArea.Width);
            window.ResizeMode=ResizeMode.CanResize;
            Update();
            if(check) {
                if(hosting) {
                    if(step!=1 || panel!=null) throw new InvalidOperationException();
                    type.GetMethod("Go",Instance).Invoke(window,new object[]{2});
                    type.GetMethod("OpenAddress",Instance).Invoke(window,new object[]{2,true});
                    Update();
                    if(step!=4 || ((PasswordBox)Read("pwBox")).Password.Length!=0) throw new InvalidOperationException();
                    Report("separate form OK");
                }
                Report("window OK"); Application.Current.Shutdown(); return;
            }
            var timer=new DispatcherTimer {Interval=TimeSpan.FromMilliseconds(180)};
            timer.Tick+=delegate {Update();};
            timer.Start();
            window.Closed+=delegate {timer.Stop();Report("closed");Application.Current.Shutdown();};
            if(!verify) window.Show();
        }
        catch(Exception e) {Report("error "+e.GetBaseException().GetType().Name); Environment.Exit(2);}
    }

    [STAThread]
    static int Main(string[] args)
    {
        string root=AppDomain.CurrentDomain.BaseDirectory;
        Directory.SetCurrentDirectory(root);
        pc=Assembly.LoadFrom(Path.Combine(root,"srv.exe"));
        if (!String.IsNullOrEmpty(Environment.GetEnvironmentVariable("RYADOM_ASKPASS")))
        {
            pc.EntryPoint.Invoke(null,new object[] {args});
            return Environment.ExitCode;
        }
        if(args.Length!=1) return 3;
        verify=args[0]=="--verify-hosting";
        hosting=verify || args[0]=="--hosting" || args[0]=="--check-hosting";
        if(!hosting && !(args[0]=="--lab" || args[0]=="--check" || args[0]=="--check-auto")) return 3;
        checkAuto=args[0]=="--check-auto";
        check=checkAuto || args[0]=="--check" || args[0]=="--check-hosting";
        password=Console.ReadLine();
        keys=Console.ReadLine().Split('|');
        if(!check && (password.Length<20 || keys.Any(String.IsNullOrWhiteSpace))) return 4;
        Dispatcher.CurrentDispatcher.BeginInvoke(DispatcherPriority.ApplicationIdle,new Action(Open));
        string[] options={"--port","18879","--find-port","18880","--no-input"};
        if(verify) options=options.Concat(new[]{"--ssh-dir",Path.Combine(Environment.SystemDirectory,"OpenSSH")}).ToArray();
        pc.EntryPoint.Invoke(null,new object[] {options});
        return Environment.ExitCode;
    }
}
