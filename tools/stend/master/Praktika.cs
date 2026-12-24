// Собирается только в учебной конфигурации. Точка входа и разметка окна ПК
// общие с MasterWindow. У учебного интерфейса нет пути к реальному установщику.
#if RYADOM_PRACTICE
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Threading;

partial class MasterWindow
{
    bool practice, waiting, copied, keyAdded, wrongPassword, offline, closing;
    string situation = "", resultNote = "";
    TextBlock feedback;
    Btn paste;
    Process stand;
    readonly Dictionary<string,string> tested = new Dictionary<string,string>();

    [STAThread]
    static int Main(string[] args)
    {
        Core.Test = Core.Shot = PhoneCast.Inp.Dry = true;
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        T.Init();
        var w = Sample("1");
        w.practice = true;
        w.Title = "Компьютер рядом · Учебный режим";
        w.ResizeMode = ResizeMode.CanResize;
        w.MinHeight = 460; w.MinWidth = 830;
        w.Width = Math.Min(960, SystemParameters.WorkArea.Width);
        w.Height = Math.Min(708, SystemParameters.WorkArea.Height);
        w.WindowStartupLocation = WindowStartupLocation.CenterScreen;
        w.Closing += delegate(object sender, System.ComponentModel.CancelEventArgs e)
        {
            if (w.waiting)
            {
                e.Cancel = true;
                w.closing = true;
                w.NotePractice("Завершаю локальную проверку…");
                w.ReleaseJob();
            }
        };
        w.Closed += delegate { w.ShutdownPractice(); app.Shutdown(); };
        w.Scenarios();
        if (args.Length == 1 && args[0] == "--self-check")
        {
            w.Dispatcher.BeginInvoke(new Action(async delegate
            {
                try { await w.SelfCheck(); }
                catch (Exception ex) { File.WriteAllText(PracticePaths.Report, "FAIL " + ex.GetType().Name + " " + w.testStage); Environment.ExitCode = 1; }
                finally { w.Close(); }
            }));
            app.Run();
        }
        else
        {
            app.MainWindow = w;
            app.Run(w);
        }
        return Environment.ExitCode;
    }

    Btn ActionButton(string caption, bool primary, Action action)
    {
        Btn b = NavBtn(caption, primary, delegate { if (!waiting) action(); });
        b.HorizontalAlignment = HorizontalAlignment.Left;
        b.Margin = new Thickness(0,12,0,0);
        return b;
    }

    void NotePractice(string s)
    {
        if (feedback != null) feedback.Text = s;
    }

    // Одинаковая видимая граница учебного режима на каждой странице мастера.
    void Shell(UIElement body, string heading, string hint, string other, Action action)
    {
        Content = null;
        var outer = new DockPanel { Background = T.Bg };
        var top = new Grid { Margin = new Thickness(26,12,24,13) };
        top.ColumnDefinitions.Add(new ColumnDefinition());
        top.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var text = new StackPanel { Margin = new Thickness(0,0,16,0), VerticalAlignment = VerticalAlignment.Center };
        var title = new StackPanel { Orientation = Orientation.Horizontal };
        title.Children.Add(UI.Tx("Учебный режим", T.Body, T.Link, true));
        title.Children.Add(UI.Tx("   /   " + heading, T.Body, T.Text, true));
        text.Children.Add(title);
        feedback = Note(hint);
        feedback.Margin = new Thickness(0,3,0,0);
        text.Children.Add(feedback);
        top.Children.Add(text);
        var b = ActionButton(other, false, action);
        b.Margin = new Thickness(0); b.VerticalAlignment = VerticalAlignment.Center;
        Grid.SetColumn(b,1); top.Children.Add(b);
        var bar = new Border { Child = top, Background = T.Card, BorderBrush = T.Line,
            BorderThickness = new Thickness(0,0,0,1) };
        DockPanel.SetDock(bar,Dock.Top); outer.Children.Add(bar);
        outer.Children.Add(body);
        Content = outer;
    }

