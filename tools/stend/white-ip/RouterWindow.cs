using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;

sealed class RouterWindow : Window
{
    static readonly Brush Blue=Paint("#006FA9"), Ink=Paint("#1D3445"), Gray=Paint("#536D7D"), Line=Paint("#D7E3EA"),
        Pale=Paint("#E6F4FC"), Back=Paint("#F1F6F9"), Green=Paint("#007253"), Warn=Paint("#AF3B22");
    static readonly string[] sections={"Системный монитор","Клиенты локальной сети","Доменное имя"};
    static readonly string[] symbols={"\uE80F","\uE772","\uE774"};
    readonly StackPanel nav=new StackPanel(), content=new StackPanel();
    readonly ScrollViewer scroller=new ScrollViewer{VerticalScrollBarVisibility=ScrollBarVisibility.Auto};
    int page;
    static Brush Paint(string color)
    {
        var b=(Brush)new BrushConverter().ConvertFromString(color);b.Freeze();return b;
    }
    static TextBlock Text(string value,double size=14,Brush color=null,bool bold=false)
    {
        return new TextBlock{Text=value,Foreground=color??Ink,FontSize=size,TextWrapping=TextWrapping.Wrap,
            FontWeight=bold?FontWeights.SemiBold:FontWeights.Normal,VerticalAlignment=VerticalAlignment.Center};
    }
    static Border Box(UIElement item, Brush fill, Thickness space, double radius=0)
    {
        return new Border {Background=fill,Padding=space,CornerRadius=new CornerRadius(radius),Child=item};
    }
    static T Gap<T>(T child,int top=12) where T:FrameworkElement
    {
        child.Margin=new Thickness(0,top,0,0);return child;
    }
    static DockPanel Pair(UIElement left, UIElement right)
    {
        var row=new DockPanel();DockPanel.SetDock(right,Dock.Right);
        row.Children.Add(right);row.Children.Add(left);return row;
    }
    static void AddDock(DockPanel parent,UIElement item,Dock side)
    {
        DockPanel.SetDock(item,side);parent.Children.Add(item);
    }
    static Button Link(string name,Action go,bool main=false)
    {
        var button=new Button{Content=Text(name,14,main?Brushes.White:Blue,true),Background=main?Blue:Brushes.White,
            BorderBrush=main?Blue:Line,BorderThickness=new Thickness(1),Padding=new Thickness(14,8,14,8),
            HorizontalAlignment=HorizontalAlignment.Left,VerticalContentAlignment=VerticalAlignment.Center,Cursor=Cursors.Hand};
        var shell=new FrameworkElementFactory(typeof(Border));
        shell.SetValue(Border.CornerRadiusProperty,new CornerRadius(5));
        shell.SetValue(Border.BackgroundProperty,new TemplateBindingExtension(Control.BackgroundProperty));
        shell.SetValue(Border.BorderThicknessProperty,new TemplateBindingExtension(Control.BorderThicknessProperty));
        shell.SetValue(Border.BorderBrushProperty,new TemplateBindingExtension(Control.BorderBrushProperty));
        shell.SetValue(Border.PaddingProperty,new TemplateBindingExtension(Control.PaddingProperty));
        var presenter=new FrameworkElementFactory(typeof(ContentPresenter));
        presenter.SetValue(ContentPresenter.VerticalAlignmentProperty,VerticalAlignment.Center);
        shell.AppendChild(presenter);button.Template=new ControlTemplate(typeof(Button)){VisualTree=shell};
        button.MouseEnter+=delegate{button.Opacity=0.77;};
        button.MouseLeave+=delegate{button.Opacity=1;};
        button.Click+=delegate{go();};return button;
    }
    static StackPanel Buttons(params Button[] buttons)
    {
        var row=new StackPanel{Orientation=Orientation.Horizontal};
        foreach(var b in buttons){b.Margin=new Thickness(0,0,8,0);row.Children.Add(b);}return row;
    }
    static TextBox Field(string text)
    {
        return new TextBox{Text=text,FontSize=15,Padding=new Thickness(9,7,9,7),MaxLength=63,Foreground=Ink,
            Background=Brushes.White,BorderBrush=Line,VerticalContentAlignment=VerticalAlignment.Center};
    }
    static ComboBox Select(string value,params string[] values)
    {
        var list=new ComboBox{FontSize=14,Foreground=Ink,Padding=new Thickness(9,8,9,8),ItemsSource=values};
        list.SelectedIndex=Array.IndexOf(values,value);
        if(list.SelectedIndex<0)list.SelectedIndex=0;
        return list;
    }
    static void Row(Panel panel,string caption,FrameworkElement control)
    {
        var row=new DockPanel();var label=Text(caption,14,Gray);label.Width=168;
        AddDock(row,label,Dock.Left);row.Children.Add(control);panel.Children.Add(Gap(row));
    }
    static Border Badge(string caption,bool good=true)
    {
        return Box(Text(caption,12,good?Green:Gray,true),good?Paint("#DFF6EE"):Back,new Thickness(10,5,10,5),15);
    }
    StackPanel Card(string heading,UIElement accessory=null)
    {
        var panel=new StackPanel();var title=Text(heading,18,Ink,true);
        if(accessory==null)panel.Children.Add(title);else panel.Children.Add(Pair(title,accessory));
        var card=Box(panel,Brushes.White,new Thickness(20,18,20,20),8);
        card.BorderThickness=new Thickness(1);card.BorderBrush=Line;
        content.Children.Add(Gap(card,15));return panel;
    }
    public RouterWindow()
    {
        UI.Setup(this,"Netcraze    /    Учебный роутер",980,800);
        MinWidth=710;MinHeight=495;Background=Back;FontSize=14;
        var root=new DockPanel();
        var header=new DockPanel();var brand=Text("netcraze",25,Brushes.White,true);
        brand.Width=190;AddDock(header,brand,Dock.Left);
        AddDock(header,Link("К мастеру ПК",Lab.ShowWizard),Dock.Right);
        header.Children.Add(Text("Учебный роутер   /   без выхода в интернет",14,Brushes.White));
        AddDock(root,Box(header,Blue,new Thickness(21,12,18,12)),Dock.Top);
        var menu=new DockPanel{Width=210};
        var tools=new StackPanel{Margin=new Thickness(15,12,12,18)};
        tools.Children.Add(Link("Подсказка",Hint));
        tools.Children.Add(Gap(Link("Начать заново",Lab.Reset),8));
        AddDock(menu,tools,Dock.Bottom);menu.Children.Add(nav);
        AddDock(root,Box(menu,Brushes.White,new Thickness(0)),Dock.Left);
        helpBox=Box(Pair(help,Link("Скрыть",delegate{helpBox.Visibility=Visibility.Collapsed;})),Pale,new Thickness(20,10,16,10));
        helpBox.Visibility=Visibility.Collapsed;
        AddDock(root,helpBox,Dock.Top);
        content.Margin=new Thickness(23,22,23,28);
        scroller.Content=content;root.Children.Add(scroller);Content=root;Page(0);
    }
    public void OpenSection(int step)
    {
        int index=step<=2?0:step==3?1:2;
        if(index!=page)Page(index);
    }
    readonly TextBlock help=Text("",14,Ink);
    void Hint()
    {
        var s=RouterLab.Read();
        if(!editing)OpenSection(!s.White?2:!s.Registered?3:4);
        help.Text=editing?"Выбери HOME-PC, введи имя на латинице, например home. Выбери «Свободный доступ», HTTP и порт "+TrainingPC.Port+". Нажми «Сохранить».":
            !s.White || !s.Registered?s.Validate(s.Url):
            s.DomainHelp()!=""?s.DomainHelp():
            !s.Protected?"Нажми «К мастеру ПК». На шаге 5 включи учебную защиту.":
            s.Sub==""?"Внизу нажми «Добавить». Выбери HOME-PC, введи имя, например home. Выбери «Свободный доступ», HTTP и порт "+TrainingPC.Port+".":
            s.RuleHelp()!=""?s.RuleHelp():
            PhoneCast.Home.Url==s.Url?"В мастере ПК перейди на шаг 8 и нажми «Проверить».":"Нажми «Копировать адрес». Вставь ссылку на шаге 7, нажми «Проверить», затем «Сохранить».";
        helpBox.Visibility=Visibility.Visible;
    }
    Border helpBox;
    bool editing;
    void Page(int index)
    {
        editing=false;helpBox.Visibility=Visibility.Collapsed;
        page=index;nav.Children.Clear();content.Children.Clear();scroller.ScrollToTop();
        for(int n=0;n<3;n++)
        {
            int i=n;
            var group=Text(new[]{"ОБЗОР","МОИ СЕТИ И WI-FI","СЕТЕВЫЕ ПРАВИЛА"}[i],11,Gray,true);
            group.Margin=new Thickness(17,23,0,6);nav.Children.Add(group);
            var b=Link(sections[i],delegate{Page(i);});b.BorderThickness=new Thickness(0);
            b.Margin=new Thickness(5,0,5,0);
            b.HorizontalAlignment=HorizontalAlignment.Stretch;b.Background=i==page?Pale:Brushes.White;
            var item=new DockPanel();var icon=Text(symbols[i],17,Blue);icon.FontFamily=new FontFamily("Segoe MDL2 Assets");icon.Width=28;
            AddDock(item,icon,Dock.Left);item.Children.Add(Text(sections[i],14,i==page?Blue:Ink,i==page));
            b.Padding=new Thickness(11,12,8,12);b.Content=item;nav.Children.Add(b);
        }
        content.Children.Add(Text(sections[page],25,Ink,true));
        var state=RouterLab.Read();
        if(page==0) Monitor(state);
        if(page==1) Clients(state);
        if(page==2) Dns(state);
    }
    static void Change(Action<Settings> modify)
    {
        var s=RouterLab.Read();modify(s);RouterLab.Save(s);Lab.RouterChanged();
    }
    void Monitor(Settings s)
    {
        var panel=Card("Интернет",Badge("●   Подключено"));
        Row(panel,"Подключение",Text("Ethernet   /   IPoE"));
        Row(panel,"Адрес IPv4 (WAN)",Text(s.White?"203.0.113.27":"100.72.8.16",17,Blue,true));
        Row(panel,"Домашняя сеть",Text("192.168.1.1/24"));
        Row(panel,"Режим работы",Text("Роутер"));
        var isp=Card("Провайдер",Badge("Имитация",false));
        var scenarios=Select(s.White?"Белый IP":"Серый IP","Белый IP","Серый IP");
        Row(isp,"Сценарий",scenarios);
        scenarios.SelectionChanged+=delegate{Change(x=>x.White=scenarios.SelectedIndex==0);Page(0);};
        isp.Children.Add(Gap(Text(s.White?"Публичный динамический IPv4. Входящий HTTPS разрешён. Для примера показан адрес из диапазона документации.":
            "Провайдер делит один адрес между абонентами (CGNAT). Из интернета прямого доступа нет.",14,Gray)));
        var clients=Card("Локальная сеть",Badge("2 устройства",false));
        Row(clients,"HOME-PC",Text("192.168.1.34   ·   Кабель"));
        Row(clients,"TV",Text("192.168.1.52   ·   Wi-Fi"));
    }
    void Clients(Settings s)
    {
        var online=Card(s.Registered?"Зарегистрированные клиенты":"Незарегистрированные клиенты");
        online.Children.Add(Gap(Pair(Text("HOME-PC    ·    192.168.1.34",15,Ink,true),
            Link(s.Registered?"Отменить регистрацию":"Зарегистрировать",delegate{
                Change(x=>x.Registered=!s.Registered);Page(1);
            },!s.Registered)),18));
        if(!s.Registered)online=Card("Зарегистрированные клиенты");
        online.Children.Add(Gap(Pair(Text("TV    ·    192.168.1.52"),Badge("Wi-Fi"))));
        content.Children.Add(Gap(Text("В упражнении автоматическая регистрация новых клиентов выключена.",13,Gray)));
    }
    void Dns(Settings s)
    {
        content.Children.Add(Gap(Text("CrazeDNS",16,Blue,true),16));
        if(s.Domain=="")
        {
            var register=Card("Имя интернет-центра");
            register.Children.Add(Gap(Text("Придумай имя на латинице. Все имена в этой панели действуют только в упражнении.",14,Gray)));
            var field=Field("");var err=Text("",13,Warn);var options=new StackPanel();
            var check=Link("Зарегистрировать",delegate{
                string prefix=field.Text.Trim().ToLowerInvariant();options.Children.Clear();
                if(!Settings.Label(prefix)){err.Text="Используй латинские буквы, цифры и дефис внутри имени.";return;}
                err.Text="";options.Children.Add(Text("Выбери доменное имя",15,Ink,true));
                foreach(var suffix in new[]{".netcraze.link",".netcraze.pro",".netcraze.club",".crazedns.ru"})
                {
                    string domain=prefix+suffix;
                    bool taken=prefix=="home" && suffix==".netcraze.link";
                    UIElement pick=taken?(UIElement)Badge("Занято",false):Link("Выбрать",delegate{
                        Change(x=>x.Domain=domain);Page(2);
                    });
                    options.Children.Add(Gap(Pair(Text(domain,14),pick),8));
                }
            },true);
            check.Margin=new Thickness(10,0,0,0);
            register.Children.Add(Gap(Pair(field,check),16));register.Children.Add(Gap(err,5));
            register.Children.Add(Gap(options,8));field.TextChanged+=delegate{options.Children.Clear();err.Text="";};
            return;
        }
        var info=Card("Доменное имя",Badge(s.Cert?"Сертификат получен":"Ожидание",s.Cert));
        info.Children.Add(Gap(Text(s.Domain,17,Blue,true)));
        var access=Select(s.Mode,"Авто","Прямой доступ","Через облако");
        Row(info,"Режим работы",access);
        var admin=new CheckBox{Content="Управление роутером из интернета",IsChecked=s.RemoteAdmin,Foreground=Ink};
        info.Children.Add(Gap(admin,14));
        var cert=new CheckBox{Content="Сертификат готов",IsChecked=s.Cert,Foreground=Ink};
        info.Children.Add(Gap(cert,10));
        if(s.DomainHelp()!="")info.Children.Add(Gap(Text(s.DomainHelp(),14,Warn),8));
        access.SelectionChanged+=delegate {Change(x=>x.Mode=(string)access.SelectedItem);Page(2);};
        admin.Click+=delegate{Change(x=>x.RemoteAdmin=admin.IsChecked==true);Page(2);};
        cert.Click+=delegate{Change(x=>x.Cert=cert.IsChecked==true);Page(2);};
        var rule=Card("Доступ к веб-приложениям в вашей сети");
        if(s.Sub=="")
        {
            rule.Children.Add(Gap(Link("＋   Добавить",Edit,true)));
            return;
        }
        rule.Children.Add(Gap(Text(s.Target+"    ·    "+s.Protocol+"    ·    TCP "+s.Port,14,Ink,true)));
        rule.Children.Add(Gap(Text(s.Public?"Свободный доступ":"Доступ закрыт",14,s.Public?Green:Warn),6));
        if(s.RuleHelp()!="")rule.Children.Add(Gap(Text(s.RuleHelp(),14,Warn),8));
        var url=Field(s.Url);url.IsReadOnly=true;url.MaxLength=0;url.TextWrapping=TextWrapping.Wrap;
        rule.Children.Add(Gap(url));
        var feedback=Text("",13,Green);
        rule.Children.Add(Gap(Buttons(Link("Копировать адрес",delegate{
            try{Clipboard.SetText(s.Url);feedback.Text="Скопировано. Вставь адрес на шаге 7 в мастере ПК.";}
            catch(System.Runtime.InteropServices.ExternalException){url.Focus();url.SelectAll();feedback.Text="Нажми Ctrl+C.";}
        },true),Link("Изменить",Edit),Link("Убрать",delegate{Change(x=>x.Sub="");Page(2);}))));
        rule.Children.Add(Gap(feedback,8));
        content.Children.Add(Gap(Text("Окончание .test добавлено только в стенде. Настоящих доменов этот роутер не регистрирует.",13,Gray)));
    }
    void Edit()
    {
        editing=true;helpBox.Visibility=Visibility.Collapsed;
        var s=RouterLab.Read();content.Children.Clear();scroller.ScrollToTop();
        content.Children.Add(Text("Доменное имя    /    CrazeDNS",15,Blue,true));
        var panel=Card("Доступ к веб-приложению");
        var device=Select(s.Target,s.Registered?new[]{"HOME-PC","TV"}:new[]{"TV"});
        var name=Field(s.Sub);
        var access=Select(s.Public?"Свободный доступ":"Запрещён","Запрещён","Свободный доступ");
        var protocol=Select(s.Protocol,"HTTP","HTTPS");
        var port=Field(s.Port.ToString());port.MaxLength=5;
        Row(panel,"Устройство",device);
        if(!s.Registered)panel.Children.Add(Gap(Text("Нет HOME-PC? Сначала зарегистрируй компьютер в разделе «Клиенты локальной сети».",13,Warn)));
        Row(panel,"Имя",name);
        var sample=Text("",13,Gray);
        Action preview=delegate{sample.Text="https://"+(name.Text==""?"…":name.Text.ToLowerInvariant())+"."+s.Domain+".test/";};
        name.TextChanged+=delegate{preview();};preview();panel.Children.Add(Gap(sample,6));
        Row(panel,"Доступ из интернета",access);Row(panel,"Протокол",protocol);Row(panel,"Порт TCP",port);
        var tip=Text("",13,Gray);
        Action explain=delegate{
            tip.Text="На HOME-PC программа принимает HTTP на порту "+TrainingPC.Port+". Ссылка для телефона останется с https://.";
            tip.Foreground=protocol.SelectedIndex==0 && port.Text.Trim()==TrainingPC.Port.ToString()?Green:Warn;
        };
        protocol.SelectionChanged+=delegate{explain();};port.TextChanged+=delegate{explain();};explain();
        panel.Children.Add(Gap(tip,8));
        var err=Text("",13,Warn);panel.Children.Add(Gap(err));
        panel.Children.Add(Gap(Buttons(Link("Сохранить",delegate{
            string n=name.Text.Trim().ToLowerInvariant(); int p;
            if(!Settings.Label(n)){err.Text="Укажи имя приложения на латинице, без точек и пробелов.";return;}
            if(!Int32.TryParse(port.Text,out p)||p<1||p>65535){err.Text="Порт TCP должен быть от 1 до 65535.";return;}
            Change(x=>{x.Sub=n;x.Target=(string)device.SelectedItem;x.Public=access.SelectedIndex==1;
                x.Protocol=(string)protocol.SelectedItem;x.Port=p;});
            Page(2);
        },true),Link("Отмена",delegate{Page(2);}))));
        panel.Children.Add(Gap(Text("Учебное правило не открывает порты на настоящем роутере.",13,Gray)));
    }
    public void CheckViews()
    {
        var initial=RouterLab.Read();
        for(int i=0;i<6;i++)
        {
            if(i==3)Change(s=>s.Domain="dacha.netcraze.link");
            if(i==4)Change(s=>{s.Registered=true;s.Sub="pc";});
            if(i==5)Edit();else Page(Math.Min(i,2));
            var root=(DockPanel)Content;
            root.Measure(new Size(700,530));root.Arrange(new Rect(0,0,700,530));
            if(content.Children.Count<2 || content.ActualWidth < 390)throw new Exception("Размер панели "+i);
        }
        Hint();
        if(!editing || helpBox.Visibility!=Visibility.Visible || !help.Text.Contains(TrainingPC.Port.ToString()))
            throw new Exception("Подсказка в редакторе");
        OpenSection(3);
        if(page!=1 || editing || helpBox.Visibility==Visibility.Visible)throw new Exception("Клиенты");
        OpenSection(6);
        if(page!=2)throw new Exception("Веб-приложение");
        OpenSection(2);
        if(page!=0)throw new Exception("Монитор");
        RouterLab.Save(initial);
    }
}
