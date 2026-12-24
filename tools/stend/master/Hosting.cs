// Только сборка стенда. В обычной программе этого файла нет.
#if RYADOM_HOSTING
using System;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using PhoneCast;

partial class MasterWindow
{
    static string LabPath(string file)
    {
        var d=new DirectoryInfo(Core.Root);
        if(!Core.Test || !Inp.Dry || !d.Name.StartsWith("wizard-") || d.Parent.Name!="ryadom-stend")
            throw new InvalidOperationException();
        return Path.Combine(d.FullName,file);
    }
    UIElement LabHosting()
    {
        var s=new StackPanel();
        s.Children.Add(UI.Tx("Полюс · Облачные серверы",T.Subtitle,T.Text,true));
        var note=Note("Учебный хостер. Можно пройти регистрацию и заказать Ubuntu с тестового баланса. Данные для SSH появятся в личном кабинете.");
        note.Margin=new Thickness(0,10,0,16);
        s.Children.Add(note);
        var open=new Btn("Открыть личный кабинет",true);
        open.HorizontalAlignment=HorizontalAlignment.Left;
        open.Clicked+=delegate {File.WriteAllText(LabPath("open.host"),"");};
        s.Children.Add(open);
        return Paper(s,new Thickness(22));
    }

    TextBlock labStatus,labCode,labTime;
    long labEnd;
    Image labQr;
    Btn labConfirm;
    Btn labRetry;
    string labAddress="";
    long labShown;
    UIElement LabPhone()
    {
        var s=new StackPanel {HorizontalAlignment=HorizontalAlignment.Center};
        s.Children.Add(UI.Tx("Только домашний Wi-Fi",T.Subtitle,T.Text,true));
        long.TryParse(Environment.GetEnvironmentVariable("RYADOM_LAB_UNTIL"),out labEnd);
        labTime=Note("");
        s.Children.Add(labTime);
        labQr=new Image {Stretch=Stretch.Uniform,Width=220,Height=220,Margin=new Thickness(0,10,0,8)};
        RenderOptions.SetBitmapScalingMode(labQr,BitmapScalingMode.NearestNeighbor);
        s.Children.Add(labQr);
        labStatus=Note("Проверяю подключение через Ubuntu…");
        labStatus.MaxWidth=356;
        s.Children.Add(labStatus);
        labRetry=new Btn("Проверить сеть",true);
        labRetry.HorizontalAlignment=HorizontalAlignment.Left;
        labRetry.Clicked+=delegate {
            File.Delete(LabPath("wifi.failed"));
            File.WriteAllText(LabPath("wifi.retry"),"");
            LabRefresh();
        };
        s.Children.Add(labRetry);
        labCode=UI.Tx("",T.Title,T.Text,true);
        labCode.Margin=new Thickness(0,6,0,4);
        s.Children.Add(labCode);
        labConfirm=new Btn("Показать код входа",true);
        labConfirm.HorizontalAlignment=HorizontalAlignment.Left;
        labConfirm.Clicked+=delegate {
            if(labAddress.Length==0 || !Ready || !Gate.On) return;
            long now=LabSeconds();
            if(now/30<=Gate.LabLastStep) return;
            byte[] key=Gate.B32Dec(File.ReadAllText(LabPath(@"txt\totp.txt")));
            try {
                labShown=now/30;
                labCode.Text=Gate.Totp(key,labShown).ToString("D6");
            }
            finally { Array.Clear(key,0,key.Length); }
            LabRefresh();
        };
        s.Children.Add(labConfirm);
        labAddress=""; labShown=0;
        return Paper(s,new Thickness(20,14,20,14));
    }
    static long LabSeconds()
    {
        return (long)(DateTime.UtcNow-new DateTime(1970,1,1,0,0,0,DateTimeKind.Utc)).TotalSeconds;
    }
    void LabRefresh()
    {
        if(labStatus==null) return;
        long left=Math.Max(0,labEnd-LabSeconds());
        labTime.Text=labEnd>0 ? "До конца сеанса "+(left/60)+":"+(left%60).ToString("D2") : "";
        if(labEnd>0 && left==0) {
            labStatus.Text="Сеанс завершён. Для нового QR-кода открой «Проверка VPS».";
            labAddress=""; labQr.Source=null; labCode.Text=""; labShown=0;
            labRetry.Visibility=labConfirm.Visibility=Visibility.Collapsed;
            return;
        }
        string target="";
        try { target=File.ReadAllText(LabPath("wifi.ready")).Trim(); }
        catch(IOException) { }
        bool failed=File.Exists(LabPath("wifi.failed"));
        labRetry.Visibility=failed ? Visibility.Visible : Visibility.Collapsed;
        if(!Ready || !Gate.On || Tls.Pin.Length!=43 || !System.Text.RegularExpressions.Regex.IsMatch(target,@"\A[0-9.]+:[0-9]+\z"))
        {
            labStatus.Text=failed ?
                "Не удалось проверить вход. Убедись, что подключена одна домашняя сеть с профилем «Частная»." :
                "Проверяю подключение через Ubuntu…";
            labAddress=""; labQr.Source=null; labCode.Text=""; labShown=0;
            labConfirm.Visibility=Visibility.Collapsed;
            return;
        }
        string url="https://"+target+"/#k="+Tls.Pin;
        if(labAddress!=url)
        {
            labAddress=url;
            labQr.Source=Qr.Image("ryadom://open?u="+Uri.EscapeDataString(url));
        }
        long now=LabSeconds(), used=Gate.LabLastStep;
        bool accepted=labShown>0 && used>=labShown;
        if(accepted || now/30>labShown) labCode.Text="";
        labConfirm.Visibility=labCode.Text.Length>0 ? Visibility.Collapsed : Visibility.Visible;
        labConfirm.SetEnabled(now/30>used);
        labStatus.Text=accepted ? "Телефон вошёл. Повторно вводить код не нужно." :
            now/30<=used ? "Новый код будет доступен через "+(30-now%30)+" с." :
            labCode.Text.Length>0 ? "Код для учебного ПК · скроется через "+(30-now%30)+" с." :
            "Когда приложение запросит код, покажи его здесь. Личный аутентификатор не нужен.";
    }
}
#endif