    void PracticeBar(Grid root)
    {
        string info = step == 3 ? "Здесь ключ переносится только в учебную панель справа." :
            step == 4 ? "Используются вымышленные данные. Свои адреса и пароли вводить не нужно." :
            step == 5 ? "На этом ПК работает локальная копия сервера. Твой рабочий доступ не затрагивается." :
            "Никаких покупок, внешних сайтов или изменений на твоём сервере.";
        Shell(root,situation,info,"Все ситуации",LeavePractice);
    }

    const string SiteCase = "На сервере сайт", IpCase = "Есть только IP",
                 NewCase = "Первая аренда", PasswordCase = "Вход по паролю";
    void Scenarios()
    {
        if (waiting) return;
        step = 0; situation = "";
        if (pwBox != null) pwBox.Clear();
        ipBox = null; pwBox = null; draftAddress = null;
        var body = new StackPanel { Margin = new Thickness(30,22,30,20) };
        body.Children.Add(Wrap("Как подключиться без белого IP",26,T.Text,true));
        var intro = Wrap("Выбери свою ситуацию и пройди настройку в мастере. На последнем шаге можно оборвать связь и вернуть её.",T.Body,T.SubText,false);
        intro.Margin = new Thickness(0,5,0,16); body.Children.Add(intro);
        var cards = new System.Windows.Controls.Primitives.UniformGrid { Columns = 2, Rows = 2, Margin = new Thickness(-7,0,-7,0) };
        cards.Children.Add(CaseTile(SiteCase,"На оплаченном VPS уже работает сайт. Проверь, что произойдёт при выборе этого сервера.", "Проверить VPS",true));
        cards.Children.Add(CaseTile(IpCase,"Хостер выдал адрес, но не прислал пароль. Попробуй войти и добавь ключ через панель хостера.","Попробовать вход",false));
        cards.Children.Add(CaseTile(NewCase,"Отдельный чистый сервер. Пройди путь от выбора тарифа до подключения по ключу.","Выбрать VPS",false));
        cards.Children.Add(CaseTile(PasswordCase,"Проверь вход по разовому паролю. Здесь можно специально выбрать неверный пароль и повторить вход.","Войти по паролю",false));
        body.Children.Add(cards);
        var tail = new StackPanel { Margin = new Thickness(0,12,0,0) };
        tail.Children.Add(Note("Для входа используются тестовые данные, а вместо хостера отвечает имитатор. Программа не принимает личные пароли."));
        body.Children.Add(tail);
        Shell(FitPanel(body),"Свой сервер","Сайт и текущий сеанс на домашнем ПК останутся без изменений.","Проверки приложения",Checks);
    }

    Border CaseTile(string name,string body,string button,bool primary)
    {
        var v = new StackPanel();
        v.Children.Add(Wrap(name,T.Subtitle,T.Text,true));
        var label = Wrap(body,T.Body,T.SubText,false);
        label.Margin = new Thickness(0,6,0,0); label.MinHeight=60; label.LineHeight=20;
        v.Children.Add(label);
        v.Children.Add(ActionButton(button,primary,delegate { Choose(name); }));
        var card = Paper(v,new Thickness(20,16,20,17)); card.Margin=new Thickness(7);
        return card;
    }

    void Choose(string name)
    {
        if (waiting) return;
        situation = name;
        copied = keyAdded = wrongPassword = offline = false;
        shotReady = false; shotCheck = ""; resultNote = "";
        shotHost = name == SiteCase ? "203.0.113.10" : "203.0.113.25";
        if (pwBox != null) pwBox.Clear();
        draftAddress = null; ipBox = null; pwBox = null; paste = null;
        keyFromAddress = false; parol = false;
        ClearAttempt();
        if (name == NewCase) Go(1);
        else OpenAddress(1, name == PasswordCase);
    }

    void NewOrder()
    {
        Choose(NewCase);
        Go(2);
    }

