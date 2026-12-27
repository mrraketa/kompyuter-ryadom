# Рисуем расширенные настройки качества без запуска окна, захвата и сетевой сессии.
# Изменения для замеров применяются только к временной копии исходника в новой папке.
param([Parameter(Mandatory)][string]$OutDir)
$File=(Resolve-Path -LiteralPath "$PSScriptRoot\..\..\..\ryadom-windows\ryadom.cs").ProviderPath
$Dir=$ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutDir)
$ErrorActionPreference='Stop'
if(Test-Path -LiteralPath $Dir){throw 'Нужен чистый каталог'}
[IO.Directory]::CreateDirectory($Dir) | Out-Null
$t=[IO.File]::ReadAllText($File)
$a=$t.IndexOf('    void ShowAdvanced()')
$b=$t.IndexOf('        live.Start();',$a);$z=$t.IndexOf('    readonly object qLock',$b)
if($a -lt 0 -or $b -lt 0 -or $z -lt 0 -or $b -lt $a -or $z -lt $b){throw 'Метод изменился'}
$code=@"
    ViewWin() { qHome=QSet.Of(3);qRoad=QSet.Of(1);homeKnown=true; }
    [STAThread] public static int Main(){
        T.Init();D.Init();
        foreach(int size in new[]{320,370,420,484})foreach(int h in new[]{342,440,620,910})foreach(int mode in new[]{0,1}){
            var inst=new ViewWin();inst.atHome=(mode==0);
            if(mode==1)inst.advStat=new Dictionary<string,object>{{"ew",1920},{"eh",1080},{"kbps",12000},{"kbpsw",24000},{"mine",0},{"ow","Тест"}};
            inst.ShowAdvanced();var win=inst.advWin;
            var el=(FrameworkElement)win.Content;
            double width=size;
            el.Measure(new Size(width,Double.PositiveInfinity));double natural=el.DesiredSize.Height;
            el.Measure(new Size(width,h));el.Arrange(new Rect(0,0,width,h));el.UpdateLayout();
            var sc=el as ScrollViewer;
            if(sc!=null){sc.ScrollToBottom();el.UpdateLayout();}
            var panel=sc==null?(StackPanel)el:(StackPanel)sc.Content;
            var last=(FrameworkElement)panel.Children[panel.Children.Count-1];
            double bottom=last.TranslatePoint(new Point(0,last.ActualHeight),el).Y;
            Console.WriteLine("width={0} height={1} mode={2} natural={3:0} end={4:0}",size,h,mode,natural,bottom);
            if(sc==null || bottom>h+2 || double.IsInfinity(win.MaxHeight) || sc.ScrollableWidth>0 || (h>=910 && sc.ScrollableHeight>0))return 1;
            sc.ScrollToTop();el.UpdateLayout(); if(h==440 && mode==0){
                DrawingVisual drawing=new DrawingVisual();
                using(DrawingContext c=drawing.RenderOpen()){c.DrawRectangle(T.Bg,null,new Rect(0,0,width,h));c.DrawRectangle(new VisualBrush(el){Stretch=Stretch.None,AlignmentX=AlignmentX.Left,AlignmentY=AlignmentY.Top},null,new Rect(0,0,width,h));}
                RenderTargetBitmap bmp=new RenderTargetBitmap((int)width,h,96,96,PixelFormats.Pbgra32);
                bmp.Render(drawing);PngBitmapEncoder png=new PngBitmapEncoder();png.Frames.Add(BitmapFrame.Create(bmp));
                using(var file=File.Create(Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"quality"+size+".png")))png.Save(file);
            }
        }
        return 0;
    }

"@
$data=$t.Substring(0,$a)+$code+$t.Substring($a,$b-$a).Replace('w.Owner = this;','')+"    }"+[Environment]::NewLine+$t.Substring($z)
[IO.File]::WriteAllText("$Dir\test.cs",$data)
$framework="$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$refList='System','System.Core','System.Drawing','System.Web.Extensions','System.Security','System.Xaml','WPF\WindowsBase','WPF\PresentationCore','WPF\PresentationFramework'|ForEach-Object{"/r:$framework\$_.dll"}
& "$framework\csc.exe" /nologo /target:exe /main:ViewWin /codepage:65001 @refList /unsafe /define:RYADOM_STEND,RYADOM_PROFILE_TEST "/out:$Dir\QualityCheck.exe" "$Dir\test.cs" *> "$Dir\compile.log"
if($LASTEXITCODE){Get-Content "$Dir\compile.log" -Tail 3;throw 'compile'}
& "$Dir\QualityCheck.exe" | Tee-Object -FilePath "$Dir\check.log";if($LASTEXITCODE){throw "quality window"}