// Локальные проверки разметки и параметров OpenSSH. Сеть не используется.
using System;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

partial class MasterWindow
{
    static int checkedItems;
    static void ExpectCheck(bool ok, string where)
    {
        if (!ok) throw new InvalidOperationException(where);
        checkedItems++;
    }

    static void BadCheck(string a, string u, string p)
    {
        try { CheckCommand(a, u, p); }
        catch (ArgumentException) { checkedItems++; return; }
        throw new InvalidOperationException("invalid input was accepted");
    }

    static void CheckPreview(MasterWindow w, string path)
    {
        var body = (FrameworkElement)w.Content;
        var size = new Size(w.Width - 18, w.Height - 44);
        body.Measure(size);
        body.Arrange(new Rect(size));
        body.UpdateLayout();
        var image = new RenderTargetBitmap((int)size.Width,(int)size.Height,96,96,PixelFormats.Pbgra32);
        image.Render(body);
        var png = new PngBitmapEncoder();
        png.Frames.Add(BitmapFrame.Create(image));
        using (var f = File.Create(path)) png.Save(f);
    }

    internal static void RunVpsTests(string dir)
    {
        new Application();
        T.Init();
        const string ip = "192.0.2.1";
        var si = CheckCommand(ip, "test", "22");
        ExpectCheck(!si.UseShellExecute && !si.RedirectStandardInput && !si.RedirectStandardOutput &&
            !si.RedirectStandardError && !si.CreateNoWindow, "password must stay in the terminal");
        ExpectCheck(si.EnvironmentVariables["SSH_ASKPASS_REQUIRE"] == "never" &&
            si.EnvironmentVariables["SSH_ASKPASS"] == null, "no askpass");
        ExpectCheck(si.Arguments.Contains("StrictHostKeyChecking=ask") &&
            si.Arguments.Contains("NumberOfPasswordPrompts=1") && si.Arguments.Contains("ClearAllForwardings=yes"), "ssh options");
        ExpectCheck(si.Arguments.Contains("-p 22 -l test " + ip), "address split");
        ExpectCheck(CheckCommand(ip, "test", "2222").Arguments.Contains("-p 2222 "), "custom port");
        foreach (string addr in new[] {"", "127.0.0.1", "0.0.0.0", "192.0.2.1:root", "test@192.0.2.1",
            "-oProxyCommand=bad", "192.0.2.1;id", "192.0.2.1\n", "192.0.2.1 -p 1", "255.255.255.255"})
            BadCheck(addr,"test","22");
        foreach (string user in new[] {"", "-p", "a/b", "a '", "a\nb", "test@host", "a;b", "a b"}) BadCheck(ip,user,"22");
        foreach (string port in new[] {"", "0", "65536", "-1", "2.1", "22 -v", "root"}) BadCheck(ip,"test",port);
        File.WriteAllText(Path.Combine(dir,"ports.sh"),PortCheck,new System.Text.UTF8Encoding(false));
        // -G только разбирает параметры, до DNS/входа дело не доходит. Адрес из TEST-NET.
        si.Arguments = "-G " + si.Arguments;
        si.CreateNoWindow=true;
        si.RedirectStandardOutput=true;
        using (var client = Process.Start(si))
        {
            string result = client.StandardOutput.ReadToEnd();
            client.WaitForExit();
            ExpectCheck(client.ExitCode == 0 && result.Contains("stricthostkeychecking ask") &&
                result.Contains("numberofpasswordprompts 1") && result.Contains("user test"), "OpenSSH -G");
        }
        var w = new MasterWindow(ip);
        ExpectCheck(w.checkProcess==null && w.goBtn.Enabled && w.pwBox==null && w.step!=4, "no login or install at startup");
        CheckPreview(w, Path.Combine(dir,"check.png"));
        foreach (int code in new[] {-1,0,1,79,80,81,83,88,127,255})
        {
            w.ShowPortCheck(code);
            ExpectCheck(w.check443.Text.Contains("телефона") && w.check8443.Text.Contains("домашнего") &&
                w.checkNote.Foreground == T.Err, "unknown is not free");
        }
        w.ShowPortCheck(255,136);
        ExpectCheck(w.checkNote.Text.Contains("Возможно") && w.checkNote.Text.Contains("yes") &&
            w.checkNote.Foreground == T.Err && w.check443.Text.Contains("телефона"), "late disconnect after trust");
        w.ShowPortCheck(255,5);
        ExpectCheck(!w.checkNote.Text.Contains("истекло") && w.checkNote.Foreground == T.Err, "early disconnect");
        ExpectCheck(KeepTerminal(255) && KeepTerminal(80) && KeepTerminal(0) &&
            w.checkNote.Text.Contains("последнюю строку"), "keep diagnostics visible");
        ExpectCheck(!KeepTerminal(-1) && !KeepTerminal(84) && !KeepTerminal(87), "close owned terminal on timeout or result");
        w.ShowPortCheck(80,136);
        ExpectCheck(w.checkNote.Text.Contains("порты") && !w.checkNote.Text.Contains("истекло"), "remote check unavailable");
        for(int code=84;code<=87;code++)
        {
            w.ShowPortCheck(code);
            ExpectCheck(w.check443.Text.Contains("занят") == ((code & 1) != 0) &&
                w.check8443.Text.Contains("занят") == ((code & 2) != 0), "port status");
            ExpectCheck(w.checkNote.Text.Contains("нельзя"),"no permission to install");
        }
        CheckPreview(w, Path.Combine(dir,"busy.png"));
        w.checkPort.Text = "23";
        ExpectCheck(w.check443.Text.Contains("телефона") && w.check8443.Text.Contains("домашнего"),"no stale results");
        w.Close();
        Console.WriteLine("Passed: " + checkedItems);
    }
}

static class VpsCheckTests
{
    [STAThread]
    static int Main(string[] args)
    {
        try { MasterWindow.RunVpsTests(args[0]); return 0; }
        catch (Exception ex) { Console.Error.WriteLine(ex.ToString()); return 1; }
    }
}