    void ClearAttempt()
    {
        shotResult = shotErr = shotKind = "";
        foreach(var r in shotRows) { r.St = ""; r.Note = ""; }
        errShown = null;
    }

    void PracticePage(int n,ref string what,ref string bottom,ref string explanation,
        ref UIElement right,List<Btn> nav)
    {
        paste = null;
        if (n == 1)
        {
            nav[0] = NavBtn("VPS уже есть",false,delegate { Choose(IpCase); });
            nav[1] = NavBtn("Выбрать VPS",true,NewOrder);
        }
        if (n == 2)
        {
            what = "Сверь параметры учебного сервера справа. Выбери, как хостер предоставит доступ.";
            var v = new StackPanel { VerticalAlignment=VerticalAlignment.Center };
            v.Children.Add(Fact(IcServer,"Чистый VPS с Ubuntu 24.04, отдельным публичным IPv4 и одним ядром.",0));
            v.Children.Add(Fact(IcLock,"Для входа по ключу нажми «Получить ключ». Для входа по паролю выбери «Есть пароль».",12));
            v.Children.Add(Fact(IcInfo,"В учебном режиме сервер предоставляется локально. Открывать сайт и оплачивать заказ не нужно.",12));
            right=v;
            nav[1] = NavBtn("Есть пароль",false,delegate { situation=PasswordCase; OpenAddress(2,true); });
        }
        if (n == 3)
        {
            what = "Нажми «Скопировать ключ». Справа вставь его в учебную панель и вернись к подключению.";
            var p = new StackPanel();
            p.Children.Add(Wrap("Панель хостера",T.Subtitle,T.Text,true));
            var label=Wrap("Чистый VPS   ·   Ubuntu 24.04   ·   203.0.113.25",T.Body,T.SubText,false);
            label.Margin=new Thickness(0,4,0,18); p.Children.Add(label);
            p.Children.Add(UI.Tx("SSH-ключ",T.Cap,T.SubText,false));
            var field = Wrap(keyAdded ? "Открытый ключ добавлен" : "Здесь появится ключ программы",T.Body,keyAdded?T.Link:T.SubText,false);
            p.Children.Add(new Border { Background=T.MonoBg, BorderBrush=T.Line,BorderThickness=new Thickness(1),
                CornerRadius=new CornerRadius(8),Padding=new Thickness(12),Margin=new Thickness(0,5,0,2),Child=field });
            paste=ActionButton("Вставить ключ",true,AddPracticeKey);
            paste.SetEnabled(copied && !keyAdded);p.Children.Add(paste);
            var card=Paper(p,new Thickness(22));card.VerticalAlignment=VerticalAlignment.Center;right=card;
            bottom="Что дальше";
            explanation=keyAdded ? "Ключ добавлен. Нажми «К подключению» и проверь вход." : "Панель принимает только учебный открытый ключ. Настоящий буфер обмена не меняется.";
        }
        if(n == 4)
        {
            // Поля личных реквизитов в этой сборке никогда не принимают ввод.
            ipBox.IsReadOnly=true; ipBox.IsTabStop=false; ipBox.IsHitTestVisible=false;
            ipBox.AllowDrop=false; ipBox.Focusable=false; ipBox.IsUndoEnabled=false;
            if (pwBox != null)
            {
                pwBox.Focusable=false; pwBox.IsEnabled=false; pwBox.AllowDrop=false;
                pwBox.Password = "fixture";
            }
            if (shotResult!="run" && (parol && shotKind=="denied" || !parol && shotKind=="pass")) ClearAttempt();
            what=parol ? "Адрес и пароль подставлены для пробы. Нажми «Настроить», чтобы проверить вход." :
                "Адрес подставлен для пробы. Нажми «Настроить» и посмотри, примет ли сервер ключ.";
            if (situation == SiteCase)
            {
                what="У этого VPS есть работающий сайт. Проверь, подходит ли он для установки.";
                bottom="Перед началом";
                explanation="Это учебный адрес. Проверка не открывает соединение с настоящим сервером.";
                nav.RemoveAt(1);
                switchAuth.Visibility=Visibility.Collapsed;
            }
            else if (parol)
            {
                var choice=ActionButton(wrongPassword?"Подставить верный пароль":"Проверить с неверным паролем",false,TogglePassword);
                ((StackPanel)switchAuth.Parent).Children.Add(choice);
                if(wrongPassword) what = "Подставлен неверный пароль. Нажми кнопку настройки, чтобы увидеть ответ сервера.";
            }
        }
        if (n == 5)
        {
            what=offline ? "Связь с учебным VPS отключена. Включи его снова, чтобы вернуть подключение." :
                "Проверь связь повторно или отключи учебный сервер. Рабочий сеанс останется подключён.";
            bottom="На настоящем ПК";
            explanation="После проверки здесь будут QR-код для Android и адрес для Windows. Учебный сервер доступен только на этом компьютере.";
            var v=new StackPanel { VerticalAlignment=VerticalAlignment.Center };
            var p=new StackPanel();
            p.Children.Add(Wrap(offline?"Сервер выключен":"Обрыв связи",T.Subtitle,T.Text,true));
            var txt=Wrap(offline?"Верни тот же сервер. Мастер сверит ключ ПК и проверит ответ без повторной установки.":
                "На время выключим только локальный ретранслятор и проверим, заметит ли это мастер.",T.Body,T.SubText,false);
            txt.Margin=new Thickness(0,6,0,0);p.Children.Add(txt);
            p.Children.Add(ActionButton(offline?"Вернуть связь":"Отключить учебный VPS",true,
                delegate { PracticeCheck(offline?"UP":"DOWN"); }));
            v.Children.Add(Paper(p,new Thickness(20)));
            var c=new StackPanel();
            c.Children.Add(Wrap("Телефон и ноутбук",T.Subtitle,T.Text,true));
            var note=Note("Можно завершить этот пример и проверить вход программных клиентов Android и Windows на отдельной копии.");
            note.Margin=new Thickness(0,6,0,0);c.Children.Add(note);
            c.Children.Add(ActionButton("К проверкам приложения",false,delegate { ReturnTo(true); }));
            var tile=Paper(c,new Thickness(20));tile.Margin=new Thickness(0,14,0,0);v.Children.Add(tile);
            right=v;
            nav.Clear(); nav.Add(NavBtn("Все ситуации",true,LeavePractice));
        }
    }

