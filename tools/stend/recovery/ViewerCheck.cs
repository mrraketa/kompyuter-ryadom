using System;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Reflection;
using System.Diagnostics;
using System.Threading;
using System.Windows.Threading;

class CheckPanel
{
    static object Get(object x, string name) { return x.GetType().GetField(name, BindingFlags.Instance|BindingFlags.NonPublic|BindingFlags.Public).GetValue(x); }
    static void Call(object x, string name) { x.GetType().GetMethod(name, BindingFlags.Instance|BindingFlags.Public|BindingFlags.NonPublic).Invoke(x,null); }
    static void Require(bool result, string name) { if(!result) throw new Exception(name); Console.WriteLine("PASS "+name); }
    static void Paint(FrameworkElement el, string name)
    {
        el.Measure(new Size(640,720));el.Arrange(new Rect(0,0,640,720));el.UpdateLayout();
        if (el is ScrollViewer) ((ScrollViewer)el).Background=T.Bg;
        var bmp=new RenderTargetBitmap(640,720,96,96,PixelFormats.Pbgra32);
        var bg=new DrawingVisual();
        using(var dc=bg.RenderOpen()) dc.DrawRectangle(T.Bg,null,new Rect(0,0,640,720));
        bmp.Render(bg);bmp.Render(el);
        var enc=new PngBitmapEncoder();
        enc.Frames.Add(BitmapFrame.Create(bmp));
        using(var file=File.Create(Path.Combine(Core.Root,name+".png"))) enc.Save(file);
    }
    static string Text(DependencyObject d)
    {
        TextBlock tb=d as TextBlock;
        if(tb!=null)return tb.Text+"\n";
        string a="";
        for(int i=0;i<VisualTreeHelper.GetChildrenCount(d);i++)a+=Text(VisualTreeHelper.GetChild(d,i));
        return a;
    }
    static void Drain() { Dispatcher.CurrentDispatcher.Invoke(DispatcherPriority.ApplicationIdle, new Action(delegate{})); }
    // Настройки проверяем на своей странице с временным профилем, без настоящего телефона.
    static void CheckQuality(SettingsWindow settings)
    {
        var fields=(System.Collections.IDictionary)Get(settings,"videoFields");
        var rows=(System.Collections.IDictionary)Get(settings,"segs");
        var preset=(Action<string>)Get(Get(settings,"preset"),"Picked");
        preset("BAL");
        preset("OWN");
        Drain();
        int i=0;
        foreach (string key in new[]{"RES","BITRATE","FPS"})
        {
            var rail=(Seg)rows[key];
            var pick=(Action<string>)Get(rail,"Picked");
            var field=fields[key];
            var input=(TextBox)Get(field,"Input");
            var group=(StackPanel)rail.Child;
            var own=(Border)group.Children[group.Children.Count-2];
            Require(!input.IsVisible && ((TextBlock)own.Child).Text=="Своё","inline choice "+key);
            double height=rail.ActualHeight;
            pick("OWN");
            Drain();
            Point pt=input.TranslatePoint(new Point(),rail);
            Require(input.IsVisible && pt.X>=own.TranslatePoint(new Point(),rail).X+own.ActualWidth
                && pt.Y>=0 && pt.Y+input.ActualHeight<=height && height==rail.ActualHeight,"same row "+key);
            string previous=Core.S[key];
            input.Text="0";
            settings.FinishNumbers();
            Require(Core.S[key]==previous && !input.IsVisible,"invalid input restored "+key);
            pick("OWN");
            input.Text=new[]{"1744","21","75"}[i];
            Require(Core.S[key]==previous,"not on each digit "+key);
            settings.FinishNumbers();
            Require(Core.S[key]==new[]{"1744","21M","75"}[i++] && input.Visibility==Visibility.Visible,"commit "+key);
        }
        Require(!Text(settings.Page).Contains("Применить"),"no extra apply button");
        preset("BAL");
        Drain();
    }
    [STAThread] static int Main()
    {
        try
        {
            Console.WriteLine("PID "+Process.GetCurrentProcess().Id);
            string root=AppDomain.CurrentDomain.BaseDirectory;
            if (Directory.Exists(Path.Combine(root,"txt")) || Directory.Exists(Path.Combine(root,"test-profile")))
                throw new InvalidOperationException("Для проверки нужна новая папка");
            T.Init();Core.Shot=true; Core.Test=true; PhoneCast.Inp.Dry=true;
            Core.Init();
            var app=new Application {ShutdownMode=ShutdownMode.OnExplicitShutdown};
            string dir=Path.Combine(Core.Root,"test-profile"); Directory.CreateDirectory(dir);
            string profile=Path.Combine(dir,"settings.json");
            string sample="{\"pcs\":[{\"name\":\"Домашний ПК\",\"lan\":\"\",\"home\":\"https://home.example.test\",\"last\":1234}],\"updauto\":true}";
            File.WriteAllText(profile,sample);
            var w=new MainWindow();
            w.ShowInTaskbar=false;w.ShowActivated=false;w.Left=-30000; w.Top=-30000; w.WindowStartupLocation=WindowStartupLocation.Manual;
            w.Show();Drain();
            FrameworkElement home=(FrameworkElement)w.Content; Paint(home,"home");
            Require(Text(home).Contains("Другой компьютер") && Text(home).Contains("Подключиться") &&
                    Text(home).Contains("Настройки") && Text(home).Contains("Журнал программы"),"home actions when access closed");
            var access = (StackPanel)Get(w,"castOn");
            Require(!Text(home).Contains("Поставить на телефон") && !Text(access).Contains("Поставить на телефон")
                && Text(access).Contains("Все способы подключения") && Text(access).Contains("Вход и устройства"),
                "home keeps links without Android installation");
            Call(w,"OpenSettings");Drain();
            Call(w,"OpenDownload");Drain();
            Require(Text(home).Contains("Установить с ПК") && Text(home).Contains("Скачать для Android"),
                "Android download with inbound access closed");
            Call(w,"OpenSettings");Drain();
            int windows = app.Windows.Count;
            var pages=(ContentControl)Get(w,"pages");
            foreach(string method in new[]{"OpenPhoneSettings","OpenSound","OpenSound","OpenGate","OpenBot","OpenLog","OpenWays","OpenLan"})
            {
                Call(w,method);Drain();
                var detail=(MenuWindow)Get(w,"detail");
                Require(!detail.IsVisible && detail.Page.IsVisible && pages.Content==detail.Page,"embedded "+method);
                if(method=="OpenPhoneSettings")
                {
                    Require(!Text(home).Contains("Установить с ПК") && Text(home).Contains("Проверить связь"),"phone options only");
                    CheckQuality((SettingsWindow)detail);
                }
                w.BackFromDetail();Drain();
                Require(pages.Content==Get(w,"settingsPage") && app.Windows.Count==windows,"clean return "+method);
            }
            Paint(home,"settings");
            string options=Text(home);
            foreach (string menu in new[]{"Вход и устройства","Сеть и подключение","Экран телефона на ПК","Звук и микрофон",
                "Геймпад","Скачать на телефон","Телеграм-бот","Запуск с Windows","Обновления и журнал"})
                Require(options.Contains(menu),"settings: "+menu);
            foreach (string key in new[]{"netPage","padPage","startupPage","updatesPage"})
            {
                var page=(FrameworkElement)Get(w,key);
                typeof(MainWindow).GetMethod("Navigate",BindingFlags.NonPublic|BindingFlags.Instance).Invoke(w,new object[]{page});
                Drain();
                Require(page.IsVisible && page.ActualWidth>0 && page.ActualHeight>0,"page "+key);
                if (key=="netPage") {
                    const string action="Телефон не видит ПК?";
                    Require(Text(page).Contains(action) && options.Contains("Сеть и подключение") &&
                        PhoneCast.PrivateLan.HelpPath.Contains("«Настройки» → «Сеть и подключение» → «"+action+"»"),"LAN hint matches settings path");
                }
                Call(w,"OpenSettings");Drain();
            }
            Require(Get(w,"autoUpdate") is Toggle,"GitHub switch");
            Call(w,"Home");Drain();
            Call(w,"OpenGate");Drain();w.BackFromDetail();Drain();
            Require(pages.Content==Get(w,"homePage"),"devices back to original page");
            var stats=(StreamStats)Get(w,"stats");
            // Не запускаем между подстановкой и проверкой таймер главного окна. Без трансляции он закономерно скрывает тестовые числа.
            stats.ShowValues(2,144,17,"H.264"); stats.UpdateLayout();
            Require(stats.IsVisible && Text(stats).Contains("144") && Text(stats).Contains("17 мс"),"live metrics");
            stats.Update(0); Require(!stats.IsVisible,"no stale metrics");
            Require(Text(home).Contains("Другой компьютер"),"back to main menu");
            string copied=null;
            var log=new LogWindow(delegate(string value) {copied=value;});
            var box=(TextBox)Get(log,"entries");
            string logSample="Событие 1\r\nвход: логин и пароль заданы (логин «example_user», PBKDF2-SHA256, 123 итераций)\r\nhttps://example.test/?pin=123456";
            string testlog=Path.Combine(Core.Root,"test-log");
            string oldlog=PhoneCast.Jr.Dir;
            try
            {
                Directory.CreateDirectory(testlog); PhoneCast.Jr.Dir=testlog;
                File.WriteAllText(PhoneCast.Jr.StartFile,logSample);
                Call(log,"Reload");
                Action<bool> copy=delegate(bool part) {typeof(LogWindow).GetMethod("Copy",BindingFlags.NonPublic|BindingFlags.Instance).Invoke(log,new object[]{part});};
                copy(false);
                Require(copied==box.Text && copied.Contains("Событие 1") && !copied.Contains("example_user") &&
                    !copied.Contains("123456"),"log copies only visible scrubbed text");
                box.Select(0,7);copy(true); Require(copied=="Событие","copy only selected log text");
                File.WriteAllText(PhoneCast.Jr.StartFile,"");Call(log,"Reload");copy(false);
                Require(copied=="Событие" && !((Btn)Get(log,"copyAll")).Enabled,"empty log leaves clipboard unchanged");
            }
            finally {PhoneCast.Jr.Dir=oldlog;log.Close();}
            bool on=false;int back=0;
            var panel=PhoneCast.Ryadom.CreateViewer(w,delegate{back++;Call(w,"GoHome");},delegate{},delegate(bool active){on=active;});
            typeof(MainWindow).GetField("viewer",BindingFlags.NonPublic|BindingFlags.Instance).SetValue(w,panel);
            w.SizeToContent=SizeToContent.Manual;w.Height=720;w.Content=panel;Drain();
            Paint(panel,"viewer");
            string list=Text(panel);
            Require(list.Contains("Домашний ПК") && list.Contains("Ввести адрес вручную") && list.Contains("Подключиться") && list.Contains("На главную"),"saved + address + home");
            Require(!list.Contains("Проверить обновления"),"no second update");
            Require(list.Contains("Другой компьютер") && list.Contains("Настройки") &&
                    !list.Contains("Полная программа для Windows"),"no redundant setup in host");
            object view=Get(panel,"view");
            var asm=view.GetType().Assembly;
            var type=asm.GetType("Found");
            foreach(string ip in new[]{"127.0.0.1","192.0.2.15"})
            {
                object f=Activator.CreateInstance(type);
                type.GetField("Name").SetValue(f,ip=="127.0.0.1"?"Self-123":"Ноутбук");
                type.GetField("Ip").SetValue(f,ip);type.GetField("Port").SetValue(f,8787);
                type.GetField("Home").SetValue(f,"");type.GetField("At").SetValue(f,asm.GetType("Clock").GetProperty("Ms").GetValue(null,null));
                view.GetType().GetMethod("AddFound").Invoke(view,new[]{f});
            }
            Drain();Paint(panel,"network");
            Require(!Text(panel).Contains("Self-123") && Text(panel).Contains("Ноутбук"),"filter self keep remote");
            Call(view,"ShowAddr");Drain();Paint(panel,"address");Require(Text(panel).Contains("Адрес компьютера"),"manual");
            Call(view,"Back");Call(view,"ShowAbout");Drain();Paint(panel,"settings");Require(!Text(panel).Contains("Проверить обновления"),"settings");
            Call(view,"Back");
            var disc=Get(panel,"disc");
            for(int i=0;i<5;i++)
            {
                Require(Get(disc,"u")!=null,"search active");
                ((Action)Get(view,"ReturnHome"))(); Drain();
                Require(w.Content==home && Get(disc,"u")==null,"return home stops search");
                w.Content=panel; Drain();
            }
            Thread.Sleep(320);
            Require(!on && back==5 && File.ReadAllText(profile)==sample,"unchanged profile");
            Require(!PhoneCast.Srv.Run && PhoneCast.Inp.Dry, "inbound stays off");
            Require(!File.Exists(Path.Combine(dir,"update.log")),"no update");
            PhoneCast.Srv.Port=8796;
            PhoneCast.Ryadom.FindPort=18796;
            PhoneCast.Srv.Start();
            try {
                var sockets=System.Net.NetworkInformation.IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners();
                var here=Array.FindAll(sockets,ip=>ip.Port==8796);
                Require(here.Length==1 && System.Net.IPAddress.IsLoopback(here[0].Address) && PhoneCast.Inp.Dry,"only loopback and no input");
                Type url=asm.GetType("Url"),api=asm.GetType("Api");
                var target=url.GetMethod("Parse").Invoke(null,new object[]{"http://127.0.0.1:8796/"});
                var info=api.GetMethod("Probe").Invoke(null,new object[]{target});
                Require(info!=null,"embedded client + host /auth");
                string tok=(string)api.GetMethod("Login",new[]{url,typeof(string)}).Invoke(null,new object[]{target,PhoneCast.Srv.Pin});
                Require(tok!=null && tok.Length==32,"embedded client login");
                var store=Get(panel,"store");
                var pc=asm.GetType("Pc");
                var record=Activator.CreateInstance(pc,new object[]{"Test PC","","https://test.example.test",tok});
                store.GetType().GetMethod("Put",new[]{pc}).Invoke(store,new[]{record});
                store.GetType().GetMethod("Save").Invoke(store,null);
                Require(!File.ReadAllText(profile).Contains(tok),"no plaintext token");
                var restored=Activator.CreateInstance(store.GetType(),new object[]{dir});
                var saved=(System.Collections.IEnumerable)store.GetType().GetMethod("Pcs").Invoke(restored,null);
                bool matched=false;
                foreach(object entry in saved) if((string)Get(entry,"Token")==tok) matched=true;
                Require(matched,"saved login restored");
            } finally {PhoneCast.Srv.Stop();}
            w.Close();app.Shutdown();
            return 0;
        }
        catch(Exception e){Console.WriteLine(e);return 1;}
    }
}
