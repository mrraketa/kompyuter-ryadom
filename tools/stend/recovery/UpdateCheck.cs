// Запускается через update-check.ps1. Файлы настоящие, SCM подменён только в этом тесте.
using System;
using System.IO;
using System.Security.Cryptography;
using PhoneCast;

class UpdateCheck
{
    sealed class Service : IUpdateService, IDisposable
    {
        public string Host { get; set; }
        public int Starts, Stops;
        public string Fault;
        public bool Running = true;
        public FileStream Handle;
        public void CheckRunning()
        {
            if (!Running || (Fault == "lost" && Starts == 1))
                throw new IOException("service unavailable");
        }
        public void Stop()
        {
            ++Stops;
            if (Fault == "stop") throw new IOException("stop refused");
            if (Fault != "locked") Dispose();
            Running = false;
        }
        public void Start()
        {
            if (Running) return;
            ++Starts;
            if (Fault == "both-starts" || (Fault == "start" && Starts == 1)) throw new IOException("start refused");
            if (Handle == null) Handle = File.OpenRead(Host);
            Running = true;
        }
        public void Dispose() { if (Handle != null) Handle.Dispose(); Handle = null; }
    }

    static string Hash(string file)
    {
        using (var sha = SHA256.Create())
        using (var stream = File.OpenRead(file))
            return BitConverter.ToString(sha.ComputeHash(stream)).Replace("-","").ToLowerInvariant();
    }

    static void Check(bool ok, string s) { if (!ok) throw new Exception(s); }
    static void Reject(Action f)
    {
        try { f(); } catch (IOException) { return; }
        throw new Exception("unexpected allow");
    }