    void PracticeCopy(TextBlock done)
    {
        copied=true;
        done.Text=keyAdded?"Ключ уже добавлен":"Скопировано";
        if(paste!=null && !keyAdded) paste.SetEnabled(true);
        NotePractice(keyAdded?"Ключ уже есть на учебном сервере.":"Теперь нажми «Вставить ключ» в учебной панели справа.");
    }
    void AddPracticeKey()
    {
        if (!copied || keyAdded || waiting) return;
        keyAdded=true;
        ClearAttempt();
        Go(3);
    }
    void TogglePassword()
    {
        if(waiting) return;
        wrongPassword=!wrongPassword;
        ClearAttempt(); Go(4);
    }

    void PracticeInstall()
    {
        if(waiting || step!=4) return;
        if(situation==SiteCase)
        {
            ClearAttempt();
            shotResult="fail"; shotKind="site";
            shotErr="Стоп. Этот VPS занят сайтом. Сервису нужен порт 443, установка меняет сетевые правила и вход по SSH. Выбери отдельный сервер. Здесь установку остановил учебный режим.";
            shotRows[0].St="fail"; Rows();
            goBtn.SetEnabled(false);
            var choice=ActionButton("Выбрать чистый VPS",true,NewOrder);
            errPanel.Children.Add(choice);
            NotePractice("Установка не начиналась. В обычной сборке ПК 21 есть предупреждение, автоматической проверки сайта пока нет.");
            return;
        }
        RunStep(parol?(wrongPassword?"WRONG":"PASS"):keyAdded?"KEY":"IP");
    }

