// Автономная проверка. Не запускает приложение, службу, UAC или рабочий стол.
using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Collections.Generic;

class SetupCheck
{
    public class Rule
    {
        public string Name {get;set;} public string Description {get;set;} public string ApplicationName {get;set;}
        public int Protocol {get;set;} public string LocalPorts {get;set;} public int Direction {get;set;}
        public int Profiles {get;set;} public string RemoteAddresses {get;set;} public bool EdgeTraversal {get;set;}
        public int Action {get;set;} public bool Enabled {get;set;}
        public string LocalAddresses {get;set;} public string RemotePorts {get;set;}
        public string ServiceName {get;set;} public object Interfaces {get;set;} public string InterfaceTypes {get;set;}
    }
    static void CheckNetworkAndCapture(Assembly a, Type svc, string dir)
    {
        var lan=a.GetType("PhoneCast.PrivateLan",true);
        var enc=a.GetType("PhoneCast.Enc",true);
        Check((bool)Invoke(svc,"UserCaptureAllowed",true,true,1,"Default") &&
              !(bool)Invoke(svc,"UserCaptureAllowed",true,true,1,"Winlogon") &&
              !(bool)Invoke(svc,"UserCaptureAllowed",true,true,1,"") &&
              !(bool)Invoke(svc,"UserCaptureAllowed",true,true,0,"Default") &&
              !(bool)Invoke(svc,"UserCaptureAllowed",false,true,1,"Default") &&
              !(bool)Invoke(svc,"UserCaptureAllowed",true,false,1,"Default"),
              "only WGC on the signed-in desktop uses the user session");
        Check((string)Invoke(svc,"CaptureReason","[gfxcapture] mock path 0x80070005 extra")=="WGC 0x80070005" &&
              (string)Invoke(svc,"CaptureReason","[av1_nvenc] mock username")=="NVENC" &&
              (string)Invoke(svc,"CaptureReason","mock private data 0x12345678")=="ffmpeg",
              "capture diagnostics discard raw output");
        var inp=a.GetType("PhoneCast.Inp",true);
        var beam=(IntPtr)inp.GetField("iBeam",flags).GetValue(null);
        Check(beam!=IntPtr.Zero && (int)Invoke(inp,"CursorKind",1,beam)==2 &&
              (int)Invoke(inp,"CursorKind",0,beam)==0 && (int)Invoke(inp,"CursorKind",1,IntPtr.Zero)==1,
              "Windows I-beam only when visible");
        Check((string)Invoke(inp,"CursorSuffix",2)=="1 i" && (string)Invoke(inp,"CursorSuffix",1)=="1" &&
              (string)Invoke(inp,"CursorSuffix",0)=="0","compatible cursor visibility and text shape");
        Check((int)Invoke(enc,"BackupFps",59,2560,1440)==30 && (int)Invoke(enc,"BackupFps",120,3840,2160)==20 &&
              (int)Invoke(enc,"BackupFps",60,1920,1080)==45 && (int)Invoke(enc,"BackupFps",120,1280,720)==60 &&
              (int)Invoke(enc,"BackupFps",15,2560,1440)==15,"limit GDI work by source size and requested fps");
        Check((System.Diagnostics.ProcessPriorityClass)Invoke(enc,"CapturePriority",true)==System.Diagnostics.ProcessPriorityClass.Normal &&
              (System.Diagnostics.ProcessPriorityClass)Invoke(enc,"CapturePriority",false)==System.Diagnostics.ProcessPriorityClass.High,
              "memory capture does not compete with foreground input at high priority");
        var machine=(string)a.GetType("PhoneCast.UserSetup",true).GetProperty("MachineExe",flags).GetValue(null,null);
        var r=new Rule{InterfaceTypes="All",LocalAddresses="*",RemotePorts="*"}; Invoke(lan,"Configure",r,machine,8878);
        Check(r.ApplicationName==machine && r.Protocol==6 && r.LocalPorts=="8878" && r.Direction==1 &&
              r.Profiles==2 && r.RemoteAddresses=="LocalSubnet" && !r.EdgeTraversal && r.Enabled && r.Action==1,"private LAN only, matching path and port");
        Check((int)Invoke(lan,"Find",(object)new Rule[]{r},8878)==1,"repeat install recognizes owned rule");
        Check((int)Invoke(lan,"Find",(object)new Rule[]{r,r},8878)==-1,"do not replace ambiguous rules");
        r.LocalAddresses="192.0.2.1";
        Check(!(bool)Invoke(lan,"Matches",r,8878),"preserve custom local addresses");
        r.LocalAddresses="*"; r.RemotePorts="1234";
        Check(!(bool)Invoke(lan,"Matches",r,8878),"preserve custom remote ports");
        r.RemotePorts="*"; r.Profiles=7;
        Check((int)Invoke(lan,"Find",(object)new Rule[]{r},8878)==-1,"preserve modified rules");
        bool rejected=false;
        try { Invoke(lan,"Configure",r,Path.Combine(dir,"other.exe"),8787); } catch(ArgumentException){rejected=true;}
        Check(rejected,"no arbitrary program exception");
        var rules=new List<Rule>();
        Func<object> make=delegate{return new Rule{InterfaceTypes="All",LocalAddresses="*",RemotePorts="*"};};
        Action<object> add=delegate(object v){rules.Add((Rule)v);};
        Action<string> rm=delegate(string name){rules.RemoveAll(delegate(Rule v){return v.Name==name;});};
        Func<int> apply=delegate{return (int)Invoke(lan,"Apply",rules,machine,8878,8879,make,add,rm);};
        Check(apply()==3 && rules.Count==2 && rules[0].Protocol==6 && rules[1].Protocol==17 &&
            rules[1].LocalPorts=="8879" && rules[1].Direction==1 && rules[1].ApplicationName==machine &&
            rules[1].Profiles==2 && rules[1].Enabled && rules[1].RemoteAddresses=="LocalSubnet" &&
            !rules[1].EdgeTraversal && rules[1].Action==1,"fresh installation covers discovery and login only in private subnet");
        Check(apply()==0 && rules.Count==2,"do not duplicate either permission");
        Rule existing=rules[0]; rules.RemoveAt(1);
        Check(apply()==2 && rules[0]==existing && rules.Count==2,"repair older TCP-only install");
        Check((bool)Invoke(lan,"RemoveOwned",rules,8878,8879,2,rm) && rules.Count==1 && rules[0]==existing,"undo only newly added UDP");
        Check(apply()==2,"repair after rollback");
        rules[1].Profiles=7;
        Check(apply()==-1 && !(bool)Invoke(lan,"RemoveOwned",rules,8878,8879,2,rm) && rules.Count==2,"preserve altered discovery rule");
        rules.Clear();
        Action<object> interrupt=delegate(object value){if(((Rule)value).Protocol==17) throw new IOException();add(value);};
        rejected=false;
        try { Invoke(lan,"Apply",rules,machine,8878,8879,make,interrupt,rm); } catch(IOException){rejected=true;}
        Check(rejected && rules.Count==0,"failed UDP addition rolls back new TCP");
        rules.Add(existing);
        rejected=false;
        try { Invoke(lan,"Apply",rules,machine,8878,8879,make,interrupt,rm); } catch(IOException){rejected=true;}
        Check(rejected && rules.Count==1 && rules[0]==existing,"failed repair keeps pre-existing TCP");
        Rule block=new Rule{Enabled=true,Direction=1,Action=0,ApplicationName=machine,Protocol=17,Profiles=2,LocalPorts="8788"};
        rules.Add(block);
        Check((bool)Invoke(lan,"HasBlock",rules,machine),"detect matching private deny");
        block.Profiles=4;
        Check(!(bool)Invoke(lan,"HasBlock",rules,machine),"ignore public-only deny");
        foreach(int profile in new int[]{0,1,2,4,6})
        {
            object[] scenario={profile,true,false,1,0,false};
            string reason=(string)Invoke(lan,"Explain",scenario);
            Check((bool)scenario[5]==(profile==2) && (profile!=4 || reason.Contains("общедоступный")),"only verified private profile can offer repair "+profile);
        }
        foreach(object[] scenario in new object[][]{new object[]{2,true,true,1,0,false},new object[]{2,false,false,0,0,false},
            new object[]{2,true,false,1,1,false},new object[]{2,true,false,1,-1,false}})
        {
            Invoke(lan,"Explain",scenario);
            Check(!(bool)scenario[5],"no repair for denied, ordinary, intact or modified rules");
        }
        var bot=a.GetType("PhoneCast.Bot",true);
        Check((string)Invoke(bot,"PairDigits","/start")=="" && (string)Invoke(bot,"PairDigits","/menu")=="" &&
            (string)Invoke(bot,"PairDigits","abc123")=="" && (string)Invoke(bot,"PairDigits","123 4567")=="","commands and non-codes are not credential attempts");
        Check((string)Invoke(bot,"PairDigits","001\u202f234")=="001234" && (string)Invoke(bot,"PairDigits","001 234")=="001234",
              "accept formatted PIN with leading zeroes");
        bot.GetField("token",flags).SetValue(null,"offline-fixture");
        foreach(int code in new int[]{0,401,404,409,429})
        {
            string reason=(string)Invoke(bot,"PollError",code);
            bot.GetField("State",flags).SetValue(null,reason);
            Check((string)Invoke(bot,"DisplayState")==reason && !(bool)bot.GetProperty("ReadyToPair",flags).GetValue(null,null),
                "unpaired bot shows actual failure "+code);
        }
        Check(((string)Invoke(bot,"ConnectionError",System.Net.WebExceptionStatus.NameResolutionFailure)).Contains("DNS")
            && ((string)Invoke(bot,"ConnectionError",System.Net.WebExceptionStatus.Timeout)).Contains("нет ответа")
            && ((string)Invoke(bot,"ConnectionError",System.Net.WebExceptionStatus.TrustFailure)).Contains("защищённое")
            && ((string)Invoke(bot,"ConnectionError",System.Net.WebExceptionStatus.ProxyNameResolutionFailure)).Contains("прокси"),
            "separate network, DNS, proxy and TLS diagnostics");
        bot.GetField("State",flags).SetValue(null,"жду код в чате");
        Check((bool)bot.GetProperty("ReadyToPair",flags).GetValue(null,null),"ready only after Telegram answers");
        bot.GetField("replyError",flags).SetValue(null,"send failed");
        Check((string)Invoke(bot,"DisplayState")=="send failed" && !(bool)bot.GetProperty("ReadyToPair",flags).GetValue(null,null),"reply errors visible before binding");
        bot.GetField("replyError",flags).SetValue(null,"");
        bot.GetField("token",flags).SetValue(null,"");
        bot.GetField("State",flags).SetValue(null,"выключен");
        string ordinary=Path.Combine(dir,"Programs","Компьютер рядом","Телефон на экране.exe");
        Func<ProcessStartInfo,int> prompt=delegate(ProcessStartInfo psi) {
            Check(psi.Verb=="runas" && psi.Arguments=="--install-service --private-lan","full install includes disclosed private rule");
            return 0;
        };
        Invoke(svc,"Request",ordinary,true,prompt);
        Func<ProcessStartInfo,int> blocked=delegate{return 4;};
        Check(((string)Invoke(svc,"Request",ordinary,true,blocked)).Contains("брандмауэре"),"service success with firewall warning");
        foreach(int t in new int[]{1,5})
            Check((bool)Invoke(enc,"StartsFrame",t,(byte)128) && !(bool)Invoke(enc,"StartsFrame",t,(byte)64),"multi-slice boundary "+t);
        enc.GetField("EncLocked",flags).SetValue(null,true);
        enc.GetField("EncIdx",flags).SetValue(null,7);
        enc.GetField("fails",flags).SetValue(null,12);
        Check((bool)Invoke(enc,"RestartSearch") && (int)enc.GetField("EncIdx",flags).GetValue(null)==0 &&
              (int)enc.GetField("seekRun",flags).GetValue(null)==0 && !(bool)enc.GetField("EncLocked",flags).GetValue(null),"retry starts on NVENC with zero failures");
        string grab=(string)Invoke(enc,"GdiGrab",30,20,40,801,601,1200,900);
        var names=(string[])enc.GetField("EncNames",flags).GetValue(null);
        string args=(string)Invoke(enc,"Args",Array.IndexOf(names,"gdi"),grab,4500,25,false,30,"640:480");
        Check(args.Contains("-filter_threads 1 -f gdigrab ") && args.Contains(" -draw_mouse 0 -offset_x 20 -offset_y 40 -video_size 800x600") &&
              args.Contains("scale=640:480") && args.Contains("libx264") && !args.Contains("d3d11"),"bounded CPU capture, resize and one cursor");
        rejected=false;
        try { Invoke(enc,"GdiGrab",30,10,0,800,600,800,600); } catch(ArgumentOutOfRangeException){rejected=true;}
        Check(rejected,"reject out-of-display GDI area");
        Check((string)Invoke(enc,"CleanGrab",12L,120,0,0,1920,1080,1920,1080) ==
            "gfxcapture=hmonitor=12:capture_cursor=0:max_framerate=120","phone pointer with cursorless frames");
        Check(((string)Invoke(enc,"CleanGrab",12L,60,40,30,1280,720,1920,1080)).EndsWith(
            ":crop_left=40:crop_top=30:crop_right=600:crop_bottom=330"),"phone zoom");
        Check(Invoke(enc,"CleanGrab",0L,60,0,0,800,600,800,600)==null &&
            Invoke(enc,"CleanGrab",12L,60,10,0,800,600,800,600)==null,"invalid capture fallback");
        Check(((string)Invoke(enc,"DesktopGrab",60,"",2)).EndsWith("draw_mouse=1") &&
              ((string)Invoke(enc,"DesktopGrab",60,"",0)).EndsWith("draw_mouse=0"),"native and legacy");
        rejected=false;
        try { Invoke(enc,"DesktopGrab",60,"",1); } catch(ArgumentException){rejected=true;}
        Check(rejected,"never fall back to baked-in cursor");
        foreach (string kind in new[]{"nvenc","qsv","amf","cpu"})
        {
            foreach(bool useAv1 in kind=="nvenc" ? new[]{true,false} : new[]{false})
            {
                string clean=(string)Invoke(enc,"Args",Array.IndexOf(names,kind),grab,4500,25,useAv1,30,"640:480");
                Check(clean.Contains(" -draw_mouse 0 ") && clean.Contains("scale=640:480") &&
                      clean.Contains(kind=="cpu"?"libx264":(useAv1?"av1_":"h264_")+kind) &&
                      !clean.Contains("ddagrab") && !clean.Contains("hwdownload") &&
                      !clean.Contains("d3d11"),"clean fallback on "+kind+(useAv1?" AV1":" H264"));
            }
        }
        object aCursor=new object(), bCursor=new object();
        var requested=enc.GetField("requestedCursor",flags);
        Invoke(enc,"Who",aCursor,"one",2);
        Check((int)requested.GetValue(null)==2,"native viewer");
        Invoke(enc,"Who",bCursor,"two",1);
        Check((int)requested.GetValue(null)==1,"clean wins on shared capture");
        Invoke(enc,"Who",bCursor,null,0);
        Check((int)requested.GetValue(null)==2,"restore native");
        Invoke(enc,"Who",aCursor,null,0);
        Check((int)requested.GetValue(null)==0,"no viewer state leaked");
        for(int i=0;i<names.Length;i++)
        {
            Invoke(enc,"Av1Can",i);
            if(i!=Array.IndexOf(names,"gdi") && !((string)Invoke(enc,"Args",i,"ddagrab",4000,25,false,30,"")).Contains("ddagrab"))
                throw new Exception("lost desktop capture");
        }
        Check(names.Length==9,"eight D3D paths and GDI");
        enc.GetField("seekRun",flags).SetValue(null,names.Length);
        Check((int)enc.GetProperty("FirstFrameMs",flags).GetValue(null,null)==0,"immediate JPEG after last failure");
        Invoke(enc,"FailReset",true);
        Check((int)enc.GetProperty("FirstFrameMs",flags).GetValue(null,null)>0,"a new session may retry H.264");
    }
    const BindingFlags flags = BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Static;
    const BindingFlags ui = BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.Instance;
    static int count;
    static void Check(bool value, string test)
    {
        if (!value) throw new Exception(test);
        ++count; Console.WriteLine("OK " + test);
    }
    static object Invoke(Type t, string name, params object[] a)
    {
        try { return t.GetMethod(name,flags).Invoke(null,a); }
        catch(TargetInvocationException e) { throw e.InnerException; }
    }
    static void TextElementFont(Border panel, Window w) { System.Windows.Documents.TextElement.SetFontFamily(panel,w.FontFamily); }
    static void Draw(Window w, string path)
    {
        FrameworkElement p = (FrameworkElement)w.Content;
        var panel = new Border { Width=520, Background=w.Background, Child=null };
        TextElementFont(panel,w);
        w.Content=null;
        panel.Child=p;
        panel.Measure(new Size(520,Double.PositiveInfinity));
        panel.Arrange(new Rect(panel.DesiredSize));
        panel.UpdateLayout();
        var b=new RenderTargetBitmap(520,(int)Math.Ceiling(panel.ActualHeight),96,96,PixelFormats.Pbgra32);
        b.Render(panel);
        var e=new PngBitmapEncoder(); e.Frames.Add(BitmapFrame.Create(b));
        using(var s=File.Create(path)) e.Save(s);
        panel.Child=null;
        w.Content=p;
    }
    [STAThread] static int Main(string[] args)
    {
        try
        {
            string dir=args[1], src=Path.Combine(dir,"normal"), stage=Path.Combine(dir,"machine");
            Assembly a=Assembly.LoadFile(args[0]);
            var t=a.GetType("SetupFiles",true); var window=a.GetType("SetupWindow",true);
            var svc=a.GetType("PhoneCast.Svc",true);
            CheckNetworkAndCapture(a,svc,dir);
            Invoke(a.GetType("T",true),"Init");
            var w=(Window)Activator.CreateInstance(window,new object[]{src});
            var full=(RadioButton)window.GetField("Full",ui).GetValue(w);
            var ordinaryChoice=(RadioButton)window.GetField("Normal",ui).GetValue(w);
            var next=(Button)window.GetField("Next",ui).GetValue(w);
            Check(ordinaryChoice.IsChecked==true && full.IsChecked==false && (string)next.Content=="Установить","ordinary selected");
            Draw(w,Path.Combine(dir,"normal.png"));
            full.IsChecked=true;
            Check(full.IsChecked==true && ordinaryChoice.IsChecked==false && (string)next.Content=="Установить","full selected in one step");
            var modeLabel=(TextBlock)window.GetField("modeDescription",ui).GetValue(w);
            Check(modeLabel.Text.Contains("до входа в Windows") && modeLabel.Text.Contains("Брандмауэр")
                && modeLabel.Text.IndexOf("служб",StringComparison.OrdinalIgnoreCase)<0 &&
                ((string)full.Content).Contains("администратора"),"full explains sign-in, elevation and firewall");
            Draw(w,Path.Combine(dir,"full.png"));
            ordinaryChoice.IsChecked=true;
            Check(full.IsChecked==false && (string)next.Content=="Установить","back to ordinary");
            int installs=0,preps=0,calls=0;
            Action install=delegate {installs++;};
            Func<string> prepare=delegate {preps++;return "";};
            Func<string> ask=delegate {calls++;return "";};
            Check((string)Invoke(t,"Run",false,install,prepare,ask)=="" && installs==1 && preps==0 && calls==0,"ordinary never requests elevation");
            Check((string)Invoke(t,"Run",true,install,prepare,ask)=="" && installs==2 && preps==1 && calls==1,"explicit full only once");
            Func<string> offline=delegate{return "offline";};
            Check((string)Invoke(t,"Run",true,install,offline,ask)=="offline" && calls==1,"offline keeps ordinary");
            string pc=Path.Combine(src,"Телефон на экране.exe");
            Func<ProcessStartInfo,int> cancel=delegate(ProcessStartInfo psi) {
                Check(psi.UseShellExecute && psi.Verb=="runas" && psi.FileName==pc && psi.Arguments=="--install-service","standard Windows prompt only for service");
                throw new Win32Exception(1223);
            };
            string reason=(string)Invoke(svc,"Request",pc,true,cancel);
            Check(reason.Contains("отменено") && reason.Contains("Обычная"),"UAC cancellation");
            Func<ProcessStartInfo,int> denied=delegate {return 1;};
            Check(((string)Invoke(svc,"Request",pc,true,denied)).Length>0,"service error");
            Func<ProcessStartInfo,int> approved=delegate {return 0;};
            Check((string)Invoke(svc,"Request",pc,true,approved)=="","approved request");
            window.GetMethod("Result",ui).Invoke(w,new object[]{true,false,reason});
            Draw(w,Path.Combine(dir,"declined.png"));
            window.GetMethod("Result",ui).Invoke(w,new object[]{true,true,""});
            var options=(StackPanel)window.GetField("options",ui).GetValue(w);
            Check(((TextBlock)options.Children[1]).Text.Contains("до входа в Windows"),"full result describes automatic startup");
            Draw(w,Path.Combine(dir,"installed.png"));
            var menu=Path.Combine(dir,"menu"); Action<string> link=delegate(string exe){Invoke(t,"Shortcut",exe,menu);};
            Invoke(t,"Install",src,link);
            Check(File.Exists(Path.Combine(menu,"Компьютер рядом.lnk")) && File.Exists(pc),"start shortcut and executable in test folder");
            // Имитация занятого файла при обновлении предыдущего комплекта.
            string repair=Path.Combine(dir,"repair"), old=Path.Combine(repair,Path.GetFileName(pc));
            Directory.CreateDirectory(Path.Combine(repair,"app"));
            File.WriteAllText(old,"previous pc");
            File.WriteAllText(old+".man","previous manifest");
            string locked=Path.Combine(repair,"app","ryadom-pc.json");
            File.WriteAllText(locked,"previous metadata");
            bool lockFailed=false, linked=false;
            Action<string> mark=delegate {linked=true;};
            using(File.OpenRead(locked))
            {
                try { Invoke(t,"Install",repair,mark); } catch(IOException) { lockFailed=true; }
            }
            Check(lockFailed && !linked,"locked client stops install before shortcut");
            Check(File.ReadAllText(old)=="previous pc" && File.ReadAllText(old+".man")=="previous manifest"
                && File.ReadAllText(locked)=="previous metadata" && !File.Exists(old+".sig")
                && Directory.GetFiles(Path.GetDirectoryName(locked)).Length==1,
                "locked client restores complete previous set");
            Invoke(t,"Install",repair,mark);
            Check(linked && File.Exists(old+".sig") && Directory.GetFiles(Path.GetDirectoryName(locked)).Length==6,
                "retry after unlock");
            string clean=Path.Combine(dir,"without-menu");
            bool noMenu=false;
            Action<string> failLink=delegate {throw new IOException("menu unavailable");};
            try { Invoke(t,"Install",clean,failLink); } catch(IOException) { noMenu=true; }
            Check(noMenu && Directory.GetFiles(clean,"*",SearchOption.AllDirectories).Length==0,
                "failed shortcut leaves no partial install");
            string retry=Path.Combine(clean,Path.GetFileName(pc));
            File.WriteAllText(retry,"keep me");
            FileStream busy=null;
            bool saved=false;
            Action<string> lockPc=delegate(string path) { busy=File.OpenRead(path); throw new IOException("menu unavailable"); };
            try { Invoke(t,"Install",clean,lockPc); }
            catch(IOException ex) { saved=ex.Message.Contains(".install-"); }
            finally { if(busy!=null) busy.Dispose(); }
            string[] left=Directory.GetFiles(clean,"*.previous",SearchOption.AllDirectories);
            Check(saved && left.Length==1 && File.ReadAllText(left[0])=="keep me",
                "second lock during rollback preserves backup and reports location");
            // Повреждаем лишь вложенные данные в копии в памяти. Диск с выпуском не меняем.
            byte[] image=File.ReadAllBytes(args[0]);
            byte[] metadata=File.ReadAllBytes(Path.Combine(src,"app","ryadom-pc.json"));
            int offset=-1;
            for (int i=0; i<=image.Length-metadata.Length; i++)
            {
                if (image[i]!=metadata[0]) continue;
                int j=1;
                while(j<metadata.Length && image[i+j]==metadata[j]) j++;
                if (j!=metadata.Length) continue;
                // Такое же описание вложено в подписанный exe ПК. Повреждаем
                // только внешний ресурс установщика и не затрагиваем сам exe.
                image[i]^=1;
                using(var probe=Assembly.Load(image).GetManifestResourceStream("setup.ryadom-pc.json"))
                {
                    if(probe==null) throw new Exception("missing setup metadata");
                    if(probe.ReadByte()==metadata[0]) { image[i]^=1; continue; }
                }
                image[i]^=1;
                if (offset!=-1) throw new Exception("ambiguous setup resource");
                offset=i;
            }
            if(offset<0) throw new Exception("missing test data");
            image[offset]^=1;
            Type broken=Assembly.Load(image).GetType("SetupFiles",true);
            string badRoot=Path.Combine(dir,"bad-client");
            bool rejected=false;
            linked=false;
            try { Invoke(broken,"Install",badRoot,mark); }
            catch(IOException ex) { rejected=ex.Message.Contains("ryadom-pc.json"); }
            Check(rejected && !linked && Directory.GetFiles(badRoot,"*",SearchOption.AllDirectories).Length==0,
                "bad client rejected before ordinary installation");
            string original = Path.Combine(menu,"Компьютер рядом.lnk");
            Check(String.Equals((string)Invoke(t,"ShortcutTarget",original),pc,StringComparison.OrdinalIgnoreCase),"Cyrillic shortcut target");
            var otherMenu=Path.Combine(dir,"Меню 文字");
            string other=Path.Combine(otherMenu,"Компьютер рядом.lnk");
            string alternative=Path.Combine(otherMenu,"Компьютер рядом (этот пользователь).lnk");
            Invoke(t,"Shortcut",args[0],otherMenu);
            Invoke(t,"Shortcut",pc,otherMenu);
            Invoke(t,"Shortcut",pc,otherMenu);
            Check(String.Equals((string)Invoke(t,"ShortcutTarget",other),args[0],StringComparison.OrdinalIgnoreCase)
                && String.Equals((string)Invoke(t,"ShortcutTarget",alternative),pc,StringComparison.OrdinalIgnoreCase),
                "foreign shortcut kept, alternate works on repair with mixed scripts");
            bool occupied=false;
            try { Invoke(t,"Shortcut",Path.Combine(dir,"SetupCheck.exe"),otherMenu); } catch(IOException){occupied=true;}
            Check(occupied && Directory.GetFiles(otherMenu).Length==2,"both shortcuts occupied");
            Check(Directory.GetFiles(Path.Combine(src,"app")).Length==6 && !Directory.Exists(Path.Combine(src,"txt")),"only clean client packages");
            string txt=Path.Combine(src,"txt");
            Directory.CreateDirectory(txt);
            File.WriteAllText(Path.Combine(txt,"state.txt"),"fixture");
            File.WriteAllText(Path.Combine(txt,"updates-local.only"),"");
            File.WriteAllText(Path.Combine(txt,"trace.log"),"fixture");
            Invoke(t,"Install",src,link);
            Check(File.ReadAllText(Path.Combine(txt,"state.txt"))=="fixture","settings kept after repair");
            Check(File.Exists(Path.Combine(txt,"updates-local.only")),"local channel survives repair");
            File.WriteAllText(Path.Combine(txt,"upd-max.txt"),"900000");
            bool blocked=false;
            try {Invoke(t,"Install",src,link);} catch(IOException) { blocked=true; }
            Check(blocked,"no downgrade");
            File.Delete(Path.Combine(txt,"upd-max.txt"));
            var signed=Assembly.LoadFile(pc);
            var mode=signed.GetType("PhoneCast.UserSetup",true);
            string normal=(string)Invoke(mode,"Folder",dir);
            Check((bool)Invoke(mode,"Ordinary",Path.Combine(normal,Path.GetFileName(pc))) && !(bool)Invoke(mode,"Ordinary",pc),"managed and portable paths separated");
            if (args.Length>2)
            {
                bool online = args[2] == "--online";
                bool faults = args.Length==4 && args[3].StartsWith("http://127.0.0.1:",StringComparison.Ordinal);
                if (online)
                    Check(!Directory.Exists(Path.Combine(src,"program")) &&
                          !Directory.Exists(Path.Combine(src,"program-zagruzka")), "first run, no component cache");
                // В автономном режиме передаём полные .part, при --online сеть штатная.
                var parts=(Array)a.GetType("PhoneCast.Chasti",true).GetField("All",flags).GetValue(null);
                foreach (object part in parts)
                {
                    string id=(string)part.GetType().GetField("Id").GetValue(part);
                    string file=Path.GetFileName((string)part.GetType().GetField("Url").GetValue(part));
                    long size=(long)part.GetType().GetField("Size").GetValue(part);
                    string tmp=Path.Combine(src,"program-zagruzka",id);
                    if (online || faults) continue;
                    Directory.CreateDirectory(tmp);
                    string archive=Path.Combine(args[2],file);
                    Check(new FileInfo(archive).Length==size,"official size "+id);
                    File.Copy(archive,Path.Combine(tmp,file+".part"));
                }
                if (faults)
                {
                    var endpoint=a.GetType("PhoneCast.Chasti",true).GetField("testBase",flags);
                    endpoint.SetValue(null,args[3]+"/bad");
                    string error=(string)window.GetMethod("Prepare",ui).Invoke(w,null);
                    Check(error.Length>0 && !File.Exists(Path.Combine(src,"program","scrcpy.exe"))
                        && !File.Exists(Path.Combine(src,"program","adb.exe"))
                        && Directory.GetFiles(src,"*.part",SearchOption.AllDirectories).Length==0,
                        "corrupted download rejected before extraction");
                    endpoint.SetValue(null,args[3]+"/cut");
                }
                string prepared=(string)window.GetMethod("Prepare",ui).Invoke(w,null);
                Check(prepared=="",(online ? "online install without cache: " : "real decompression before elevation: ")+prepared);
                var prog=Path.Combine(src,"program");
                Check(File.Exists(Path.Combine(prog,"scrcpy.exe")) && File.Exists(Path.Combine(prog,"ffmpeg.exe")),"components ready");
                File.WriteAllText(Path.Combine(prog,"extra.dll"),"fixture");
                Directory.CreateDirectory(stage);
                Invoke(mode,"Stage",src,stage);
                Check(!File.Exists(Path.Combine(stage,"program","extra.dll")) && !File.Exists(Path.Combine(stage,"txt","trace.log")) &&
                    File.ReadAllText(Path.Combine(stage,"txt","state.txt"))=="fixture","verified components and explicit settings only");
                Check(Directory.GetFiles(Path.Combine(stage,"app")).Length==6,"same six clients in full mode");
                Check(File.Exists(Path.Combine(stage,"txt","updates-local.only")),"local channel survives switching to full mode");
                File.AppendAllText(Path.Combine(prog,"adb.exe"),"fixture");
                blocked=false;
                try { Invoke(mode,"Stage",src,Path.Combine(dir,"bad")); } catch(IOException) {blocked=true;}
                Check(blocked,"component mismatch rejected before service registration");
                string active=Path.Combine(dir,"installed");
                Invoke(mode,"Publish",stage,active);
                Check(File.Exists(Path.Combine(active,"Телефон на экране.exe")),"prepared profile becomes active");
                string again=Path.Combine(dir,"again");
                Directory.CreateDirectory(again);
                File.WriteAllText(Path.Combine(again,"new"),"fixture");
                Invoke(mode,"Publish",again,active);
                Check(File.Exists(Path.Combine(active,"new")) && !File.Exists(Path.Combine(active,"txt","state.txt"))
                    && Directory.GetDirectories(dir,"installed.previous-*").Length==1,"re-enabling archives previous service profile");
                string foreign=Path.Combine(dir,"foreign");
                Directory.CreateDirectory(foreign);
                Directory.CreateDirectory(again);
                File.WriteAllText(Path.Combine(foreign,"other"),"fixture");
                blocked=false;
                try {Invoke(mode,"Publish",again,foreign);} catch(IOException) {blocked=true;}
                Check(blocked && File.Exists(Path.Combine(foreign,"other")),"unrelated folder preserved");
            }
            var core=signed.GetType("Core",true);
            core.GetField("Shot",flags).SetValue(null,true);
            Invoke(signed.GetType("T",true),"Init");
            Invoke(core,"Init");
            var diag=signed.GetType("LanWindow",true);
            var page=(Window)Activator.CreateInstance(diag);
            var label=(TextBlock)diag.GetField("status",ui).GetValue(page);
            label.Text="У этой сети общедоступный профиль. "+signed.GetType("PhoneCast.PrivateLan",true).GetField("TrustHint",flags).GetRawConstantValue();
            ((TextBlock)diag.GetField("address",ui).GetValue(page)).Text="Открой в браузере телефона\nhttp://192.0.2.1:8787/";
            Check(((FrameworkElement)diag.GetField("repair",ui).GetValue(page)).Visibility==Visibility.Collapsed && page.Content is ScrollViewer,"diagnosis defaults read-only and scrollable");
            Draw(page,Path.Combine(dir,"lan.png"));
            var tg=signed.GetType("PhoneCast.Bot",true);
            tg.GetField("token",flags).SetValue(null,"offline-fixture");
            string tgOffline=(string)Invoke(tg,"PollError",0);
            tg.GetField("State",flags).SetValue(null,tgOffline);
            var botUI=signed.GetType("BotWindow",true);
            var botWindow=(Window)Activator.CreateInstance(botUI);
            Check(((TextBlock)botUI.GetField("state",ui).GetValue(botWindow)).Text.Contains("api.telegram.org") &&
                ((FrameworkElement)botUI.GetField("pairNew",ui).GetValue(botWindow)).Visibility==Visibility.Collapsed,
                "bot settings show offline error and hide invitation");
            Draw(botWindow,Path.Combine(dir,"bot-offline.png"));
            botWindow.Close();
            var main=signed.GetType("MainWindow",true);
            Window mw=(Window)Activator.CreateInstance(main);
            main.GetMethod("RefreshBot",ui).Invoke(mw,null);
            Check(((TextBlock)main.GetField("botSt",ui).GetValue(mw)).Text.Contains("api.telegram.org"),
                "main window displays unpaired connection error");
            tg.GetField("token",flags).SetValue(null,"");
            tg.GetField("State",flags).SetValue(null,"выключен");
            var btn=(FrameworkElement)main.GetField("svcBtn",ui).GetValue(mw);
            var card=(FrameworkElement)btn.Parent;
            while (card.Parent!=null && !(card is Border)) card=(FrameworkElement)card.Parent;
            Check(card is Border && btn.Visibility==Visibility.Visible && ((TextBlock)((Border)btn).Child).Text=="Включить полный доступ","in-app upgrade available");
            var hint=(TextBlock)main.GetField("svcSt",ui).GetValue(mw);
            Check(hint.Text.Contains("до входа в Windows") && hint.Text.Contains("администратора")
                && hint.Text.IndexOf("служб",StringComparison.OrdinalIgnoreCase)<0,"mode describes features and privileges");
            var update=(FrameworkElement)main.GetField("updateBtn",ui).GetValue(mw);
            Check(update.Visibility==Visibility.Collapsed && update.Focusable,"no update prompt in preview");
            var run=main.GetMethod("RunManualUpdate",ui);
            var streamClients=signed.GetType("PhoneCast.Enc",true).GetField("Clients",flags);
            var input=signed.GetType("PhoneCast.Inp",true).GetField("LastInput",flags);
            var now=signed.GetType("Tk",true).GetProperty("Now",flags);
            streamClients.SetValue(null,1);
            input.SetValue(null,now.GetValue(null,null));
            int starts=0;
            Func<string> start=delegate {starts++;return "";};
            try
            {
                Check((bool)main.GetMethod("UpdateInUse",ui).Invoke(mw,null),"stream blocks automatic updates");
                main.GetField("instBusy",ui).SetValue(mw,true);
                run.Invoke(mw,new object[]{start});
                Check(starts==0 && ((TextBlock)main.GetField("updateFeedback",ui).GetValue(mw)).Visibility==Visibility.Visible,
                    "installation protected, inline feedback");
                main.GetField("instBusy",ui).SetValue(mw,false);
                run.Invoke(mw,new object[]{new Func<string>(delegate { return "package error"; })});
                Check(((TextBlock)main.GetField("updateFeedback",ui).GetValue(mw)).Text=="package error",
                    "validation error inline, retry possible");
                run.Invoke(mw,new object[]{start});
                run.Invoke(mw,new object[]{start});
                Check(starts==1,"one manual update during remote viewing and input, no confirmation");
            }
            finally {streamClients.SetValue(null,0);input.SetValue(null,0);}
            var scroll=mw.Content as ScrollViewer;
            Check(scroll!=null && scroll.VerticalScrollBarVisibility==ScrollBarVisibility.Auto && btn.Focusable,
                "main window scrolls and upgrade button accepts keyboard focus");
            Action<string> openPage = delegate(string name) {
                main.GetMethod("Navigate",ui).Invoke(mw,new object[] { main.GetField(name,ui).GetValue(mw) });
                scroll.UpdateLayout();
            };
            openPage("startupPage");
            var compact=new Size(650,180);
            scroll.Measure(compact);
            scroll.Arrange(new Rect(compact));
            scroll.UpdateLayout();
            scroll.ScrollToBottom();
            scroll.UpdateLayout();
            var y=btn.TranslatePoint(new Point(),scroll).Y;
            Check(scroll.ScrollableHeight>0 && y>=0 && y+btn.ActualHeight<=compact.Height,
                "upgrade button fits after scrolling on small desktop");
            openPage("updatesPage");
            // На стенде сетевой канал выключен. Раскрываем ту же карточку, что в рабочей версии.
            var status=(FrameworkElement)main.GetField("updateStatus",ui).GetValue(mw);
            ((FrameworkElement)((FrameworkElement)status.Parent).Parent).Visibility=Visibility.Visible;
            update.Visibility=Visibility.Visible;
            scroll.InvalidateMeasure();
            scroll.Measure(compact);
            scroll.Arrange(new Rect(compact));
            scroll.UpdateLayout();
            update.BringIntoView();
            scroll.UpdateLayout();
            var updatePos=update.TranslatePoint(new Point(),scroll);
            Check(update.ActualWidth>0 && updatePos.X>=0 && updatePos.X+update.ActualWidth<=compact.Width &&
                updatePos.Y>=0 && updatePos.Y+update.ActualHeight<=compact.Height,"local update fits on small desktop");
            ((Panel)card.Parent).Children.Remove(card);
            Window preview=new Window { Content=card, Background=w.Background, FontFamily=w.FontFamily };
            Draw(preview,Path.Combine(dir,"later.png"));
            Console.WriteLine("PASS "+count);
            return 0;
        }
        catch(Exception ex) {Console.WriteLine(ex);return 1;}
    }
}
