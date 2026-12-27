// Проверка редких окон ПК и установщика. Тестовая папка создаётся сценарием rare.ps1.
// Данные вымышленные. Визуальные образцы строятся в памяти без снимков рабочего стола.
using System;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Reflection;
using System.Collections.Generic;

class RareCheck {
 const BindingFlags fields=BindingFlags.Instance|BindingFlags.NonPublic|BindingFlags.Public;
 static object Get(object x,string k){return x.GetType().GetField(k,fields).GetValue(x);}
 static void Run(object x,string k){x.GetType().GetMethod(k,fields).Invoke(x,null);}
 static int checks;
 static void Test(bool ok,string name){if(!ok)throw new Exception(name);checks++;}
 static IEnumerable<FrameworkElement> Walk(DependencyObject root) {
    for(int i=0;i<VisualTreeHelper.GetChildrenCount(root);i++){
        var child=VisualTreeHelper.GetChild(root,i);
        var el=child as FrameworkElement;
        if(el!=null && el.Visibility==Visibility.Collapsed)continue;
        if(el!=null)yield return el;
        foreach(var c in Walk(child))yield return c;
    }
 }
 static void CheckMarker(RadioButton choice,string name,double scale) {
   var ring=(FrameworkElement)choice.Template.FindName("ring",choice);
   var dot=(FrameworkElement)choice.Template.FindName("dot",choice);
   var a=ring.TranslatePoint(new Point(ring.ActualWidth/2,ring.ActualHeight/2),choice);
   var b=dot.TranslatePoint(new Point(dot.ActualWidth/2,dot.ActualHeight/2),choice);
   Test(ring.ActualWidth==ring.ActualHeight && dot.ActualWidth==dot.ActualHeight &&
        dot.ActualWidth>0 && dot.ActualWidth<ring.ActualWidth,name+" circular marker");
   Test((a-b).Length*scale<0.01,name+" off-centre marker "+(b-a));
 }
 static void Draw(Window win,string name,int width,int height,double scale){
   var el=(FrameworkElement)win.Content; win.Content=null;
   var panel=new Border {Background=win.Background,Child=el,Width=width,SnapsToDevicePixels=true,UseLayoutRounding=true};
   TextBlock.SetFontFamily(panel,win.FontFamily);TextOptions.SetTextFormattingMode(panel,TextFormattingMode.Display);
   panel.Resources[typeof(System.Windows.Controls.Primitives.ScrollBar)]=UI.ThinScroll();
   panel.Measure(new Size(width,height==0?Double.PositiveInfinity:height));
   int h=height==0?(int)Math.Ceiling(panel.DesiredSize.Height):height;
   panel.Arrange(new Rect(0,0,width,h));panel.UpdateLayout();
   int clip=0,buttons=0;
   foreach(var item in Walk(panel)){
      if(item.ActualWidth<1 ||item.ActualHeight<1)continue;
      var origin=item.TranslatePoint(new Point(),panel);
      bool button=item is Btn || item is Button;
      if(button)buttons++;
      if((button || item is PasswordBox || item is TextBox || item is CheckBox || item is RadioButton) && (origin.X<-1 || origin.X+item.ActualWidth>width+1 || (button && origin.Y+item.ActualHeight>h+1)))clip++;
   }
   Console.WriteLine(name+" "+width+"x"+h+" clip="+clip+" buttons="+buttons);
   Test(clip==0,name+" clipping"); Test(buttons>0,name+" buttons");
   var setup=win as SetupWindow;
   if(setup!=null && setup.Normal.Parent!=null) CheckMarker(setup.Full.IsChecked==true?setup.Full:setup.Normal,name,scale);
   var b=new RenderTargetBitmap((int)Math.Ceiling(width*scale),(int)Math.Ceiling(h*scale),96*scale,96*scale,PixelFormats.Pbgra32);
   b.Render(panel);
   var enc=new PngBitmapEncoder();enc.Frames.Add(BitmapFrame.Create(b));
   using(var f=File.Create(Path.Combine(Core.Root,name+".png"))) enc.Save(f);
   panel.Child=null;win.Content=el;
 }
 static void See(Window w,string name){
    int width=(int)w.Width-12; bool picker=w is PickerWindow;
    Draw(w,name,width,picker?460:0,1);
    Draw(w,name+"-short",picker?548:Math.Min(width,428),342,1.5);
    Draw(w,name+"-large",width,picker?510:0,2);
 }

