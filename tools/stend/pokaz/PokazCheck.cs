using System;
using System.Collections.Generic;
using System.IO;
using PhoneCast;
using System.Windows.Input;

// Ни сервер adb, ни GUI не запускаем. Все адреса и ответы вымышленные.
static class PokazCheck
{
    const string Ip = "192.0.2.10", Other = "192.0.2.100";
    const string Name = "ryadom-abcdef";
    static int checks, failed;
    static void Check(bool ok, string what)
    {
        checks++;
        if (!ok) { Console.WriteLine("FAIL " + what); failed++; }
    }

    sealed class Fake
    {
        public Pokaz.Req Request = new Pokaz.Req { Ip = Ip, Port = 43210 };
        public List<string> Calls = new List<string>(), Announced = new List<string>();
        public string Services = "", Saved = Other + ":5555", Online = Ip + ":43210", Last;
        public bool Stop, StopAtConnect, Reject;
        public int Discoveries, Browses, ReadyAt = 1, VisibleAt = 1;
        public string Run(bool paired = false)
        {
            return Pokaz.ConnectRequested(Request, Saved, delegate(string cmd)
            {
                if (cmd == "mdns services") return ++Browses >= VisibleAt ? Services : "";
                if (cmd == "devices") return Other + ":5555\tdevice\n" + Last +
                    (Calls.Count >= ReadyAt && Last == Online ? "\tdevice" : "\toffline");
                if (!cmd.StartsWith("connect " + Ip + ":")) throw new Exception("Unexpected command");
                Last = cmd.Substring(8);
                Calls.Add(Last);
                if (StopAtConnect) Stop = true;
                return Reject ? "failed to authenticate to " + Last : "connected";
            }, delegate { Discoveries++; return Announced; }, delegate { return Stop; }, paired);
        }
    }

    static List<string> Announcement(string service, bool many = false)
    {
        List<byte> bytes = new List<byte>(new byte[12]);
        bytes[7] = 1;
        foreach (string part in (Name + "." + service + "._tcp.local").Split('.'))
        {
            bytes.Add((byte)part.Length);
            bytes.AddRange(System.Text.Encoding.ASCII.GetBytes(part));
        }
        bytes.AddRange(new byte[] {0, 0,33, 0,1, 0,0,0,1, 0,9, 0,0,0,0, 0xa8,0xca, 1,97,0});
        if (many)
        {
            bytes[7] = 4;
            bytes.AddRange(new byte[] {1,97,0, 0,1, 0,1, 0,0,0,1, 0,4, 192,0,2,10});
            bytes.AddRange(new byte[] {1,97,0, 0,1, 0,1, 0,0,0,1, 0,4, 192,0,2,11});
            bytes.AddRange(new byte[] {1,98,0, 0,1, 0,1, 0,0,0,1, 0,4, 192,0,2,100});
        }
        return Mdns.Parse(bytes.ToArray(), bytes.Count, Ip, "_adb-tls-pairing", Name);
    }

