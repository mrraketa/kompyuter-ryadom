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
            Require(Text(home).Contains("Подключиться к другому ПК"),"button when access closed");
            bool on=false;int back=0;
            var panel=PhoneCast.Ryadom.CreateViewer(w,delegate{back++;Call(w,"GoHome");},delegate{},delegate(bool active){on=active;});
            typeof(MainWindow).GetField("viewer",BindingFlags.NonPublic|BindingFlags.Instance).SetValue(w,panel);
            w.SizeToContent=SizeToContent.Manual;w.Height=720;w.Content=panel;Drain();
            Paint(panel,"viewer");
            string list=Text(panel);
            Require(list.Contains("Домашний ПК") && list.Contains("Ввести адрес вручную") && list.Contains("Подключиться") && list.Contains("На главную"),"saved + address + home");
            Require(!list.Contains("Проверить обновления"),"no second update");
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