    void PracticeCheck(string cmd)
    {
        if(!waiting && step==5) RunStep(cmd);
    }

    void MarkRow(int number)
    {
        if(step!=4 || number<1 || number>5 || !waiting) return;
        for(int i=0;i<number;i++) shotRows[i].St=i+1==number?"run":"ok";
        Rows();
    }

    void Waiting(bool value)
    {
        waiting=value;
        ((UIElement)Content).IsEnabled=!value;
    }

    async void RunStep(string command)
    {
        if(waiting) return;
        bool install=step==4;
        Waiting(true);
        if(install)
        {
            ClearAttempt();
            shotResult="run"; MarkRow(1);
            NotePractice("Запускаю отдельную копию ПК и локальный сервер. Обычно это занимает несколько секунд.");
        }
        else
        {
            shotCheck="run"; Tick();
            NotePractice(command=="DOWN"?"Останавливаю учебный сервер и жду, когда мастер заметит обрыв…":
                "Проверяю обратный путь на локальной копии без повторной установки…");
        }
        string result=await SendToStand(command);
        Waiting(false);
        if(closing) { Close(); return; }
        if (result=="OK" || result=="DOWN" || result=="UNREACHABLE")
        {
            offline=result=="DOWN";
            shotReady=result=="OK"; shotCheck=shotReady?"ok":"fail";
            shotResult="ok";
            resultNote=offline?"Нет ответа. Учебный VPS выключен.":shotReady?"Этот ПК ответил через учебный сервер.":
                "Сервер запущен, но ответ не вернулся. Нажми «Проверить связь» ещё раз.";
            Go(5); return;
        }
        string why=result=="BUSY"?"Локальная проверка уже идёт. Дождись её окончания и повтори попытку.":
            "Не удалось завершить локальную проверку. Вернись к списку ситуаций и начни заново.";
        if (install)
        {
            shotResult="fail"; shotRows[0].St="fail";
            shotKind=result=="DENIED"?"denied":result=="PASSWORD"?"pass":"";
            shotErr=result=="DENIED"?"Сервер не принял ключ. По одному IP войти нельзя. Нажми «Показать ключ» и добавь его в панели хостера. Если такой возможности нет, запроси доступ у хостера.":
                result=="PASSWORD"?"Пароль не подошёл. Нажми «Подставить верный пароль», затем повтори вход.":why;
            Rows();
            NotePractice(result=="DENIED"||result=="PASSWORD"?"Вход отклонён. Установка на сервере не началась.":why);
        }
        else
        {
            ShutdownPractice();
            Scenarios();
            NotePractice("Учебный сеанс закончился. Выбери ситуацию ещё раз.");
        }
    }

    void LeavePractice() { ReturnTo(false); }
    async void ReturnTo(bool checks)
    {
        if (waiting) return;
        if(stand!=null)
        {
            Waiting(true); NotePractice("Останавливаю локальную копию…");
            await SendToStand("RESET");
            Waiting(false);
            if(closing) { Close(); return; }
            ShutdownPractice();
        }
        if(checks) Checks(); else Scenarios();
    }

    void Checks()
    {
        step=0;
        var body=new StackPanel { Margin = new Thickness(30,20,30,20) };
        body.Children.Add(Wrap("Проверки приложения",26,T.Text,true));
        var help=Wrap("Выбери проверку. Данные создаются заново для каждого запуска. Для тестов не нужен настоящий телефон.",T.Body,T.SubText,false);
        help.Margin=new Thickness(0,5,0,8); body.Children.Add(help);
        CheckTile(body,"Phone","Показать мой экран","Поиск телефона, недоступная домашняя сеть и ответ ПК на запрос показа.");
        CheckTile(body,"White","Белый IP и адрес ПК","Проверка адреса и ответа по HTTPS на копии роутера.");
        CheckTile(body,"Web","Браузер и повторный вход","Два домена, код, пароль, разовая ссылка и восстановление декодера.");
        CheckTile(body,"Recovery","Обрыв на телефоне и ноутбуке","Программные клиенты Android и Windows. Вход через VPS, возврат видеопакетов и отзыв доступа. Около трёх минут.");
        var foot=Note("Проверяется передача данных. Настоящие изображение, звук, управление и работа через VPN требуют отдельных устройств.");
        foot.Margin=new Thickness(0,14,0,0);body.Children.Add(foot);
        Shell(FitPanel(body),"Локальный стенд","Ни одна проверка не разрывает рабочий сеанс. Результат появится под названием.","Все ситуации",Scenarios);
    }

