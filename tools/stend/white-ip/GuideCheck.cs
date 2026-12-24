// Проверка собранного ПК без запуска Main, ввода, захвата рабочего стола и доступа к роутеру.
using System;
using System.IO;
using System.Reflection;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;

class GuideCheck
{
    const BindingFlags Instance = BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public;
    static object Field(object o,string key) { return o.GetType().GetField(key,Instance).GetValue(o); }
    static void Check(bool ok,string issue) { if(!ok) throw new Exception(issue); }
    static void Collect(DependencyObject item,StringBuilder text)
    {
        var block=item as TextBlock;
        if(block!=null)text.AppendLine(block.Text);
        var field=item as TextBox;
        if(field!=null)text.AppendLine(field.Text);
        for(int i=0;i<VisualTreeHelper.GetChildrenCount(item);i++)Collect(VisualTreeHelper.GetChild(item,i),text);
    }
    static void Draw(FrameworkElement root,string file)
    {
        var png=new PngBitmapEncoder();
        var bmp=new RenderTargetBitmap(900,555,96,96,PixelFormats.Pbgra32);
        bmp.Render(root);
        png.Frames.Add(BitmapFrame.Create(bmp));
        using(var f=File.Create(file))png.Save(f);
    }
    static string Page(Window w)
    {
        var root=(Grid)w.Content;
        root.Background=w.Background;
        root.Measure(new Size(900,555));root.Arrange(new Rect(0,0,900,555));root.UpdateLayout();
        var text=new StringBuilder();
        Collect(root,text);
        return text.ToString();
    }
    static void QuickPath(Type wizard,string[] args)
    {
        var home=wizard.Assembly.GetType("PhoneCast.Home",true);
        var normalize=home.GetMethod("Normalize",BindingFlags.Static | BindingFlags.NonPublic);
        foreach(string invalid in new[]{"","ordinary text","http://pc.example.org","https://pc.example.org/?pin=123","https://one.org\nhttps://two.org"})
            Check((string)normalize.Invoke(null,new object[]{invalid})=="","invalid clipboard text");
        const string existing="https://pc.example.org/";
        Check((string)normalize.Invoke(null,new object[]{" HTTPS://PC.EXAMPLE.ORG:443 "})==existing,"valid clipboard text");
        var url=home.GetField("Url");
        url.SetValue(null,existing);
        var w=(Window)Activator.CreateInstance(wizard,Instance,null,new object[]{false,1},null);
        Check(Page(w).Contains("У меня уже есть адрес"),"ready address shortcut missing");
        var go=wizard.GetMethod("Go",Instance);
        var quick=wizard.GetField("ReadyAddress",BindingFlags.Static | BindingFlags.NonPublic).GetRawConstantValue();
        go.Invoke(w,new[]{quick});
        string text=Page(w);
        Check(text.Contains(existing),"saved address prefilled");
        url.SetValue(null,"");
        Check(text.Contains("Проверить") && text.Contains("Вставить") && text.Contains("Сохранить"),"direct actions");
        Check(!text.Contains("из 8 шагов") && !text.Contains("на шаге 6") && text.Contains("Готово"),"standalone address view");
        Check(((FrameworkElement)Field(w,"router")).Visibility==Visibility.Collapsed,"no router choice");
        Check(!(bool)Field(Field(w,"next"),"Enabled"),"cannot finish without save");
        if(args.Length>1)Draw((Grid)w.Content,Path.Combine(args[1],"quick.png"));
        var panel=Field(w,"addressPanel");
        wizard.GetMethod("GoBack",Instance).Invoke(w,null);
        Check((int)Field(w,"step")==1 && Page(w).Contains("У меня уже есть адрес"),"back to start");
        go.Invoke(w,new object[]{7});
        Check(Object.ReferenceEquals(panel,Field(w,"addressPanel")) && Page(w).Contains("из 8 шагов"),"shared address check");
        go.Invoke(w,new[]{quick});
        wizard.GetMethod("AddressSaved",Instance).Invoke(w,new object[]{true});
        Check((bool)Field(Field(w,"next"),"Enabled"),"finish after save");
        wizard.GetMethod("AddressSaved",Instance).Invoke(w,new object[]{false});
        Check(!(bool)Field(Field(w,"next"),"Enabled"),"reset quick validation");
        w.Close();
    }
    [STAThread] static int Main(string[] args)
    {
        try
        {
            var app=Assembly.LoadFrom(Path.GetFullPath(args[0]));
            app.GetType("Core",true).GetField("Test").SetValue(null,true);
            app.GetType("T",true).GetMethod("Init").Invoke(null,null);
            new Application();
            var wizard=app.GetType("WhiteIpWindow",true);
            var server=app.GetType("PhoneCast.Srv",true);
            var port=server.GetField("Port");
            int normal=(int)port.GetValue(null);
            int alt=normal==8796?9876:8796;
            QuickPath(wizard,args);
            int count=0;
            foreach(int number in new[]{normal,alt})
            foreach(string brand in new[]{"Netcraze","Keenetic","TPLink","Asus","Other"})
            foreach(bool preview in new[]{true,false})
            {
                bool nc=brand=="Netcraze", keen=brand=="Keenetic", guided=nc||keen;
                port.SetValue(null,number);
                var w=(Window)Activator.CreateInstance(wizard,Instance,null,new object[]{preview,1},null);
                var root=(Grid)w.Content;
                for(int step=1;step<=8;step++)
                {
                    if(step==2)
                    {
                        var field=wizard.GetField("brand",Instance);
                        wizard.GetMethod("SelectRouter",Instance).Invoke(w,new object[]{Enum.Parse(field.FieldType,brand)});
                        Check((int)Field(w,"step")==2 && Field(w,"brand").ToString()==brand,"step 2");
                        string panel=(string)wizard.GetProperty("PanelUrl",Instance).GetValue(w,null);
                        Check(panel==(nc?"http://my.netcraze.net/":keen?"http://my.keenetic.net/":""),"router panel");
                    }
                    else wizard.GetMethod("Go",Instance).Invoke(w,new object[]{step});
                    root.Background=w.Background;
                    root.Measure(new Size(900,555));root.Arrange(new Rect(0,0,900,555));root.UpdateLayout();
                    var right=(Border)Field(w,"right");
                    var left=(Border)Field(w,"left");
                    var text=new StringBuilder();Collect(root,text);
                    string page=text.ToString();
                    if(preview && args.Length>1 && (number==normal || step==6))
                        Draw(root,Path.Combine(args[1],brand+number+"-"+step+".png"));
                    Check(right.Child.DesiredSize.Height<=right.MaxHeight+1 && left.Child.DesiredSize.Height<=left.ActualHeight-45,"layout "+step);
                    Check((((FrameworkElement)Field(w,"router")).Visibility == Visibility.Visible)==(guided && (step==2 || step==3 || step==4 || step==6 || step==7)),"router link");
                    if(step==1)foreach(string label in new[]{"Netcraze","Keenetic","TP-Link","ASUS","Другой роутер","У меня уже есть адрес"})
                        Check(page.Contains(label),"first page: "+label);
                    if(step==(guided?2:3))
                    {
                        Check(page.Contains("WAN") && page.Contains("IPv4"),"WAN");
                        var box=(StackPanel)((Border)((StackPanel)right.Child).Children[0]).Child;
                        var vps=((StackPanel)right.Child).Children[2];
                        var nextButton=Field(w,"next");
                        var field=(TextBox)box.Children[1];
                        var result=(TextBlock)box.Children[2];
                        field.Text="8.8";
                        Check(!(bool)Field(vps,"primary") && !(bool)Field(nextButton,"primary"),"incomplete WAN");
                        field.Text="100.64.100.1";
                        Check((bool)Field(vps,"primary") && !(bool)Field(nextButton,"primary"),"CGNAT action");
                        Page(w);
                        Check(result.Text.Contains("CGNAT") && right.Child.DesiredSize.Height<=right.MaxHeight,"CGNAT hint");
                        if(preview && args.Length>1 && number==normal)Draw(root,Path.Combine(args[1],brand+"-cgnat.png"));
                        field.Text="8.8.8.8";
                        Check(result.Text.Contains("Похож") && !(bool)Field(vps,"primary") && (bool)Field(nextButton,"primary"),"public WAN hint");
                        field.Text="";
                    }
                    if(step==2 && (brand=="Asus" || brand=="TPLink"))
                        Check(page.Contains(brand=="Asus"?"DDNS":"NAT") && page.Contains("WebSocket") && page.Contains("VPS"),"compatibility");
                    if(step==3 && guided)Check(page.Contains("Клиенты локальной сети"),"registration");
                    if((step==4 || step==6) && guided)
                        Check(page.Contains(nc?"CrazeDNS":"KeenDNS") && !page.Contains(nc?"KeenDNS":"CrazeDNS"),"DNS");
                    if(step==4 && guided)Check(page.Contains(nc?"netcraze.link":"keenetic.pro"),"suffix");
                    if(step==5 && !preview)Check(page.Contains("Доступ к ПК закрыт") && page.Contains("Настрой вход с кодом"),"inactive access");
                    if(step==6)
                    {
                        Check(page.Contains("Порт TCP   "+number) && page.Contains("Копировать порт"),"TCP port");
                        if(!preview)Check(page.Contains("Доступ закрыт"),"inactive port status");
                        Check(page.Contains("HTTP") && page.Contains("443"),"external HTTPS");
                        Check(nc==page.Contains("Поля в Netcraze") && keen==page.Contains("Поля в Keenetic"),"router model");
                        if(number!=normal)Check(!page.Contains(normal.ToString()),"hardcoded port");
                    }
                    if(step==7)
                    {
                        var next=Field(w,"next");
                        Check(!page.Contains(":"+number) && !(bool)Field(next,"Enabled"),"unsaved");
                        foreach(bool saved in new[]{true,false,true})
                        {
                            wizard.GetMethod("AddressSaved",Instance).Invoke(w,new object[]{saved});
                            Check((bool)Field(next,"Enabled")==saved,"save state");
                        }
                    }
                    count++;
                }
                w.Close();
            }
            Console.WriteLine("PASS "+count+" pages + ready address, 5 router choices, TCP "+normal+" and "+alt+", address saved/reset");
            return 0;
        }
        catch(Exception e){Console.Error.WriteLine(e);return 1;}
    }
}