    static void Binding()
    {
        string exe = UserSetup.MachineExe;
        string host = Path.Combine(UserSetup.MachineDir, "service", "host.exe");
        string full = "\"" + host + "\" --service \"" + exe + "\"";
        string profile = Path.Combine(UserSetup.Folder(@"C:\Test\Local"), UserSetup.FileName);
        string portable = Path.Combine(@"C:\Test\Portable", UserSetup.FileName);
        string oldHost = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
                                      "TelefonNaEkrane", "host.exe");
        string old = "\"" + oldHost + "\" --service \"" + portable + "\"";
        Check(UpdateService.SelectHost(exe, full, true, true) == host, "machine");
        Check(UpdateService.SelectHost(portable, old, true, true) == oldHost, "portable");
        Check(UpdateService.SelectHost(profile, null, false, false) == null, "ordinary");
        Check(UpdateService.SelectHost(portable, full, true, false) == null, "independent");
        Reject(delegate { UpdateService.SelectHost(exe, old, true, true); });
        Reject(delegate { UpdateService.SelectHost(exe, full, false, true); });
        Reject(delegate { UpdateService.SelectHost(portable, old, true, false); });
        Reject(delegate { UpdateService.SelectHost(profile, full, true, false); });
        Reject(delegate { UpdateService.SelectHost(portable, null, false, true); });
        Console.WriteLine("OK service binding, profile and legacy (9)");
        Check(Svc.SameApplication(exe,exe,false),"machine path");
        Check(Svc.SameApplication(exe,profile,false),"user fallback");
        Check(!Svc.SameApplication(exe,portable,false),"different installation");
        Check(!Svc.SameApplication(exe,Path.Combine(@"C:\Lab","update","swap.exe"),true),"unrelated swap");
        Check(Svc.SameApplication(exe,Path.Combine(UserSetup.MachineDir,"update","swap.exe"),true),"own swap");
        Check(Upd.LaunchArguments(new[]{"--closed"},false,8787)=="--swapped","stay closed");
        Check(Upd.LaunchArguments(new[]{"--sha","hash"},false,8787)=="--cast-on --swapped","prior release");
        Check(Upd.LaunchArguments(new[]{"--closed"},true,8796)=="--port 8796 --no-input --swapped","isolated test");
        Console.WriteLine("OK own processes, access mode, --port (8)");
    }

    static void One(string root, string update, string fault)
    {
        string dir = Path.Combine(root, fault);
        Directory.CreateDirectory(Path.Combine(dir,"service"));
        Directory.CreateDirectory(Path.Combine(dir,"update"));
        string exe = Path.Combine(dir, UserSetup.FileName);
        string host = Path.Combine(dir,"service","host.exe");
        string pack = Path.Combine(dir,"update",UserSetup.FileName);
        string src = Path.Combine(dir,"update","swap.exe");
        string hash = Hash(update);
        string floor = Path.Combine(dir,"txt","upd-max.txt");
        Directory.CreateDirectory(Path.GetDirectoryName(floor));
        int priorVersion = fault == "downgrade" ? Upd.Version + 1 : Upd.Version - 1;
        File.WriteAllText(floor,priorVersion.ToString());
        bool ordinary = fault == "ordinary", ok = fault == "normal" || ordinary || fault == "portable";
        foreach (var suffix in new [] {"",".sig",".man"})
        {
            File.Copy(update+suffix,pack+suffix);
            if (fault != "portable" || suffix == "") File.WriteAllText(exe+suffix, "prior"+suffix);
        }
        File.Copy(update,src);
        File.WriteAllText(host,"prior-service");
        File.WriteAllText(exe+".bak","old-backup");
        if (fault == "manifest") File.WriteAllText(pack + ".man", "wrong");
        if (fault == "signature") File.WriteAllText(pack+".sig","wrong");
        if (fault == "source") File.AppendAllText(src, "changed");
        if (fault == "hash") hash = "wrong";
        using (var svc = new Service {Host = host, Fault = fault, Handle = File.OpenRead(host)})
        {
            bool returned=false, attempted=false, closed=false;
            try
            {
                Upd.InstallBatch(exe,src,pack,hash,ordinary ? null : svc,
                    delegate {
                        attempted=true;
                        Check(Hash(exe)==hash && (ordinary || Hash(host)==hash),"exe/host differ at startup");
                        Check(svc.Running,"service not up");
                        Check(int.Parse(File.ReadAllText(floor))==priorVersion,"new version marked too early");
                        if (fault=="hello") throw new IOException("no hello");
                    },
                    delegate {closed=true;});
                returned=true;
            }
            catch (IOException e) { if (ok) throw; Console.WriteLine("  "+e.Message); }
            Check(returned==ok && attempted==(ok || fault=="hello") && closed==(fault=="hello"),fault+" result");
            Check(svc.Running==(fault!="both-starts"), fault+" service state");
            Check(int.Parse(File.ReadAllText(floor))==(ok ? Upd.Version : priorVersion),fault+" floor");
            if (ordinary || fault=="hash" || fault=="manifest" || fault=="source" || fault=="signature" || fault=="downgrade")
                Check(svc.Stops==0 && svc.Starts==0,fault+" touched service");
            if (ok)
            {
                Check(Upd.ThisVersion(exe) && Upd.Signed(exe),"bad installed manifest");
                Check(File.ReadAllText(exe+".bak")=="prior","backup");
                if (!ordinary) Check(Hash(host)==hash && File.ReadAllText(host+".bak")=="prior-service","host backup");
                else Check(File.ReadAllText(host)=="prior-service","ordinary touched host");
            }
            else
            {
                foreach (string suffix in new [] {"",".sig",".man"})
                    Check(File.ReadAllText(exe+suffix)=="prior"+suffix,fault+" rollback "+suffix);
                Check(File.ReadAllText(exe+".bak")=="old-backup","lost backup");
                Check(File.ReadAllText(host)=="prior-service",fault+" host rollback");
            }
        }
        foreach (string pattern in new [] {"*.new","*.previous"})
            Check(Directory.GetFiles(dir,pattern,SearchOption.AllDirectories).Length==0,"leftovers");
        Console.WriteLine("OK "+fault);
    }

    // Первую попытку срываем уже ПОСЛЕ /hello нового процесса. Вторая попытка
    // той же подписанной версией обязана пройти. Никакого системного сервиса.
    static void RetryAfterLaunch(string root, string update, string previous)
    {
        string dir = Path.Combine(root, "repeat");
        string exe = Path.Combine(dir, UserSetup.FileName);
        string host = Path.Combine(dir, "service", "host.exe");
        string floor = Path.Combine(dir, "txt", "upd-max.txt");
        foreach (string name in new [] {"txt","program","service"})
            Directory.CreateDirectory(Path.Combine(dir,name));
        foreach (string name in new [] {"adb.exe","ffmpeg.exe","scrcpy.exe"})
            File.WriteAllBytes(Path.Combine(dir,"program",name),new byte[0]);
        foreach (string suffix in new [] {"",".man",".sig"}) File.Copy(previous+suffix,exe+suffix);
        File.Copy(previous,host);
        string old = Hash(previous), expected = Hash(update);
        int prior = int.Parse(File.ReadAllLines(previous+".man")[0].Split('|')[1]);
        Check(prior < Upd.Version,"previous version expected");
        File.WriteAllText(floor,prior.ToString());
        using (var svc = new Service {Host=host, Handle=File.OpenRead(host)})
        {
            for (int retry=0;retry<2;retry++)
            {
                bool sawReply=false;
                try
                {
                    Upd.InstallBatch(exe,update,update,expected,svc,delegate {
                        Check(svc.Running && Hash(host)==expected && Hash(exe)==expected,"running pair");
                        var start = new System.Diagnostics.ProcessStartInfo(exe,
                            "--port 8796 --find-port 18796 --no-input --swapped --chasti-url http://127.0.0.1:1");
                        start.WorkingDirectory=dir;
                        start.UseShellExecute=false;
                        start.CreateNoWindow=true;
                        using (var child = System.Diagnostics.Process.Start(start))
                        {
                            Console.WriteLine("Loopback PID "+child.Id);
                            try
                            {
                                for (int i=0;i<80 && !child.HasExited;i++)
                                {
                                    var r=(System.Net.HttpWebRequest)System.Net.WebRequest.Create("http://127.0.0.1:8796/hello");
                                    r.Proxy=null; r.Timeout=500; r.KeepAlive=false;
                                    try
                                    {
                                        using (var response=(System.Net.HttpWebResponse)r.GetResponse())
                                            if ((int)response.StatusCode==204) {sawReply=true;break;}
                                    }
                                    catch (System.Net.WebException) { }
                                    System.Threading.Thread.Sleep(100);
                                }
                                Check(sawReply && !child.HasExited,"new version did not respond");
                                Check(int.Parse(File.ReadAllText(floor))==prior,"premature version write");
                                if (retry==0) throw new IOException("after hello");
                            }
                            finally
                            {
                                if (!child.HasExited) child.Kill();
                                Check(child.WaitForExit(5000),"test cleanup");
                            }
                        }
                    },delegate {});
                    Check(retry==1,"first attempt should fail");
                }
                catch (IOException e) { if (retry!=0 || e.Message!="after hello") throw; }
                string wanted=retry==0 ? old : expected;
                Check(sawReply && Hash(exe)==wanted && Hash(host)==wanted && svc.Running,"inconsistent restore");
                Check(int.Parse(File.ReadAllText(floor))==(retry==0 ? prior : Upd.Version),"wrong committed version");
                Console.WriteLine(retry==0 ? "OK rollback after 204" : "OK retry after rollback");
            }
        }
    }

    static int Main(string[] args)
    {
        try
        {
            Jr.Dir=args[1];
            Binding();
            foreach (string fault in new [] {"ordinary","normal","portable","hash","manifest","signature","source",
                                              "stop","start","both-starts","lost","hello","downgrade","locked"})
                One(args[1], args[0], fault);
            if (args.Length==3) RetryAfterLaunch(args[1],args[0],args[2]);
            Console.WriteLine("PASS update");
            return 0;
        }
        catch(Exception e) {Console.WriteLine(e);return 1;}
    }
}
