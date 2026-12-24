param([switch]$Before)
$ErrorActionPreference='Stop'
Set-Location "$PSScriptRoot\..\.."
$out='_workspace\critical-input\test'
New-Item -ItemType Directory -Force $out |Out-Null
$fw="$env:windir\Microsoft.NET\Framework64\v4.0.30319"
$opts=@('/nologo',"/r:$fw\WPF\PresentationFramework.dll","/r:$fw\WPF\PresentationCore.dll","/r:$fw\WPF\WindowsBase.dll","/r:$fw\System.Xaml.dll",'/r:System.dll','/r:System.Core.dll','/r:System.Drawing.dll','/r:System.Web.Extensions.dll','/r:System.Windows.Forms.dll','/r:System.ServiceProcess.dll','/r:System.IO.Compression.FileSystem.dll','/r:System.Security.dll')

# Без вызовов службы, запуска дочерних процессов и ввода Windows.
$source=if($Before){'_workspace\input-check29\original.cs'}else{'app.cs'}
$s=Get-Content -LiteralPath $source -Raw -Encoding UTF8
function Replace-InputStub([string]$sourceText,[string]$marker,[string]$body){
    $start=$sourceText.IndexOf($marker)
    if($start -lt 0 -or $sourceText.LastIndexOf($marker) -ne $start){throw "Не найден однозначный метод $marker"}
    $a=$sourceText.IndexOf('{',$start)
    $end=$sourceText.IndexOf("`n    }",$a)
    if($end -lt 0){throw 'Не найдена граница заглушки'}
    return $sourceText.Substring(0,$a)+'{ '+$body+$sourceText.Substring($end)
}
$s=Replace-InputStub $s 'public static bool Sas()' 'return InputCheck.Service();'
$s=Replace-InputStub $s 'public static int Detached(string exe, string args, string dir)' 'return ++InputCheck.launches;'
$send='static void Send(INPUT[] a)'
$i=$s.IndexOf($send)
if($i -lt 0 -or $s.LastIndexOf($send) -ne $i){throw 'Не найден Send'}
$begin=$s.IndexOf('{',$i)
$s=$s.Insert($begin+1,' if (Dry) { InputCheck.events += a.Length; return; } ')
$test=@'
class InputCheck {
    public static int launches, events;
    static int calls, warnings, failures;
    static bool service;
    public static bool Service(){ calls++; return service; }
    const System.Reflection.BindingFlags Flags = System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Static;
    static Type srv=typeof(PhoneCast.Srv);
    static Type session=srv.GetNestedType("WsSess",System.Reflection.BindingFlags.NonPublic);
    static object channel;
    static void Input(string cmd,int key=0,string mods="") {
        var q = new System.Collections.Generic.Dictionary<string,string> {
            {"c",cmd},{"k",key.ToString()},{"m",mods},{"x","8"},{"y","0"} };
        srv.GetMethod("DoInput",Flags,null,new Type[]{q.GetType(), session},null).Invoke(null,new object[]{q,channel});
    }
    static void Check(bool ok,string what) {
        if (!ok){ Console.WriteLine("FAIL "+what); failures++; }
    }
    static void After() {
        int x,y,u,v;
        PhoneCast.Inp.CursorAt(out x,out y);
        int before=events;
        Input("m"); Input("v",65);Input("d");Input("u");
        PhoneCast.Inp.CursorAt(out u,out v);
        Check(u==x+8 && y==v && events-before==4,"dry mouse + key + click");
    }
    static void Run(bool live) {
        calls=warnings=launches=0;service=live;
        Input("v",46,"ca");Input("v",110,"ac");
        Check(calls==2 && launches==0,"single commands launched "+launches+" task managers");
        After();
        channel=Activator.CreateInstance(session,true);
        int prev=events;
        Input("kd",17);Input("kd",18);Input("kd",46);Input("kd",46);
        Input("ku",18);Input("kd",46);Input("ku",46);Input("ku",17);
        Check(calls==3 && events-prev==4,"repeated Delete or leaked Delete after releasing Alt");
        Input("kd",163);Input("kd",165);Input("kd",110);
        srv.GetMethod("ReleaseHeld",Flags).Invoke(null,new object[]{channel});
        channel=null;
        Check(calls==4 && launches==0 && warnings==(live?0:4),"CAD outcomes");
        prev=events;
        Input("kd",46);Input("ku",46);Input("kd",110);Input("ku",110);
        Check(calls==4 && events-prev==4,"normal Delete after channel loss");
        After();
        Console.WriteLine("service="+live+" requests="+calls+" taskmgr="+launches+" notices="+warnings);
    }
    static int Main() {
        try {
            PhoneCast.Inp.Dry=true;
            Core.Root=AppDomain.CurrentDomain.BaseDirectory;
            PhoneCast.Pad.Toast=delegate(string s){ warnings++; };
            Run(false); Run(true);
            if(failures==0)Console.WriteLine("PASS dry input, service available/unavailable, repeat, disconnect, modifiers");
            return failures==0?0:1;
        } catch(Exception ex) {Console.WriteLine(ex);return 2;}
    }
}
'@
Set-Content "$out\check.cs" -Encoding UTF8 -Value ($s+"`n"+$test)
& "$fw\csc.exe" @opts /target:exe /main:InputCheck "/out:$out\check.exe" "$out\check.cs"
if($LASTEXITCODE){throw 'compile failed'}
& ".\$out\check.exe"
if($LASTEXITCODE){throw 'test failed'}