    static void Keyboard()
    {
        Core.Defaults();
        Core.StFile = Path.Combine(Core.TxtDir, "state.txt");
        Core.CfgFile = Path.Combine(Core.TxtDir, "config.txt");
        File.WriteAllText(Core.StFile, "MOUSE=NORMAL\r\nCTRLCOPY=ON\r\n");
        Core.Load();
        string usb = Core.MirrorFlags("-d", true);
        Check(usb.Contains(" --keyboard=uhid") && !usb.Contains(" --mouse="), "physical keyboard with touch mouse by default");
        Check(usb.Contains(" --shortcut-mod=lalt") && !usb.Contains("lctrl"), "Ctrl stays with Android");
        string wifi = Core.MirrorFlags("-s " + Ip + ":5555", false);
        Check(wifi.Contains(" --keyboard=uhid") && wifi.Contains("--video-bit-rate=16M") &&
              !wifi.Contains("--window-borderless"), "Wi-Fi and native window");
        string target = "-s " + Ip + ":5555";
        int queries = 0;
        string withoutHid = Core.PhoneKeyboard(wifi, target, delegate(string command)
        {
            queries++;
            Check(command.StartsWith(target + " shell ") && command.Contains("/dev/uhid"), "probe only selected phone");
            return "sdk\r\n";
        });
        Check(queries == 1 && withoutHid == wifi.Replace("--keyboard=uhid", "--keyboard=sdk"),
              "old Android only changes the keyboard");
        Check(Core.S["KEYBOARD"] == "AUTO" && Core.MirrorFlags(target, false) == wifi, "fallback does not stick");
        Check(Core.PhoneKeyboard(usb, "-d", delegate(string command)
        {
            Check(command.StartsWith("-d shell "), "USB probe uses USB");
            return "uhid\n";
        }) == usb, "USB accepts HID");
        Func<string, string> noProbe = delegate { throw new Exception("unexpected keyboard probe"); };
        Core.S["MOUSE"] = "HID";
        Core.S["KEYBOARD"] = "SDK";
        string sdk = Core.BuildFlags();
        Check(sdk.Contains(" --mouse=uhid") && sdk.Contains(" --keyboard=sdk") &&
              !sdk.Contains(" --keyboard=uhid"), "compatibility keyboard independent of mouse");
        Check(Core.PhoneKeyboard(sdk, target, noProbe) == sdk, "manual compatibility bypasses probe");
        foreach (string key in Core.Order)
            if (!Core.S.ContainsKey(key)) Core.S[key] = "";
        Core.Save();
        Core.Defaults();
        Core.Load();
        Check(Core.BuildFlags() == sdk && Core.S["KEYBOARD"] == "SDK", "manual choice survives restart");
        Core.S["KEYBOARD"] = "AUTO";
        Core.S["MODE"] = "NEWDISP";
        string app = Core.BuildFlags();
        Check(app.Contains(" --new-display=") && app.Contains(" --keyboard=uhid") &&
              app.IndexOf("--keyboard=") == app.LastIndexOf("--keyboard="), "separate display, only one keyboard");
        foreach (string mode in new string[] { "CAMBACK", "CAMFRONT" })
        {
            Core.S["MODE"] = mode;
            string camera = Core.BuildFlags();
            Check(Core.PhoneKeyboard(camera, target, noProbe) == camera, "camera bypasses probe " + mode);
            Check(!camera.Contains("--keyboard=") && !camera.Contains("--mouse=") && !camera.Contains("--shortcut-mod="),
                  "no keyboard for " + mode);
        }
        Core.Defaults();
        Check(Core.S["KEYBOARD"] == "AUTO" && Core.MirrorFlags("-d", true) == usb, "reset restores keyboard");
    }

