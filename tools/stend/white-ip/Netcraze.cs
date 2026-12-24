using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Security.Authentication;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Home = PhoneCast.Home;

partial class WhiteIpWindow
{
    public WhiteIpWindow() : this(false,1) {}
    TextBlock phone;
    Btn routerButton;
    Btn RouterButton()
    {
        var button=NavBtn("Роутер",false,delegate { Lab.ShowRouter(step); });
        button.Margin=new Thickness(0,0,10,0);
        routerButton=button;
        return button;
    }

    Action routeChanged;
    void UpdateNavigation()
    {
        var s=RouterLab.Read();
        bool ready=step==2?s.White:step==3?s.Registered:step==4?s.DomainHelp()=="":
            step==5?s.Protected:step==6?s.Validate(s.Url)=="":step==7?addressSaved:true;
        next.SetEnabled(ready);
        routerButton.SetPrimary(!ready && step!=5 && step!=7);
    }
    public void RefreshGuide()
    {
        if(routeChanged!=null)routeChanged();
        if(step==2 || step==3 || step==4 || step==6)Go(step);
    }
    void TrainingGuide(int n,out string title,out string what,out string note,out string result,out FrameworkElement example)
    {
        var s=RouterLab.Read();
        if(n==2)
        {
            title="Проверь тип адреса";
            what="Нажми «Роутер». В «Системном мониторе» найди блок «Провайдер» и посмотри поле «Сценарий».";
            note="На стенде можно переключать тип адреса. Дома его назначает провайдер.";
            result=s.White?"Выбран белый IP. Нажми «Дальше».":"Выбери «Белый IP» в списке сценариев.";
            example=Examples(Fact(s.White?IcOk:IcWarn,s.White?"Выбран белый IP":"Выбран серый IP",
                s.White?"Учебный роутер принимает запросы из интернета.":"В этом сценарии провайдер делит один адрес между абонентами."),
                Fact(IcInfo,"Зачем это проверять","Чтобы телефон мог обратиться к роутеру из другой сети, роутеру нужен свой публичный адрес."));
        }
        else if(n==3)
        {
            title="Выбери компьютер";
            what="Нажми «Роутер». В разделе «Клиенты локальной сети» найди HOME-PC и нажми рядом «Зарегистрировать».";
            note="Так роутер запомнит, на какой компьютер передавать запросы.";
            result=s.Registered?"HOME-PC зарегистрирован. Нажми «Дальше».":"После регистрации рядом с HOME-PC появится «Отменить регистрацию».";
            example=Examples(Fact(IcDesktop,"HOME-PC","192.168.1.34   ·   Кабель"),
                Fact(s.Registered?IcOk:IcHand,s.Registered?"Компьютер зарегистрирован":"Ожидаю регистрации",
                     s.Registered?"Теперь HOME-PC можно выбрать в настройках веб-приложения.":"Найди компьютер в списке «Незарегистрированные клиенты»."));
        }
        else if(n==4)
        {
            title="Дай роутеру имя";
            what="Нажми «Роутер». В разделе «Доменное имя» введи, например, dacha. Нажми «Зарегистрировать», затем «Выбрать» у свободного имени.";
            note="Это имя роутера. Ссылку на компьютер получишь отдельно на шаге 6.";
            string help=s.DomainHelp();
            result=help==""?"Имя и сертификат готовы. Нажми «Дальше».":"Должна появиться отметка «Сертификат получен». Управление из интернета оставь выключенным.";
            example=s.Domain==""?
                Examples(Fact(IcServer,"Пример имени","Введи dacha → выбери dacha.netcraze.link"),
                    Fact(IcInfo,"Если имя занято","Выбери другое окончание из списка или добавь цифру к имени и повтори регистрацию.")):
                Examples(Fact(IcServer,"Твоё имя в CrazeDNS",s.Domain),
                    Fact(help==""?IcOk:IcHand,help==""?"Готово":"Что осталось",help==""?"Роутер получил сертификат.":help));
        }
        else
        {
            title=s.Sub==""?"Добавь веб-приложение":"Проверь настройки";
            what="Нажми «Роутер». Под заголовком «Доступ к веб-приложениям в вашей сети» нажми «Добавить». Заполни поля по образцу справа.";
            note="Телефон открывает ссылку по HTTPS. От роутера до HOME-PC в этом упражнении используется HTTP.";
            string help=s.Validate(s.Url);
            if(!s.Registered || !s.White || s.Domain=="" || !s.Protected)what="Вернись кнопкой «Назад» на шаг "+(!s.White?2:!s.Registered?3:s.Domain==""?4:5)+" и заверши настройку.";
            else if(s.Sub!="")what=help==""?"В Netcraze нажми «Копировать адрес» под веб-приложением. Затем нажми «Дальше».":"Нажми «Роутер» и исправь настройки в Netcraze.";
            result=s.Sub==""?"Нажми «Сохранить». Под правилом появится кнопка «Копировать адрес».":help==""?"Настройки верны. Ссылка готова для проверки на шаге 7.":"После исправления здесь появится подтверждение.";
            example=Examples(Fact(IcDesktop,"Устройство и имя","Устройство → HOME-PC\nИмя → любое, например home"),
                Fact(IcServer,"Настройки приложения","Доступ из интернета → Свободный доступ\nПротокол → HTTP\nПорт TCP → "+TrainingPC.Port+" (порт программы на ПК)"),
                Fact(help==""?IcOk:IcHand,help==""?"Правило готово":s.Sub==""?"Перед сохранением":"Что исправить",
                    help==""?"Скопируй ссылку целиком, включая https://.":s.Sub==""?"Оставь «Управление роутером из интернета» выключенным.":help));
        }
    }
    void TrainingLogin(out string title,out string what,out string note,out string result,out FrameworkElement example)
    {
        title="Защити вход на ПК";
        what="Нажми «Включить учебную защиту» справа. Если защита уже включена, нажми «Дальше».";
        note="Упражнение не просит действующий код, пароль или QR. Настоящий способ входа останется прежним.";
        result="Справа появится «Защита включена». Тогда нажми «Дальше».";
        var s=RouterLab.Read();
        example=Examples(Fact(IcKey,"Вход и устройства","На настоящем ПК здесь подключают приложение-аутентификатор."),
            Fact(IcLock,s.Protected ? "Защита включена" : "Учебная защита выключена",
            s.Protected ? "Способ входа — код. Можно продолжать." : "Без защиты учебный адрес сохранить нельзя."),
            NavBtn(s.Protected ? "Выключить учебную защиту" : "Включить учебную защиту",!s.Protected,delegate {
                var nextState=RouterLab.Read();nextState.Protected=!nextState.Protected;RouterLab.Save(nextState);RefreshGuide();Go(5);
            }));
    }
    void TrainingPhone(out string title,out string what,out string note,out string result,out FrameworkElement example)
    {
        title="Проверь связь";
        what="Нажми «Проверить». Стенд выполнит ещё один запрос по сохранённому адресу, как при входе из другой сети.";
        note="Стенд имитирует телефон. Оставь свой телефон в стороне, вся проверка пройдёт на ПК.";
        result="Увидишь «Готово» и время ответа HOME-PC. После этого можно закрыть мастер.";
        phone=Wrap("Ожидает проверки",T.Body,T.SubText,false);
        example=Examples(Fact(IcMobile,"Телефон   /   имитация",Home.Url=="" ? "Адрес пока не сохранён" : Home.Url),
            Fact(IcDesktop,"HOME-PC","Учебный компьютер   ·   192.168.1.34"),Paper(phone,new Thickness(20)));
    }
    async void Finish()
    {
        if(Home.Url==""){phone.Foreground=T.Err;phone.Text="Вернись на шаг 7, проверь адрес и нажми «Сохранить».";return;}
        var output=phone;output.Foreground=T.SubText;output.Text="Жду ответ ПК…";
        next.SetEnabled(false);back.SetEnabled(false);
        string url=Home.Url;
        try
        {
            var sw=Stopwatch.StartNew();
            string error=await Task.Run(delegate {return Home.Probe(url);});
            output.Foreground=error=="" ? Brushes.SeaGreen:T.Err;
            output.Text=error=="" ? "Готово. HOME-PC ответил за "+sw.ElapsedMilliseconds+" мс. Можно закрыть мастер." : error;
        }
        catch(Exception){ output.Foreground=T.Err;output.Text="Не удалось проверить адрес. Повтори проверку."; }
        finally { next.SetEnabled(true);back.SetEnabled(true); }
    }
    public void CheckGuide(Settings ready)
    {
        var initial=RouterLab.Read();
        foreach(int i in new[]{3,4,5,6,7})
        {
            Go(i);
            if(next.Enabled)throw new Exception("Пропущен шаг "+i);
        }
        RouterLab.Save(ready);
        for(int i=2;i<=6;i++)
        {
            Go(i);
            if(!next.Enabled)throw new Exception("Заблокирован шаг "+i);
        }
        var bad=ready.Copy();bad.RemoteAdmin=true;bad.Protocol="HTTPS";
        RouterLab.Save(bad);RefreshGuide();
        if(next.Enabled)throw new Exception("Пропущены две ошибки");
        bad.RemoteAdmin=false;RouterLab.Save(bad);RefreshGuide();
        if(next.Enabled)throw new Exception("Пропущен протокол");
        RouterLab.Save(ready);RefreshGuide();
        if(!next.Enabled)throw new Exception("Не обновился шаг 6");
        Go(7);AddressSaved(true);
        if(!next.Enabled)throw new Exception("Недоступен итоговый шаг");
        RouterLab.Save(initial);RefreshGuide();
        if(next.Enabled)throw new Exception("Настройки изменились");
        Go(1);
    }
    public void CheckPages()
    {
        for(int i=1;i<=Steps;i++)
        {
            Go(i);
            var root=(Grid)Content;
            root.Measure(new Size(900,555));root.Arrange(new Rect(0,0,900,555));
            if(left.Child.DesiredSize.Height>left.ActualHeight-45 || right.Child.DesiredSize.Height>right.MaxHeight+1)
                throw new Exception("Размер шага "+i);
        }
        Go(1);
    }
}