    void CheckTile(StackPanel parent,string id,string name,string text)
    {
        var row=new Grid();
        row.ColumnDefinitions.Add(new ColumnDefinition());
        row.ColumnDefinitions.Add(new ColumnDefinition {Width=GridLength.Auto});
        var p=new StackPanel { Margin=new Thickness(0,0,20,0) };
        p.Children.Add(Wrap(name,T.Value,T.Text,true));
        var descr=Note(text); descr.Margin=new Thickness(0,3,0,0);p.Children.Add(descr);
        string value;
        if(tested.TryGetValue(id,out value))
        {
            var result=Wrap(value,T.Cap,value.StartsWith("Пройдено")?T.Link:T.Err,true);
            result.Margin=new Thickness(0,4,0,0); p.Children.Add(result);
        }
        row.Children.Add(p);
        Btn b=ActionButton(tested.ContainsKey(id)?"Повторить":"Проверить",false,delegate { RunCheck(id,name); });
        b.Margin=new Thickness(0); b.VerticalAlignment=VerticalAlignment.Center;
        Grid.SetColumn(b,1); row.Children.Add(b);
        var card=Paper(row,new Thickness(18,12,18,12));
        card.Margin=new Thickness(0,10,0,0);parent.Children.Add(card);
    }

    async void RunCheck(string id,string name)
    {
        if(waiting) return;
        Waiting(true);
        var sw=Stopwatch.StartNew();
        var clock=new DispatcherTimer { Interval=TimeSpan.FromSeconds(1) };
        clock.Tick+=delegate
        {
            if(!closing) NotePractice("Проверяю «"+name+"» · "+(int)sw.Elapsed.TotalSeconds+" с");
        };
        NotePractice("Запускаю проверку «"+name+"»…"); clock.Start();
        string result;
        try { result=await RunSuite(id); }
        catch { result="ERROR"; }
        finally { clock.Stop(); Waiting(false); }
        if(closing) { Close(); return; }
        tested[id]=result=="OK"?"Пройдено за "+Math.Max(1,(int)sw.Elapsed.TotalSeconds)+" с" :
            result=="BUSY"?"Стенд занят. Попробуй позже.":"Проверка не прошла. Повтори запуск.";
        Checks(); NotePractice(name+" · "+tested[id]);
    }

    // Ни адрес, ни пароль, ни содержимое формы в процесс не передаются.
    // Команды, имена и пути заданы сборкой. Помощники работают без окон.