 static void Wizard(Window win,string name,int width) {
    var root=(Grid)win.Content;
    int height=432;
    if(width!=680)name+="-"+width;
    PcDialog.FitGuide(win,root,width+12);
    win.Content=null;
    var panel=new Border {Background=win.Background,Child=root,UseLayoutRounding=true};
    TextBlock.SetFontFamily(panel,T.UI);
    panel.Resources[typeof(System.Windows.Controls.Primitives.ScrollBar)]=UI.ThinScroll();
    panel.Measure(new Size(width,height));panel.Arrange(new Rect(0,0,width,height));panel.UpdateLayout();
    int bad=0;
    foreach(var e in Walk(panel)){
       if(!(e is Btn || e is TextBox || e is PasswordBox) || e.ActualHeight<1)continue;
       var p=e.TranslatePoint(new Point(),panel);
       if(p.X<-1||p.X+e.ActualWidth>width+1)bad++;
    }
    var b=new RenderTargetBitmap(width,height,96,96,PixelFormats.Pbgra32);
    b.Render(panel);
    var enc=new PngBitmapEncoder();enc.Frames.Add(BitmapFrame.Create(b));
    using(var f=File.Create(Path.Combine(Core.Root,name+".png")))enc.Save(f);
    Console.WriteLine(name+" horizontal clip="+bad);
    Test(bad==0,name+" horizontal");
    if(width<728){
    Test(root.RowDefinitions.Count==2 && root.Children[0] is ScrollViewer && root.Children[1] is WrapPanel,name+" layout");
    var bar=(WrapPanel)root.Children[1];
    Test(bar.TranslatePoint(new Point(),panel).Y+bar.ActualHeight<=height+1,name+" nav");
    var scroll=(ScrollViewer)root.Children[0];
    foreach(var item in Walk(scroll)) if(item is ScrollViewer) Test(!(((ScrollViewer)item).Content is Border), name+" nested");
    scroll.ScrollToBottom();panel.UpdateLayout();
    var finalView=new RenderTargetBitmap(width,height,96,96,PixelFormats.Pbgra32); finalView.Render(panel); var png=new PngBitmapEncoder();png.Frames.Add(BitmapFrame.Create(finalView));
    using(var f=File.Create(Path.Combine(Core.Root,name+"-below.png")))png.Save(f);
    }
 }
 static void Guides(){
    foreach(int width in new[]{680,780,908}){
    for(int i=0;i<=8;i++){
       Window ip=(Window)Activator.CreateInstance(typeof(WhiteIpWindow),fields,null,new object[]{true,i},null);
       Wizard(ip,"ip"+i,width);
    }
    foreach(var n in new[]{"1","2","3","4","4-parol","4-key","4-plan","4-oshibka","5-off","5"}){
       Window vps=(Window)typeof(MasterWindow).GetMethod("Sample",BindingFlags.NonPublic|BindingFlags.Static).Invoke(null,new object[]{n});
       Wizard(vps,"vps"+n,width);
    }
    }
 }
 [STAThread] static int Main(){
 try{
   Console.WriteLine("PID "+System.Diagnostics.Process.GetCurrentProcess().Id);
   T.Init();Core.Shot=true;Core.Test=true;PhoneCast.Inp.Dry=true;Core.Init();
   var app=new Application {ShutdownMode=ShutdownMode.OnExplicitShutdown};
   Guides();
   var install=new SetupWindow(Core.Root);
   Test(install.Normal.IsChecked==true && install.Full.IsChecked==false,"standard selected by default");
   See(install,"install");Draw(install,"install-125",512,0,1.25);Draw(install,"install-175",428,342,1.75);
   install.Full.IsChecked=true;
   Test(install.Full.IsChecked==true && install.Normal.IsChecked==false,"full replaces standard");
   See(install,"full");Draw(install,"full-125",512,0,1.25);Draw(install,"full-175",428,342,1.75);
   var finished=new SetupWindow(Core.Root); finished.Result(true,true,""); See(finished,"done");
   var err=new SetupWindow(Core.Root); err.Result(false,false,"Проверь доступ к папке пользователя."); See(err,"error");
   See(ChastiWindow.ForShot(false),"loading"); See(ChastiWindow.ForShot(true),"failed");
   var pair=new PhoneCast.Pokaz.Pair {Name="demo",Pass="localtest"};
   var phone=new PokazQrWindow(pair);See(phone,"code");
   var codeBox=(PasswordBox)Get(phone,"password");
   codeBox.Password=new Random().Next(100000,1000000).ToString();
   Test(codeBox.Password.Length==6,"pairing code filled");
   phone.Mode(1);See(phone,"usb");Test(!pair.AllowWifi && ((PasswordBox)Get(phone,"password")).Password.Length==0,"no default permission, clear password");
   phone.Mode(2);See(phone,"qr");pair.NeedEndpoint=true;Run(phone,"Tick");See(phone,"endpoint");
   See(new PassWindow(null),"pass");
   var picker=new PickerWindow("- Браузер  com.example.browser\n- Календарь  com.example.calendar\n* Настройки  com.example.settings\n- Почта  com.example.mail\n- Фото  com.example.photos","com.example.calendar");
   See(picker,"pick");
   var filter=(TextBox)Get(picker,"filter");filter.Text="Калькулятор";See(picker,"empty");
   Test(!((Btn)Get(picker,"ok")).Enabled,"disabled without selection");
   filter.Text="settings"; ((CheckBox)Get(picker,"sys")).IsChecked=true;
   Test(((Btn)Get(picker,"ok")).Enabled && ((List<AppItem>)Get(picker,"vis")).Count==1,"system filter");
   var notice=PcDialog.Message(null,"Забыть телефон","Удалить с этого ПК адрес и привязку для показа по Wi-Fi?\n\nВход на компьютер и разрешения Android сохранятся. Снова подключиться можно по USB или по коду.","Забыть телефон",true);
   See(notice,"confirm");
   Test(notice.DialogResult==null,"no default consent");
   var cancel=(Button)((WrapPanel)((Border)((DockPanel)notice.Content).Children[0]).Child).Children[0];
   Test(cancel.IsCancel && !cancel.IsDefault,"cancel path");
   var sys=(CheckBox)Get(picker,"sys");See(picker,"system");
   var pair2=new PhoneCast.Pokaz.Pair { Name="example",Pass="sample" }; var p2=new PokazQrWindow(pair2);
   p2.Mode(1);var permission=(CheckBox)Get(p2,"allowWifi"); Test(permission.IsChecked==false,"no USB consent");
   permission.IsChecked=true;See(p2,"optin");pair2.Working=true;Run(p2,"Tick");
   Test(!permission.IsEnabled && !((Btn)Get(p2,"submit")).Enabled,"busy block");p2.Mode(0);Test(pair2.Mode==1,"busy blocks mode");
   pair2.Done=true;pair2.Working=false;pair2.State="Время подключения истекло. Начни заново.";Run(p2,"Tick");See(p2,"expired");
   var emptyApp=new PickerWindow("","");Test(!((Btn)Get(emptyApp,"ok")).Enabled,"empty app list");
   var invalid=new PassWindow(null);Run(invalid,"Save");Test(((TextBlock)Get(invalid,"err")).Visibility==Visibility.Visible,"validation");See(invalid,"invalid");
   See(PcDialog.Message(null,"Диагностика","Связь с компьютером есть.\n\nПроверка подключения завершена.",null,false),"info");
   See(PcDialog.Message(null,"Ключ сервера изменился",new string('A',1100),"Забыть ключ",true),"long");
   See(BotWindow.RecoverDialog(null),"recover");
   Console.WriteLine("PASS "+checks);return 0;
 }catch(Exception e){Console.WriteLine(e);return 1;}}
}