static class Lab
{
    static RouterWindow router;
    static WhiteIpWindow wizard;
    static bool ending;
    public static void RouterChanged()
    {
        if(wizard!=null)wizard.RefreshGuide();
    }
    public static void ShowRouter(int step)
    {
        router.OpenSection(step);
        if(!router.IsVisible)router.Show();
        if(router.WindowState==WindowState.Minimized)router.WindowState=WindowState.Normal;
        router.Activate();
    }
    public static void ShowWizard()
    {
        wizard.WindowState=WindowState.Normal;wizard.Activate();
    }
    public static void Reset()
    {
        if(RouterLab.Busy){ MessageBox.Show(router,"Дождись окончания проверки.");return; }
        if(MessageBox.Show(router,"Сбросить только учебный адрес, защиту и настройки учебного роутера?","Начать заново",MessageBoxButton.YesNo,MessageBoxImage.Question)!=MessageBoxResult.Yes)return;
        // A fresh process isolates any pending UI callbacks from the new session.
        Process.Start(System.Reflection.Assembly.GetExecutingAssembly().Location);
        wizard.Close();
    }
    static void Open(bool report)
    {
        var a=SystemParameters.WorkArea;
        router=new RouterWindow();wizard=new WhiteIpWindow();
        router.Closing+=delegate(object o,System.ComponentModel.CancelEventArgs e){if(!ending){e.Cancel=true;router.Hide();ShowWizard();}};
        wizard.Closed+=delegate{ending=true;router.Close();};
        var gap=14;
        double room=Math.Min(1120,a.Width-wizard.Width-gap-24);
        bool pair=room>=750;
        router.Width=pair ? room:Math.Min(940,a.Width);
        router.Height=Math.Min(810,a.Height-12);
        router.WindowStartupLocation=wizard.WindowStartupLocation=WindowStartupLocation.Manual;
        router.Left=pair ? a.Left+(a.Width-router.Width-wizard.Width-gap)/2:a.Left;
        router.Top=a.Top+(a.Height-router.Height)/2;
        wizard.Left=pair ? router.Left+router.Width+gap : a.Left+Math.Max(0,a.Width-wizard.Width);
        wizard.Top=a.Top+Math.Max(0,(a.Height-wizard.Height)/2);
        if(a.Width<920 || a.Height<600)
        {
            var body=(UIElement)wizard.Content;
            wizard.Content=null;
            var grid=(Grid)body;grid.Width=900;grid.Height=555;
            wizard.Content=new Viewbox{Child=grid,Stretch=Stretch.Uniform};
            wizard.Width=Math.Min(a.Width,920); wizard.Height=Math.Min(a.Height,600);
        }
        if(report)
        {
            // Только проверка запуска самого стенда. Ни адресов, ни пользовательского ввода.
            bool aReady=false, bReady=false;
            Action ready=delegate{
                if(!aReady || !bReady || !router.IsVisible || !wizard.IsVisible) return;
                try
                {
                    File.WriteAllText(Path.Combine(Core.TxtDir,"ready.txt"),String.Format(
                        "pid={0} router={1}x{2} wizard={3}x{4} sideBySide={5} clean={6}",
                        Process.GetCurrentProcess().Id,router.ActualWidth,router.ActualHeight,wizard.ActualWidth,wizard.ActualHeight,
                        router.Left+router.ActualWidth<=wizard.Left,Home.Url=="" && RouterLab.Read().Domain==""));
                }
                catch(IOException){}
            };
            router.ContentRendered+=delegate{aReady=true;ready();};
            wizard.ContentRendered+=delegate{bReady=true;ready();};
        }
        router.Show();wizard.Show();wizard.Activate();
    }
    [STAThread]
    static int Main(string[] args)
    {
        bool tests=args.Length==1 && args[0]=="--check";
        string dir=Path.Combine(Path.GetTempPath(),"ryadom-nc-"+Guid.NewGuid().ToString("N"));
        try
        {
            Core.TxtDir=dir; Directory.CreateDirectory(dir);
            T.Init();var app=new Application();
            if(tests){ Check();return 0; }
            Open(args.Length==1 && args[0]=="--verify-open"); app.Run();return 0;
        }
        catch(Exception ex)
        {
            if(tests)Console.Error.WriteLine(ex.ToString());
            else MessageBox.Show("Не удалось запустить стенд. "+ex.GetBaseException().Message,"Практика Netcraze");
            return 1;
        }
        finally
        {
            try { File.Delete(Path.Combine(dir,"home.txt"));File.Delete(Path.Combine(dir,"ready.txt"));Directory.Delete(dir); }
            catch(IOException){} catch(UnauthorizedAccessException){}
        }
    }
    static int count;
    static void Expect(bool ok,string reason)
    {
        if(!ok) throw new InvalidOperationException(reason); count++;
    }
    static void Check()
    {
        var pc=new WhiteIpWindow();
        pc.CheckPages();Expect(Home.Url=="","blank");
        var panel=new RouterWindow();
        panel.CheckViews();
        string disk=Path.Combine(Core.TxtDir,"home.txt");
        var configured=new Settings{Domain="dacha.netcraze.link",Sub="pc",Protected=true,Public=true,Registered=true,Port=TrainingPC.Port};
        pc.CheckGuide(configured);
        string addr=configured.Url;
        Expect(Home.Probe(addr)!="","no route");
        Expect(Settings.Label("dom-7")&&!Settings.Label("-bad")&&!Settings.Label("дом")&&!Settings.Label("x.y"),"labels");
        RouterLab.Save(configured);
        foreach(var invalid in new[]{"http://pc.dacha.netcraze.link.test","https://example.org","https://127.0.0.1",addr+"?pin=123",addr+"extra","https://other.netcraze.link.test/",addr.TrimEnd('/')+":"+TrainingPC.Port})
            Expect(Home.Probe(invalid)!="" && Home.SaveVerified(invalid)!="",invalid);
        foreach(Action<Settings> change in new Action<Settings>[]{
            s=>s.White=false,s=>s.Registered=false,s=>s.Cert=false,s=>s.Public=false,s=>s.Protected=false,s=>s.Mode="Через облако",
            s=>s.Domain="",s=>s.RemoteAdmin=true,s=>s.Sub="",s=>s.Target="TV",s=>s.Protocol="HTTPS",s=>s.Port=80})
        {
            var s=configured.Copy();change(s);RouterLab.Save(s);
            Expect(Home.Probe(addr)!="" && Home.SaveVerified(addr)!="" && !File.Exists(disk),"bad config");
        }
        var both=configured.Copy();both.RemoteAdmin=true;both.Protocol="HTTPS";
        string hint=both.Validate(addr);
        Expect(hint.Contains("Управление роутером из интернета") && hint.Contains("Изменить") &&
            hint.Contains("Протокол") && hint.Contains("HTTP"),"two mistakes in the same rule");
        both.RemoteAdmin=false;
        Expect(both.Validate(addr).Contains("Изменить") && !both.Validate(addr).Contains("Управление роутером"),"only remaining issue");
        both.Protocol="HTTP";
        Expect(both.Validate(addr)=="" && both.Url==addr && addr.StartsWith("https://"),"unchanged external URL");
        Expect(RouterLab.Arrivals==0,"no traffic before validation");
        bool denied=false;
        try { RouterLab.Exchange(new string('a',32),true); }
        catch(AuthenticationException) {denied=true;}
        Expect(denied && RouterLab.Arrivals==0,"certificate mismatch");
        RouterLab.Save(configured);
        string problem=Home.Probe(addr); Expect(problem=="","probe: "+problem);
        Expect(!File.Exists(disk),"no implicit save");
        RouterLab.Save(configured);
        Expect(Home.SaveVerified(addr)!="" && !File.Exists(disk),"invalidated");
        Expect(Home.Probe(addr)==""&&Home.SaveVerified(addr)==""&&File.ReadAllText(disk).Trim()==addr,"save");
        Expect(Home.SaveVerified(addr)!="","one save");
        configured.Mode="Прямой доступ"; RouterLab.Save(configured);
        Expect(Home.Probe(Home.Url)==""&&RouterLab.Arrivals==3,"second path");
        configured.Port=8888;RouterLab.Save(configured);
        Expect(Home.Probe(Home.Url)!=""&&File.ReadAllText(disk).Trim()==addr,"broken after save");
        Console.WriteLine("PASS Netcraze "+count+" checks, 8 wizard steps, router views, HTTPS + HTTP loopback, "+RouterLab.Arrivals+" arrivals");
    }
}
