// Отдельный процесс, тестовые файлы в собственной папке. Установку не запускает.
using System;
using System.IO;
using System.Net;
using System.Linq;
using PhoneCast;

class FeedCheck
{
    static void Check(bool condition, string text)
    {
        if (!condition) throw new Exception(text);
        Console.WriteLine("OK " + text);
    }
    static void Main(string[] args)
    {
        Core.Test = true;
        Core.Root = Path.GetDirectoryName(Upd.ExePath);
        Core.TxtDir = Path.Combine(Core.Root, "txt");
        Directory.CreateDirectory(Core.TxtDir);
        string expected = args[0];
        int next = int.Parse(args[1]);
        // Публикация не должна смешивать назначение даже двух правильно подписанных файлов.
        string setup = Path.Combine(Path.GetDirectoryName(expected), "Установить Компьютер рядом.exe");
        byte[] original = File.ReadAllBytes(setup);
        if (args.Length > 2)
        {
            ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
            Check(Upd.VerifiedSetup(Upd.Fetch).SequenceEqual(original), "GitHub Windows setup for Telegram");
        }
        else
        {
            foreach (string mode in new[] { "valid", "manifest", "setup", "truncated", "pc" })
            {
                int calls = 0;
                Func<string,int,byte[]> read = delegate(string url, int max)
                {
                    bool first = ++calls == 1;
                    string link = first ? Upd.SetupLink + ".man" : Upd.Releases + "download/pc-" + next + "/" + Upd.SetupFile;
                    if (calls > 2 || url != link || max != (first ? 4096 : original.Length))
                        throw new Exception("wrong Windows installer link or size");
                    byte[] bytes = first ? File.ReadAllBytes((mode == "pc" ? expected : setup) + ".man") : (byte[])original.Clone();
                    if (mode == (first ? "manifest" : "setup")) bytes[1] ^= 1;
                    if (mode == "truncated" && !first) Array.Resize(ref bytes, bytes.Length - 1);
                    return bytes;
                };
                bool refused = false;
                try { Check(Upd.VerifiedSetup(read).SequenceEqual(original), "signed setup bytes"); }
                catch (InvalidDataException) { refused = true; }
                Check(refused == (mode != "valid") && calls == ((mode == "manifest" || mode == "pc") ? 1 : 2), "setup " + mode);
            }
            int version, key; long length; string digest;
            Check(Upd.DecodeManifest(File.ReadAllText(setup+".man"),out version,out length,out digest,out key).Length != 0,
                  "setup rejected as PC update");
        }
        int n = 0;
        string damage = "";
        Func<string,int,byte[]> fake = delegate(string url, int max)
        {
            n++;
            string suffix = Path.GetExtension(url);
            string folder = suffix == ".man" ? "latest/download/" : "download/pc-" + next + "/";
            if (url != Upd.Releases + folder + "pc-update" + suffix) throw new Exception("unexpected url");
            byte[] b = File.ReadAllBytes(expected + (suffix == ".bin" ? "" : suffix));
            if (suffix == damage) b[1] ^= 1;
            if (b.Length > max) throw new Exception("limit");
            return b;
        };
        if (args.Length > 2)
        {
            ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
            Check(Upd.GetRelease(Upd.Fetch, false) == next && Upd.Pending(), "GitHub release and signature");
            foreach (string suffix in new[] {"",".man",".sig"})
                Check(File.ReadAllBytes(Upd.NewExe+suffix).SequenceEqual(File.ReadAllBytes(expected+suffix)), "GitHub matches build "+suffix);
            return;
        }
        Check(!Upd.CanFetch,"test process never updates itself");
        Check(!Upd.LocalOnly && Ryadom.UpdateHeader == "X-Ryadom-Updates: github\r\n","public installations default to GitHub");
        string marker = Path.Combine(Core.TxtDir, Upd.LocalFile);
        File.WriteAllText(marker, "");
        Check(Upd.LocalOnly && Ryadom.UpdateHeader == "X-Ryadom-Updates: local\r\n","local file selects PC for both clients");
        Upd.CheckOnline(true);
        Check(!Upd.Checking && Upd.News.Contains("update") && !Upd.SetAuto(true),"local mode checks only the update directory");
        File.Delete(marker);
        Check(!Upd.LocalOnly,"return to GitHub after removing local setting");
        Check(Upd.ReleaseUrl(new Uri(Upd.Releases+"latest/download/pc-update.man")) &&
              Upd.ReleaseUrl(new Uri("https://release-assets.githubusercontent.com/asset")),"release and CDN");
        foreach(string u in new[]{"http://github.com/","https://github.com/other/repo/releases/",
                "https://release-assets.githubusercontent.com.example.org/p","https://objects.githubusercontent.com:8080/a",
                new UriBuilder("https://objects.githubusercontent.com/file"){UserName="fixture"}.Uri.AbsoluteUri,"https://localhost/"})
            Check(!Upd.ReleaseUrl(new Uri(u)),"reject untrusted redirect");
        int start=0;
        Check(!Upd.IdleWindow(true,100,ref start) && !Upd.IdleWindow(true,120099,ref start),"grace period");
        Check(!Upd.IdleWindow(false,120100,ref start) && start==0,"activity cancels a pending restart");
        Check(!Upd.IdleWindow(true,130000,ref start) && Upd.IdleWindow(true,250000,ref start),"new two minute quiet interval");
        Check(Svc.HttpsProxy("HTTP=127.0.0.1:3000;HTTPS=127.0.0.1:4000").Port==4000 &&
              Svc.HttpsProxy("127.0.0.1:5000").Port==5000 && Svc.HttpsProxy("http://localhost:6000").Port==6000,"Windows HTTPS proxy formats");
        Check(Svc.HttpsProxy("http=example.org:80")==null && Svc.HttpsProxy("ftp://example.org")==null &&
              Svc.HttpsProxy("user:pass@localhost:3000")==null && Svc.HttpsProxy("")==null,"ignore invalid or unrelated proxy");
        if (next == Upd.Version)
        {
            Check(Upd.GetRelease(fake,false)==0 && !File.Exists(Upd.NewExe) && n==1,"same version only fetches manifest");
            return;
        }
        foreach (var bad in new[]{".man",".sig",".bin"})
        {
            n=0; damage=bad;
            bool refused=false;
            try { Upd.GetRelease(fake,false); } catch(InvalidDataException) { refused=true; }
            Check(refused && !File.Exists(Upd.NewExe) && (bad!=".man" || n==1),"reject damage "+bad);
        }
        damage="";
        bool offline=false;
        try { Upd.GetRelease(delegate(string u,int limit){throw new WebException();},false); }
        catch(WebException){ offline=true; }
        Check(offline && !File.Exists(Upd.NewExe),"offline preserves current installation");
        Directory.CreateDirectory(Upd.Dir);
        File.WriteAllText(Upd.NewExe,"manual");
        bool kept=false;
        try { Upd.GetRelease(fake,false); } catch(IOException){kept=true;}
        Check(kept && File.ReadAllText(Upd.NewExe)=="manual","preserve local package");
        File.Delete(Upd.NewExe);
        Check(Upd.GetRelease(fake,false)==next && Upd.Pending() && Upd.Signed(Upd.NewExe),"valid upgrade staged");
        n=0;
        Check(Upd.GetRelease(fake,false)==next && n==1,"do not redownload a ready upgrade");
        File.Move(Upd.NewExe, Upd.NewExe+".failed");
        n=0;
        Check(Upd.GetRelease(fake,false)==-next && !File.Exists(Upd.NewExe) && n==1,"no automatic retry loop after rollback");
        Check(Upd.GetRelease(fake,true)==-next && Upd.Pending(),"manual retry after rollback");
        Check(Directory.GetFiles(Upd.Dir,"*.part*").Length==0,"no partial files");
    }
}