    static int Main()
    {
        Core.TxtDir = Path.GetFullPath("txt");
        Jr.Dir = Core.TxtDir;
        Keyboard();
        Check(PhoneTyping.AndroidKey(Key.Enter, 0) == 66 && PhoneTyping.AndroidKey(Key.Back, 0) == 67, "editor controls");
        Check(PhoneTyping.AndroidKey(Key.Left, ModifierKeys.Shift) == (21 | 256), "select left");
        Check(PhoneTyping.AndroidKey(Key.A, ModifierKeys.Control) == (29 | (4096 << 8)), "select all");
        Check(PhoneTyping.AndroidKey(Key.A, 0) == 0 && PhoneTyping.AndroidKey(Key.OemPeriod, 0) == 0, "letters and punctuation via text only");
        Check(PhoneTyping.AndroidKey(Key.Q, ModifierKeys.Alt | ModifierKeys.Control) == 0, "AltGr preserved");
        string pair = Name + " _adb-tls-pairing._tcp " + Ip + ":43210\n";
        Check(Pokaz.PairAddr(pair, Name) == Ip + ":43210", "pair");
        Check(Pokaz.PairAddr(pair, Name + "x") == "", "pair name");
        Check(Pokaz.PairAddr(pair.Replace("pairing", "pairing-other"), Name) == "", "pair service");
        Check(Pokaz.PairAddr(pair.Replace("43210", "65536"), Name) == "", "pair port");
        string foreign = pair.Replace(Ip, Other);
        Check(Pokaz.PairAddr(foreign, Name, Ip) == "", "pair wrong phone");
        Check(Pokaz.PairAddr(foreign + pair, Name, Ip) == Ip + ":43210", "pair second result");
        Check(Pokaz.PairAddr(pair.Replace("43210", "0"), Name, Ip) == "", "pair zero port");
        Check(Announcement("_adb-tls-pairing").Contains(Ip + ":43210"), "mDNS exact");
        Check(Announcement("_adb-tls-pairing-other").Count == 0, "mDNS wrong service");
        List<string> multiple = Announcement("_adb-tls-pairing", true);
        Check(multiple.Count == 2 && multiple.Contains(Ip + ":43210") &&
              multiple.Contains("192.0.2.11:43210"), "mDNS multiple hosts and interfaces");
        Fake f = new Fake();
        Check(f.Run() == f.Online && f.Discoveries == 0 && f.Calls.Count == 1, "direct");
        f = new Fake { ReadyAt = 2 };
        Check(f.Run() == f.Online && f.Calls.Count == 2, "late Wi-Fi");
        f = new Fake { Online = Ip + ":45678" };
        f.Announced.Add(Other + ":45678");
        f.Announced.Add(f.Online);
        Check(f.Run() == f.Online && f.Calls.Count == 2, "changed port");
        f = new Fake { Services = "a _adb-tls-connect._tcp " + Other + ":5555\nb _adb-tls-connect._tcp.local. " + Ip + ":43210" };
        f.Request.Port = 0;
        f.Announced.Add(Other + ":5555");
        Check(f.Run() == f.Online && f.Calls.Count == 1, "own through adb");
        f = new Fake { Services = "a _adb-tls-connect._tcp " + Other + ":5555\n" + pair };
        f.Request.Port = 0;
        f.Announced.Add(Other + ":43210");
        f.Announced.Add(Ip + ":0");
        f.Announced.Add(Ip + ":65536");
        Check(f.Run() == "" && f.Calls.Count == 1 && f.Last == Ip + ":5555", "only same phone legacy");
        f = new Fake { Online = Ip + ":5555" };
        f.Request.Port = 0;
        Check(f.Run() == f.Online, "legacy without saved address");
        f = new Fake { VisibleAt = 2, Services = "a _adb-tls-connect._tcp " + Ip + ":43210" };
        f.Request.Port = 0;
        Check(f.Run() == f.Online && f.Browses == 2, "late discovery");
        f = new Fake { VisibleAt = 2, Services = "a _adb-tls-connect._tcp " + Ip + ":43210" };
        f.Request.Port = 40123;
        f.Announced.Add(Ip + ":40123");
        Check(f.Run() == f.Online && f.Browses == 2, "late discovery after stale port");
        f = new Fake { Saved = Ip + ":43210" };
        f.Request.Port = 0;
        f.Request.Forwarded = true;
        f.Announced.Add(f.Online);
        Check(f.Run() == "" && f.Calls.Count == 0 && f.Discoveries == 0, "forwarded IP alone is insufficient");
        Check(f.Run(true) == f.Online, "confirmed by QR");
        f = new Fake();
        f.Request.Forwarded = true;
        Check(f.Run() == f.Online && f.Discoveries == 0, "forwarded exact endpoint");
        f.Request.Port++;
        f.Announced.Add(f.Online);
        Check(f.Run() == "" && f.Discoveries == 0, "forwarded mismatch gets no guesses");
        f = new Fake { Saved = Ip + ":5555", Online = Ip + ":5555" };
        f.Request.Port = 0;
        Check(f.Run() == f.Saved, "same phone saved");
        f = new Fake { StopAtConnect = true };
        Check(f.Run() == "" && f.Calls.Count == 1 && f.Discoveries == 0, "cancel");
        f = new Fake { Online = Other + ":5555" };
        Check(f.Run() == "" && f.Calls.Count == 2, "offline");
        f = new Fake { Reject = true, Online = "" };
        f.Request.Forwarded = true;
        Check(f.Run() == "" && f.Calls.Count == 1 && f.Discoveries == 0,
              "explicit authorization refusal must go to pairing without retry");
        f = new Fake { Reject = true, Online = "" };
        Check(f.Run() == "" && f.Calls.Count == 1 && f.Discoveries == 0,
              "no discovery after the selected phone rejects the PC");
        Check(f.Request.Rejected, "authentication failed, not a network timeout");
        string tls = "12-17 00:00:01.111 101 102 E adb : tls_connection.cpp:290 [client]: SSL_peek failed [SSLV3_ALERT_CERTIFICATE_UNKNOWN]\n";
        string tail = "12-17 00:00:01.112 101 103 I adb : transport.cpp:1222 " + Ip + ":43210: connection terminated: read failed\n";
        string log = Path.Combine(Core.TxtDir, "adb.log");
        File.WriteAllText(log, tls + tail);
        long pos = new FileInfo(log).Length;
        Check(!Pokaz.NewRefusal(log, pos, Ip + ":43210"), "old rejection ignored");
        File.AppendAllText(log, tls + tail);
        Check(Pokaz.NewRefusal(log, pos, Ip + ":43210"), "new failure for this transport");
        Check(!Pokaz.NewRefusal(log, pos, Ip + ":4321"), "different port ignored");
        Check(!Pokaz.CertificateRefused(tls + tail.Replace(" 101 ", " 104 "), Ip + ":43210"), "other server ignored");
        Check(!Pokaz.CertificateRefused(tls + tail.Replace(Ip, Other), Ip + ":43210"), "other phone ignored");
        Check(!Pokaz.CertificateRefused(tail, Ip + ":43210"), "disconnect by itself is not a rejection");
        string known = Pokaz.Tag("Example-Device01");
        Check(known.Length == 44 && !known.Contains("Example") && Pokaz.SameDevice(known, Pokaz.Tag(" Example-Device01\r\n")), "known phone after port change");
        Check(!Pokaz.SameDevice(known, Pokaz.Tag("Example-Device02")), "address given to a different device");
        Check(!Pokaz.SameDevice("", "") && !Pokaz.SameDevice(known, Pokaz.Tag("unknown")) &&
              Pokaz.Tag("adb: device offline") == "", "missing identity is not a match");
        Check(Pokaz.ValidPairCode("012345") && !Pokaz.ValidPairCode("12345") &&
              !Pokaz.ValidPairCode("1234567") && !Pokaz.ValidPairCode("00000\n") &&
              !Pokaz.ValidPairCode("１２３４５６"), "exactly six ASCII digits, leading zero allowed");
        Check(Pokaz.ValidPairAddress("192.168.0.19:43210", x => true) &&
              !Pokaz.ValidPairAddress("192.168.0.19:43210", x => false) &&
              !Pokaz.ValidPairAddress("127.0.0.1:43210", x => true) &&
              !Pokaz.ValidPairAddress("203.0.113.1:43210", x => true) &&
              !Pokaz.ValidPairAddress("192.168.0.19:43210 extra", x => true) &&
              !Pokaz.ValidPairAddress("192.168.0.19:65536", x => true), "pair to a single local phone only");
        Check(Pokaz.UsbVerified(known, known, true) && !Pokaz.UsbVerified(known, known, false) &&
              !Pokaz.UsbVerified(known, Pokaz.Tag("Example-Device02"), true) &&
              !Pokaz.UsbVerified("", "", true), "USB alone is not proof that Wi-Fi works");
        Core.WfFile = Path.Combine(Core.TxtDir, "wifi.txt");
        string oldAddr = Ip + ":40100", newAddr = Other + ":40101";
        string advert = "mobile.test _adb-tls-connect._tcp ";
        string remembered = Pokaz.ServiceMark(advert + oldAddr, oldAddr);
        Check(remembered.Length == 44 && !remembered.Contains("mobile"), "service identity stored as hash");
        Check(Pokaz.Relocated(remembered, "another _adb-tls-connect._tcp " + oldAddr + "\n" + advert + newAddr, x => true) == newAddr &&
              Pokaz.Relocated(remembered, advert + newAddr, x => false) == "" &&
              Pokaz.Relocated("", advert + newAddr, x => true) == "", "new address only with known announcement on home network");
        string trust = Path.Combine(Core.TxtDir, "pokaz.txt");
        File.WriteAllText(trust, "chosen\nother\n");
        Pokaz.Remember(oldAddr, known, "chosen", remembered);
        string snap = Pokaz.Snapshot();
        Pokaz.Remember(newAddr, known, "chosen", remembered);
        Check(!Pokaz.Forget(snap) && Core.WifiAddr() == newAddr, "old confirmation cannot erase newer pairing");
        Check(Pokaz.Forget(Pokaz.Snapshot()) && Core.WifiAddr() == "" &&
              File.ReadAllText(trust).Trim() == "other" && !Pokaz.SameDevice(Pokaz.SavedTag(), known),
              "forget clears address and only selected auto-accept");
        Pokaz.Remember(newAddr, known, "chosen", remembered);
        Check(Core.WifiAddr() == newAddr && Pokaz.SavedTag() == known &&
              File.ReadAllText(trust).Trim() == "other", "first reconnect does not restore silent acceptance");
        File.Delete(trust);
        var incoming = new Pokaz.Req { Id = "chosen", Ip = Ip, Port = 40222 };
        string secondTag = Pokaz.Tag("Example-Device02");
        Pokaz.Remember(oldAddr, secondTag, "other", "");
        Check(Pokaz.MatchesRequest(incoming, known) && !Pokaz.MatchesRequest(incoming, secondTag) &&
              !Pokaz.MatchesRequest(incoming, ""), "bound phone still checked after last phone changes");
        Pokaz.PairedAt(incoming, Ip + ":43210");
        Check(incoming.Port == 40222, "keep real port from app after pairing");
        Pokaz.PairedAt(incoming, Other + ":43210");
        Check(incoming.Port == 0 && incoming.Ip == Other, "different Wi-Fi address drops old port");
        incoming.Port = 43210;
        Pokaz.PairedAt(incoming, Other + ":43210");
        Check(incoming.Port == 0, "do not use pairing port for video");
        File.WriteAllText(Path.Combine(Core.TxtDir, "wifi-device.txt"), known);
        File.WriteAllText(trust, "chosen\nother\n");
        Check(!Pokaz.Forget(Pokaz.Snapshot(), "absent") && Core.WifiAddr() == oldAddr, "no guessed legacy record");
        Check(Pokaz.Forget(Pokaz.Snapshot(), "chosen") && File.ReadAllText(trust).Trim() == "other" &&
              Pokaz.BoundTag("chosen") == "" && Pokaz.BoundTag("other") == secondTag, "forget selected legacy record only");
        File.Delete(trust);
        f = new Fake { Saved = Ip + ":40100" };
        f.Request.Manual = true;
        f.Request.Port = 0;
        f.Announced.Add(Other + ":40000");
        f.Announced.Add(f.Online);
        Check(f.Run() == f.Online && f.Calls.Count == 1, "desktop prefers fresh port over stale one");
        f = new Fake { Saved = Ip + ":40100", Online = "" };
        f.Request.Manual = true;
        f.Request.Port = 0;
        Check(f.Run() == "" && f.Calls.Count == 1 && f.Last == f.Saved && !f.Request.Rejected, "no legacy search on desktop timeout");
        Check(!Pokaz.PairTarget(f.Request, Other + ":44000", x => false), "manual QR only on home network");
        Check(Pokaz.PairTarget(f.Request, Other + ":44000", x => true), "manual QR can bind new address");
        f.Request.Manual = false;
        Check(!Pokaz.PairTarget(f.Request, Other + ":44000", x => true), "direct request stays on its own address");
        f.Request.Forwarded = true;
        Check(!Pokaz.PairTarget(f.Request, Other + ":44000", x => true), "missing address is not guessed");
        f.Request.Addresses = Ip + "," + Other;
        Check(Pokaz.PairTarget(f.Request, Other + ":44000", x => true) &&
            !Pokaz.PairTarget(f.Request, Other + ":44000", x => false), "QR from second local interface of same phone");
        Check(Pokaz.Ask(Ip, "43210", "a", "One", true) == "ask", "ask");
        Check(Pokaz.Progress("a") == "pending" && Pokaz.Progress("b") == "idle" &&
            Pokaz.Progress(null) == "idle", "progress restricted to this device");
        Pokaz.Req first = Pokaz.Pending;
        Pokaz.Ask(Other, "43210", "b", "Two", true);
        Pokaz.Req second = Pokaz.Pending;
        Pokaz.Decline(first);
        Check(Pokaz.Pending == second && second != first, "decline old request");
        Pokaz.Accept(first, true);
        Check(Pokaz.Pending == second && !File.Exists(Path.Combine(Core.TxtDir, "pokaz.txt")), "stale confirmation");
        second.At -= 120001;
        Pokaz.Accept(second, true);
        Check(Pokaz.Pending == null && !File.Exists(Path.Combine(Core.TxtDir, "pokaz.txt")), "expired");
        Pokaz.Ask(Ip, "43210", "a", "One", true);
        Pokaz.Decline(Pokaz.Pending);
        Check(Pokaz.Pending == null, "decline");
        Check(Pokaz.Progress("a") == "cancelled" && Pokaz.Progress("b") == "idle", "declined request reported");
        Console.WriteLine("Pokaz: {0}/{1} OK", checks - failed, checks);
        return failed == 0 ? 0 : 1;
    }
}