    // Отдельное системное задание для текущей проверки. В нём только наши
    // процессы. Даже при аварийном выходе учебного окна они завершаются вместе.
    IntPtr job;
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode)]
    static extern IntPtr CreateJobObject(IntPtr attr,string name);
    [DllImport("kernel32.dll")]
    static extern bool SetInformationJobObject(IntPtr job,int kind,byte[] info,int size);
    [DllImport("kernel32.dll")]
    static extern bool AssignProcessToJobObject(IntPtr job,IntPtr process);
    [DllImport("kernel32.dll")]
    static extern bool CloseHandle(IntPtr handle);

    void ReleaseJob()
    {
        if(job==IntPtr.Zero) return;
        CloseHandle(job);job=IntPtr.Zero;
    }
    Process Helper(string file,string args)
    {
        if(job!=IntPtr.Zero) throw new InvalidOperationException();
        var si=new ProcessStartInfo(file,args) {
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,
            RedirectStandardOutput=true,RedirectStandardError=true,
            WorkingDirectory=AppDomain.CurrentDomain.BaseDirectory
        };
        si.EnvironmentVariables["POWERSHELL_TELEMETRY_OPTOUT"]="1";
        si.EnvironmentVariables["POWERSHELL_UPDATECHECK"]="Off";
        var p=new Process { StartInfo=si };
        p.ErrorDataReceived+=delegate { };
        bool started=false;
        try {
            job=CreateJobObject(IntPtr.Zero,null);
            // JOBOBJECT_EXTENDED_LIMIT_INFORMATION: LimitFlags = KILL_ON_JOB_CLOSE.
            byte[] info=new byte[IntPtr.Size==8?144:112];
            BitConverter.GetBytes(0x2000).CopyTo(info,16);
            if(job==IntPtr.Zero || !SetInformationJobObject(job,9,info,info.Length))
                throw new InvalidOperationException();
            started=p.Start();
            if(!started || !AssignProcessToJobObject(job,p.Handle)) throw new InvalidOperationException();
            p.BeginErrorReadLine(); LogPid(p.Id);
            return p;
        } catch {
            if(started) try { if(!p.HasExited) p.Kill(); } catch { }
            p.Dispose(); ReleaseJob(); throw;
        }
    }

    async Task<string> TimedResult(Process p,int seconds)
    {
        Task<string> reading=ReadResult(p);
        if(await Task.WhenAny(reading,Task.Delay(TimeSpan.FromSeconds(seconds)))!=reading)
        {
            ReleaseJob();
            return "ERROR";
        }
        return await reading;
    }

    static void LogPid(int pid)
    {
        try { File.AppendAllText(PracticePaths.Pids, DateTime.Now.ToString("s")+" PID "+pid+Environment.NewLine); }
        catch(IOException) { }
        catch(UnauthorizedAccessException) { }
    }
    static string Q(string x) { return "\""+x+"\""; }

    async Task<string> ReadResult(Process p)
    {
        string line;
        while((line=await p.StandardOutput.ReadLineAsync())!=null)
        {
            int n;
            if(line.StartsWith("PID ") && int.TryParse(line.Substring(4),out n)) LogPid(n);
            if(line.StartsWith("ROW ") && int.TryParse(line.Substring(4),out n)) MarkRow(n);
            if(line.StartsWith("END ")) return line.Substring(4).Trim();
        }
        return "ERROR";
    }
    async Task<string> SendToStand(string command)
    {
        try
        {
            if(stand==null || stand.HasExited)
            {
                if(command=="RESET") return "RESET";
                if(stand!=null) ShutdownPractice();
                stand=Helper(PracticePaths.Python,"-I -B -u "+Q(PracticePaths.Driver)+" "+Q(PracticePaths.Server));
            }
            stand.StandardInput.WriteLine(command);
            stand.StandardInput.Flush();
            string result=await TimedResult(stand,135);
            if(result=="ERROR" || result=="BUSY") ShutdownPractice();
            return result;
        }
        catch { ShutdownPractice(); return "ERROR"; }
    }
    async Task<string> RunSuite(string id)
    {
        try
        {
            using(var p=Helper(PracticePaths.Shell,"-NoProfile -NonInteractive -File "+Q(PracticePaths.Tests)+" -Case "+id+" -Python "+Q(PracticePaths.Python)+" -WaitForParent"))
            {
                p.StandardInput.WriteLine("START");p.StandardInput.Close();
                string status=await TimedResult(p,id=="Recovery"?420:150);
                if(!await Task.Run(delegate { return p.WaitForExit(5000); })) return "ERROR";
                return p.ExitCode==0 || status=="BUSY"?status:"ERROR";
            }
        }
        finally { ReleaseJob(); }
    }
    void ShutdownPractice()
    {
        Process p=stand;stand=null;
        if(p==null)return;
        try
        {
            if(!p.HasExited)
            {
                p.StandardInput.WriteLine("QUIT");
                p.StandardInput.Close();
                p.WaitForExit(5000);
            }
        }
        catch { }
        finally
        {
            ReleaseJob();
            try { if(!p.HasExited) p.WaitForExit(2000); } catch { }
            p.Dispose();
        }
    }

    string testStage="";
    void Expect(bool ok,string label)
    {
        testStage=label;
        if(!ok) throw new InvalidOperationException();
        File.AppendAllText(PracticePaths.Report,"OK "+label+Environment.NewLine);
    }
    async Task Idle(string label)
    {
        var watch=Stopwatch.StartNew();
        testStage=label;
        while(waiting && watch.Elapsed.TotalSeconds<150) await Task.Delay(100);
        Expect(!waiting,label);
    }
    void RenderPage(string name)
    {
        // Только содержимое учебной страницы. Рабочий стол не читается.
        var page=(FrameworkElement)Content;
        Size size=new Size(948,665);
        page.Measure(size); page.Arrange(new Rect(size));page.UpdateLayout();
        var bmp=new System.Windows.Media.Imaging.RenderTargetBitmap(948,665,96,96,PixelFormats.Pbgra32);
        bmp.Render(page);
        var encoder=new System.Windows.Media.Imaging.PngBitmapEncoder();
        encoder.Frames.Add(System.Windows.Media.Imaging.BitmapFrame.Create(bmp));
        using(var s=File.Create(Path.Combine(PracticePaths.Images,"practice-"+name+".png"))) encoder.Save(s);
    }
    async Task SelfCheck()
    {
        File.WriteAllText(PracticePaths.Report,"");
        RenderPage("home");
        Choose(SiteCase);Start();
        Expect(shotKind=="site" && stand==null && !goBtn.Enabled,"site-stopped");
        RenderPage("site");
        BackFromInput(); NewOrder(); Go(3); PracticeCopy(new TextBlock()); AddPracticeKey(); OpenAddress(3,false);
        Expect(Host=="203.0.113.25" && ipBox.Text==Host && shotKind=="" && keyAdded,"site-new-address");
        Start();await Idle("first-key");Expect(step==5 && Ready,"new-vps-ready");
        LeavePractice();await Idle("cleanup-first");
        Choose(IpCase);
        Expect(ipBox.IsReadOnly && !ipBox.Focusable,"ip-locked");
        Start();await Idle("ip");
        Expect(shotKind=="denied" && step==4,"denied");
        RenderPage("denied");
        ShowKey();PracticeCopy(new TextBlock());AddPracticeKey();
        Expect(keyAdded && shotKind=="" && shotResult=="","host-panel"); RenderPage("key");
        OpenAddress(1,false);Start();await Idle("key");
        Expect(step==5 && Ready,"ready-key");RenderPage("done");
        PracticeCheck("CHECK");await Idle("check");
        Expect(Ready && !offline,"checked");
        PracticeCheck("DOWN");await Idle("down");
        Expect(!Ready && offline,"disconnected");RenderPage("down");
        PracticeCheck("UP");await Idle("up");
        Expect(Ready && !offline,"reconnected");
        LeavePractice();await Idle("reset");
        Choose(PasswordCase); TogglePassword();
        Expect(!pwBox.IsEnabled,"password-locked"); RenderPage("password");
        Start();await Idle("wrong");
        Expect(shotKind=="pass" && step==4,"refused-wrong");
        TogglePassword();Start();await Idle("pass");
        Expect(step==5 && Ready,"ready-pass");
        ReturnTo(true);await Idle("cleanup");RenderPage("checks");
        Expect(step==0 && stand==null && job==IntPtr.Zero,"suite-menu");
        Expect(await RunSuite("White")=="OK","white");
        Expect(await RunSuite("Phone")=="OK","phone");
        Choose(IpCase);Start();await Idle("ip-before-close");
        Expect(shotKind=="denied","close-with-worker");
    }
}
#endif

