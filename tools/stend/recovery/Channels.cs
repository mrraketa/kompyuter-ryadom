using System;
using System.IO;
using System.Linq;

// Только тестовая сборка. Сетевой транспорт GitHub заменяется на эти файлы.
class Channels
{
    static string folder, prefix;
    static int requests;
    static bool bad;
    public static Resp Asset(string part, int limit)
    {
        requests++;
        string file;
        if (part == "latest/download/clients.json") file = "clients.json";
        else if (part == prefix+"ryadom-pc.exe.man" || part == prefix+"ryadom-pc.exe") file = Path.GetFileName(part);
        else throw new Exception("unexpected URL");
        byte[] bytes = File.ReadAllBytes(Path.Combine(folder,file));
        if (bad && file.EndsWith(".exe")) bytes[0x50] ^= 1;
        if (bytes.Length > limit) throw new Exception("size limit");
        return new Resp { Code=200, Body=bytes };
    }
    static void Check(bool value, string name)
    {
        if (!value) throw new Exception(name);
        Console.WriteLine("OK laptop "+name);
    }
    static void Main(string[] args)
    {
        folder=args[0]; prefix="download/pc-"+args[1]+"/";
        Program.NoteDir=Path.Combine(Path.GetDirectoryName(Upd.Exe),args[2]);
        Directory.CreateDirectory(Program.NoteDir);
        foreach(string u in new[]{"http://github.com/","https://github.com/other/",
                "https://objects.githubusercontent.com:999/a","https://release-assets.githubusercontent.com.invalid/x"})
            Check(!Upd.ReleaseUrl(new Uri(u)),"reject redirect");
        var pc=new Url(false,"127.0.0.1",8796);
        var store = new Store(Program.NoteDir);
        store.UpdPublic = args[2]=="local";
        var m = Upd.Fetch(pc,"fixture",store);
        Check(Js.Num(m,"code",0)==int.Parse(args[3]),"version");
        Check((new Store(Program.NoteDir)).UpdPublic == (args[2]=="github"),"source survives restart");
        if (args[2]=="local") {
            Check(!m.ContainsKey("release") && requests==0,"no GitHub in local mode");
            return;
        }
        Check(requests==1 && m.ContainsKey("release"),"GitHub manifest");
        string next=Upd.NewFile(Upd.Exe);
        bad=true;
        try { Upd.Download(pc,"fixture",m); throw new Exception("accepted damaged file"); }
        catch(IOException) { Check(!File.Exists(next),"damaged EXE rejected"); }
        bad=false;
        Upd.Download(pc,"fixture",m);
        Check(File.ReadAllBytes(next).SequenceEqual(File.ReadAllBytes(Path.Combine(folder,"ryadom-pc.exe"))),"signed version-pinned EXE");
    }
}
