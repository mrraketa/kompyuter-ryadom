// «Компьютер рядом» для Windows — зритель на ноутбуке для домашнего компьютера,
// на котором работает «Компьютер рядом». Показывает его экран, играет его
// звук и передаёт настоящие мышь и клавиатуру. Пара к одноимённому приложению
// для Android: протокол тот же самый и перенесён оттуда байт в байт
// (ryadom-android\src\ru\raketo4ka\ryadom\net), а не придуман заново.
//
// Один файл без библиотек: сеть — свои WebSocket поверх сокета и TLS; картинка —
// декодер H.264 из Media Foundation, который есть в каждой Windows 10/11;
// звук — декодер Opus оттуда же и WASAPI. Ставить на ноутбук ничего не надо.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Security;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Authentication;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Crypto = System.Security.Cryptography;

// ======================================================================
// Оформление — копия из app.cs, чтобы обе программы выглядели одной семьёй.
// ======================================================================

static class T
{
    public static Brush Bg, Card, CardHover, Text, SubText, Line, Accent, AccentHover, AccentText, Sel, MonoBg, Press, Track, Outline, Link, Disabled;
    public static FontFamily UI, Icons, Mono;

    // Шкала кеглей — шесть ступеней, те же, что в app.cs. Раньше их было
    // одиннадцать, соседние отличались на полпикселя: глаз такой разницы не
    // видит, и иерархия держалась только на цвете. Cap — подписи и пояснения,
    // Body — основной текст и кнопки, Value — имена и адреса, Large и
    // Subtitle — заголовки (здесь пока не нужны, держим для одной шкалы с ПК),
    // Title — название программы, заголовки страниц и цифры кода.
    public const double Cap = 12, Body = 14, Value = 16, Large = 18, Subtitle = 20, Title = 26;

    static SolidColorBrush B(int rgb)
    {
        SolidColorBrush b = new SolidColorBrush(Color.FromRgb((byte)((rgb >> 16) & 255), (byte)((rgb >> 8) & 255), (byte)(rgb & 255)));
        b.Freeze();
        return b;
    }

    public static void Init()
    {
        Bg = B(0xEFF1F4); Card = B(0xFFFFFF); CardHover = B(0xF5F7FA); Press = B(0xEBEEF2);
        // Серый #707579 на фоне окна давал 4,1:1 — мелкий текст ниже нормы 4,5:1.
        // Этот 5,3:1 на фоне и 6:1 на белых карточках, одной заменой на всё.
        Text = B(0x17181A); SubText = B(0x5F6368); Line = B(0xE4E7EB);
        Accent = B(0x3390EC); AccentHover = B(0x4AA0F0); AccentText = B(0xFFFFFF);
        // Ссылки — темнее акцента: #3390EC на сером фоне читался как 2,9:1.
        // Акцент остаётся заливкам кнопок, переключателю и рамке клетки кода.
        Link = B(0x1D6BBE);
        Sel = B(0xE6F1FD); MonoBg = B(0xF6F8FA);
        Track = B(0xC4CAD3);   // выбранный, но выключенный вариант в ряду Seg
        // Обводка и кружок выключенного переключателя. Серая заливка Track на
        // белом давала 1,65:1 — «выключено» читалось как «переключателя нет».
        // Этот серый даёт 3,2:1, как требует WCAG для элементов управления.
        Outline = B(0x8A9099);
        // Подпись выключенной кнопки. SubText стал тёмным (6:1 на белом), и
        // выключенная «Дальше» тем же цветом читалась как рабочая кнопка.
        Disabled = B(0x9AA0A6);
        UI = new FontFamily("Segoe UI");
        // На Windows 10 шрифта Fluent нет — там те же значки в MDL2 Assets.
        Icons = new FontFamily("Segoe Fluent Icons, Segoe MDL2 Assets");
        Mono = new FontFamily("Cascadia Mono, Consolas");
        D.Init();
    }

    public static DropShadowEffect Shadow(double blur, double depth, double op)
    {
        DropShadowEffect e = new DropShadowEffect();
        e.BlurRadius = blur; e.ShadowDepth = depth; e.Opacity = op;
        e.Color = Color.FromRgb(20, 30, 45); e.Direction = 270;
        e.Freeze();
        return e;
    }

    public static SolidColorBrush Rgb(int rgb) { return B(rgb); }
}

// Тёмная гамма окна просмотра — та же, что у страницы программы (#0d0e10,
// полоса #17181b, кнопки #25272b): поверх чужого экрана светлая панель
// слепила бы и спорила с картинкой.
static class D
{
    public static Brush Bg, Bar, Btn, BtnHover, BtnLine, Text, Sub, Veil, Danger, Ok;

    public static void Init()
    {
        Bg = T.Rgb(0x0D0E10); Bar = Semi(0xEE, 0x17181B); Btn = T.Rgb(0x25272B); BtnHover = T.Rgb(0x33363B);
        // Вторичный #8B9098 на полосе #17181B — APCA Lc −41: мелкие пояснения в
        // меню качества едва читались. #A9AEB5 — Lc −57, как подписи у Parsec и Moonlight.
        BtnLine = T.Rgb(0x33363B); Text = T.Rgb(0xE8EAED); Sub = T.Rgb(0xA9AEB5);
        Veil = Semi(0xB8, 0x000000); Danger = T.Rgb(0xE5484D); Ok = T.Rgb(0x2EA043);
    }

    static Brush Semi(int a, int rgb)
    {
        SolidColorBrush b = new SolidColorBrush(Color.FromArgb((byte)a, (byte)((rgb >> 16) & 255), (byte)((rgb >> 8) & 255), (byte)(rgb & 255)));
        b.Freeze();
        return b;
    }
}

static class Native
{
    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr h, int a, ref int v, int s);

    public static void Chrome(Window w, bool dark)
    {
        w.SourceInitialized += delegate
        {
            try
            {
                IntPtr h = new WindowInteropHelper(w).Handle;
                int d = dark ? 1 : 0;
                DwmSetWindowAttribute(h, 20, ref d, 4);
                int round = 2;
                DwmSetWindowAttribute(h, 33, ref round, 4);
            }
            catch { }
        };
    }

    // Окно просмотра: без тонкой светлой обводки Windows 11 (его жалоба 10.10.2026 —
    // «белая рамка мешает» поверх тёмной картинки) и без скругления во весь экран.
    public static void NoBorder(Window w)
    {
        try
        {
            IntPtr h = new WindowInteropHelper(w).Handle;
            if (h == IntPtr.Zero) return;
            int none = unchecked((int)0xFFFFFFFE);   // DWMWA_COLOR_NONE
            DwmSetWindowAttribute(h, 34, ref none, 4);
        }
        catch { }
    }

    [StructLayout(LayoutKind.Sequential)] struct BlurBehind { public int Flags, Enable; public IntPtr Rgn; public int Transition; }
    [DllImport("dwmapi.dll")] static extern int DwmEnableBlurBehindWindow(IntPtr h, ref BlurBehind b);
    [DllImport("gdi32.dll")] static extern IntPtr CreateRectRgn(int l, int t, int r, int b);
    [DllImport("gdi32.dll")] static extern bool DeleteObject(IntPtr o);

    /// Окно, сквозь пустые места которого видно то, что под ним, — подложку с
    /// видео (VideoLayer). «Размытие позади» с пустой областью размытия: так DWM
    /// берёт прозрачность пикселей окна, ничего не размывая (тот же приём у
    /// Chromium и mpv). Окно остаётся обычным: мышь ловит всей площадью.
    public static void SeeThrough(Window w, bool on)
    {
        try
        {
            IntPtr h = new WindowInteropHelper(w).Handle;
            if (h == IntPtr.Zero) return;
            HwndSource src = HwndSource.FromHwnd(h);
            if (src != null && src.CompositionTarget != null)
                src.CompositionTarget.BackgroundColor = on ? Colors.Transparent : Color.FromRgb(0x0D, 0x0E, 0x10);
            BlurBehind b = new BlurBehind();
            b.Flags = on ? 3 : 1;   // DWM_BB_ENABLE | DWM_BB_BLURREGION
            b.Enable = on ? 1 : 0;
            b.Rgn = on ? CreateRectRgn(0, 0, -1, -1) : IntPtr.Zero;
            try { DwmEnableBlurBehindWindow(h, ref b); }
            finally { if (b.Rgn != IntPtr.Zero) DeleteObject(b.Rgn); }
        }
        catch { }
    }

    public static void Corners(Window w, bool round)
    {
        try
        {
            IntPtr h = new WindowInteropHelper(w).Handle;
            if (h == IntPtr.Zero) return;
            int v = round ? 2 : 1;   // DWMWCP_ROUND / DWMWCP_DONOTROUND
            DwmSetWindowAttribute(h, 33, ref v, 4);
        }
        catch { }
    }
}

class Btn : Border
{
    public event EventHandler Clicked;
    TextBlock tb = new TextBlock();
    bool primary, dim;
    public bool Enabled = true;

    public Btn(string text, bool isPrimary)
    {
        primary = isPrimary;
        CornerRadius = new CornerRadius(8);
        BorderThickness = new Thickness(1);
        Padding = new Thickness(16, 9, 16, 9);
        Cursor = Cursors.Hand;
        SnapsToDevicePixels = true;
        tb.Text = text;
        tb.FontFamily = T.UI;
        tb.FontSize = T.Body;
        tb.HorizontalAlignment = HorizontalAlignment.Center;
        tb.VerticalAlignment = VerticalAlignment.Center;
        // Белый обычного начертания на синем — 3,3:1, тонкие буквы тают;
        // полужирным, как на кнопках Телеграма, подпись держится.
        if (primary) tb.FontWeight = FontWeights.SemiBold;
        Child = tb;
        Paint(false);
        MouseEnter += delegate { if (Enabled) Paint(true); };
        MouseLeave += delegate { if (Enabled) Paint(false); };
        MouseLeftButtonDown += delegate { if (Enabled) Background = primary ? T.AccentHover : T.Press; };
        MouseLeftButtonUp += delegate
        {
            if (!Enabled) return;
            Paint(true);
            if (Clicked != null) Clicked(this, EventArgs.Empty);
        };
    }

    public void SetGlyph(string glyph, double size)
    {
        tb.Text = glyph; tb.FontFamily = T.Icons; tb.FontSize = size;
    }

    public void SetText(string s)
    {
        tb.Text = s; tb.FontFamily = T.UI; tb.FontSize = T.Body;
    }

    public void SetEnabled(bool on)
    {
        Enabled = on; dim = !on;
        Cursor = on ? Cursors.Hand : Cursors.Arrow;
        Paint(false);
    }

    void Paint(bool hover)
    {
        if (dim)
        {
            // Серая заливка и бледная подпись — так выключенную кнопку рисует
            // Windows 11. Белая с тёмной подписью выглядела обычной вторичной
            // кнопкой, которая почему-то не нажимается. Рамка — как у Windows:
            // на сером фоне окна заливка Press почти не видна, и без рамки
            // кнопка растворялась до одной надписи.
            Background = T.Press; BorderBrush = T.Line; tb.Foreground = T.Disabled;
            return;
        }
        if (primary)
        {
            Background = hover ? T.AccentHover : T.Accent;
            BorderBrush = Background;
            tb.Foreground = T.AccentText;
        }
        else
        {
            Background = hover ? T.CardHover : T.Card;
            BorderBrush = T.Line;
            tb.Foreground = T.Text;
        }
    }
}

class Toggle : Border
{
    public event EventHandler Changed;
    Border knob = new Border();
    Effect knobShadow = T.Shadow(3, 1, 0.25);
    bool on;
    public bool On { get { return on; } set { on = value; Paint(); } }

    public Toggle()
    {
        Width = 46; Height = 26;
        CornerRadius = new CornerRadius(13);
        Cursor = Cursors.Hand;
        SnapsToDevicePixels = true;
        BorderBrush = T.Outline;
        knob.HorizontalAlignment = HorizontalAlignment.Left;
        knob.VerticalAlignment = VerticalAlignment.Center;
        Child = knob;
        MouseLeftButtonUp += delegate
        {
            on = !on; Paint();
            if (Changed != null) Changed(this, EventArgs.Empty);
        };
        Paint();
    }

    // Выключенный — как в Windows 11 и в программе на компьютере: белая дорожка
    // с серой обводкой и маленький серый кружок. Серая заливка без обводки на
    // белой карточке почти пропадала. Включённый — прежний: синий, большой
    // белый кружок с тенью.
    void Paint()
    {
        if (on)
        {
            Background = T.Accent;
            BorderThickness = new Thickness(0);
            knob.Width = 20; knob.Height = 20;
            knob.CornerRadius = new CornerRadius(10);
            knob.Background = Brushes.White;
            knob.Effect = knobShadow;
            knob.Margin = new Thickness(23, 0, 0, 0);
        }
        else
        {
            Background = T.Card;
            BorderThickness = new Thickness(1.5);
            knob.Width = 14; knob.Height = 14;
            knob.CornerRadius = new CornerRadius(7);
            knob.Background = T.Outline;
            knob.Effect = null;
            knob.Margin = new Thickness(4, 0, 0, 0);
        }
    }
}

// Ряд вариантов, из которых выбран один: все видны сразу, выбранный залит.
// Так устроены настройки Windows 11, Moonlight и Parsec.
//
// Варианты лежат на одной серой дорожке, без рамок — как на ПК (app.cs).
// Отдельными белыми плашками с рамкой они выглядели так же, как кнопки-действия
// рядом, и было не понять, где «выбери одно», а где «нажми». Дорожка высотой
// 38 — как кнопка Btn, чтобы ряды не скакали.
class Seg : Border
{
    public event Action<string> Picked;
    readonly string[] vals;
    readonly List<Border> chips = new List<Border>();
    string cur = "";
    bool enabled = true;

    public Seg(string[] values, string[] labels, int pad = 14)
    {
        vals = values;
        Background = T.Press;
        CornerRadius = new CornerRadius(10);
        Padding = new Thickness(3);
        HorizontalAlignment = HorizontalAlignment.Left;
        SnapsToDevicePixels = true;
        StackPanel row = new StackPanel();
        row.Orientation = Orientation.Horizontal;
        Child = row;
        for (int i = 0; i < values.Length; i++)
        {
            Border b = new Border();
            b.CornerRadius = new CornerRadius(7);
            b.Height = 32;
            b.Padding = new Thickness(pad, 0, pad, 0);
            b.Cursor = Cursors.Hand;
            TextBlock t = UI.Tx(labels[i], T.Body, T.Text, false);
            t.VerticalAlignment = VerticalAlignment.Center;
            b.Child = t;
            string v = values[i];
            b.MouseLeftButtonUp += delegate
            {
                if (!enabled || v == cur) return;
                if (Picked != null) Picked(v);
            };
            b.MouseEnter += delegate { if (enabled && v != cur) b.Background = T.CardHover; };
            b.MouseLeave += delegate { Paint(); };
            chips.Add(b);
            row.Children.Add(b);
        }
        Paint();
    }

    public void Set(string v) { cur = v; Paint(); }
    public void Enable(bool on) { enabled = on; Paint(); }

    void Paint()
    {
        for (int i = 0; i < chips.Count; i++)
        {
            bool sel = vals[i] == cur;
            Border b = chips[i];
            TextBlock t = (TextBlock)b.Child;
            b.Cursor = enabled ? Cursors.Hand : Cursors.Arrow;
            // Невыбранный прозрачный, а не пустой: иначе мимо него проходит щелчок.
            b.Background = sel ? (enabled ? T.Accent : T.Track) : Brushes.Transparent;
            t.Foreground = sel ? T.AccentText : (enabled ? T.Text : T.SubText);
        }
    }
}

static class UI
{
    public static TextBlock Tx(string text, double size, Brush color, bool semibold)
    {
        TextBlock t = new TextBlock();
        t.Text = text; t.FontFamily = T.UI; t.FontSize = size; t.Foreground = color;
        if (semibold) t.FontWeight = FontWeights.SemiBold;
        t.TextTrimming = TextTrimming.CharacterEllipsis;
        return t;
    }

    public static void Setup(Window w, string title, double width, double height)
    {
        w.Title = title;
        w.Width = width; w.Height = height;
        w.Background = T.Bg;
        w.FontFamily = T.UI;
        w.UseLayoutRounding = true;
        w.SnapsToDevicePixels = true;
        TextOptions.SetTextFormattingMode(w, TextFormattingMode.Display);
        w.WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Native.Chrome(w, false);
    }

    internal static Border Card(UIElement child)
    {
        Border b = new Border();
        b.Background = T.Card;
        b.BorderBrush = T.Line;
        b.BorderThickness = new Thickness(1);
        b.CornerRadius = new CornerRadius(14);
        b.Padding = new Thickness(20, 16, 20, 18);
        b.Effect = T.Shadow(14, 2, 0.10);
        b.Child = child;
        return b;
    }

    // Надпись-ссылка: синим, с рукой, без рамки — для второстепенных действий
    // вроде «Ввести адрес вручную», которые не должны спорить с главной кнопкой.
    public static TextBlock Link(string text, double size, Action go)
    {
        TextBlock t = Tx(text, size, T.Link, false);
        t.Cursor = Cursors.Hand;
        t.MouseEnter += delegate { t.TextDecorations = TextDecorations.Underline; };
        t.MouseLeave += delegate { t.TextDecorations = null; };
        t.MouseLeftButtonUp += delegate { if (go != null) go(); };
        return t;
    }

    public static Geometry Geo(string d)
    {
        Geometry g = Geometry.Parse(d);
        if (!g.IsFrozen) g.Freeze();
        return g;
    }

    // Значок из набора Tabler: путь на холсте 24×24, ужатый до size. Линия 2 на
    // сетке 24 ужимается вместе с ним — на 16 px выходит 1,33, как в их SVG.
    // Path отдаётся наружу, чтобы кнопка могла перекрашивать и менять значок.
    public static Viewbox Ico(string d, double size, Brush stroke, out System.Windows.Shapes.Path p)
    {
        p = new System.Windows.Shapes.Path();
        if (d != null) p.Data = Geo(d);
        p.Stroke = stroke;
        p.StrokeThickness = 2;
        p.StrokeStartLineCap = PenLineCap.Round;
        p.StrokeEndLineCap = PenLineCap.Round;
        p.StrokeLineJoin = PenLineJoin.Round;
        Canvas c = new Canvas();
        c.Width = 24; c.Height = 24;
        c.Children.Add(p);
        Viewbox v = new Viewbox();
        v.Width = size; v.Height = size;
        v.Child = c;
        v.SnapsToDevicePixels = true;
        return v;
    }

    public static Viewbox Ico(string d, double size, Brush stroke)
    {
        System.Windows.Shapes.Path p;
        return Ico(d, size, stroke, out p);
    }

    // Кольцо ожидания — «loader-2» из Tabler, оборот за секунду, как у поиска
    // устройств в Windows 11. Крутится, только пока его видно: спрятанное на
    // время просмотра окно списка иначе гоняло бы отрисовку впустую.
    public static Viewbox Spinner(double size, Brush stroke)
    {
        Viewbox v = Ico(Tabler.Loader2, size, stroke);
        RotateTransform r = new RotateTransform();
        v.RenderTransform = r;
        v.RenderTransformOrigin = new Point(0.5, 0.5);
        v.IsVisibleChanged += delegate
        {
            if (!v.IsVisible) { r.BeginAnimation(RotateTransform.AngleProperty, null); return; }
            DoubleAnimation a = new DoubleAnimation(0, 360, TimeSpan.FromSeconds(1));
            a.RepeatBehavior = RepeatBehavior.Forever;
            r.BeginAnimation(RotateTransform.AngleProperty, a);
        };
        return v;
    }

    // Полоса прокрутки как в Параметрах Windows 11 и Телеграме: тонкий
    // скруглённый ползунок без стрелок. Стандартная WPF — серая дорожка в 17
    // точек со стрелками — выдавала программу из 2009 года. Ширина полосы
    // постоянная, при наведении толстеет только ползунок: ScrollViewer отводит
    // под полосу колонку, и меняйся она — содержимое дёргалось бы вбок.
    // Ловит мышь вся ширина: попасть в ползунок в 4 точки было бы трудно.
    // Только вертикальная — горизонтальных полос в программе нет.
    static Style thinScroll;
    public static Style ThinScroll()
    {
        if (thinScroll != null) return thinScroll;
        const string blank = "<RepeatButton.Template><ControlTemplate TargetType='RepeatButton'><Border Background='Transparent'/></ControlTemplate></RepeatButton.Template>";
        thinScroll = (Style)System.Windows.Markup.XamlReader.Parse(
            "<Style xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml' TargetType='ScrollBar'>" +
            "<Setter Property='Width' Value='12'/><Setter Property='MinWidth' Value='0'/>" +
            "<Setter Property='Background' Value='Transparent'/><Setter Property='SnapsToDevicePixels' Value='True'/>" +
            "<Setter Property='Template'><Setter.Value><ControlTemplate TargetType='ScrollBar'>" +
            "<Grid Background='{TemplateBinding Background}'>" +
            "<Track x:Name='PART_Track' IsDirectionReversed='True' Orientation='{TemplateBinding Orientation}' Margin='0,6,0,6'>" +
            "<Track.DecreaseRepeatButton><RepeatButton Command='ScrollBar.PageUpCommand' Focusable='False'>" + blank + "</RepeatButton></Track.DecreaseRepeatButton>" +
            "<Track.IncreaseRepeatButton><RepeatButton Command='ScrollBar.PageDownCommand' Focusable='False'>" + blank + "</RepeatButton></Track.IncreaseRepeatButton>" +
            "<Track.Thumb><Thumb x:Name='t' Padding='4,0,4,0' Background='#C4C8CE'><Thumb.Template><ControlTemplate TargetType='Thumb'>" +
            "<Border Background='Transparent' Padding='{TemplateBinding Padding}'><Border Background='{TemplateBinding Background}' CornerRadius='4'/></Border>" +
            "</ControlTemplate></Thumb.Template></Thumb></Track.Thumb>" +
            "</Track></Grid>" +
            // Толстый, пока мышь над полосой и пока ползунок тянут: увела мышь
            // в сторону посреди перетаскивания — он не должен худеть под рукой.
            "<ControlTemplate.Triggers><Trigger Property='IsMouseOver' Value='True'>" +
            "<Setter TargetName='t' Property='Padding' Value='2,0,2,0'/><Setter TargetName='t' Property='Background' Value='#9AA0A6'/>" +
            "</Trigger><Trigger SourceName='t' Property='IsDragging' Value='True'>" +
            "<Setter TargetName='t' Property='Padding' Value='2,0,2,0'/><Setter TargetName='t' Property='Background' Value='#80868B'/>" +
            "</Trigger></ControlTemplate.Triggers>" +
            "</ControlTemplate></Setter.Value></Setter></Style>");
        thinScroll.Seal();
        return thinScroll;
    }
}

// Значки Tabler Icons (MIT), набор outline: пути из их SVG как есть, без
// пустого квадрата-рамки. Свои значки не рисуем — только из набора.
static class Tabler
{
    public const string Trash = "M4 7l16 0 M10 11l0 6 M14 11l0 6 M5 7l1 12a2 2 0 0 0 2 2h8a2 2 0 0 0 2 -2l1 -12 M9 7v-3a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v3";
    public const string X = "M18 6l-12 12 M6 6l12 12";
    public const string AlertCircle = "M3 12a9 9 0 1 0 18 0a9 9 0 0 0 -18 0 M12 8v4 M12 16h.01";
    public const string CircleCheck = "M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0 M9 12l2 2l4 -4";
    public const string Adjustments = "M12 6a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M4 6l8 0 M16 6l4 0 M6 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M4 12l2 0 " +
                                      "M10 12l10 0 M15 18a2 2 0 1 0 4 0a2 2 0 1 0 -4 0 M4 18l11 0 M19 18l1 0";
    public const string Volume = "M15 8a5 5 0 0 1 0 8 M17.7 5a9 9 0 0 1 0 14 " +
                                 "M6 15h-2a1 1 0 0 1 -1 -1v-4a1 1 0 0 1 1 -1h2l3.5 -4.5a.8 .8 0 0 1 1.5 .5v14a.8 .8 0 0 1 -1.5 .5l-3.5 -4.5";
    public const string VolumeOff = "M15 8a5 5 0 0 1 1.912 4.934m-1.377 2.602a5 5 0 0 1 -.535 .464 " +
                                    "M17.7 5a9 9 0 0 1 2.362 11.086m-1.676 2.299a9 9 0 0 1 -.686 .615 " +
                                    "M9.069 5.054l.431 -.554a.8 .8 0 0 1 1.5 .5v2m0 4v8a.8 .8 0 0 1 -1.5 .5l-3.5 -4.5h-2a1 1 0 0 1 -1 -1v-4a1 1 0 0 1 1 -1h2l1.294 -1.664 " +
                                    "M3 3l18 18";
    public const string Pointer = "M7.904 17.563a1.2 1.2 0 0 0 2.228 .308l2.09 -3.093l4.907 4.907a1.067 1.067 0 0 0 1.509 0l1.047 -1.047" +
                                  "a1.067 1.067 0 0 0 0 -1.509l-4.907 -4.907l3.113 -2.09a1.2 1.2 0 0 0 -.309 -2.228l-13.582 -3.904l3.904 13.563";
    public const string Keyboard = "M2 8a2 2 0 0 1 2 -2h16a2 2 0 0 1 2 2v8a2 2 0 0 1 -2 2h-16a2 2 0 0 1 -2 -2l0 -8 M6 10l0 .01 M10 10l0 .01 " +
                                   "M14 10l0 .01 M18 10l0 .01 M6 14l0 .01 M18 14l0 .01 M10 14l4 .01";
    public const string ChartBar = "M3 13a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v6a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1l0 -6 " +
                                   "M15 9a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v10a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1l0 -10 " +
                                   "M9 5a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v14a1 1 0 0 1 -1 1h-4a1 1 0 0 1 -1 -1l0 -14 M4 20h14";
    public const string Maximize = "M4 8v-2a2 2 0 0 1 2 -2h2 M4 16v2a2 2 0 0 0 2 2h2 M16 4h2a2 2 0 0 1 2 2v2 M16 20h2a2 2 0 0 0 2 -2v-2";
    public const string Minimize = "M15 19v-2a2 2 0 0 1 2 -2h2 M15 5v2a2 2 0 0 0 2 2h2 M5 15h2a2 2 0 0 1 2 2v2 M5 9h2a2 2 0 0 0 2 -2v-2";
    public const string FolderIcon = "M3 6 Q3 4 5 4 H10 L13 7 H19 Q21 7 21 9 V18 Q21 20 19 20 H5 Q3 20 3 18 Z M3 10 H21";
    public const string Clipboard = "M9 5h-2a2 2 0 0 0 -2 2v12a2 2 0 0 0 2 2h10a2 2 0 0 0 2 -2v-12a2 2 0 0 0 -2 -2h-2 " +
                                    "M9 5a2 2 0 0 1 2 -2h2a2 2 0 0 1 2 2a2 2 0 0 1 -2 2h-2a2 2 0 0 1 -2 -2";
    public const string ShieldLock = "M12 3a12 12 0 0 0 8.5 3a12 12 0 0 1 -8.5 15a12 12 0 0 1 -8.5 -15a12 12 0 0 0 8.5 -3 " +
                                     "M11 11a1 1 0 1 0 2 0a1 1 0 1 0 -2 0 M12 12l0 2.5";
    public const string PlugX = "M20 16l-4 4 M7 12l5 5l-1.5 1.5a3.536 3.536 0 1 1 -5 -5l1.5 -1.5 M17 12l-5 -5l1.5 -1.5a3.536 3.536 0 1 1 5 5l-1.5 1.5 " +
                                "M3 21l2.5 -2.5 M18.5 5.5l2.5 -2.5 M10 11l-2 2 M13 14l-2 2 M16 16l4 4";
    public const string Microphone = "M9 5a3 3 0 0 1 3 -3a3 3 0 0 1 3 3v5a3 3 0 0 1 -3 3a3 3 0 0 1 -3 -3l0 -5 M5 10a7 7 0 0 0 14 0 M8 21l8 0 M12 17l0 4";
    public const string Download = "M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2 -2v-2 M7 11l5 5l5 -5 M12 4l0 12";
    public const string Loader2 = "M12 3a9 9 0 1 0 9 9";
    public const string ChevronLeft = "M15 6l-6 6l6 6";
    public const string ChevronDown = "M6 9l6 6l6 -6";
    public const string DeviceDesktop = "M3 5a1 1 0 0 1 1 -1h16a1 1 0 0 1 1 1v10a1 1 0 0 1 -1 1h-16a1 1 0 0 1 -1 -1v-10 M7 20h10 M9 16v4 M15 16v4";
    public const string DeviceGamepad2 = "M12 5h3.5a5 5 0 0 1 0 10h-5.5l-4.015 4.227a2.3 2.3 0 0 1 -3.923 -2.035l1.634 -8.173a5 5 0 0 1 4.904 -4.019h3.4 " +
                                         "M14 15l4.07 4.284a2.3 2.3 0 0 0 3.925 -2.023l-1.6 -8.232 M8 9v2 M7 10h2 M14 10h2";
}

// Часы для замеров: Environment.TickCount идёт шагами по 15 мс, а время
// декодирования кадра измеряется единицами миллисекунд.
static class Clock
{
    static readonly Stopwatch sw = Stopwatch.StartNew();
    public static long Ms { get { return sw.ElapsedMilliseconds; } }
    public static double MsF { get { return sw.Elapsed.TotalMilliseconds; } }
}

// Числа наружу — всегда с точкой: у человека в системе стоит запятая, а
// компьютер разбирает «0,5» как ноль.
static class Fmt
{
    public static readonly CultureInfo Inv = CultureInfo.InvariantCulture;
    public static string F5(double v) { return v.ToString("0.00000", Inv); }
    public static string N1(double v) { return v.ToString("0.0", CultureInfo.GetCultureInfo("ru-RU")); }
    /// Прошедшее время «мм:сс», как таймер звонка в Телеграме.
    public static string Mmss(long ms)
    {
        long sec = ms / 1000;
        return (sec / 60).ToString("00", Inv) + ":" + (sec % 60).ToString("00", Inv);
    }
}

// Разбор JSON — встроенным сериализатором .NET: ответ на поиск в сети, /stat
// и файл настроек. Числа он отдаёт то int, то decimal — сводим к double.
static class Js
{
    public static Dictionary<string, object> Obj(string s)
    {
        try
        {
            JavaScriptSerializer j = new JavaScriptSerializer();
            return j.DeserializeObject(s) as Dictionary<string, object>;
        }
        catch { return null; }
    }

    public static string Str(Dictionary<string, object> m, string k, string def)
    {
        object v;
        if (m == null || !m.TryGetValue(k, out v) || v == null) return def;
        if (v is string) return (string)v;
        if (v is bool) return (bool)v ? "true" : "false";
        try { return Convert.ToDouble(v, Fmt.Inv).ToString(Fmt.Inv); } catch { return def; }
    }

    public static double Num(Dictionary<string, object> m, string k, double def)
    {
        object v;
        if (m == null || !m.TryGetValue(k, out v) || v == null) return def;
        if (v is bool) return (bool)v ? 1 : 0;
        if (v is string)
        {
            double d;
            return double.TryParse((string)v, NumberStyles.Float, Fmt.Inv, out d) ? d : def;
        }
        try { return Convert.ToDouble(v, Fmt.Inv); } catch { return def; }
    }

    public static string Write(object o) { return new JavaScriptSerializer().Serialize(o); }
}

// ======================================================================
// Сеть. Перенесено из приложения для Android (пакет net) — там протокол
// выверен против программы байт в байт, здесь только переписан на C#.
// ======================================================================

/// Компьютер не пустил: код неверный, пропуск устарел или слишком много попыток.
class AuthException : IOException
{
    public readonly bool Locked;
    public AuthException(string msg, bool locked) : base(msg) { Locked = locked; }
}

/// Адрес своего сервера несёт отпечаток ключа ПК (#k= из QR), а ответил ключ с другим
/// отпечатком: на том конце не этот компьютер (подмена на сервере или по дороге) или ПК
/// переустановили и ключ у него новый. Соединение закрыто ещё в рукопожатии TLS — ни
/// пропуск, ни код, ни один байт запроса туда не ушли (Net.Tls). Текст — для человека как есть.
class KeyMismatchException : IOException
{
    public const string Text = "Ключ компьютера не совпал — это не твой компьютер или его переустановили. Отсканируй QR заново";
    /// Отпечаток, который прислал тот конец (для журнала; пусто — сертификат не разобрался).
    public readonly string Got;
    public KeyMismatchException(string got, Exception inner) : base(Text, inner) { Got = got ?? ""; }

    /// Эта ошибка или её причина — несовпадение ключа.
    public static bool In(Exception e)
    {
        for (Exception x = e; x != null; x = x.InnerException) if (x is KeyMismatchException) return true;
        return false;
    }
}

/// Адрес компьютера: схема, хост, порт и, для своего сервера (трубы на VPS), отпечаток
/// ключа ПК. Путь не храним — он у каждого запроса свой.
sealed class Url
{
    public readonly bool Tls;
    public readonly string Host;
    public readonly int Port;
    /// Отпечаток ключа ПК (vps\PROTOKOL.md: SHA-256 от SPKI, base64url без «=») — из «#k=…»
    /// адреса в QR. Есть — соединение принимается, только если ключ ПК ровно этот (Net.Tls),
    /// имя и цепочка сертификатов не сверяются. Пусто — обычная проверка сертификата.
    public readonly string Key;

    public Url(bool tls, string host, int port) : this(tls, host, port, "") { }

    public Url(bool tls, string host, int port, string key) { Tls = tls; Host = host; Port = port; Key = key ?? ""; }

    // Понимает «https://pc.example.net», «http://192.168.1.5:8787/», «192.168.1.5»
    // и «192.168.1.5:8787». Без схемы — это адрес в домашней сети, то есть http,
    // и порт по умолчанию тот, на котором работает программа, 8787.
    // Адрес своего сервера — «https://203.0.113.7/#k=<отпечаток ключа ПК>»: отпечаток только
    // для https (без схемы с ним — тоже https), испорченный — ошибка, а не адрес без него.
    public static Url Parse(string s)
    {
        if (s == null) throw new IOException("пустой адрес");
        s = s.Trim();
        string key = "";
        int hash = s.IndexOf('#');
        if (hash >= 0)
        {
            key = FragKey(s.Substring(hash + 1));
            s = s.Substring(0, hash);
        }
        bool tls = false, schemeGiven = false;
        string low = s.ToLowerInvariant();
        if (low.StartsWith("https://")) { tls = true; s = s.Substring(8); schemeGiven = true; }
        else if (low.StartsWith("http://")) { s = s.Substring(7); schemeGiven = true; }
        else if (low.StartsWith("wss://")) { tls = true; s = s.Substring(6); schemeGiven = true; }
        else if (low.StartsWith("ws://")) { s = s.Substring(5); schemeGiven = true; }
        if (key.Length > 0)
        {
            // Отпечаток без шифрования ничего не защищает: пропуск ушёл бы открытым текстом.
            if (schemeGiven && !tls) throw new IOException("отпечаток ключа — только для https");
            tls = true;
        }
        int cut = s.IndexOfAny(new char[] { '/', '?', '#' });
        if (cut >= 0) s = s.Substring(0, cut);
        int at = s.LastIndexOf('@');
        if (at >= 0) s = s.Substring(at + 1);
        if (s.Length == 0) throw new IOException("пустой адрес");
        string host = s;
        int port = -1;
        if (s.StartsWith("["))
        {
            int e = s.IndexOf(']');
            if (e < 0) throw new IOException("неверный адрес");
            host = s.Substring(1, e - 1);
            if (e + 1 < s.Length && s[e + 1] == ':') port = Num(s.Substring(e + 2));
        }
        else
        {
            int c = s.LastIndexOf(':');
            if (c >= 0 && s.IndexOf(':') == c) { host = s.Substring(0, c); port = Num(s.Substring(c + 1)); }
        }
        if (host.Length == 0) throw new IOException("пустой адрес");
        foreach (char c in host)
            if (c <= ' ' || c == '"' || c == '<' || c == '>' || c == '\\') throw new IOException("неверный адрес");
        if (port < 0) port = tls ? 443 : (schemeGiven ? 80 : 8787);
        if (port <= 0 || port > 65535) throw new IOException("неверный порт");
        return new Url(tls, host.ToLowerInvariant(), port, key);
    }

    /// Отпечаток из фрагмента «k=…» (среди прочих через &); нет k= — пусто.
    static string FragKey(string frag)
    {
        foreach (string kv in frag.Split('&'))
        {
            if (!kv.StartsWith("k=")) continue;
            string k = NormKey(kv.Substring(2));
            if (k == null) throw new IOException("неверный отпечаток ключа компьютера");
            return k;
        }
        return "";
    }

    /// Отпечаток в обычной записи (base64url без «=», 43 знака) или null, если это не он.
    /// Прощаем «=» в конце и знаки обычного base64 (+ и /); прочее не угадываем.
    public static string NormKey(string k)
    {
        if (k == null) return null;
        string s = k.Trim().Replace('+', '-').Replace('/', '_').TrimEnd('=');
        if (s.Length != 43) return null;
        foreach (char c in s)
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_')) return null;
        byte[] b;
        try { b = Convert.FromBase64String(s.Replace('-', '+').Replace('_', '/') + "="); }
        catch (FormatException) { return null; }
        if (b.Length != 32) return null;
        // Лишние биты в последнем знаке — другая запись того же числа: берём только обычную.
        string n = B64Url(b);
        return n == s ? n : null;
    }

    static string B64Url(byte[] b) { return Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_'); }

    /// Отпечаток ключа из DER сертификата: SHA-256 от SubjectPublicKeyInfo, взятого из самого
    /// сертификата байт в байт (так же считают телефон и openssl). Не сертификат — IOException.
    public static string KeyOf(byte[] certDer)
    {
        using (System.Security.Cryptography.SHA256 sha = System.Security.Cryptography.SHA256.Create())
            return B64Url(sha.ComputeHash(Spki(certDer)));
    }

    /// Равны ли два отпечатка (пустой не равен ничему). Сравнение за постоянное время.
    public static bool SameKey(string a, string b)
    {
        if (string.IsNullOrEmpty(a) || string.IsNullOrEmpty(b) || a.Length != b.Length) return false;
        int d = 0;
        for (int i = 0; i < a.Length; i++) d |= a[i] ^ b[i];
        return d == 0;
    }

    /// Коротко для журнала: первые 8 знаков отпечатка.
    public static string Brief(string k)
    {
        if (string.IsNullOrEmpty(k)) return "—";
        return k.Length > 8 ? k.Substring(0, 8) + "…" : k;
    }

    // Certificate ::= SEQUENCE { tbsCertificate SEQUENCE { [0] version OPTIONAL, serialNumber,
    // signature, issuer, validity, subject, subjectPublicKeyInfo, … }, … } — SPKI отдаём
    // его TLV целиком, как он лежит в сертификате.
    static byte[] Spki(byte[] d)
    {
        if (d == null) throw BadCert();
        int p = 0;
        Into(d, ref p, 0x30);                                  // Certificate
        Into(d, ref p, 0x30);                                  // tbsCertificate
        if (p < d.Length && d[p] == 0xA0) Over(d, ref p);      // [0] version
        for (int i = 0; i < 5; i++) Over(d, ref p);            // serial, signature, issuer, validity, subject
        int from = p;
        int n = Into(d, ref p, 0x30);                          // subjectPublicKeyInfo
        byte[] r = new byte[p + n - from];
        Buffer.BlockCopy(d, from, r, 0, r.Length);
        return r;
    }

    static IOException BadCert() { return new IOException("это не сертификат X.509"); }

    static int Into(byte[] d, ref int p, int tag)
    {
        if (p >= d.Length || d[p] != tag) throw BadCert();
        p++;
        int n = DerLen(d, ref p);
        if (n > d.Length - p) throw BadCert();
        return n;
    }

    static void Over(byte[] d, ref int p)
    {
        if (p >= d.Length || (d[p] & 0x1F) == 0x1F) throw BadCert();
        p++;
        int n = DerLen(d, ref p);
        if (n > d.Length - p) throw BadCert();
        p += n;
    }

    static int DerLen(byte[] d, ref int p)
    {
        if (p >= d.Length) throw BadCert();
        int b = d[p++];
        if (b < 0x80) return b;
        int k = b & 0x7F;
        // 0 — «неопределённая длина» (в DER её нет), больше трёх байт — не сертификат.
        if (k == 0 || k > 3) throw BadCert();
        int n = 0;
        for (int i = 0; i < k; i++)
        {
            if (p >= d.Length) throw BadCert();
            n = (n << 8) | d[p++];
        }
        return n;
    }

    static int Num(string s)
    {
        int v;
        if (!int.TryParse(s.Trim(), NumberStyles.Integer, Fmt.Inv, out v)) throw new IOException("неверный порт");
        return v;
    }

    /// Значение заголовка Host: порт по умолчанию не пишем.
    public string HostHeader()
    {
        bool def = Tls ? Port == 443 : Port == 80;
        string h = Host.IndexOf(':') >= 0 ? "[" + Host + "]" : Host;
        return def ? h : h + ":" + Port;
    }

    /// Схема, хост и порт — без отпечатка: «https://203.0.113.7».
    public string Address() { return (Tls ? "https://" : "http://") + HostHeader(); }

    /// Нормальная запись: «http://192.168.1.5:8787», «https://pc.example.net»,
    /// «https://203.0.113.7#k=<отпечаток>». Отпечаток в записи — чтобы он не терялся в
    /// settings.json и списках адресов: Parse читает её обратно тем же адресом.
    public override string ToString() { return Key.Length == 0 ? Address() : Address() + "#k=" + Key; }

    /// То, что показываем человеку: без схемы и без порта по умолчанию.
    public string Short() { return HostHeader(); }

    public override bool Equals(object o)
    {
        Url u = o as Url;
        return u != null && u.Tls == Tls && u.Port == Port && u.Host == Host && u.Key == Key;
    }

    public override int GetHashCode() { return (Host.GetHashCode() * 31 + Port + (Tls ? 1 : 0)) * 31 + Key.GetHashCode(); }
}

/// Чтение с буфером. Не BufferedStream: тот при записи в тот же поток пытается
/// «отмотать» прочитанное вперёд и на сетевом потоке падает.
sealed class InBuf
{
    readonly Stream s;
    readonly byte[] b = new byte[1 << 16];
    int pos, len;

    public InBuf(Stream s) { this.s = s; }

    public int ReadByte()
    {
        if (pos >= len)
        {
            pos = 0;
            len = s.Read(b, 0, b.Length);
            if (len <= 0) { len = 0; return -1; }
        }
        return b[pos++];
    }

    public int Read(byte[] d, int off, int n)
    {
        if (pos < len)
        {
            int k = Math.Min(n, len - pos);
            Buffer.BlockCopy(b, pos, d, off, k);
            pos += k;
            return k;
        }
        return s.Read(d, off, n);
    }

    public void ReadFully(byte[] d, int off, int n)
    {
        while (n > 0)
        {
            int k = Read(d, off, n);
            if (k <= 0) throw new EndOfStreamException("соединение закрылось");
            off += k; n -= k;
        }
    }
}

/// ПК 19. Представляем приложение на каждом соединении с закреплённым ключом ПК.
/// Закрытый ключ остаётся в Windows. Ни пропуск, ни код входа в подпись не входят.
static class VpsProof
{
    const int RsaBytes = 256;
    static readonly byte[] Hello = { 0, 82, 89, 65, 80, 80, 49, 10 };
    static readonly object keyLock = new object();
#if RYADOM_STEND
    // Все запросы одного проверочного процесса должны видеть один и тот же ключ для данного ПК.
    static readonly Dictionary<string, Crypto.RSACryptoServiceProvider> keys =
        new Dictionary<string, Crypto.RSACryptoServiceProvider>(StringComparer.Ordinal);
#endif

    static int Left(long until)
    {
        long ms = until - Clock.Ms;
        if (ms <= 0) throw new IOException("компьютер не отвечает");
        return (int)ms;
    }

    static byte[] Sign(string pin, byte[] message, long until)
    {
        // Видео, звук и ввод могут впервые подключиться одновременно. Сеть под замком не ждём.
        if (!Monitor.TryEnter(keyLock, Left(until))) throw new IOException("не удалось дождаться ключа приложения");
        try
        {
            Crypto.CspParameters p = new Crypto.CspParameters(24);
            p.KeyNumber = (int)Crypto.KeyNumber.Signature;
            p.Flags = Crypto.CspProviderFlags.UseNonExportableKey | Crypto.CspProviderFlags.NoPrompt;
#if RYADOM_STEND
            Crypto.RSACryptoServiceProvider rsa;
            if (!keys.TryGetValue(pin, out rsa))
            {
                p.Flags |= Crypto.CspProviderFlags.CreateEphemeralKey;
                rsa = new Crypto.RSACryptoServiceProvider(2048, p);
                keys.Add(pin, rsa);
            }
            return Signed(rsa, message);
#else
            // Именованный контейнер текущего пользователя. При ошибке хранилища вход прекращается.
            using (Crypto.SHA256 sha = Crypto.SHA256.Create())
                p.KeyContainerName = "Ryadom.VPS.1." + BitConverter.ToString(sha.ComputeHash(Encoding.ASCII.GetBytes(pin))).Replace("-", "");
            using (Crypto.RSACryptoServiceProvider rsa = new Crypto.RSACryptoServiceProvider(2048, p))
            {
                if (!rsa.PersistKeyInCsp || rsa.CspKeyContainerInfo.MachineKeyStore || rsa.CspKeyContainerInfo.Exportable)
                    throw new IOException("не удалось защитить ключ приложения в Windows");
                return Signed(rsa, message);
            }
#endif
        }
        catch (Crypto.CryptographicException) { throw new IOException("Windows не смогла использовать ключ приложения"); }
        finally { Monitor.Exit(keyLock); }
    }

    static byte[] Signed(Crypto.RSACryptoServiceProvider rsa, byte[] message)
    {
        Crypto.RSAParameters pub = rsa.ExportParameters(false);
        byte[] e = pub.Exponent;
        if (rsa.KeySize != 2048 || pub.Modulus.Length != RsaBytes || (pub.Modulus[0] & 128) == 0 ||
            e.Length != 3 || e[0] != 1 || e[1] != 0 || e[2] != 1)
            throw new IOException("неверный ключ приложения");
        // RSACryptoServiceProvider подписывает по PKCS#1 v1.5. Оба числа уже старшим байтом вперёд.
        byte[] signature = rsa.SignData(message, "SHA256");
        if (signature.Length != RsaBytes) throw new IOException("неверная длина подписи приложения");
        byte[] proof = new byte[RsaBytes * 2];
        Buffer.BlockCopy(pub.Modulus, 0, proof, 0, RsaBytes);
        Buffer.BlockCopy(signature, 0, proof, RsaBytes, RsaBytes);
        return proof;
    }

    public static void Send(SslStream tls, Socket socket, Url u, int timeoutMs)
    {
        // Один срок на весь обмен, даже если ПК присылает по байту или задержал часть записи TLS.
        long until = Clock.Ms + timeoutMs;
        int armed = 1;
        using (System.Threading.Timer timer = new System.Threading.Timer(delegate
        {
            if (Interlocked.Exchange(ref armed, 0) != 0)
                try { socket.Close(); } catch { }
        }, null, Left(until), Timeout.Infinite))
        {
            tls.Write(Hello, 0, Hello.Length);
            tls.Flush();
            byte[] prefix = Encoding.ASCII.GetBytes("Ryadom/VPS/1\n" + u.Key + "\n");
            byte[] message = new byte[prefix.Length + 32];
            Buffer.BlockCopy(prefix, 0, message, 0, prefix.Length);
            for (int pos = prefix.Length; pos < message.Length; )
            {
                Left(until);
                int n = tls.Read(message, pos, message.Length - pos);
                if (n <= 0) throw new EndOfStreamException("компьютер прервал проверку приложения");
                pos += n;
            }
            byte[] proof = Sign(u.Key, message, until);
            Left(until);
            tls.Write(proof, 0, proof.Length);
            tls.Flush();
            // Dispose сам по себе не отменяет уже поставленный в очередь вызов таймера.
            if (Interlocked.Exchange(ref armed, 0) == 0 || Clock.Ms >= until)
                throw new IOException("компьютер не отвечает");
        }
        // Подтверждения нет. Следующие байты этого же потока принадлежат HTTP или WebSocket.
    }
}

/// Открытие соединения: обычного в домашней сети и шифрованного для постоянного адреса.
///
/// Постоянный адрес открывается так же, как его открыл бы браузер: через системный
/// прокси Windows, если он задан (его выставляют Karing и подобные программы),
/// и только если прокси не отвечает — напрямую. Раньше шли всегда напрямую, и
/// вне дома с мобильного интернета ноутбук до компьютера не доходил, хотя
/// страница в браузере рядом открывалась. Адреса домашней сети — всегда напрямую.
static class Net
{
    /// Через что прошло последнее открытие постоянного адреса: «прокси 127.0.0.1:3067»
    /// или «напрямую». Для самопроверки и статистики.
    public static volatile string Via = "";

    public static Stream Open(Url u, int timeoutMs, out Socket sock)
    {
#if RYADOM_STEND
        if (u.Host != "127.0.0.1") throw new IOException("на стенде разрешён только адрес 127.0.0.1");
#endif
        if (u.Key.Length == 0) return OpenTransport(u, timeoutMs, out sock);
        if (!u.Tls || u.Key.Length != 43 || Url.NormKey(u.Key) != u.Key)
            throw new IOException("неверный адрес с ключом компьютера");
        // OpenTransport возвращает поток только после проверки отпечатка в Tls.
        // Обмен вне цикла попыток, чтобы при отказе не повторить его по другому пути.
        Stream s = OpenTransport(u, timeoutMs, out sock);
        try
        {
            VpsProof.Send((SslStream)s, sock, u, timeoutMs);
            return s;
        }
        catch
        {
            try { sock.Close(); } catch { }
            try { s.Dispose(); } catch { }
            throw;
        }
    }

    static Stream OpenTransport(Url u, int timeoutMs, out Socket sock)
    {
        IPEndPoint px = u.Tls ? ProxyFor(u) : null;
        Exception pxErr = null;
        if (px != null)
        {
            try
            {
                Stream r = ViaProxy(u, px, timeoutMs, out sock);
                Via = "прокси " + px;
                return r;
            }
            catch (Exception e) { pxErr = e; }
        }
        try
        {
            Stream r = Direct(u, timeoutMs, out sock);
            if (u.Tls) Via = "напрямую";
            return r;
        }
        catch (IOException e)
        {
            // Не дошли ни так, ни так — в ошибке оба пути: иначе непонятно,
            // кто виноват, прокси или сеть. Ключ ПК не совпал хоть на одном пути —
            // причиной ставим его: «нет сети» на другом пути его не отменяет.
            if (pxErr != null)
            {
                Exception inner = KeyMismatchException.In(e) || !KeyMismatchException.In(pxErr) ? (Exception)e : pxErr;
                throw new IOException(e.Message + "; через прокси " + px + ": " + pxErr.Message, inner);
            }
            throw;
        }
    }

    /// TLS поверх уже открытого соединения ns. Обычный адрес — стандартная проверка
    /// сертификата и имени, как у браузера. Адрес своего сервера с отпечатком ключа ПК
    /// (#k= из QR, vps\PROTOKOL.md) — верим только ключу с этим отпечатком: имя не сверяем
    /// (адрес трубы — IP), цепочку и центр сертификации тоже (сервер мог бы выпустить себе
    /// «настоящий» сертификат на свой IP). Ключ не тот — рукопожатие рвётся до первого байта
    /// запроса (пропуска и кода там ещё нет), строка в журнал и KeyMismatchException.
    /// Через Net.Open идут и HTTP (Http, Api, Upd), и все каналы WebSocket (Ws).
    /// Версии заданы явно: без этого старый .NET предлагает только TLS 1.0.
    internal static SslStream Tls(Stream ns, Url u)
    {
        if (u.Key.Length == 0)
        {
            SslStream ss = new SslStream(ns, false);
            ss.AuthenticateAsClient(u.Host, null, (SslProtocols)(3072 | 768), false);
            return ss;
        }
        string got = null;
        SslStream ps = new SslStream(ns, false, delegate(object o, System.Security.Cryptography.X509Certificates.X509Certificate cert,
                                                         System.Security.Cryptography.X509Certificates.X509Chain chain, SslPolicyErrors errs)
        {
            try { got = cert == null ? "" : Url.KeyOf(cert.GetRawCertData()); }
            catch (IOException) { got = ""; }
            return Url.SameKey(got, u.Key);
        });
        try { ps.AuthenticateAsClient(u.Host, null, (SslProtocols)(3072 | 768), false); }
        catch (Exception e)
        {
            try { ps.Dispose(); } catch { }
            if (got == null || Url.SameKey(got, u.Key)) throw;
            Diag.Rare("ключ " + u.Address(), "сеть: " + u.Address() + " — ключ компьютера не совпал. " +
                      "Соединение закрыто, запрос и пропуск не отправлены. " +
                      "Не тот компьютер или его переустановили — нужен новый QR");
            throw new KeyMismatchException(got, e);
        }
        // Проверка ключа идёт в самом рукопожатии; дошли сюда — ключ тот. Ещё раз — на
        // случай, если обратный вызов почему-то не позвали: без него соединения нет.
        if (!Url.SameKey(got, u.Key)) { ps.Close(); throw new KeyMismatchException(got, null); }
        return ps;
    }

    /// Системный прокси для этого адреса, как его видит браузер (настройки
    /// Windows, в том числе сценарий автонастройки). null — идти напрямую.
    static IPEndPoint ProxyFor(Url u)
    {
#if RYADOM_STEND
        return null;
#else
        try
        {
            IWebProxy p = WebRequest.GetSystemWebProxy();
            if (p == null) return null;
            Uri target = new Uri("https://" + u.HostHeader() + "/");
            if (p.IsBypassed(target)) return null;
            Uri pu = p.GetProxy(target);
            if (pu == null || pu == target || string.Equals(pu.Host, target.Host, StringComparison.OrdinalIgnoreCase)) return null;
            if (pu.Scheme != "http" && pu.Scheme != "https") return null;
            IPAddress ip;
            if (!IPAddress.TryParse(pu.Host, out ip))
            {
                IPAddress[] all = Dns.GetHostAddresses(pu.Host);
                if (all.Length == 0) return null;
                ip = all[0];
                foreach (IPAddress a in all) if (a.AddressFamily == AddressFamily.InterNetwork) { ip = a; break; }
            }
            return new IPEndPoint(ip, pu.Port);
        }
        catch { return null; }
#endif
    }

    /// Туннель через прокси: CONNECT host:port, ответ 200 — и дальше TLS с самим
    /// компьютером, прокси видит только шифрованный поток.
    static Stream ViaProxy(Url u, IPEndPoint px, int timeoutMs, out Socket sock)
    {
        Socket s = new Socket(px.AddressFamily, SocketType.Stream, ProtocolType.Tcp);
        try
        {
            IAsyncResult ar = s.BeginConnect(px.Address, px.Port, null, null);
            if (!ar.AsyncWaitHandle.WaitOne(timeoutMs)) throw new IOException("прокси не отвечает");
            s.EndConnect(ar);
            s.NoDelay = true;
            s.ReceiveTimeout = timeoutMs;
            s.SendTimeout = timeoutMs;
            Stream ns = new NetworkStream(s, true);
            string hp = (u.Host.IndexOf(':') >= 0 ? "[" + u.Host + "]" : u.Host) + ":" + u.Port;
            byte[] rq = Encoding.ASCII.GetBytes("CONNECT " + hp + " HTTP/1.1\r\nHost: " + hp + "\r\n" +
                                                "User-Agent: RyadomWin/" + Program.Version + "\r\nProxy-Connection: keep-alive\r\n\r\n");
            ns.Write(rq, 0, rq.Length);
            ns.Flush();
            // До нашего TLS-приветствия компьютер молчит, поэтому за заголовками
            // ответа прокси в буфере ничего лишнего не остаётся.
            Resp r = new Resp();
            Http.ReadHead(new InBuf(ns), r);
            if (r.Code != 200) throw new IOException("прокси ответил " + r.Code);
            SslStream ss = Tls(ns, u);
            sock = s;
            return ss;
        }
        catch
        {
            try { s.Close(); } catch { }
            throw;
        }
    }

    static Stream Direct(Url u, int timeoutMs, out Socket sock)
    {
        IPAddress[] all;
        IPAddress one;
        try
        {
            if (IPAddress.TryParse(u.Host, out one)) all = new IPAddress[] { one };
            else all = Dns.GetHostAddresses(u.Host);
        }
        catch (Exception e) { throw new IOException("адрес не найден: " + e.Message, e); }
        // Сначала IPv4: у домашних роутеров IPv6 бывает объявлен, но не пропущен.
        List<IPAddress> order = new List<IPAddress>();
        foreach (IPAddress a in all) if (a.AddressFamily == AddressFamily.InterNetwork) order.Add(a);
        foreach (IPAddress a in all) if (a.AddressFamily != AddressFamily.InterNetwork) order.Add(a);
        Exception last = null, keyErr = null;
        foreach (IPAddress a in order)
        {
            Socket s = new Socket(a.AddressFamily, SocketType.Stream, ProtocolType.Tcp);
            try
            {
                IAsyncResult ar = s.BeginConnect(a, u.Port, null, null);
                if (!ar.AsyncWaitHandle.WaitOne(timeoutMs)) throw new IOException("компьютер не отвечает");
                s.EndConnect(ar);
                s.NoDelay = true;
                s.ReceiveTimeout = timeoutMs;
                s.SendTimeout = timeoutMs;
                Stream ns = new NetworkStream(s, true);
                // Проверка сертификата — стандартная или по отпечатку ключа ПК (Tls).
                if (u.Tls) ns = Tls(ns, u);
                sock = s;
                return ns;
            }
            catch (Exception e)
            {
                try { s.Close(); } catch { }
                last = e;
                if (e is KeyMismatchException) keyErr = e;
            }
        }
        // Чужой ключ на одном адресе имени важнее «не отвечает» на другом.
        if (keyErr != null) throw (IOException)keyErr;
        if (last is IOException) throw (IOException)last;
        throw new IOException(last == null ? "нет адреса" : last.Message, last);
    }
}

sealed class Resp
{
    public int Code;
    public readonly Dictionary<string, List<string>> Headers = new Dictionary<string, List<string>>();
    public byte[] Body = new byte[0];

    public string Header(string name)
    {
        List<string> l;
        return Headers.TryGetValue(name.ToLowerInvariant(), out l) && l.Count > 0 ? l[0] : null;
    }

    /// Значение cookie из Set-Cookie, или null.
    public string Cookie(string name)
    {
        List<string> l;
        if (!Headers.TryGetValue("set-cookie", out l)) return null;
        foreach (string c in l)
        {
            int semi = c.IndexOf(';');
            string kv = semi >= 0 ? c.Substring(0, semi) : c;
            int eq = kv.IndexOf('=');
            if (eq > 0 && kv.Substring(0, eq).Trim() == name) return kv.Substring(eq + 1).Trim();
        }
        return null;
    }

    public string Text() { return Encoding.UTF8.GetString(Body); }
}

/// Простой GET поверх своего сокета. Сервер у программы самодельный и отвечает
/// всегда с Content-Length и «Connection: close»; постоянный адрес идёт через
/// роутер, а тот может ответить кусками (chunked) — понимаем и это.
static class Http
{
    public static Resp Get(Url u, string path, string token, int timeoutMs)
    {
        return Get(u, path, token, timeoutMs, 4 << 20);
    }

    /// limit — сколько байт ответа терпим: обычным ответам хватает 4 МБ,
    /// скачивание новой версии программы просит больше.
    public static Resp Get(Url u, string path, string token, int timeoutMs, int limit)
    {
        Socket sock;
        using (Stream s = Net.Open(u, timeoutMs, out sock))
        {
            StringBuilder rq = new StringBuilder();
            rq.Append("GET ").Append(path).Append(" HTTP/1.1\r\n");
            rq.Append("Host: ").Append(u.HostHeader()).Append("\r\n");
            rq.Append("User-Agent: RyadomWin/").Append(Program.Version).Append("\r\n");
            rq.Append("Accept-Encoding: identity\r\n");
            if (!string.IsNullOrEmpty(token)) rq.Append("Cookie: t=").Append(token).Append("\r\n");
            rq.Append("Connection: close\r\n\r\n");
            byte[] rb = Encoding.UTF8.GetBytes(rq.ToString());
            s.Write(rb, 0, rb.Length);
            s.Flush();
            InBuf inb = new InBuf(s);
            Resp r = new Resp();
            ReadHead(inb, r);
            ReadBody(inb, r, limit);
            return r;
        }
    }

    /// POST формы (application/x-www-form-urlencoded) без пропуска в Cookie — вход паролем.
    /// Ответ читается целиком: нужен Set-Cookie или страница с ошибкой.
    public static Resp PostForm(Url u, string path, byte[] body, int timeoutMs)
    {
        Socket sock;
        using (Stream s = Net.Open(u, timeoutMs, out sock))
        {
            StringBuilder rq = new StringBuilder();
            rq.Append("POST ").Append(path).Append(" HTTP/1.1\r\n");
            rq.Append("Host: ").Append(u.HostHeader()).Append("\r\n");
            rq.Append("User-Agent: RyadomWin/").Append(Program.Version).Append("\r\n");
            rq.Append("Accept-Encoding: identity\r\n");
            rq.Append("Content-Type: application/x-www-form-urlencoded\r\n");
            rq.Append("Content-Length: ").Append(body.Length).Append("\r\n");
            rq.Append("Connection: close\r\n\r\n");
            byte[] rb = Encoding.UTF8.GetBytes(rq.ToString());
            s.Write(rb, 0, rb.Length);
            s.Write(body, 0, body.Length);
            s.Flush();
            InBuf inb = new InBuf(s);
            Resp r = new Resp();
            ReadHead(inb, r);
            ReadBody(inb, r, 1 << 20);
            return r;
        }
    }

    /// Тело ответа в r.Body: по Content-Length или кусками (chunked), не больше limit.
    static void ReadBody(InBuf inb, Resp r, int limit)
    {
        MemoryStream mem = new MemoryStream();
        long total = -1;
        string cl = r.Header("content-length");
        if (cl != null) long.TryParse(cl.Trim(), out total);
        string te = r.Header("transfer-encoding");
        bool chunked = te != null && te.ToLowerInvariant().Contains("chunked");
        byte[] buf = new byte[65536];
        if (chunked)
        {
            while (true)
            {
                string line = ReadLine(inb);
                int semi = line.IndexOf(';');
                if (semi >= 0) line = line.Substring(0, semi);
                long n;
                if (!long.TryParse(line.Trim(), NumberStyles.HexNumber, Fmt.Inv, out n)) throw new IOException("испорченный ответ");
                if (n == 0) { while (ReadLine(inb).Length > 0) { } break; }
                while (n > 0)
                {
                    int k = inb.Read(buf, 0, (int)Math.Min(buf.Length, n));
                    if (k <= 0) throw new IOException("ответ оборвался");
                    n -= k;
                    mem.Write(buf, 0, k);
                    if (mem.Length > limit) throw new IOException("ответ слишком большой");
                }
                ReadLine(inb);
            }
        }
        else if (r.Code != 204 && r.Code != 304 && !(r.Code >= 100 && r.Code < 200))
        {
            long got = 0;
            while (total < 0 || got < total)
            {
                int want = total < 0 ? buf.Length : (int)Math.Min(buf.Length, total - got);
                int k = inb.Read(buf, 0, want);
                if (k <= 0)
                {
                    if (total >= 0) throw new IOException("ответ оборвался");
                    break;
                }
                got += k;
                mem.Write(buf, 0, k);
                if (mem.Length > limit) throw new IOException("ответ слишком большой");
            }
        }
        r.Body = mem.ToArray();
    }

    /// POST с телом без ответа по существу — запись проверки (DiagSend). Тело ответа не читаем.
    public static Resp Post(Url u, string path, string token, byte[] body, int timeoutMs)
    {
        Socket sock;
        using (Stream s = Net.Open(u, timeoutMs, out sock))
        {
            StringBuilder rq = new StringBuilder();
            rq.Append("POST ").Append(path).Append(" HTTP/1.1\r\n");
            rq.Append("Host: ").Append(u.HostHeader()).Append("\r\n");
            rq.Append("User-Agent: RyadomWin/").Append(Program.Version).Append("\r\n");
            rq.Append("Content-Type: text/plain; charset=utf-8\r\n");
            rq.Append("Content-Length: ").Append(body.Length).Append("\r\n");
            if (!string.IsNullOrEmpty(token)) rq.Append("Cookie: t=").Append(token).Append("\r\n");
            rq.Append("Connection: close\r\n\r\n");
            byte[] rb = Encoding.UTF8.GetBytes(rq.ToString());
            s.Write(rb, 0, rb.Length);
            s.Write(body, 0, body.Length);
            s.Flush();
            Resp r = new Resp();
            ReadHead(new InBuf(s), r);
            r.Body = new byte[0];
            return r;
        }
    }

// Роутер видит только запрос upgrade и записи TLS. Идентификация приложения
    // и обычный POST выполняются внутри, на том же ключе ПК, что в домашней сети.
    sealed class FileFrames : Stream
    {
        readonly Ws ws;
        byte[] frame;
        int offset;
        FileFrames(Ws w){ws=w;}
        public static Stream Open(Url router,Url pc,string token)
        {
            if(!router.Tls||router.Key.Length!=0||pc.Host!=router.Host||pc.Port!=router.Port)
                throw new IOException("Неверный адрес обмена");
            string nonce=Guid.NewGuid().ToString("N");
            Ws w=Ws.Open(router,"/exchange-ws?fx="+nonce+"&k="+Discovery.TokId(token)+
                "&mac="+Discovery.Hmac(token,"files-ws\n"+nonce),null,15000);
            try
            {
                w.ReadTimeout=15000;w.WriteTimeout=15000;
                SslStream inner=Net.Tls(new FileFrames(w),pc);
                VpsProof.Send(inner,w.Transport,pc,15000);
                return inner;
            }
            catch {w.Close();throw;}
        }
        public override int Read(byte[] bytes,int off,int count)
        {
            if(count==0) return 0;
            if(frame==null||offset==frame.Length)
            {
                bool text;
                frame=ws.Read(out text);offset=0;
                if(frame==null) return 0;
                if(text||frame.Length==0||frame.Length>65535) throw new IOException("Неверный кадр обмена");
            }
            int n=Math.Min(count,frame.Length-offset);
            Buffer.BlockCopy(frame,offset,bytes,off,n);
            offset+=n;
            return n;
        }
        public override void Write(byte[] bytes,int off,int count)
        {
            while(count>0)
            {
                int n=Math.Min(count,32768);
                byte[] part=new byte[n];
                Buffer.BlockCopy(bytes,off,part,0,n);
                ws.Send(Ws.BINARY,part);
                off+=n;count-=n;
            }
        }
        public override void Flush(){}
        protected override void Dispose(bool disposing){if(disposing) ws.Close(); base.Dispose(disposing);}
        public override bool CanTimeout{get{return true;}}
        public override int ReadTimeout{get{return ws.Transport.ReceiveTimeout;}set{ws.ReadTimeout=value;}}
        public override int WriteTimeout{get{return ws.Transport.SendTimeout;}set{ws.WriteTimeout=value;}}
        public override bool CanRead{get{return true;}}
        public override bool CanWrite{get{return true;}}
        public override bool CanSeek{get{return false;}}
        public override long Length{get{throw new NotSupportedException();}}
        public override long Position{get{throw new NotSupportedException();}set{throw new NotSupportedException();}}
        public override void SetLength(long n){throw new NotSupportedException();}
        public override long Seek(long n,SeekOrigin origin){throw new NotSupportedException();}
    }

internal sealed class FileLink : IDisposable
    {
        const string Protocol="ryadom-files/1";
        readonly Stream wire;
        readonly InBuf reader;
        readonly byte[] count=new byte[4];
        byte[] buffer;
        public const string Upgrade="Connection: Upgrade\r\nUpgrade: "+Protocol+"\r\n";
        internal FileLink(Stream stream,InBuf input,Resp r)
        {
            if(r.Header("upgrade")!=Protocol||!String.Equals(r.Header("connection"),"Upgrade",StringComparison.OrdinalIgnoreCase))
                throw new IOException("Неизвестный протокол передачи");
            wire=stream;reader=input;
        }
        public void Dispose(){try{wire.Dispose();}catch{}}
        public void Write(byte[] message,byte[] data,int n)
        {
            int len=message.Length+n;
            byte[] prefix=new byte[4+message.Length];
            prefix[0]=(byte)(len>>24);prefix[1]=(byte)(len>>16);prefix[2]=(byte)(len>>8);prefix[3]=(byte)len;
            Buffer.BlockCopy(message,0,prefix,4,message.Length);
            wire.Write(prefix,0,prefix.Length);
            if(n!=0)wire.Write(data,0,n);
            wire.Flush();
        }
        public byte[] Read()
        {
            reader.ReadFully(count,0,4);
            int size=(count[0]<<24)|(count[1]<<16)|(count[2]<<8)|count[3];
            if(size<1||size>524289)throw new IOException("Неверный размер блока");
            if(size==524289&&buffer==null)buffer=new byte[size];
            byte[] b=size==524289?buffer:new byte[size];
            reader.ReadFully(b,0,size);
            return b;
        }
    }
    internal static Resp FilePost(Url u,string token,byte[] body,Url router=null,Action<FileLink> keep=null,int remaining=1)
    {
        if(!u.Tls||u.Key.Length!=43) throw new IOException("Для обмена нужен защищённый канал");
        Socket socket;
        Stream s=router==null?Net.Open(u,15000,out socket):FileFrames.Open(router,u,token);
        try
        {
            byte[] head=Encoding.ASCII.GetBytes("POST /exchange HTTP/1.1\r\nHost: "+u.HostHeader()+
                "\r\nUser-Agent: RyadomWin/"+Program.Version+"\r\nX-Ryadom-Device: "+Convert.ToBase64String(Encoding.UTF8.GetBytes(Environment.MachineName))+"\r\nContent-Type: application/octet-stream\r\nCookie: t="+token+
                "\r\nContent-Length: "+body.Length+"\r\n"+(keep==null?"Connection: close\r\n":FileLink.Upgrade+"X-Ryadom-Files: "+remaining+"\r\n")+"\r\n");
            s.Write(head,0,head.Length);s.Write(body,0,body.Length);s.Flush();
            InBuf input=new InBuf(s); Resp r=new Resp();
            ReadHead(input,r);
            if(r.Code==101&&keep!=null)
            {
                var link=new FileLink(s,input,r);
                r.Body=link.Read();r.Code=200;
                keep(link);s=null;
            }
            else if(r.Code==200) ReadBody(input,r,1024*1024);
            return r;
        }
        finally{if(s!=null)s.Dispose();}
    }

    internal static void ReadHead(InBuf inb, Resp r)
    {
        string first = ReadLine(inb);
        string[] p = first.Split(new char[] { ' ' }, 3);
        int code;
        if (p.Length < 2 || !p[0].StartsWith("HTTP/") || !int.TryParse(p[1], out code))
            throw new IOException("это не ответ HTTP");
        r.Code = code;
        int lines = 0;
        while (true)
        {
            string l = ReadLine(inb);
            if (l.Length == 0) break;
            if (++lines > 200) throw new IOException("слишком длинный ответ");
            int c = l.IndexOf(':');
            if (c <= 0) continue;
            string k = l.Substring(0, c).Trim().ToLowerInvariant();
            List<string> v;
            if (!r.Headers.TryGetValue(k, out v)) { v = new List<string>(); r.Headers[k] = v; }
            v.Add(l.Substring(c + 1).Trim());
        }
    }

    /// Строка до \n, без \r. Не длиннее 16 КБ — иначе это не заголовок.
    internal static string ReadLine(InBuf inb)
    {
        MemoryStream b = new MemoryStream(128);
        while (true)
        {
            int c = inb.ReadByte();
            if (c < 0)
            {
                if (b.Length == 0) throw new IOException("соединение закрылось");
                break;
            }
            if (c == '\n') break;
            if (c != '\r') b.WriteByte((byte)c);
            if (b.Length > 16384) throw new IOException("слишком длинная строка");
        }
        return Encoding.UTF8.GetString(b.ToArray());
    }

    /// Для строки запроса: всё, кроме латиницы, цифр и -_.~, идёт как %XX (UTF-8).
    public static string Enc(string s)
    {
        StringBuilder o = new StringBuilder();
        foreach (byte x in Encoding.UTF8.GetBytes(s))
        {
            char c = (char)x;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~')
                o.Append(c);
            else o.Append('%').Append(((int)x).ToString("X2"));
        }
        return o.ToString();
    }
}

/// Обычные запросы к программе: вход по коду, проверка пропуска, имя, /stat.
static class Api
{
    public const int Timeout = 7000;

    /// Как этот ноутбук называется в списке устройств на компьютере. «Ноутбук» —
    /// чтобы хозяин сразу отличил его от телефонов; имя Windows — чтобы два
    /// ноутбука не слились в одну строку. Сервер дальше 40 знаков не берёт.
    public static string DeviceName
    {
        get
        {
            string n;
            try { n = "Ноутбук " + Environment.MachineName; } catch { n = "Ноутбук"; }
            return n.Length > 40 ? n.Substring(0, 40) : n;
        }
    }

    /// Что компьютер ответил на GET /auth: код из аутентификатора или постоянный,
    /// и пришёл ли запрос из домашней сети (тогда код не нужен вовсе).
    public sealed class AuthInfo
    {
        public bool Totp, Home;
        /// Способ входа (ПК с 24.11.2026): «code» — код, «password» — логин и пароль, «both» —
        /// и пароль, и код (какой — Totp). Прежний ПК поля не шлёт — это «code».
        public string Login = "code";
        public bool Password { get { return Login != "code"; } }
        public bool Both { get { return Login == "both"; } }
    }

    /// GET /auth, без пропуска. Прежняя программа /auth не знает и отвечает 401
    /// или страницей входа — это «постоянный код, не из дома», а не поломка.
    /// Компьютер не ответил вовсе — исключение: пусть пробуют второй адрес.
    public static AuthInfo Probe(Url u)
    {
        Resp r = Http.Get(u, "/auth", null, 5000);
        AuthInfo a = new AuthInfo();
        if (u.Key.Length == 0 && r.Code == 401) return a;
        if (r.Code != 200) throw new IOException("/auth: HTTP " + r.Code);
        string raw = r.Text();
        Dictionary<string, object> m = Js.Obj(raw);
        if (m == null && u.Key.Length == 0 &&
            Regex.IsMatch(raw, @"<input\b[^>]*\sname\s*=\s*['""]?pin\b", RegexOptions.IgnoreCase)) return a;
        string mode = Js.Str(m, "mode", "");
        string lg = m != null && m.ContainsKey("login") ? Js.Str(m, "login", "") : "code";
        if ((mode != "totp" && mode != "pin") || (lg != "code" && lg != "password" && lg != "both")
            || !m.ContainsKey("home") || !(m["home"] is bool))
            throw new IOException("Не удалось определить способ входа");
        a.Totp = mode == "totp";
        // Через свой сервер первый вход всегда со своим кодом или паролем.
        a.Home = u.Key.Length == 0 && Js.Num(m, "home", 0) != 0;
        a.Login = lg;
        return a;
    }

    public static string Login(Url u, string pin) { return Login(u, pin, null, null); }

    // Вход: GET /?pin=XXXXXX&n=имя&t=прежний пропуск. Верный код — 302 и cookie t=….
    // Неверный или слишком много попыток — страница входа с текстом ошибки.
    // У каждого устройства свой пропуск: имя — чтобы хозяин видел его в списке,
    // прежний пропуск — чтобы компьютер заменил старую строку, а не завёл вторую.
    // Из дома с кодом из аутентификатора код пустой — компьютер пускает и так.
    public static string Login(Url u, string pin, string name, string old)
    {
        string q = "/?pin=" + Http.Enc(pin ?? "");
        if (!string.IsNullOrEmpty(name)) q += "&n=" + Http.Enc(name);
        if (!string.IsNullOrEmpty(old)) q += "&t=" + Http.Enc(old);
        Resp r = Http.Get(u, q, null, Timeout);
        string t = r.Cookie("t");
        if (!string.IsNullOrEmpty(t)) return t;
        if (r.Code == 200)
        {
            Match m = Regex.Match(r.Text(), "<div class='e'>(.*?)</div>", RegexOptions.Singleline);
            if (m.Success)
            {
                string e = m.Groups[1].Value.Trim();
                throw new AuthException(e, e.StartsWith("Слишком"));
            }
            throw new AuthException("Компьютер не принял код", false);
        }
        throw new IOException("компьютер ответил " + r.Code);
    }

    // Вход логином и паролем (способ «Логин и пароль» или «Оба сразу», ПК с 24.11.2026):
    // POST /login, поля только в теле формы (u, p, pin, n, t) — адрес запроса оседает в
    // журналах посредников, тело нет. Ответ как у входа кодом: 302 и cookie t=…, ошибка —
    // страница входа с текстом. code — код у «Оба сразу» (иначе null). Пароль здесь не
    // хранится и в журнал не идёт.
    public static string LoginPass(Url u, string user, string pass, string code, string name, string old)
    {
        StringBuilder b = new StringBuilder();
        b.Append("u=").Append(Http.Enc((user ?? "").Trim())).Append("&p=").Append(Http.Enc(pass ?? ""));
        if (!string.IsNullOrEmpty(code)) b.Append("&pin=").Append(Http.Enc(code));
        if (!string.IsNullOrEmpty(name)) b.Append("&n=").Append(Http.Enc(name));
        if (!string.IsNullOrEmpty(old)) b.Append("&t=").Append(Http.Enc(old));
        byte[] body = Encoding.UTF8.GetBytes(b.ToString());
        b.Length = 0;
        Resp r;
        try { r = Http.PostForm(u, "/login", body, Timeout); }
        finally { Array.Clear(body, 0, body.Length); }
        string t = r.Cookie("t");
        if (!string.IsNullOrEmpty(t)) return t;
        if (r.Code == 200)
        {
            Match m = Regex.Match(r.Text(), "<div class='e'>(.*?)</div>", RegexOptions.Singleline);
            if (m.Success)
            {
                string e = m.Groups[1].Value.Trim();
                throw new AuthException(e, e.StartsWith("Слишком"));
            }
            throw new AuthException("Компьютер не принял логин и пароль", false);
        }
        if (r.Code == 401 || r.Code == 404) throw new AuthException("На компьютере старая программа — входа по паролю у неё нет. Обнови её", false);
        throw new IOException("компьютер ответил " + r.Code);
    }

    /// Имя компьютера — из заголовка страницы, как его показывает браузер.
    public static string Name(Url u, string token)
    {
        try
        {
            Resp r = Http.Get(u, "/", token, Timeout);
            if (r.Code != 200) return null;
            Match m = Regex.Match(r.Text(), "<title>(.*?)</title>", RegexOptions.Singleline);
            if (!m.Success) return null;
            string n = m.Groups[1].Value.Trim();
            if (n.Length == 0 || n == "Вход" || n.Length > 60) return null;
            return n;
        }
        catch { return null; }
    }

    public static Dictionary<string, object> Stat(Url u, string token)
    {
        Resp r = Http.Get(u, "/stat", token, Timeout);
        if (r.Code == 401) throw new AuthException("нужен код доступа", false);
        if (r.Code != 200) throw new IOException("компьютер ответил " + r.Code);
        return Js.Obj(r.Text());
    }

    /// Набор качества (docs\kachestvo.md): разрешение и подстройка — в придачу к
    /// потоку, кадрам и чёткости. Прежний компьютер лишнее пропускает.
    public static void Quality(Url u, string token, QSet q, int maxFps, bool pick)
    {
        Resp r = Http.Get(u, "/q?kbps=" + q.Kbps + "&fps=" + Math.Min(q.Fps, maxFps) + "&cq=" + q.Cq + "&res=" + q.Res
                          + "&adapt=" + (q.Adapt ? 1 : 0) + (q.GameAt(maxFps) ? "&game60=1" : "") + (pick ? "&pick=1" : ""), token, Timeout);
        if (r.Code == 401) throw new AuthException("нужен код доступа", false);
        if (r.Code != 204 && r.Code != 200) throw new IOException("компьютер ответил " + r.Code);
    }

    /// Качество трансляции — тот же GET /q, что шлёт страница. Компьютер сверяет
    /// с прошлым выбором и перезапускает кодер, только если что-то поменялось.
    public static void Quality(Url u, string token, int i)
    {
        int[] p = Q.Vals[i];
        Resp r = Http.Get(u, "/q?kbps=" + p[0] + "&fps=" + p[1] + "&cq=" + p[2], token, Timeout);
        if (r.Code == 401) throw new AuthException("нужен код доступа", false);
        if (r.Code != 204 && r.Code != 200) throw new IOException("компьютер ответил " + r.Code);
    }
}

/// Уровни качества — те же, что на странице (QP в app.cs): «Экономно», «Обычное»,
/// «Максимум». Поток в кбит/с, кадры в секунду, бережность сжатия (cq).
static class Q
{
    public const int Game = 4;
    public static readonly string[] Names = { "Экономно", "Обычно", "Максимум", "Без ограничений", "Игры 60" };
    // «Без ограничений» (20.10.2026): кадров — сколько даёт монитор (240 сервер урежет).
    public static readonly int[][] Vals = { new int[] { 1200, 20, 29 }, new int[] { 6000, 30, 25 }, new int[] { 25000, 60, 19 }, new int[] { 50000, 240, 17 }, new int[] { 60000, 60, 19 } };
    public static readonly string[] Notes = {
        "20 кадров/с · до 1,2 Мбит/с",
        "30 кадров/с · до 6 Мбит/с",
        "60 кадров/с · до 25 Мбит/с",
        "Частота монитора · до 50 Мбит/с",
        "До 1440p · 60 кадров/с · 60 Мбит/с" };

    public static int Clamp(int i) { return Math.Max(0, Math.Min(Vals.Length - 1, i)); }
}

/// Набор качества (docs\kachestvo.md) — как QSet в приложении для Android: поток,
/// кадры, чёткость сжатия, разрешение, кодек, подстройка, звук и плавность. Наборов
/// два — «Дома» (внутри домашней сети компьютера) и «В дороге». Уровень задаёт набор
/// целиком; тронул поле в «Расширенных» — уровень «Свой» (Preset −1).
sealed class QSet
{
    public const int ResAuto = 0, ResNative = 1, HomeDefault = 3, RoadDefault = 1;
    public int Preset, Kbps, Fps, Cq, Res, Codec, Sound, Smooth;
    public bool Adapt = true;
    public bool Game;
    public bool GameAt(int maxFps)
    {
        int fps = Math.Min(Fps, maxFps);
        return Game && Adapt && fps >= 50 && fps <= 60 && Kbps <= 60000;
    }

    public static QSet Of(int i)
    {
        i = Q.Clamp(i);
        QSet q = new QSet();
        q.Preset = i;
        q.Game = i == Q.Game;
        if (q.Game) q.Codec = 2; // H.264 keeps 60 fps viable if the GPU decoder falls behind.
        q.Kbps = Q.Vals[i][0]; q.Fps = Q.Vals[i][1]; q.Cq = Q.Vals[i][2];
        // Скромные уровни — для неровной сети: разрешение подстраивается, кадры выравниваются.
        bool low = i <= 1;
        q.Res = i == Q.Game ? 1440 : low ? ResAuto : ResNative;
        q.Smooth = low ? 1 : 0;
        return q;
    }

    public int Match()
    {
        for (int i = 0; i < Q.Vals.Length; i++)
        {
            QSet p = Of(i);
            if (p.Game == Game && p.Kbps == Kbps && p.Fps == Fps && p.Cq == Cq && p.Res == Res && p.Codec == Codec
                && p.Adapt == Adapt && p.Sound == Sound && p.Smooth == Smooth) return i;
        }
        return -1;
    }

    public QSet Copy() { return (QSet)MemberwiseClone(); }

    public string Save()
    {
        return Preset + "," + Kbps + "," + Fps + "," + Cq + "," + Res + "," + Codec + "," + (Adapt ? 1 : 0) + "," + Sound + "," + Smooth + (Game ? ",1" : "");
    }

    public static QSet Load(string s, int def)
    {
        try
        {
            string[] p = (s ?? "").Split(',');
            if (p.Length >= 9)
            {
                QSet q = new QSet();
                q.Preset = int.Parse(p[0]);
                q.Kbps = Math.Max(500, Math.Min(100000, int.Parse(p[1])));
                q.Fps = Math.Max(5, Math.Min(240, int.Parse(p[2])));
                q.Cq = Math.Max(15, Math.Min(35, int.Parse(p[3])));
                q.Res = int.Parse(p[4]);
                q.Codec = Math.Max(0, Math.Min(2, int.Parse(p[5])));
                q.Adapt = p[6] != "0";
                q.Sound = Math.Max(0, Math.Min(2, int.Parse(p[7])));
                q.Smooth = Math.Max(0, Math.Min(2, int.Parse(p[8])));
                q.Game = p.Length >= 10 && p[9] == "1" && q.Adapt && q.Fps == 60 && q.Kbps <= 60000;
                if (q.Preset == Q.Game && !q.Game) q.Preset = -1;
                return q;
            }
        }
        catch { }
        return Of(def);
    }

    public string Name { get { return Preset >= 0 && Preset < Q.Names.Length ? Q.Names[Preset] : "Свой"; } }

    /// «6 Мбит/с», «0,5 Мбит/с».
    public static string Mbit(int kbps)
    {
        if (kbps < 10000 && kbps % 1000 != 0) return (kbps / 100 / 10.0).ToString("0.#", Fmt.Inv).Replace('.', ',') + " Мбит/с";
        return (kbps / 1000) + " Мбит/с";
    }

    /// Ползунок потока: 0…1000 → 0,5…100 Мбит/с по степенной шкале (внизу точнее).
    public static int KbpsAt(double p)
    {
        double k = 500 * Math.Pow(200, p / 1000.0);
        int step = k < 1000 ? 100 : k < 10000 ? 500 : 1000;
        return (int)Math.Max(500, Math.Min(100000, Math.Round(k / step) * step));
    }

    public static double PosOf(int kbps) { return Math.Log(Math.Max(500, kbps) / 500.0) / Math.Log(200) * 1000; }
}

// Только сжатое видео одного просмотра. Максимум восемь свободных массивов
// до 512 КиБ каждый. Не передаём их другим соединениям или каналам.
sealed class CompressedBuffers
{
    readonly byte[][] free = new byte[8][];
    int count;
    public static bool Fits(long length) { return length >= 8192 && length <= 524288; }
    public byte[] Rent(int length)
    {
        lock (free)
        {
            int best = -1;
            for (int i = 0; i < count; ++i)
                if (free[i].Length >= length && (best < 0 || free[i].Length < free[best].Length)) best = i;
            if (best >= 0)
            {
                byte[] b = free[best];
                free[best] = free[--count];
                free[count] = null;
                return b;
            }
        }
        return new byte[(length + 16383) & ~16383];
    }
    public void GiveBack(byte[] b)
    {
        lock (free)
        {
            if (count < free.Length) free[count++] = b;
            else
            {
                int small = 0;
                for (int i = 1; i < count; ++i)
                    if (free[i].Length < free[small].Length) small = i;
                if (b.Length > free[small].Length) free[small] = b;
            }
        }
    }
}

/// Плавность (docs\kachestvo.md): мобильная сеть отдаёт кадры пачками, и показанные
/// сразу они дёргаются. Кадр с временем от компьютера (/wsv?...&t=1) отдаём декодеру в
/// момент «время кадра + сдвиг»: сдвиг — наименьшая дорога за последние ~150 кадров
/// плюс запас под 95 % заминок, до 150 мс («авто») или 40–300 («плавно»). Держим
/// сжатые кадры — они по нескольку килобайт. Очередь не длиннее 20 кадров: дальше
/// канал ждёт, и компьютер, как раньше, сам придерживает следующие.
sealed class Pacer : IVideoSink
{
    public static volatile int Mode;
    public static volatile bool Game;
    public volatile int SmoothMs;
    readonly IVideoSink to;
    readonly object lk = new object();
    readonly Queue<KeyValuePair<double, Frame>> q = new Queue<KeyValuePair<double, Frame>>();
    readonly int[] road = new int[150], sorted = new int[150];
    int roadN, roadPos, origin, afterBurst;
    long previousRecv, previousTs, seriesStart;
    volatile int generation;
    // Поток очереди отдаёт кадр декодеру: пока он занят, новый кадр тоже встаёт в
    // очередь — два кадра разом в декодер нельзя, и порядок важен.
    bool busy;
    volatile bool stop;
    [DllImport("winmm.dll")] static extern int timeBeginPeriod(int ms);
    [DllImport("winmm.dll")] static extern int timeEndPeriod(int ms);
    Thread th;

    public Pacer(IVideoSink to) { this.to = to; }

    // Декодер — строго по одному вызову: поток очереди отдаёт кадр, а поток канала
    // в ту же секунду закрывал декодер при переподключении (OnVideoFinished) — тот
    // ломался дважды подряд, и ноутбук бросал AV1 (запись 20.10.2026, 19:42).
    readonly object feed = new object();

    public void OnTiles(Tiles t) { lock (feed) to.OnTiles(t); }
    void ClearPending()
    {
        // Один кадр мог уже покинуть очередь и ждать блокировку декодера.
        lock (lk)
        {
            generation++;
            while (q.Count != 0) q.Dequeue().Value.ReturnBuffer();
            Monitor.PulseAll(lk);
        }
    }
    public void OnVideoOpen()
    {
        // Приём выполняется одним потоком. Очередь очищалась, но 150 замеров
        // предыдущего канала влияли на новый ещё несколько секунд после сна.
        ClearPending();
        roadN = roadPos = SmoothMs = 0;
        lock (feed) to.OnVideoOpen();
    }
    public void OnVideoFinished() { ClearPending(); lock (feed) to.OnVideoFinished(); }
    public void Stop() { stop = true; ClearPending(); }

    public void OnFrame(Frame f)
    {
        int channel = generation;
        double now = Clock.MsF, at = ShowAt(f, now);
        lock (lk)
        {
            if (stop || channel != generation) { f.ReturnBuffer(); return; }
            if (q.Count != 0 || busy || at > now + 1)
            {
                while (q.Count >= 20 && !stop && channel == generation) Monitor.Wait(lk, 50);
                if (stop || channel != generation) { f.ReturnBuffer(); return; }
                q.Enqueue(new KeyValuePair<double, Frame>(at, f));
                if (th == null)
                {
                    // Ожидание до момента кадра — по миллисекундам: шаг таймера Windows
                    // по умолчанию 15,6 мс, и кадры шли бы рывками по нему.
                    try { timeBeginPeriod(1); } catch { }
                    th = new Thread(Loop);
                    th.Name = "ryadom-pacer";
                    th.IsBackground = true;
                    th.Priority = ThreadPriority.AboveNormal;
                    th.Start();
                }
                Monitor.PulseAll(lk);
                return;
            }
        }
        try { lock (feed) { if (!stop && channel == generation) to.OnFrame(f); } }
        finally { f.ReturnBuffer(); }
    }

    double ShowAt(Frame f, double now)
    {
        int m = Mode;
        if (f.Ts < 0 || m == 2) { roadN = roadPos = SmoothMs = 0; return now; }
        // После долгой паузы даже живой сокет может пережить сон ноутбука.
        // Короткий сетевой провал оставляем в статистике плавности.
        // Четыре секунды — порог ранней проверки видеоканала. Считаем
        // промежутки на обеих сторонах независимо, с учётом оборота u32.
        int sourceGap = unchecked((int)(f.Ts - previousTs));
        if (roadN != 0 && (f.RecvAt - previousRecv >= 4000 || sourceGap >= 4000 || sourceGap <= -4000))
            roadN = roadPos = 0;
        previousRecv = f.RecvAt;
        previousTs = f.Ts;
        // Относительно начала серии, чтобы переход метки u32 и смещение
        // часов около границы int не превращали миллисекунды в часы.
        int d = unchecked((int)(f.RecvAt - f.Ts));
        // Первый ключевой кадр после пробуждения может задержаться, а за ним
        // сразу прийти пачка. Учитываем её последний кадр, пока задержка
        // убывает подряд. После первой ровной пары обычное окно неизменно.
        if (roadN == 0) { origin = d; seriesStart = f.RecvAt; }
        else if (roadN == 1 && f.RecvAt - seriesStart < 1500 && unchecked(d - origin) < -2)
        {
            origin = d;
            roadN = roadPos = 0;
        }
        d = unchecked(d - origin);
        road[roadPos] = d;
        roadPos = (roadPos + 1) % road.Length;
        if (roadN < road.Length) roadN++;
        Array.Copy(road, sorted, roadN);
        Array.Sort(sorted, 0, roadN);
        int bs = sorted[0], p95 = sorted[Math.Min(roadN - 1, roadN * 95 / 100)];
        int lo = m == 1 ? 40 : 0, hi = m == 1 ? 300 : 150;
        int sh = Math.Max(lo, Math.Min(hi, p95 - bs + 4));
        if (Game && m == 0 && roadN >= 12 && sorted[roadN - 1] - bs >= 100)
        {
            // После длинной пачки одна старая задержка не должна влиять
            // на следующие 2,5 с. Снижаем запас постепенно, без скачка очереди.
            if (sh > 4)
            {
                int high = bs, second = bs;
                for (int i = 1; i <= 12; i++)
                {
                    int sample = road[(roadPos + road.Length - i) % road.Length];
                    if (sample >= high) { second = high; high = sample; }
                    else if (sample > second) second = sample;
                }
                // После пачки короткие кадры могут прийти заметно раньше крупных.
                // Оставляем запас для обычного крупного кадра по 70-му процентилю.
                // При 60 Гц он ограничен одним кадром и не держит разовый пик.
                int recent = second - bs + 4;
                if (!f.Av1) recent = Math.Max(recent, Math.Min(16, sorted[roadN * 7 / 10] - bs + 4));
                sh = Math.Min(sh, recent);
            }
            // Долгая пачка заполнила весь игровой запас. Когда кадры снова
            // приходят быстрее, снимаем лишнее ожидание по 3 мс, пока старые
            // пики ещё в окне. Повторное опоздание учитываем по текущему кадру.
            if (!f.Av1 && sh > 100 && SmoothMs >= 100 && p95 - bs + 4 >= hi)
            {
                int current = d - bs + 4;
                int next = SmoothMs - (current < 100 ? 3 : 0);
                sh = Math.Min(sh, Math.Max(100, Math.Max(current, next)));
            }
            int step = Math.Max(1, Math.Min(8, sourceGap / 3));
            sh = Math.Max(sh, Math.Min(150, SmoothMs) - step);
        }
        // Когда из статистики уходит пик, предыдущая пачка ещё влияет на p95.
        // Не создаём вторую паузу на ровном месте. Реальное опоздание нового
        // кадра учитываем сразу, как раньше.
        if (Game && m == 0 && !f.Av1 && roadN >= 12)
        {
            // Наблюдаем ещё одно короткое окно после ухода пика из статистики.
            // Отрицательное значение — уже сглаживаем скачок больше половины
            // кадра. Выходим, как только расчётный запас догнал обычный.
            if (afterBurst >= 0 && sorted[roadN - 1] - bs >= 100) afterBurst = 12;
            if (afterBurst != 0)
            {
                if (afterBurst < 0 && sh <= SmoothMs + 2) afterBurst = 0;
                else if (afterBurst > 0) afterBurst--;
                if (sh > SmoothMs + 8) afterBurst = -1;
                if (afterBurst < 0)
                    sh = Math.Min(sh, Math.Max(SmoothMs + 2, d - bs + 4));
            }
        }
        else afterBurst = 0;
        SmoothMs = sh;
        double w = bs + sh - d - (now - f.RecvAt);
        return w > 0 ? now + w : now;
    }

    void Loop()
    {
        try
        {
            while (!stop)
            {
                Frame f = null;
                int channel;
                lock (lk)
                {
                    if (q.Count == 0) { Monitor.Wait(lk, 250); continue; }
                    double w = q.Peek().Key - Clock.MsF;
                    if (w > 1) { Monitor.Wait(lk, (int)Math.Min(w, 250)); continue; }
                    f = q.Dequeue().Value;
                    channel = generation;
                    busy = true;
                    Monitor.PulseAll(lk);
                }
                try { lock (feed) { if (!stop && channel == generation) to.OnFrame(f); } }
                catch { }
                finally { f.ReturnBuffer(); lock (lk) busy = false; }
            }
        }
        finally
        {
            // Пара к timeBeginPeriod(1) при запуске потока (Н-5): после закрытия
            // просмотра таймер Windows возвращается к обычному шагу — иначе ноутбук
            // до выхода из программы просыпается каждую миллисекунду и ест батарею.
            try { timeEndPeriod(1); } catch { }
        }
    }
}

/// Клиент WebSocket (RFC 6455) без библиотек. Сервер программы самодельный:
/// требует только Sec-WebSocket-Key, отвечает 101 с Sec-WebSocket-Accept,
/// сам шлёт кадры без маски и не фрагментирует, а от клиента ждёт маску и
/// сообщения не длиннее 16 КБ. На ping отвечает pong, на канале ввода сам
/// пингует раз в секунду — отвечаем тем же содержимым.
sealed class Ws
{
    public const int TEXT = 1, BINARY = 2, CLOSE = 8, PING = 9, PONG = 10;
    const string GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    const int MaxMsg = 32 << 20;
    static readonly Random rnd = new Random();

    readonly Socket sock;
    readonly Stream raw;
    readonly InBuf inb;
    readonly object wlk = new object();
    volatile bool closed;
    /// Когда пришло последнее сообщение любого рода — по нему видно, жив ли канал.
    public long LastHeard = Clock.Ms;
    public long BytesIn;
    // Круг до компьютера и обратно по нашему ping — «дорога» без очереди кадров.
    long pingAt;
    public volatile int RttMs = -1;

    internal Socket Transport { get { return sock; } }
    Ws(Socket s, Stream raw, InBuf inb) { sock = s; this.raw = raw; this.inb = inb; }

    /// Открыть канал. 401 от сервера — это AuthException: пропуск устарел или его нет.
    public static Ws Open(Url u, string path, string token, int timeoutMs)
    {
        Socket s;
        Stream st = Net.Open(u, timeoutMs, out s);
        try
        {
            byte[] kb = new byte[16];
            lock (rnd) rnd.NextBytes(kb);
            string key = Convert.ToBase64String(kb);
            StringBuilder rq = new StringBuilder();
            rq.Append("GET ").Append(path).Append(" HTTP/1.1\r\n");
            rq.Append("Host: ").Append(u.HostHeader()).Append("\r\n");
            rq.Append("Upgrade: websocket\r\nConnection: Upgrade\r\n");
            rq.Append("Sec-WebSocket-Key: ").Append(key).Append("\r\n");
            rq.Append("Sec-WebSocket-Version: 13\r\n");
            rq.Append("User-Agent: RyadomWin/").Append(Program.Version).Append("\r\n");
            if (!string.IsNullOrEmpty(token)) rq.Append("Cookie: t=").Append(token).Append("\r\n");
            rq.Append("\r\n");
            byte[] rb = Encoding.UTF8.GetBytes(rq.ToString());
            st.Write(rb, 0, rb.Length);
            st.Flush();
            InBuf inb = new InBuf(st);
            Resp r = new Resp();
            Http.ReadHead(inb, r);
            if (r.Code == 401 || r.Code == 403) throw new AuthException("нужен код доступа", false);
            if (r.Code != 101) throw new IOException("компьютер ответил " + r.Code);
            string acc = r.Header("sec-websocket-accept");
            if (acc == null || acc != Accept(key)) throw new IOException("неверный ответ на рукопожатие");
            return new Ws(s, st, inb);
        }
        catch
        {
            try { st.Close(); } catch { }
            throw;
        }
    }

    static string Accept(string key)
    {
        using (System.Security.Cryptography.SHA1 sha = System.Security.Cryptography.SHA1.Create())
            return Convert.ToBase64String(sha.ComputeHash(Encoding.ASCII.GetBytes(key + GUID)));
    }

    public int ReadTimeout { set { try { sock.ReceiveTimeout = value; } catch { } } }
    public int WriteTimeout { set { try { sock.SendTimeout = value; } catch { } } }
    public bool IsClosed { get { return closed; } }

    public void SendText(string s) { Send(TEXT, Encoding.UTF8.GetBytes(s)); }

    public void Ping()
    {
        pingAt = Clock.Ms;
        Send(PING, new byte[0]);
    }

    /// Кадр от клиента обязан быть под маской — это требование протокола.
    public void Send(int op, byte[] p)
    {
        if (closed) throw new IOException("канал закрыт");
        int n = p.Length, o;
        byte[] f;
        if (n < 126) { f = new byte[6 + n]; f[1] = (byte)(0x80 | n); o = 2; }
        else if (n < 65536) { f = new byte[8 + n]; f[1] = 0x80 | 126; f[2] = (byte)(n >> 8); f[3] = (byte)n; o = 4; }
        else
        {
            f = new byte[14 + n]; f[1] = 0x80 | 127;
            for (int i = 0; i < 8; i++) f[9 - i] = (byte)((long)n >> (8 * i));
            o = 10;
        }
        f[0] = (byte)(0x80 | op);
        lock (wlk)
        {
            byte[] mk = new byte[4];
            lock (rnd) rnd.NextBytes(mk);
            Buffer.BlockCopy(mk, 0, f, o, 4);
            o += 4;
            for (int i = 0; i < n; i++) f[o + i] = (byte)(p[i] ^ mk[i & 3]);
            try { raw.Write(f, 0, f.Length); raw.Flush(); }
            catch (Exception e) { Close(); throw new IOException(e.Message, e); }
        }
    }

    /// Следующее сообщение с данными. Служебные кадры разбираются здесь же:
    /// на ping отвечаем pong, pong отмечаем как признак жизни, close — конец.
    public byte[] Read(out bool text)
    {
        int ignored;
        return ReadPacket(out text, null, out ignored);
    }

    // used > 0 только для одиночного кадра H.264/AV1 во временном буфере.
    // Остальные сообщения по-прежнему имеют ровно длину массива.
    internal byte[] ReadPacket(out bool text, CompressedBuffers pool, out int used)
    {
        used = 0;
        MemoryStream frag = null;
        bool fragText = false;
        byte[] hd = new byte[8];
        while (true)
        {
            inb.ReadFully(hd, 0, 2);
            bool fin = (hd[0] & 0x80) != 0;
            int op = hd[0] & 0x0F;
            bool masked = (hd[1] & 0x80) != 0;
            long len = hd[1] & 0x7F;
            if (len == 126) { inb.ReadFully(hd, 0, 2); len = (hd[0] << 8) | hd[1]; }
            else if (len == 127)
            {
                inb.ReadFully(hd, 0, 8);
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | hd[i];
            }
            if (len < 0 || len > MaxMsg) throw new IOException("слишком большое сообщение");
            byte[] mk = null;
            if (masked) { mk = new byte[4]; inb.ReadFully(mk, 0, 4); }
            if (pool != null && op == BINARY && fin && !masked && frag == null && CompressedBuffers.Fits(len))
            {
                int first = inb.ReadByte();
                if (first < 0) throw new EndOfStreamException("соединение закрылось");
                int count = (int)len;
                bool video = first == 0xA2 || first == 0xA6;
                byte[] body = video ? pool.Rent(count) : new byte[count];
                body[0] = (byte)first;
                try { inb.ReadFully(body, 1, count - 1); }
                catch { if (video) pool.GiveBack(body); throw; }
                BytesIn += 2 + len;
                LastHeard = Clock.Ms;
                used = video ? count : 0;
                text = false;
                return body;
            }
            byte[] p = new byte[len];
            inb.ReadFully(p, 0, p.Length);
            if (mk != null) for (int i = 0; i < p.Length; i++) p[i] ^= mk[i & 3];
            BytesIn += 2 + len;
            LastHeard = Clock.Ms;

            if (op == CLOSE)
            {
                try { Send(CLOSE, new byte[0]); } catch { }
                Close();
                throw new EndOfStreamException("компьютер закрыл канал");
            }
            if (op == PING) { Send(PONG, p); continue; }
            if (op == PONG)
            {
                if (pingAt > 0) { RttMs = (int)(Clock.Ms - pingAt); pingAt = 0; }
                continue;
            }
            if (op == 0)
            {
                if (frag == null) throw new IOException("кусок без начала");
                frag.Write(p, 0, p.Length);
                if (frag.Length > MaxMsg) throw new IOException("слишком большое сообщение");
                if (fin) { text = fragText; return frag.ToArray(); }
                continue;
            }
            if (op == TEXT || op == BINARY)
            {
                if (fin) { text = op == TEXT; return p; }
                frag = new MemoryStream(p.Length * 2);
                frag.Write(p, 0, p.Length);
                fragText = op == TEXT;
            }
            // Неизвестный код — пропускаем, как велит протокол для расширений.
        }
    }

    public void Close()
    {
        if (closed) return;
        closed = true;
        try { raw.Close(); } catch { }
        try { sock.Close(); } catch { }
    }
}

/// Один канал WebSocket со своим потоком: открыть, читать, при обрыве ждать
/// две секунды и открыть снова. Живость проверяем сами: раз в 3 с шлём ping,
/// и если 10 с с той стороны не пришло ничего (ни данных, ни pong) — рвём и
/// переподключаемся. Иначе «повисший» Wi-Fi держал бы мёртвый канал минутами.
abstract class Link
{
    public const int RetryMs = 2000;
    protected const int PingMs = 3000;
    const int DeadMs = 10000;

    protected readonly Session Ses;
    readonly string name;
    volatile Ws ws;
    volatile bool stopped, up, retry = true;
    volatile Url openedOn;
    internal Url LiveAddress { get { return up && !stopped ? openedOn : null; } }
    Thread th;
    readonly object sleepLk = new object();
    long lastPing;
    public volatile string LastError = "";
    /// Полный текст последней ошибки — для самопроверки.
    public volatile string LastTrace = "";
    /// Та же причина простыми словами — человеку на плашке «Связь потеряна».
    public volatile string LastPlain = "";
    public volatile int Opens;
    // Почему канал порвали мы сами (сторож живости, сторож картинки, смена
    // кодека). Без этого в LastError оставался текст исключения чтения, которым
    // кончается закрытый нами сокет, а не настоящая причина.
    volatile string closeWhy;

    /// Имя канала в журнале.
    string Title { get { return name == "video" ? "картинка" : name == "input" ? "ввод" : name == "audio" ? "звук" : name == "mic" ? "микрофон" : name; } }

    protected Link(Session s, string name) { Ses = s; this.name = name; }

    protected abstract string Path();
    /// Канал открылся — можно слать первые сообщения.
    protected virtual void OnOpen(Ws w) { }
    protected abstract void OnMessage(Ws w, bool text, byte[] data);
    protected virtual void ReadNext(Ws w)
    {
        bool text;
        byte[] data = w.Read(out text);
        OnMessage(w, text, data);
    }
    /// Канал закрылся (любой причиной). Вызывается в потоке канала.
    protected virtual void OnClosed() { }
    /// Канал не открылся. false — не считать это бедой адреса: необязательный
    /// канал (микрофон), которого нет у старой программы, иначе уводил бы весь
    /// сеанс на второй адрес, хотя картинка и ввод по первому работают.
    protected virtual bool OpenFailed(Exception e) { return true; }
    /// Поток канала заканчивается насовсем — освободить то, что создано в нём.
    protected virtual void OnFinished() { }
    /// Канал отвечает, но не делает своего дела — причина, чтобы порвать его и
    /// открыть заново; null — всё в порядке. Зовётся таймером сеанса.
    protected virtual string Stalled(long now) { return null; }

    public bool IsUp { get { return up; } }
    public bool IsStopped { get { return stopped; } }
    public Ws W { get { return ws; } }

    public virtual void Start()
    {
        lock (this)
        {
            if (th != null) return;
            stopped = false;
            th = new Thread(Loop);
            th.Name = "ryadom-" + name;
            th.IsBackground = true;
            th.Start();
        }
    }

    /// Больше не переподключаться (например, звук выключен на компьютере).
    protected void NoRetry() { retry = false; }

    void Loop()
    {
        bool wasUp = false;
        int misses = 0;
        long upAt = 0;
        try
        {
            while (!stopped)
            {
                Ws w = null;
                Url u = Ses.Attempt(this, misses);
                try
                {
                    closeWhy = null;
                    w = Ws.Open(u, Path(), Ses.Token, Ses.OpenTimeout(u, misses));
                    misses = 0;
                    w.ReadTimeout = 15000;
                    w.WriteTimeout = 6000;
                    ws = w;
                    lastPing = Clock.Ms;
                    Opens++;
                    openedOn = u;
                    up = true;
                    wasUp = true;
                    upAt = Clock.Ms;
                    // Путь канала без пропуска: пропуск идёт в Cookie, а не в адресе.
                    Diag.Rare("канал " + name + " открыт", "канал «" + Title + "»: открыт, " + u.Short()
                              + (u.Tls ? " (" + Net.Via + ")" : "") + (Opens > 1 ? ", открытие №" + Opens : ""));
                    Ses.LinkChanged(this);
                    OnOpen(w);
                    while (!stopped)
                    {
                        ReadNext(w);
                    }
                }
                catch (AuthException e)
                {
                    LastError = e.Message;
                    // 401 старого адреса после перехода не отменяет вход на новом.
                    if (Ses.AuthFailed(u))
                    {
                        LastPlain = "компьютер больше не принимает вход с этого ноутбука";
                        Diag.Log("канал «" + Title + "»: компьютер не принял пропуск (" + e.Message + ") — понадобится код");
                        stopped = true;
                    }
                }
                catch (Exception e)
                {
                    // Порвали сами — причина наша, а не «канал закрыт» из чтения.
                    string why = closeWhy;
                    LastError = why ?? e.Message;
                    LastTrace = e.ToString();
                    LastPlain = why != null ? Plain(why) : Plain(e);
                    if (!stopped)
                    {
                        if (w != null && wasUp)
                            Diag.Rare("канал " + name + " оборвался", "канал «" + Title + "»: оборвался через " + Fmt.Mmss(Clock.Ms - upAt)
                                      + " — " + LastError + (why == null ? " [" + e.GetType().Name + "]" : ""));
                        else
                            Diag.Rare("канал " + name + " не открылся", "канал «" + Title + "»: не открылся (" + u.Short() + ") — " + e.Message
                                      + " [" + e.GetType().Name + "]");
                        // Не сеть, а ошибка в самой программе (разбор сообщения и
                        // т. п.) — с трассой: иначе её не отличить от обрыва.
                        if (why == null && !NetError(e)) Diag.Fail("канал " + Title, e);
                    }
                    if (!wasUp && w == null && OpenFailed(e)) Ses.ConnectFailed(this, u);
                }
                finally
                {
                    if (w != null) w.Close();
                    ws = null;
                    if (up) { up = false; Ses.LinkChanged(this); }
                    try { OnClosed(); } catch { }
                }
                if (stopped || !retry) break;
                // Только что работавший канал пробуем поднять почти сразу, дальше — раз в 2 с.
                // Один быстрый повтор. При долгом обрыве возвращаем обычную паузу.
                if (!wasUp) misses++;
                bool switched = u != Ses.Url;
                Nap(wasUp || misses == 1 || (switched && misses == 2) ? 300 : RetryMs);
                wasUp = false;
            }
        }
        finally
        {
            try { OnFinished(); } catch { }
        }
    }

    void Nap(int ms)
    {
        lock (sleepLk)
        {
            long end = Clock.Ms + ms, left;
            while (!stopped && (left = end - Clock.Ms) > 0) Monitor.Wait(sleepLk, (int)left);
        }
    }

    /// Порвать текущее соединение — поток сам откроет новое. why — для журнала.
    public void Reconnect(string why)
    {
        Ws w = ws;
        if (w == null) return;
        closeWhy = why;
        w.Close();
    }

    /// Сетевая беда, а не ошибка программы.
    static bool NetError(Exception e)
    {
        return e is IOException || e is SocketException || e is ObjectDisposedException || e is AuthenticationException;
    }

    /// Причина обрыва простыми словами — для плашки. Технический текст остаётся в журнале.
    internal static string Plain(Exception e)
    {
        // Ключ ПК не тот, что в QR (адрес своего сервера): текст уже для человека — целиком.
        if (KeyMismatchException.In(e)) return KeyMismatchException.Text;
        for (Exception x = e; x != null; x = x.InnerException)
        {
            SocketException se = x as SocketException;
            if (se == null) continue;
            switch (se.SocketErrorCode)
            {
                case SocketError.ConnectionRefused: return "компьютер отказал в соединении — программа на нём закрыта или доступ выключен";
                case SocketError.TimedOut: return "компьютер не отвечает";
                case SocketError.ConnectionReset:
                case SocketError.ConnectionAborted:
                case SocketError.Shutdown: return "соединение оборвалось";
                case SocketError.NetworkDown:
                case SocketError.NetworkUnreachable:
                case SocketError.HostUnreachable:
                case SocketError.HostDown: return "нет сети до компьютера";
                case SocketError.HostNotFound:
                case SocketError.TryAgain:
                case SocketError.NoData: return "адрес компьютера не находится — нет интернета?";
            }
        }
        if (e is AuthenticationException) return "защищённое соединение не установилось — проверь дату и время на ноутбуке";
        if (e is EndOfStreamException) return "компьютер закрыл соединение";
        string m = e.Message ?? "";
        if (m.StartsWith("адрес не найден")) return "адрес компьютера не находится — нет интернета?";
        if (m.StartsWith("компьютер не отвечает") || m.StartsWith("прокси не отвечает") || m.StartsWith("компьютер ответил")
            || m.StartsWith("прокси ответил"))
        {
            int semi = m.IndexOf(';');
            return semi > 0 ? m.Substring(0, semi) : m;
        }
        return "сбой связи";
    }

    /// Причина, которую назвали мы сами (сторож, смена кодека).
    static string Plain(string why)
    {
        if (why.StartsWith("нет ответа")) return "компьютер перестал отвечать — сеть пропала или он уснул";
        if (why.StartsWith("нет кадров")) return "картинка встала — переоткрываю её";
        if (why.StartsWith("не ушло")) return "соединение оборвалось";
        if (why.StartsWith("смена кодека") || why.StartsWith("декодеру нужен")) return "картинка переоткрывается";
        return why;
    }

    public virtual void Stop()
    {
        stopped = true;
        Ws w = ws;
        if (w != null) w.Close();
        lock (sleepLk) Monitor.PulseAll(sleepLk);
    }

    /// Зовётся таймером сеанса раз в полсекунды.
    internal void KeepAlive(long now)
    {
        Ws w = ws;
        if (w == null) return;
        if (now - w.LastHeard > DeadMs)
        {
            closeWhy = "нет ответа " + (DeadMs / 1000) + " с";
            w.Close();
            return;
        }
        string st = Stalled(now);
        if (st != null)
        {
            closeWhy = st;
            w.Close();
            return;
        }
        if (now - lastPing >= PingMs)
        {
            lastPing = now;
            try { w.Ping(); } catch (Exception e) { closeWhy = "не ушло: " + e.Message; w.Close(); }
        }
    }

    protected bool Send(string s)
    {
        Ws w = ws;
        if (w == null) return false;
        try { w.SendText(s); return true; }
        catch (Exception e) { closeWhy = "не ушло: " + e.Message; w.Close(); return false; }
    }

    /// Двоичное сообщение — геймпад. Старая программа на компьютере такие
    /// пропускает молча, поэтому спрашивать её версию незачем.
    protected bool SendBin(byte[] b)
    {
        Ws w = ws;
        if (w == null) return false;
        try { w.Send(Ws.BINARY, b); return true; }
        catch (Exception e) { closeWhy = "не ушло: " + e.Message; w.Close(); return false; }
    }
}

interface ISessionListener
{
    /// Связь появилась или пропала (ввод и картинка вместе).
    void OnLinkState(bool up);
    /// Компьютер не принял пропуск — нужен код доступа.
    void OnAuthFailed();
}

/// Сеанс с одним компьютером: адрес(а), пропуск и три канала — картинка, ввод,
/// звук. Каналы живут сами по себе, каждый со своим переподключением; сеанс
/// только держит общий таймер живости и говорит наружу «связь есть / потеряна».
/// Если адресов два (в сети и постоянный) и первый не отвечает, переходим на второй.
sealed class Session
{
    readonly List<Url> urls = new List<Url>();
    volatile int cur;
    public readonly string Token;
    public volatile ISessionListener Listener;
    readonly List<Link> links = new List<Link>();
    Thread timer;
    volatile bool stopped, lastUp;
    internal volatile int UpGeneration; // различаем восстановления связи даже между тиками
    int fails;

    public Session(List<Url> u, string token)
    {
        if (u.Count == 0) throw new ArgumentException("нет адреса");
        urls.AddRange(u);
        Token = token;
    }

    public Url Url { get { return urls[cur % urls.Count]; } }

    public void Add(Link l)
    {
        lock (this)
        {
            links.Add(l);
            if (timer != null) l.Start();
        }
    }

    public void Remove(Link l)
    {
        lock (this) links.Remove(l);
        l.Stop();
        LinkChanged(l);
    }

    public void Start()
    {
        lock (this)
        {
            stopped = false;
            foreach (Link l in links) l.Start();
            if (timer == null)
            {
                timer = new Thread(Tick);
                timer.Name = "ryadom-keepalive";
                timer.IsBackground = true;
                timer.Start();
            }
        }
    }

    public void Stop()
    {
        stopped = true;
        List<Link> copy;
        lock (this) copy = new List<Link>(links);
        foreach (Link l in copy) l.Stop();
    }

    void Tick()
    {
        while (!stopped)
        {
            long now = Clock.Ms;
            List<Link> copy;
            lock (this) copy = new List<Link>(links);
            foreach (Link l in copy) l.KeepAlive(now);
            Thread.Sleep(500);
        }
    }

    internal void LinkChanged(Link changed)
    {
        // Всё под одним замком: каналы меняются каждый в своём потоке, и без него
        // два потока могли разойтись в lastUp — окно осталось бы при «связь есть»,
        // когда её нет (Н-13). Слушатель только ставит дело окну, под замком это можно.
        lock (this)
        {
            if (changed.IsUp) fails = 0;
            bool up = true;
            foreach (Link l in links)
            {
                if (l is AudioLink) continue;   // звук не считается: он бывает выключен
                if (l is MicLink) continue;     // микрофона нет у старой программы на компьютере
                if (!l.IsUp) up = false;
            }
            if (up == lastUp) return;
            if (up) ++UpGeneration;
            lastUp = up;
            ISessionListener li = Listener;
            if (li != null) li.OnLinkState(up);
        }
    }

    /// Не удалось даже открыть канал. Два раза подряд — пробуем другой адрес, если он есть.
    // Две короткие попытки по локальной сети при наличии запасного пути.
    internal int OpenTimeout(Url at, int misses)
    {
        return urls.Count > 1 && !at.Tls && misses < 2 ? 1800 : 6000;
    }

    // Как на телефоне, при частичном сбое запасной адрес пробует только
    // отключившийся канал. Отказ на нём не должен прервать рабочий сеанс.
    Url LiveRoute(Url except)
    {
        foreach (Link link in links)
        {
            if (link is AudioLink || link is MicLink) continue;
            Url at = link.LiveAddress;
            if (at != null && at != except) return at;
        }
        return null;
    }

    internal Url Attempt(Link link, int misses)
    {
        lock (this)
        {
            if (urls.Count > 1 && misses >= 3 && misses % 3 == 0
                && !(link is AudioLink || link is MicLink) && LiveRoute(null) != null)
            {
                int offset = 1 + (misses / 3 - 1) % (urls.Count - 1);
                return urls[(cur + offset) % urls.Count];
            }
            return Url;
        }
    }

    bool PreferLive(Url except)
    {
        Url at = LiveRoute(except);
        if (at == null) return false;
        cur = urls.IndexOf(at);
        fails = 0;
        return true;
    }

    internal void ConnectFailed(Link l, Url attempted)
    {
        if (urls.Count < 2) return;
        lock (this)
        {
            // Старые каналы могли ответить уже после перехода на следующий адрес.
            if (stopped || l.IsStopped || attempted != Url || PreferLive(null)) return;
            if (++fails >= 2)
            {
                fails = 0;
                Url was = Url;
                cur = (cur + 1) % urls.Count;
                Diag.Rare("сеанс адрес", "сеанс: " + was.Short() + " не отвечает — пробую " + Url.Short());
            }
        }
    }

    internal bool AuthFailed(Url at)
    {
        lock (this)
        {
            if (stopped || at != Url || PreferLive(at)) return false;
            ISessionListener li = Listener;
            if (li != null) li.OnAuthFailed();
            return true;
        }
    }

    public bool IsUp { get { return lastUp; } }
}

/// Кадр быстрого видео с канала /wsv?v=h264 (или ?v=h264,av1):
/// [тип][ключевой 0/1][vx][vy][vw][vh][sw][sh] (по 16 бит, старший байт первым),
/// дальше сам кадр. Тип 0xA2 — H.264 в виде Annex B, ключевой кадр несёт перед
/// собой SPS и PPS. Тип 0xA6 — AV1: один temporal unit из OBU с полем размера,
/// первым идёт разделитель, ключевой несёт заголовок последовательности.
/// vx..vh — какой кусок экрана компьютера в кадре, sw×sh — размер всего экрана.
sealed class Frame
{
    public const int Head = 14;
    public bool Key, Av1;
    public int Vx, Vy, Vw, Vh, Sw, Sh;
    public byte[] Buf;
    public int Off, Len;
    public long RecvAt;
    /// Время кадра по часам компьютера (u32, мс) — для плавности; −1 — не прислано.
    public long Ts = -1;

    // Только поток декодера либо владелец очереди до выдачи кадра.
    internal CompressedBuffers Pool;
    internal void KeepBuffer() { Pool = null; }
    internal void ReturnBuffer()
    {
        CompressedBuffers p = Pool;
        if (p == null) return;
        Pool = null;
        byte[] payload = Buf;
        Buf = null;
        p.GiveBack(payload);
    }

    public static Frame Parse(byte[] b) { return ParseSized(b, b == null ? 0 : b.Length); }
    internal static Frame ParseSized(byte[] b, int size)
    {
        if (b == null || size < Head || size > b.Length || (b[0] != 0xA2 && b[0] != 0xA6)) return null;
        Frame f = new Frame();
        f.Key = (b[1] & 1) != 0;
        f.Av1 = b[0] == 0xA6;
        f.Vx = U16(b, 2); f.Vy = U16(b, 4); f.Vw = U16(b, 6); f.Vh = U16(b, 8);
        f.Sw = U16(b, 10); f.Sh = U16(b, 12);
        f.Buf = b; f.Off = Head;
        // Бит 2 — компьютер прислал время кадра (&t=1): u32 LE в 14..17, данные с 18.
        if ((b[1] & 2) != 0 && size >= Head + 4)
        {
            f.Ts = (long)b[14] | ((long)b[15] << 8) | ((long)b[16] << 16) | ((long)b[17] << 24);
            f.Off = Head + 4;
        }
        f.Len = size - f.Off;
        return f;
    }

    public static int U16(byte[] b, int o) { return (b[o] << 8) | b[o + 1]; }
}

/// Запасной путь, когда на компьютере не завёлся кодер: плитки jpeg.
/// [0xA1][колонок][строк][W 16][H 16][n], дальше n раз: [номер][длина 24][jpeg].
/// n = 0 — весь кадр одним jpeg сразу после заголовка.
sealed class Tiles
{
    public int Tc, Tr, W, H, N;
    public int[] Idx, Off, Len;
    public byte[] Buf;

    public static Tiles Parse(byte[] b)
    {
        if (b == null || b.Length < 8 || b[0] != 0xA1) return null;
        Tiles t = new Tiles();
        t.Buf = b; t.Tc = b[1]; t.Tr = b[2]; t.W = Frame.U16(b, 3); t.H = Frame.U16(b, 5); t.N = b[7];
        if (t.N == 0)
        {
            t.Idx = new int[] { -1 }; t.Off = new int[] { 8 }; t.Len = new int[] { b.Length - 8 };
            return t;
        }
        t.Idx = new int[t.N]; t.Off = new int[t.N]; t.Len = new int[t.N];
        int o = 8;
        for (int k = 0; k < t.N; k++)
        {
            if (o + 4 > b.Length) return null;
            t.Idx[k] = b[o];
            int l = (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3];
            o += 4;
            if (o + l > b.Length) return null;
            t.Off[k] = o; t.Len[k] = l;
            o += l;
        }
        return t;
    }

    /// Левый верхний угол плитки в пикселях кадра — так же, как считает страница.
    public int TileX(int i) { return Tc == 0 ? 0 : (int)((long)(i % Tc) * W / Tc); }
    public int TileY(int i) { return Tc == 0 || Tr == 0 ? 0 : (int)((long)(i / Tc) * H / Tr); }
}

interface IVideoSink
{
    /// Кадр для декодера. Декодируем прямо тут — пока декодер занят, подтверждение
    /// не уходит, и компьютер сам придерживает следующие кадры.
    void OnFrame(Frame f);
    void OnTiles(Tiles t);
    void OnVideoOpen();
    void OnVideoFinished();
}

/// Картинка: /wsv?v=h264. Сервер держит в полёте не больше «окна» кадров
/// (2…12) и следующий шлёт только после нашего «a». Поэтому «a» уходит после
/// того, как кадр раскодирован: пока декодер не успевает, сервер сам ждёт,
/// и очередь нигде не копится. Первым приходит ключевой кадр с SPS/PPS.
/// AV1 просим, только если в Windows есть его декодер и он в этом запуске
/// ещё не ломался: компьютер жмёт AV1, лишь когда его умеют все зрители.
sealed class VideoLink : Link
{
    // Время до получения свежего кадра, без чтения пикселей и оценки времени вывода.
    public sealed class FrameTiming
    {
        readonly object gate = new object();
        volatile bool enabled;
        int id, sample = -1, pending = -1;
        long sent = -1, next, at;

        public void Enable(bool on) { lock (gate) { enabled = on; Reset(); } }
        public void Reset() { lock (gate) { sent = -1; next = 0; sample = pending = -1; } }

        public string Ack(int mark, long received, long now)
        {
            if (!enabled) return "a";
            lock (gate)
            {
                if (!enabled) return "a";
                if (mark < 0) { Reset(); return "a"; }
                if (sent >= 0)
                {
                    long dt = received - sent;
                    if (dt > 3000) sent = -1;
                    else if (mark == id && dt >= 0)
                    {
                        sample = pending = (int)dt; at = received; sent = -1;
                    }
                }
                if (sent >= 0 || now < next) return "a";
                id = id % 63 + 1;
                sent = now; next = now + 1500;
                return "a:" + id;
            }
        }

        public int Read(long now, bool diag)
        {
            lock (gate)
            {
                int value = diag ? pending : sample;
                if (diag) pending = -1;
                return now - at <= 5000 ? value : -1;
            }
        }
    }
    public readonly FrameTiming Timing = new FrameTiming();

    readonly IVideoSink sink;
    public long Frames, Keys, Acks, Bytes, TileFrames;
    /// Самая долгая пауза между кадрами (мс) — для записи проверки, сбрасывает она же.
    public volatile int GapMax;
    long lastAt;
    // Сколько кадр пролежал у нас от прихода до «a» — это и есть наша доля в задержке.
    readonly object slk = new object();
    double ackSum, ackMax;
    int ackN;

    CompressedBuffers buffers;
    public VideoLink(Session s, IVideoSink sink) : base(s, "video") { this.sink = sink; }

    // Адрес спрашивается заново при каждом подключении — так после поломки
    // AV1 следующее же переподключение просит только H.264.
    /// Кодек из набора качества: 0 — авто, 1 — AV1, 2 — только H.264.
    public static volatile int Codec;
    public volatile bool AskedAv1;
    // Нехватка производительности у одного зрителя не ломает AV1 для остальных.
    // В новой сессии или при явной смене кодека снова учитываем выбор владельца.
    static readonly object codecGate = new object();
    bool slowAv1;
    public bool AskAv1
    {
        get
        {
            lock (codecGate)
            {
                if (Codec == 2 || (Codec == 0 && slowAv1)) return false;
            }
            return VideoDec.Av1Usable();
        }
    }
    public void ClearPressure() { lock (codecGate) slowAv1 = false; }

    // Выбор режима и решение декодера должны видеть друг друга целиком.
    public static void ApplyCodec(VideoLink v, int codec, bool game)
    {
        lock (codecGate)
        {
            bool reset = Codec != codec || codec != 0 || !game;
            Pacer.Game = game;
            Codec = codec;
            if (v != null && reset) v.ClearPressure();
        }
    }
    public bool PreferH264()
    {
        lock (codecGate)
        {
            if (slowAv1 || !Pacer.Game || Codec != 0 || !AskedAv1) return false;
            slowAv1 = true;
            return true;
        }
    }

    protected override string Path()
    {
        bool a = AskAv1;
        AskedAv1 = a;
        // t=1 — время кадра для плавности; прежний компьютер его не знает.
        return (a ? "/wsv?v=h264,av1" : "/wsv?v=h264") + "&t=1" + ScreenSize();
    }

    // Экран ноутбука в точках — для «Отдельного экрана» на компьютере.
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern IntPtr GetDC(IntPtr h);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern int ReleaseDC(IntPtr h, IntPtr dc);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern int GetDeviceCaps(IntPtr dc, int i);
    static string ScreenSize()
    {
        try
        {
            IntPtr dc = GetDC(IntPtr.Zero);
            int w = GetDeviceCaps(dc, 118), h = GetDeviceCaps(dc, 117);
            ReleaseDC(IntPtr.Zero, dc);
            return w > 0 && h > 0 ? "&sw=" + w + "&sh=" + h : "";
        }
        catch { return ""; }
    }

    // Сторож картинки (П-9). Бывает, что на компьютере отправка кадров умерла, а
    // канал живёт и отвечает на ping: картинка замерла навсегда, ввод работает,
    // плашки нет. Обычно через 20 с без кадров тихо переоткрываем один видеоканал.
    // Раньше — только при подтверждённом росте vseq того же кодера, как на Android.
    // Неподвижный экран при H.264/AV1 сюда не попадает: ffmpeg (ddagrab)
    // повторяет кадр с частотой съёмки. Свёрнутое окно тоже: кадры принимаются и
    // раскодируются всегда. Плитки jpeg — другое дело: на неподвижном экране ПК
    // (всех версий) шлёт их «раз в 10 с» по счёту Sleep(2), а без таймера кодера
    // Sleep(2) длится ~15,6 мс, и на деле плитка приходит раз в ~78 с, сменённые
    // часы на панели задач — раз в 60 с. Поэтому, пока идут плитки, порог не
    // меньше двух минут: иначе после каждой паузы от 20 с ПК зря перезапускал бы
    // кодер и до 5 с ждал опорный кадр, а картинка стояла бы.
    const int StallMs = 20000, StallMaxMs = 120000;
    long frameAt;           // последний кадр, а до первого — открытие канала; 0 — сторож спит
    int openFrames;         // кадров с открытия канала
    volatile int codedRun;  // для ранней проверки нужны 30 кадров кодера подряд
    int stallLimit = StallMs;
    // Последними приходили плитки 0xA1 (а не H.264/AV1). Переживает переоткрытие:
    // ПК без кодера после него снова уйдёт на плитки; сбрасывает его кадр кодера.
    volatile bool tileMode;
    /// Сколько раз сторож переоткрыл канал — окно по нему не пугает плашкой.
    public volatile int Stalls;

    protected override void OnOpen(Ws w)
    {
        openFrames = codedRun = 0;
        // Между двумя разными каналами могло пройти несколько часов.
        // Время переподключения видно отдельно в журнале связи.
        lastAt = 0;
        Interlocked.Exchange(ref frameAt, Clock.Ms);
        Timing.Reset();
        sink.OnVideoOpen();
    }

    protected override void OnClosed() { Timing.Reset(); Interlocked.Exchange(ref frameAt, 0); }

    protected override void OnFinished()
    {
        buffers = null;
        sink.OnVideoFinished();
    }

    // Таймер общий для всех каналов. Он только ставит один запрос в очередь
    // и забирает готовый ответ на следующем тике. Рабочий поток канал не закрывает.
    sealed class ProgressProbe
    {
        public Ws Channel;
        public int Generation;
        public long FrameAt, At, Seq, Gen;
        public bool Legacy;
        public volatile bool Done;

        static long Number(Dictionary<string, object> st, string key)
        {
            object value;
            if (!st.TryGetValue(key, out value)) return -1;
            return value is int ? (int)value : value is long ? (long)value : -1;
        }

        public void Read(Url via, string token, long start)
        {
            try
            {
                Resp r = Http.Get(via, "/stat?brief=1", token, 1500, 16384);
                if (r.Code != 200) return;
                Dictionary<string, object> st = Js.Obj(r.Text());
                At = Clock.Ms;
                if (st == null || At - start > 1500) return;
                Legacy = !st.ContainsKey("vseq");
                Gen = Number(st, "gen");
                if (Gen >= 0 && Number(st, "ec") > 0) Seq = Number(st, "vseq");
            }
            catch { } // Ошибка диагностики не повод прерывать видео.
            finally { Done = true; }
        }
    }

    ProgressProbe pendingProbe, previousProbe;
    Url legacyAddress;
    long nextProbe;

    bool SameStream(Ws w, Url via, long at, int generation)
    {
        return w != null && w == W && via != null && via == LiveAddress && via == Ses.Url
            && Ses.IsUp && generation == Ses.UpGeneration && !tileMode && codedRun >= 30
            && Interlocked.Read(ref frameAt) == at;
    }

    bool EncoderMoving(long now, long at, Ws w, Url via, int generation)
    {
        if (!SameStream(w, via, at, generation) || via == legacyAddress) { previousProbe = null; return false; }
        ProgressProbe p = pendingProbe;
        if (p != null)
        {
            if (!p.Done) return false;
            pendingProbe = null;
            ProgressProbe prev = previousProbe;
            previousProbe = null;
            if (p.Channel == w && p.FrameAt == at && p.Generation == generation && now - p.At <= 1500)
            {
                if (p.Legacy) { legacyAddress = via; return false; }
                if (p.Seq > 0)
                {
                    previousProbe = p;
                    long heard = Interlocked.Read(ref w.LastHeard);
                    if (prev != null && prev.Channel == w && prev.FrameAt == at
                        && prev.Generation == generation && prev.Gen == p.Gen
                        && p.Seq > prev.Seq && p.At - prev.At >= 600 && p.At - prev.At < 3500
                        && now - at >= 3000 && heard > at && now - heard < PingMs + 1000)
                        return true;
                }
            }
        }
        if (now < nextProbe) return false;
        nextProbe = now + 850;
        ProgressProbe probe = new ProgressProbe { Channel = w, FrameAt = at, Generation = generation };
        if (ThreadPool.QueueUserWorkItem(delegate
        {
            if (SameStream(w, via, at, generation) && Clock.Ms - now <= 1500) probe.Read(via, Ses.Token, now);
            else probe.Done = true;
        })) pendingProbe = probe;
        return false;
    }

    protected override string Stalled(long now)
    {
        long at = Interlocked.Read(ref frameAt);
        bool tiles = tileMode;
        int limit = tiles ? Math.Max(stallLimit, StallMaxMs) : stallLimit;
        if (at == 0 || now - at < 2200) return null;
        Ws w = W;
        bool early = now - at < limit;
        if (early)
        {
            Url via = LiveAddress;
            int generation = Ses.UpGeneration;
            if (tiles || !EncoderMoving(now, at, w, via, generation) || !SameStream(w, via, at, generation)) return null;
        }
        // Кадр мог прийти между чтением времени и решением сторожа.
        if (w == null || w != W || Interlocked.CompareExchange(ref frameAt, 0, at) != at) return null;
        if (early) nextProbe = now + 60000;
        previousProbe = null;
        // Кадры шли и встали — это и есть умершая отправка, порог остаётся 20 с.
        // Не пошли и после прошлого переоткрытия — картинке на компьютере, видно,
        // взяться неоткуда (экран блокировки без службы, старая программа на
        // неподвижном экране): ждём вдвое дольше, до двух минут, чтобы не
        // перезапускать там кодер каждые 20 с впустую.
        bool flowed = openFrames >= 30;
        string why = "нет кадров " + (now - at) / 1000 + " с при живом канале";
        if (early) why += ", счётчик кадров на ПК растёт";
        stallLimit = flowed ? StallMs : Math.Min(StallMaxMs, stallLimit * 2);
        Stalls++;
        Diag.Log("картинка: " + why + " (кадров с открытия " + openFrames + (tiles ? ", плитки jpeg" : "")
                 + ") — переоткрываю видеоканал, следующий порог " + (tiles ? Math.Max(stallLimit, StallMaxMs) : stallLimit) / 1000 + " с");
        return why;
    }

    protected override void ReadNext(Ws w)
    {
        bool text;
        int used;
        // У других приёмников (например, самопроверки) массив остаётся у кадра.
        if (buffers == null && sink is Pacer) buffers = new CompressedBuffers();
        byte[] b = w.ReadPacket(out text, buffers, out used);
        AcceptPacket(w, text, b, used);
    }

    protected override void OnMessage(Ws w, bool text, byte[] b) { AcceptPacket(w, text, b, 0); }

    void AcceptPacket(Ws w, bool text, byte[] b, int used)
    {
        if (text) return;
        double t0 = Clock.MsF;
        int mark = -1;
        int size = used > 0 ? used : b.Length;
        Bytes += size;
        if (size > 0 && (b[0] == 0xA2 || b[0] == 0xA6))
        {
            Frame f = Frame.ParseSized(b, size);
            if (f != null)
            {
                if (used > 0) f.Pool = buffers;
                mark = b[1] >> 2;
                f.RecvAt = Clock.Ms;
                if (f.Key) Keys++;
                Frames++;
                if (lastAt > 0 && f.RecvAt - lastAt > GapMax) GapMax = (int)(f.RecvAt - lastAt);
                lastAt = f.RecvAt;
                FrameCame(false);
                sink.OnFrame(f);
            }
        }
        else if (b.Length > 0 && b[0] == 0xA1)
        {
            Tiles t = Tiles.Parse(b);
            if (t != null) { Frames++; TileFrames++; FrameCame(true); sink.OnTiles(t); }
        }
        // Подтверждаем КАЖДОЕ сообщение, даже пропущенное: без «a» сервер
        // считает кадр в полёте и после окна перестаёт слать совсем.
        w.SendText(Timing.Ack(mark, (long)t0, Clock.Ms));
        Acks++;
        double dt = Clock.MsF - t0;
        lock (slk) { ackSum += dt; ackN++; if (dt > ackMax) ackMax = dt; }
    }

    void FrameCame(bool tile)
    {
        Interlocked.Exchange(ref frameAt, Clock.Ms);
        if (tile) codedRun = 0;
        else if (codedRun < 30) ++codedRun;
        if (tile != tileMode)
        {
            tileMode = tile;
            Diag.Log(tile ? "картинка: пошли плитки jpeg — сторож ждёт кадров до " + StallMaxMs / 1000 + " с"
                          : "картинка: пошли кадры кодера — сторож снова по порогу " + stallLimit / 1000 + " с");
        }
        ++openFrames;
        // Поток кодера пошёл по-настоящему — порог сторожа снова 20 с. По плиткам
        // не сбрасываем: их на неподвижном экране и так ждём до двух минут.
        if (!tile && openFrames >= 30) stallLimit = StallMs;
    }

    /// Средняя и наибольшая задержка подтверждения с прошлого вызова.
    public void TakeAck(out double avg, out double max, out int n)
    {
        lock (slk)
        {
            n = ackN; avg = ackN > 0 ? ackSum / ackN : 0; max = ackMax;
            ackSum = 0; ackMax = 0; ackN = 0;
        }
    }
}

/// Курсор компьютера для режима «Захват мыши». Настоящее место приходит по каналу
/// ввода («p x y ширина высота номер») с опозданием на всю дорогу. У каждого
/// нашего сдвига есть номер; компьютер возвращает номер последнего учтённого,
/// и к пришедшему месту прибавляем только ещё не учтённые сдвиги. Остаток
/// расхождения догоняем плавно — ровно как на странице программы.
sealed class RCursor
{
    double curX, curY, tgtX, tgtY;
    int scrW, scrH;
    bool tiles, known;
    double dx, dy;
    int mseq;
    readonly LinkedList<int[]> pend = new LinkedList<int[]>();
    readonly object lk = new object();

    public int ScrW { get { lock (lk) return scrW; } }
    public int ScrH { get { lock (lk) return scrH; } }
    public double X { get { lock (lk) return curX; } }
    public double Y { get { lock (lk) return curY; } }
    public bool Known { get { lock (lk) return known; } }
    public int Seq { get { lock (lk) return mseq; } }
    public int Pending { get { lock (lk) return pend.Count; } }

    /// В запасном режиме (плитки jpeg) система координат — размер картинки.
    public void SetScreen(int w, int h, bool tilesMode)
    {
        lock (lk)
        {
            if (w <= 0 || h <= 0) return;
            if (scrW > 0 && (w != scrW || h != scrH))
            {
                curX = curX * w / scrW; curY = curY * h / scrH;
                tgtX = tgtX * w / scrW; tgtY = tgtY * h / scrH;
            }
            scrW = w; scrH = h; tiles = tilesMode;
        }
    }

    /// Ответ компьютера: где курсор и какой наш сдвиг последним учтён (s < 0 — номера нет).
    public void OnServer(double x, double y, int w, int h, int s)
    {
        lock (lk)
        {
            if (w > 0)
            {
                if (scrW == 0 || !tiles) { scrW = w; scrH = h; }
                else { x = x * scrW / w; y = y * scrH / h; }
            }
            double nx = x, ny = y;
            if (s >= 0)
            {
                while (pend.Count > 0 && pend.First.Value[0] - s <= 0) pend.RemoveFirst();
                foreach (int[] p in pend) { nx += p[1]; ny += p[2]; }
                nx += dx; ny += dy;
            }
            else pend.Clear();
            tgtX = Clamp(nx, scrW); tgtY = Clamp(ny, scrH);
            if (!known) { curX = tgtX; curY = tgtY; known = true; }
            // Чужая рука: стрелку сдвинул не этот ноутбук (мышь самого компьютера, геймпад,
            // другое устройство). 400 мс — запас на дорогу: пока наши собственные места ещё
            // в пути, ответ компьютера отстаёт от них и чужим не считается.
            srvX = Clamp(x, scrW); srvY = Clamp(y, scrH);
            if (Clock.Ms - ownAt > 400)
            {
                bool same = ownNx >= 0 && Math.Abs(x - ownNx * scrW) <= 3 && Math.Abs(y - ownNy * scrH) <= 3;
                if (!same) foreign = true;
            }
        }
    }

    // Обычный режим (без захвата): стрелку компьютера не рисуем, пока её водит мышь
    // ноутбука — над картинкой стоит его настоящая стрелка. Его жалоба 11.11.2026: лёг с
    // ноутбуком, взял мышь, подключённую к компьютеру, — стрелки на картинке нет
    // (в поток она не попадает: draw_mouse=0). Поэтому стрелку, сдвинутую не нами,
    // рисуем сами — до первого движения мыши ноутбука.
    double srvX, srvY, ownNx = -1, ownNy;
    long ownAt;
    bool foreign;
    public bool Foreign { get { lock (lk) return foreign && known; } }
    public double SrvX { get { lock (lk) return srvX; } }
    public double SrvY { get { lock (lk) return srvY; } }
    /// Ноутбук сам поставил мышь в точку (0…1 от экрана) — стрелка снова наша.
    public void Own(double nx, double ny)
    {
        lock (lk) { ownNx = nx; ownNy = ny; ownAt = Clock.Ms; foreign = false; }
    }
    /// Вышли из захвата: в нём стрелку водили мы, хоть и сдвигами, а не местом.
    public void NotForeign() { lock (lk) { foreign = false; ownAt = Clock.Ms; } }

    static double Clamp(double v, int max)
    {
        if (max <= 0) return v;
        return Math.Max(0, Math.Min(max - 1, v));
    }

    /// Сдвиг мыши в захвате: курсор идёт сразу, сдвиг копится до отправки.
    public void Move(double mx, double my)
    {
        lock (lk)
        {
            dx += mx; dy += my;
            if (scrW <= 0) return;
            tgtX = Clamp(tgtX + mx, scrW); tgtY = Clamp(tgtY + my, scrH);
            curX = tgtX; curY = tgtY;
        }
    }

    /// Мышь поставлена в точку (обычный режим) — курсор там же.
    public void SetAbs(double x, double y)
    {
        lock (lk)
        {
            tgtX = curX = Clamp(x, scrW);
            tgtY = curY = Clamp(y, scrH);
            known = true;
        }
    }

    /// Раз в 12 мс: целые пиксели накопителя уходят командой с номером,
    /// дробный остаток остаётся — иначе округление копится и наш курсор
    /// медленно уползает от настоящего.
    public string TakeMove()
    {
        lock (lk)
        {
            if (dx == 0 && dy == 0) return null;
            long sx = (long)Math.Round(dx), sy = (long)Math.Round(dy);
            if (sx == 0 && sy == 0) return null;
            dx -= sx; dy -= sy;
            mseq++;
            pend.AddLast(new int[] { mseq, (int)sx, (int)sy });
            if (pend.Count > 240) pend.RemoveFirst();
            return "c=m&x=" + sx + "&y=" + sy + "&s=" + mseq;
        }
    }

    /// Плавно догнать цель. true — ещё едем, нужен следующий кадр.
    public bool Step(double dtMs)
    {
        lock (lk)
        {
            double ex = tgtX - curX, ey = tgtY - curY;
            if (Math.Abs(ex) < 0.4 && Math.Abs(ey) < 0.4) { curX = tgtX; curY = tgtY; return false; }
            double k = 1 - Math.Exp(-Math.Min(64, dtMs) / 45.0);
            curX += ex * k; curY += ey * k;
            return true;
        }
    }

    /// Разрыв связи: старые номера больше ничего не значат.
    public void ResetSeq()
    {
        lock (lk) { pend.Clear(); dx = 0; dy = 0; }
    }
}

/// Ввод: /ws, текстовые команды в виде строки запроса («c=k&b=l»). В одном
/// сообщении можно слать несколько команд через перевод строки. Сдвиги мыши и
/// место указателя копятся и уходят раз в 12 мс; компьютер присылает
/// «p x y ширина высота номер» и раз в секунду ping — на него Ws сам отвечает.
sealed class InputLink : Link
{
    public readonly RCursor Cursor = new RCursor();
    /// Сдвиги мыши — с меткой «сглаживай» (sm=1). Ставит окно: только в захвате мыши
    /// и при включённой «Плавной мыши»; вне захвата курсор сверяется, и сглаживать нельзя.
    public volatile bool Smooth;
    /// Предел одного сообщения с запасом: компьютер рвёт канал на сообщении длиннее 16384 байт.
    const int MaxMsg = 12000;
    readonly Queue<string> q = new Queue<string>();
    readonly object qlk = new object();
    readonly AutoResetEvent qev = new AutoResetEvent(false);
    string abs;
    Thread writer;
    // Что компьютер сейчас считает зажатым: на каждую нажатую клавишу и кнопку —
    // готовая команда её отпустить. Отпускание, отданное без связи, отсюда не
    // уходит и посылается первым делом после подъёма канала. Иначе обрыв посреди
    // нажатия оставлял на компьютере бегущего персонажа и залипший Shift (П-2).
    readonly HashSet<string> pressed = new HashSet<string>();
    // Отпускания, отданные в сеть недавно, и когда. Мёртвый канал замечаем только
    // через 10 с тишины, и всё, что ушло в него за это время, могло не дойти, —
    // такие при обрыве повторяем.
    readonly Dictionary<string, long> relSent = new Dictionary<string, long>();
    const int RelLostMs = 15000;
    // Клавиша-маска: ничего не делает, но Alt или Win, отпущенные после неё, не
    // открывают на компьютере меню программы и «Пуск» (так делают RDP и Parsec).
    const string MaskDown = "c=kd&k=255", MaskUp = "c=ku&k=255";
    public long Sent, CursorMsgs;
    public volatile int LastSeqEcho = -1;
    /// Курсор на компьютере спрятан (игра от первого лица) и с какого момента.
    /// HasVis — компьютер вообще присылает это (старые программы — нет).
    public volatile bool RemoteHidden, HasVis;
    public long HiddenSince;
    public event Action CursorMoved;
    // Геймпад: состояние ждёт отправки в одной ячейке, а не в очереди. Пока
    // сеть занята, новое затирает старое — уходит только свежее, и стик не
    // «догоняет» сам себя после заминки. padLast — что держим сейчас: после
    // переподключения компьютер его не знает, и зажатый стик надо прислать снова.
    byte[] padNext, padLast;
    bool padToggle;
    public long PadSent;
    /// Компьютер просит вибрацию: сильный и слабый мотор, 0…255. Поток канала.
    public event Action<int, int> Rumble;
    /// Компьютер сменил режим геймпада: 0 — мышь, 1 — игра; почему: 0 — сам, 1 — по просьбе. Поток канала.
    public event Action<int, int> PadMode;

    public InputLink(Session s) : base(s, "input") { }

    protected override string Path() { return "/ws"; }

    public override void Start()
    {
        base.Start();
        lock (this)
        {
            if (writer != null) return;
            writer = new Thread(WriteLoop);
            writer.Name = "ryadom-input-send";
            writer.IsBackground = true;
            writer.Start();
        }
    }

    protected override void OnOpen(Ws w)
    {
        Cursor.ResetSeq();
        int n;
        lock (qlk)
        {
            KeepReleases();
            q.Clear(); abs = null;
            // «Отпустить всё»: что было зажато до обрыва — первым делом. Компьютер
            // мог не заметить обрыва и держать это до сих пор.
            n = pressed.Count;
            QueueReleases();
            padToggle = false;
            padNext = padLast != null && !Pad.IsNeutral(padLast) ? padLast : null;
        }
        qev.Set();
        if (n > 0) Diag.Log("ввод: канал поднялся, отпускаю зажатое до обрыва: " + n);
    }

    protected override void OnClosed()
    {
        int n;
        lock (qlk)
        {
            KeepReleases();
            long now = Clock.Ms;
            foreach (KeyValuePair<string, long> kv in relSent)
                if (now - kv.Value < RelLostMs) pressed.Add(kv.Key);
            relSent.Clear();
            q.Clear(); padNext = null; padToggle = false;
            n = pressed.Count;
        }
        // Что курсор спрятан, знали от прошлого соединения. Без связи этого не
        // знаем — иначе автозахват мыши держался бы весь обрыв (Н-14).
        RemoteHidden = false;
        HasVis = false;
        if (n > 0) Diag.Log("ввод: канал закрылся, отпущу после подъёма: " + n);
    }

    /// Команда, которая отпустит то, что зажимает c; null — c ничего не зажимает.
    static string ReleaseOf(string c)
    {
        if (c.StartsWith("c=kd&k=")) return "c=ku&k=" + c.Substring(7);
        if (c.StartsWith("c=d&b=")) return "c=u&b=" + c.Substring(6);
        return null;
    }

    static bool IsRelease(string c) { return c.StartsWith("c=ku&k=") || c.StartsWith("c=u&b="); }

    /// Отпускания, которые так и не ушли из очереди, — назад в зажатое. Под qlk.
    void KeepReleases()
    {
        foreach (string c in q) if (IsRelease(c) && c != MaskUp) pressed.Add(c);
    }

    /// Поставить в очередь отпускание всего зажатого. Под qlk.
    void QueueReleases()
    {
        if (pressed.Count == 0) return;
        foreach (string r in pressed)
            if (r == "c=ku&k=18" || r == "c=ku&k=164" || r == "c=ku&k=165" || r == "c=ku&k=91" || r == "c=ku&k=92")
            {
                q.Enqueue(MaskDown);
                q.Enqueue(MaskUp);
                break;
            }
        foreach (string r in pressed) q.Enqueue(r);
        pressed.Clear();
    }

    /// Отпустить на компьютере всё, что он считает зажатым. Без связи — сразу
    /// после её подъёма.
    public void ReleaseAll()
    {
        lock (qlk)
        {
            if (!IsUp) return;
            QueueReleases();
        }
        qev.Set();
    }

    protected override void OnMessage(Ws w, bool text, byte[] data)
    {
        if (!text) { OnBinary(data); return; }
        string s = Encoding.UTF8.GetString(data);
        if (!s.StartsWith("p ")) return;
        string[] a = s.Split(' ');
        if (a.Length < 5) return;
        double x, y;
        int sw, sh, sq = -1;
        if (!double.TryParse(a[1], NumberStyles.Float, Fmt.Inv, out x) || !double.TryParse(a[2], NumberStyles.Float, Fmt.Inv, out y)
            || !int.TryParse(a[3], out sw) || !int.TryParse(a[4], out sh)) return;
        if (a.Length > 5 && !int.TryParse(a[5], out sq)) sq = -1;
        int vis;
        if (a.Length > 6 && int.TryParse(a[6], out vis))
        {
            bool hid = vis == 0;
            if (hid != RemoteHidden || !HasVis) { RemoteHidden = hid; HiddenSince = Clock.Ms; }
            HasVis = true;
        }
        Cursor.OnServer(x, y, sw, sh, sq);
        CursorMsgs++;
        LastSeqEcho = sq;
        Action h = CursorMoved;
        if (h != null) h();
    }

    /// Двоичное от компьютера — только про геймпад: [0xB1][сильный][слабый] —
    /// вибрация, [0xB2][режим][почему] — режим сменился.
    void OnBinary(byte[] d)
    {
        if (d.Length < 3) return;
        Action<int, int> h = d[0] == 0xB1 ? Rumble : d[0] == 0xB2 ? PadMode : null;
        if (h != null) h(d[1], d[2]);
    }

    /// Новое состояние геймпада (поток геймпада). Без связи только запоминается.
    public void PadState(byte[] f)
    {
        lock (qlk)
        {
            padLast = f;
            if (IsUp) padNext = f;
        }
        qev.Set();
    }

    /// Просьба переключить геймпад между режимом игры и режимом мыши.
    public void PadToggle()
    {
        if (!IsUp) return;
        lock (qlk) padToggle = true;
        qev.Set();
    }

    /// Команда ввода. Нажатие без связи теряется: слать клик через секунду после
    /// нажатия хуже. Отпускание — нет: зажатое остаётся в pressed и отпустится,
    /// как только канал поднимется.
    public void Cmd(string c)
    {
        lock (qlk)
        {
            if (!IsUp) return;
            string rel = ReleaseOf(c);
            bool isRel = rel == null && IsRelease(c);
            // Полная очередь — сеть стоит; нажатие можно потерять, отпускание нельзя.
            if (q.Count >= 512 && !isRel) return;
            if (rel != null) pressed.Add(rel);
            else if (isRel) pressed.Remove(c);
            q.Enqueue(c);
        }
        qev.Set();
    }

    /// Место указателя (0…1 от всего экрана). Уходит не чаще раза в 12 мс —
    /// мышь присылает сотни событий в секунду, и слать столько же по сети незачем.
    public void Abs(double nx, double ny)
    {
        if (!IsUp) return;
        Cursor.Own(nx, ny);
        lock (qlk) abs = "c=a&x=" + Fmt.F5(nx) + "&y=" + Fmt.F5(ny);
    }

    void WriteLoop()
    {
        StringBuilder b = new StringBuilder();
        while (!IsStopped)
        {
            qev.WaitOne(12);
            // Геймпад — первым: ему задержка заметнее всего, а с мышью и
            // клавишами он не связан порядком.
            byte[] pf;
            bool tg;
            lock (qlk) { pf = padNext; padNext = null; tg = padToggle; padToggle = false; }
            if (pf != null && SendBin(pf)) PadSent++;
            if (tg) SendBin(new byte[] { 0xB3, 1 });
            b.Length = 0;
            // Сначала место и накопленный сдвиг: они были раньше, чем команды после них.
            lock (qlk)
            {
                if (abs != null) { b.Append(abs); abs = null; }
            }
            string mv = Cursor.TakeMove();
            if (mv != null && Smooth) mv += "&sm=1";
            if (mv != null) { if (b.Length > 0) b.Append('\n'); b.Append(mv); }
            lock (qlk)
            {
                while (q.Count > 0 && b.Length + 1 + q.Peek().Length <= MaxMsg)
                {
                    if (b.Length > 0) b.Append('\n');
                    b.Append(q.Dequeue());
                }
                if (q.Count > 0) qev.Set();
            }
            if (b.Length == 0) continue;
            string msg = b.ToString();
            bool ok = Send(msg);
            if (ok) Sent++;
            if (msg.IndexOf("c=ku&", StringComparison.Ordinal) >= 0 || msg.IndexOf("c=u&", StringComparison.Ordinal) >= 0)
                SentReleases(msg, ok);
        }
    }

    /// Отпускания из ушедшего сообщения: дошли — запомнить когда (вдруг канал уже
    /// мёртв), не ушли — вернуть в зажатое.
    void SentReleases(string msg, bool ok)
    {
        long now = Clock.Ms;
        lock (qlk)
        {
            foreach (string c in msg.Split('\n'))
            {
                if (!IsRelease(c) || c == MaskUp) continue;
                if (ok) relSent[c] = now; else pressed.Add(c);
            }
        }
    }

    public override void Stop()
    {
        base.Stop();
        qev.Set();
    }
}

/// Геймпад ноутбука (XInput: Xbox и всё, что им притворяется). Свой поток раз в
/// 4 мс читает первый подключённый и отдаёт наружу кадр
/// [0xB0][1][кнопки u16][LT][RT][LX][LY][RX][RY] — ровно XINPUT_GAMEPAD, так
/// компьютер подставит его своему виртуальному геймпаду без пересчёта.
/// Только пока окно просмотра впереди: ушёл в другое окно — игра на компьютере
/// не должна ловить задетый стик. Уходя (окно сзади, геймпад пропал, просмотр
/// закрыт), шлём один кадр «всё отпущено» и глушим вибрацию — иначе персонаж
/// бежал бы дальше, а геймпад в руке гудел.
sealed class Pad
{
    [StructLayout(LayoutKind.Sequential)] struct XState { public uint Packet; public ushort Buttons; public byte LT, RT; public short LX, LY, RX, RY; }
    [StructLayout(LayoutKind.Sequential)] struct XVib { public ushort L, R; }
    // xinput1_4 — в Windows 8 и новее; xinput9_1_0 — запасная, есть и в старых.
    [DllImport("xinput1_4.dll", EntryPoint = "XInputGetState")] static extern int Get14(int i, out XState s);
    [DllImport("xinput1_4.dll", EntryPoint = "XInputSetState")] static extern int Set14(int i, ref XVib v);
    [DllImport("xinput9_1_0.dll", EntryPoint = "XInputGetState")] static extern int Get91(int i, out XState s);
    [DllImport("xinput9_1_0.dll", EntryPoint = "XInputSetState")] static extern int Set91(int i, ref XVib v);
    [DllImport("winmm.dll")] static extern int timeBeginPeriod(int ms);
    [DllImport("winmm.dll")] static extern int timeEndPeriod(int ms);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();

    /// «Всё отпущено»: заголовок и нули.
    public static readonly byte[] Neutral = { 0xB0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 };
    // Какая библиотека отвечает: 0 — ещё не пробовали, 1 — xinput1_4, 2 — xinput9_1_0, -1 — никакой.
    static volatile int lib;

    readonly Action<byte[]> sink;
    readonly object vlk = new object();
    Thread th;
    volatile bool stop;
    volatile int idx = -1;
    bool vibOn;
    /// Окно просмотра активно (ставит окно по Activated/Deactivated).
    public volatile bool Active;
    /// Его окно: ещё и сверяемся, что впереди именно оно.
    public IntPtr Hwnd;
    /// Компьютер хоть раз просил вибрацию — для статистики.
    public volatile bool Rumbled;
    /// Геймпад нашёлся или пропал. Зовётся из потока геймпада.
    public event Action<bool> Connected;

    public Pad(Action<byte[]> sink) { this.sink = sink; }

    public bool IsConnected { get { return idx >= 0; } }

    public static bool IsNeutral(byte[] f)
    {
        for (int i = 2; i < f.Length; i++) if (f[i] != 0) return false;
        return true;
    }

    public void Start()
    {
        th = new Thread(Loop);
        th.Name = "ryadom-pad";
        th.IsBackground = true;
        th.Priority = ThreadPriority.AboveNormal;
        th.Start();
    }

    /// Закрыть: поток сам пошлёт «всё отпущено» и заглушит вибрацию. Ждём его,
    /// чтобы последний кадр ушёл раньше, чем рвётся сеанс.
    public void Stop()
    {
        stop = true;
        Thread t = th;
        if (t != null) t.Join(300);
    }

    static int GetState(int i, out XState s)
    {
        s = new XState();
        int l = lib;
        try
        {
            if (l == 1) return Get14(i, out s);
            if (l == 2) return Get91(i, out s);
            if (l < 0) return 1167;
        }
        catch (Exception) { return 1167; }
        // Первый раз — какая из двух есть.
        try { int r = Get14(i, out s); lib = 1; return r; }
        catch (DllNotFoundException) { }
        catch (EntryPointNotFoundException) { }
        try { int r = Get91(i, out s); lib = 2; return r; }
        catch (DllNotFoundException) { }
        catch (EntryPointNotFoundException) { }
        lib = -1;
        return 1167;   // ERROR_DEVICE_NOT_CONNECTED
    }

    static void SetState(int i, int l, int r)
    {
        XVib v = new XVib();
        v.L = (ushort)l; v.R = (ushort)r;
        try
        {
            if (lib == 1) Set14(i, ref v);
            else if (lib == 2) Set91(i, ref v);
        }
        catch (Exception) { }
    }

    /// Вибрация от компьютера: 0…255 растягиваем на 0…65535. Левый мотор у
    /// XInput — тяжёлый низкий, правый — лёгкий высокий. Окно сзади — не гудим.
    public void Rumble(int large, int small)
    {
        lock (vlk)
        {
            int i = idx;
            if (i < 0 || stop || !Active) return;
            Rumbled = true;
            SetState(i, large * 257, small * 257);
            vibOn = large > 0 || small > 0;
        }
    }

    void Quiet()
    {
        lock (vlk)
        {
            int i = idx;
            if (vibOn && i >= 0) SetState(i, 0, 0);
            vibOn = false;
        }
    }

    void Fire(bool on)
    {
        Action<bool> h = Connected;
        if (h != null) try { h(on); } catch { }
    }

    static byte[] Frame(XState s)
    {
        byte[] f = new byte[14];
        f[0] = 0xB0; f[1] = 1;
        f[2] = (byte)s.Buttons; f[3] = (byte)(s.Buttons >> 8);
        f[4] = s.LT; f[5] = s.RT;
        Put(f, 6, s.LX); Put(f, 8, s.LY); Put(f, 10, s.RX); Put(f, 12, s.RY);
        return f;
    }

    static void Put(byte[] f, int o, short v) { f[o] = (byte)v; f[o + 1] = (byte)(v >> 8); }

    static bool Same(byte[] a, byte[] b)
    {
        for (int i = 0; i < 14; i++) if (a[i] != b[i]) return false;
        return true;
    }

    void Loop()
    {
        byte[] sent = Neutral;
        bool live = false;     // шлём настоящее состояние, а не «всё отпущено»
        bool fine = false;     // таймер Windows ужат до 1 мс
        long nextScan = 0;
        try
        {
            while (!stop)
            {
                int i = idx;
                if (i < 0)
                {
                    // Опрос пустых гнёзд у XInput дорогой — ищем раз в секунду.
                    if (Clock.Ms >= nextScan)
                    {
                        nextScan = Clock.Ms + 1000;
                        XState probe;
                        for (int k = 0; k < 4 && i < 0; k++) if (GetState(k, out probe) == 0) i = k;
                        if (i >= 0) { idx = i; Fire(true); }
                    }
                    if (i < 0)
                    {
                        Fine(ref fine, false);
                        Thread.Sleep(100);
                        continue;
                    }
                }
                XState s;
                if (GetState(i, out s) != 0)
                {
                    Quiet();
                    idx = -1;
                    nextScan = 0;
                    if (live) { live = false; sent = Neutral; sink(Neutral); }
                    Fire(false);
                    continue;
                }
                bool act = Active && (Hwnd == IntPtr.Zero || GetForegroundWindow() == Hwnd);
                if (act)
                {
                    byte[] f = Frame(s);
                    if (!live || !Same(f, sent)) { sent = f; sink(f); }
                    live = true;
                }
                else
                {
                    if (live) { live = false; sent = Neutral; sink(Neutral); }
                    Quiet();
                }
                // Sleep(4) без ужатого таймера спит все 15,6 мс. Ужимаем, только
                // пока геймпадом играют, — иначе ноутбук зря не спит между тиками.
                Fine(ref fine, act);
                Thread.Sleep(act ? 4 : 50);
            }
        }
        finally
        {
            if (live) sink(Neutral);
            Quiet();
            Fine(ref fine, false);
        }
    }

    static void Fine(ref bool on, bool want)
    {
        if (on == want) return;
        try { if (want) timeBeginPeriod(1); else timeEndPeriod(1); } catch { }
        on = want;
    }
}

interface IAudioSink
{
    void OnConfig(int rate, int channels);
    void OnOpus(long tsMs, byte[] b, int off, int len);
    void OnOff();
    void OnAudioFinished();
}

/// Звук: /wsa. Первым приходит [0xA4][частота u32 LE][каналы u8], дальше пакеты
/// Opus по 20 мс: [0xA3][время мс u32 LE][пакет]. Текст «off» — звук на
/// компьютере выключен: канал закрывается, и стучаться снова незачем.
sealed class AudioLink : Link
{
    readonly IAudioSink sink;
    public long Packets, Bytes;
    public volatile int Rate, Channels;
    public volatile bool Off;

    public AudioLink(Session s, IAudioSink sink) : base(s, "audio") { this.sink = sink; }

    protected override string Path() { return "/wsa"; }

    protected override void OnFinished() { sink.OnAudioFinished(); }

    protected override void OnMessage(Ws w, bool text, byte[] b)
    {
        if (text)
        {
            if (Encoding.UTF8.GetString(b) == "off") { Off = true; NoRetry(); sink.OnOff(); }
            return;
        }
        if (b.Length >= 6 && b[0] == 0xA4)
        {
            Rate = b[1] | (b[2] << 8) | (b[3] << 16) | (b[4] << 24);
            Channels = b[5];
            sink.OnConfig(Rate, Channels);
            return;
        }
        if (b.Length < 6 || b[0] != 0xA3) return;
        Packets++;
        Bytes += b.Length;
        long ts = (long)b[1] | ((long)b[2] << 8) | ((long)b[3] << 16) | ((long)b[4] << 24);
        sink.OnOpus(ts, b, 5, b.Length - 5);
    }
}

/// Микрофон ноутбука → компьютер: /wsm (docs\mikrofon.md). Первым уходит
/// заголовок [0xA7][2 = PCM s16le][16000 u32 LE][1 канал], дальше, пока микрофон
/// включён, — пакеты по 20 мс [0xA8][время мс u32 LE][640 байт]. Слова «on» и
/// «off» — наши, «ok», «nocable» и «taken» — ответы компьютера. Пока выключено,
/// канал просто живёт: включение не ждёт рукопожатия и первый слог не теряется.
/// Отправка — своим потоком с очередью на 200 мс: встала сеть — поток захвата
/// не должен ждать сокет, а голос полусекундной давности уже никому не нужен.
sealed class MicLink : Link
{
    public const int Rate = 16000;
    const int MaxQueue = 10;
    // string — слово, byte[] — пакет голоса; в одной очереди, чтобы «off» ушёл
    // после хвоста фразы, а не обогнал его.
    readonly Queue<object> q = new Queue<object>();
    readonly object qlk = new object();
    readonly AutoResetEvent qev = new AutoResetEvent(false);
    Thread writer;
    volatile bool on, hdr, done;
    /// Ok — компьютер подтвердил, что голос идёт в виртуальный микрофон.
    /// Old — на /wsm компьютер ответил 404: программа там старая, микрофона не знает.
    public volatile bool Ok, Old;
    public long Packets, Drops;
    /// Ответ компьютера («ok», «nocable», «taken») или «lost» — канал оборвался,
    /// пока микрофон был включён. Зовётся в потоке канала.
    public event Action<string> Reply;

    public MicLink(Session s) : base(s, "mic") { }

    protected override string Path() { return "/wsm"; }

    public bool IsOn { get { return on; } }

    public override void Start()
    {
        base.Start();
        lock (this)
        {
            if (writer != null) return;
            writer = new Thread(WriteLoop);
            writer.Name = "ryadom-mic-send";
            writer.IsBackground = true;
            writer.Start();
        }
    }

    protected override void OnOpen(Ws w)
    {
        byte[] h = { 0xA7, 2, unchecked((byte)Rate), (byte)(Rate >> 8), (byte)(Rate >> 16), (byte)(Rate >> 24), 1 };
        lock (qlk)
        {
            // Заголовок — строго первым: до него компьютер не знает, что за пакеты.
            w.Send(Ws.BINARY, h);
            hdr = true;
            if (on) q.Enqueue("on");
        }
        qev.Set();
    }

    protected override bool OpenFailed(Exception e)
    {
        if (e.Message == "компьютер ответил 404") { Old = true; NoRetry(); }
        return false;
    }

    protected override void OnClosed()
    {
        bool was;
        lock (qlk) { hdr = false; q.Clear(); was = on; on = false; Ok = false; }
        if (was) Fire("lost");
    }

    protected override void OnFinished() { done = true; qev.Set(); }

    protected override void OnMessage(Ws w, bool text, byte[] b)
    {
        if (!text) return;
        string s = Encoding.UTF8.GetString(b).Trim();
        if (s == "ok") { if (on) Ok = true; }
        else if (s == "nocable" || s == "taken")
        {
            // Компьютер нас уже выключил сам — «off» в ответ не нужен.
            lock (qlk) { on = false; Ok = false; q.Clear(); }
        }
        else return;
        Fire(s);
    }

    void Fire(string s)
    {
        Action<string> h = Reply;
        if (h != null) h(s);
    }

    public void On()
    {
        lock (qlk)
        {
            if (on) return;
            on = true; Ok = false;
            if (hdr) q.Enqueue("on");   // канала ещё нет — «on» уйдёт из OnOpen
        }
        qev.Set();
    }

    public void Off()
    {
        lock (qlk)
        {
            if (!on) return;
            on = false; Ok = false;
            if (hdr) q.Enqueue("off");
        }
        qev.Set();
    }

    /// Готовый пакет от захвата. Очередь полна — выкидываем самый старый: лучше
    /// потерять 20 мс, чем копить отставание голоса от губ.
    public void Push(byte[] pkt)
    {
        lock (qlk)
        {
            if (!on || !hdr) return;
            if (q.Count >= MaxQueue && q.Peek() is byte[]) { q.Dequeue(); Drops++; }
            q.Enqueue(pkt);
        }
        qev.Set();
    }

    void WriteLoop()
    {
        while (!IsStopped && !done)
        {
            qev.WaitOne(200);
            for (;;)
            {
                object o;
                lock (qlk)
                {
                    if (!hdr || q.Count == 0) break;
                    o = q.Dequeue();
                }
                string s = o as string;
                if (s != null) { Send(s); continue; }
                Ws w = W;
                if (w == null) break;
                try { w.Send(Ws.BINARY, (byte[])o); Packets++; }
                catch { w.Close(); break; }
            }
        }
    }

    public override void Stop()
    {
        base.Stop();
        qev.Set();
    }
}

/// Найденный в сети компьютер.
sealed class Found
{
    public string Ip, Name, Home;
    public int Port, Ver;
    public long At;
    /// Ответ новой программы на компьютере: в нём есть подпись (пусть и не нашим
    /// пропуском). Прежняя подписи не даёт вовсе.
    public bool Sig;
    /// Пропуска, которыми подпись сошлась: этот компьютер их знает — он и есть
    /// тот сохранённый (docs\poisk.md). SigAt — когда сошлась последний раз.
    public List<string> Signed = new List<string>();
    public long SigAt;
    /// Адрес в домашней сети: «http://192.168.1.5:8787».
    public string Lan { get { return "http://" + Ip + ":" + Port; } }
}

/// Поиск компьютеров в домашней сети: раз в 2 с шлём широковещательно на порт
/// 8788 текст «RYADOM?», программа отвечает с того же IP строкой JSON
/// {"name":"…","port":8787,"home":"https://…","ver":1}. Новая программа на
/// компьютере отвечает и на «RYADOM? n=… k=…» — тем же JSON с подписью числа n
/// нашим пропуском (docs\poisk.md). Шлём оба: прежняя второго запроса не знает.
sealed class Discovery
{
    public const int PortNo = 8788;
    static readonly byte[] Ask = Encoding.ASCII.GetBytes("RYADOM?");
    public event Action<Found> FoundOne;
    /// Дополнительные адреса, куда тоже спрашивать (проверка: копия слушает только 127.0.0.1).
    public readonly List<IPAddress> Extra = new List<IPAddress>();
    /// Только Extra, без широковещания (проверка на стенде: в сеть не кричим).
    public bool OnlyExtra;
    /// Пропуска сохранённых компьютеров, свежие первыми: их номера уходят в
    /// запрос, а подпись в ответе сверяется с ними.
    public Func<List<string>> Tokens;
    readonly int port;
    volatile bool stopped;
    volatile UdpClient u;
    // Число в запросе меняется каждый круг; годится текущее и прошлое — ответ
    // мог прийти уже после смены. Старую подпись не повторить: числа другие.
    volatile string nonce = "", prevNonce = "";

    public Discovery() : this(PortNo) { }
    public Discovery(int port) { this.port = port; }

    public void Start()
    {
        lock (this)
        {
            if (u != null) return;
            stopped = false;
#if RYADOM_STEND
            UdpClient c = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
#else
            UdpClient c = new UdpClient(0);
            c.EnableBroadcast = true;
#endif
            c.Client.ReceiveTimeout = 1000;
            // Ответ на уже закрытый порт Windows превращает в ошибку следующего приёма.
            try { c.Client.IOControl(-1744830452, new byte[] { 0 }, null); } catch { }
            u = c;
            Thread rx = new Thread(delegate() { Receive(c); });
            rx.Name = "ryadom-find-rx"; rx.IsBackground = true; rx.Start();
            Thread tx = new Thread(delegate() { AskLoop(c); });
            tx.Name = "ryadom-find-tx"; tx.IsBackground = true; tx.Start();
        }
    }

    public void Stop()
    {
        lock (this)
        {
            stopped = true;
            if (u != null) { try { u.Close(); } catch { } }
            u = null;
        }
    }

    /// Куда кричать: общий широковещательный адрес и адрес каждой сети ноутбука.
    static List<IPAddress> Targets()
    {
        List<IPAddress> r = new List<IPAddress>();
        r.Add(IPAddress.Broadcast);
        try
        {
            foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
                foreach (UnicastIPAddressInformation ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork || ua.IPv4Mask == null) continue;
                    byte[] a = ua.Address.GetAddressBytes(), m = ua.IPv4Mask.GetAddressBytes();
                    if (m.Length != 4 || (m[0] | m[1] | m[2] | m[3]) == 0) continue;
                    for (int i = 0; i < 4; i++) a[i] = (byte)(a[i] | ~m[i]);
                    IPAddress b = new IPAddress(a);
                    if (!r.Contains(b)) r.Add(b);
                }
            }
        }
        catch { }
        return r;
    }

    void AskLoop(UdpClient c)
    {
        while (!stopped && u == c)
        {
#if RYADOM_STEND
            List<IPAddress> all = new List<IPAddress>();
            lock (Extra) if (Extra.Contains(IPAddress.Loopback)) all.Add(IPAddress.Loopback);
#else
            List<IPAddress> all = OnlyExtra ? new List<IPAddress>() : Targets();
            lock (Extra) all.AddRange(Extra);
#endif
            prevNonce = nonce;
            nonce = Hex(16);
            byte[] ext = Encoding.ASCII.GetBytes(Query(nonce, Tokens != null ? Tokens() : null));
            foreach (IPAddress a in all)
            {
                try { c.Send(ext, ext.Length, new IPEndPoint(a, port)); } catch { }
                try { c.Send(Ask, Ask.Length, new IPEndPoint(a, port)); } catch { }
            }
            for (int i = 0; i < 20 && !stopped && u == c; i++) Thread.Sleep(100);
        }
    }

    /// «RYADOM? n=<число> k=<номер>,<номер>» — номера не больше чем восьми пропусков.
    public static string Query(string n, List<string> tokens)
    {
        StringBuilder sb = new StringBuilder("RYADOM? n=" + n);
        int cnt = 0;
        if (tokens != null)
            foreach (string t in tokens)
            {
                if (string.IsNullOrEmpty(t)) continue;
                sb.Append(cnt == 0 ? " k=" : ",").Append(TokId(t));
                if (++cnt >= 8) break;
            }
        return sb.ToString();
    }

    void Receive(UdpClient c)
    {
        while (!stopped && u == c)
        {
            IPEndPoint from = new IPEndPoint(IPAddress.Any, 0);
            byte[] b;
            try { b = c.Receive(ref from); }
            catch { if (stopped || u != c) return; continue; }
            if (u != c) return;
#if RYADOM_STEND
            if (!from.Address.Equals(IPAddress.Loopback)) continue;
#endif
            Found f = Parse(from.Address.ToString(), Encoding.UTF8.GetString(b), Tokens != null ? Tokens() : null, nonce, prevNonce);
            Action<Found> h = FoundOne;
            if (f != null && h != null) h(f);
        }
    }

    public static Found Parse(string ip, string text) { return Parse(ip, text, null, null, null); }

    /// Разбор ответа. Не JSON или без порта — не наш. Подпись сверяем с адресом,
    /// С КОТОРОГО пришёл ответ, а не с полем ip в нём: чужое устройство, переславшее
    /// подпись настоящего компьютера, отвечает со своего адреса, и она не сойдётся.
    public static Found Parse(string ip, string text, List<string> tokens, string n1, string n2)
    {
        Dictionary<string, object> m = Js.Obj(text.Trim());
        if (m == null) return null;
        int port = (int)Js.Num(m, "port", 0);
        if (port <= 0 || port > 65535) return null;
        Found f = new Found();
        f.Ip = ip;
        f.Port = port;
        f.Name = Js.Str(m, "name", "").Trim();
        if (f.Name.Length == 0) f.Name = ip;
        f.Home = Js.Str(m, "home", "").Trim();
        if (!f.Home.StartsWith("https://")) f.Home = "";
        f.Ver = (int)Js.Num(m, "ver", 0);
        f.At = Clock.Ms;
        object so;
        Dictionary<string, object> sig = m.TryGetValue("sig", out so) ? so as Dictionary<string, object> : null;
        if (sig != null)
        {
            f.Sig = true;
            if (tokens != null)
                foreach (string t in tokens)
                {
                    if (string.IsNullOrEmpty(t)) continue;
                    string got = Js.Str(sig, TokId(t), "");
                    if (got.Length != 64) continue;
                    foreach (string n in new string[] { n1, n2 })
                        if (!string.IsNullOrEmpty(n) && Same(got, Hmac(t, "ryadom-poisk\n" + n + "\n" + ip + ":" + port)))
                        {
                            if (!f.Signed.Contains(t)) f.Signed.Add(t);
                            f.SigAt = f.At;
                        }
                }
        }
        return f;
    }

    /// Номер пропуска в запросе: 16 знаков HMAC(пропуск, "ryadom-id"). Сам пропуск
    /// по нему не узнать, а компьютеру он говорит, каким пропуском подписывать.
    public static string TokId(string token) { return Hmac(token, "ryadom-id").Substring(0, 16); }

    public static string Hmac(string key, string msg)
    {
        using (System.Security.Cryptography.HMACSHA256 h = new System.Security.Cryptography.HMACSHA256(Encoding.UTF8.GetBytes(key)))
            return BitConverter.ToString(h.ComputeHash(Encoding.UTF8.GetBytes(msg))).Replace("-", "").ToLowerInvariant();
    }

    static string Hex(int bytes)
    {
        byte[] b = new byte[bytes];
        using (System.Security.Cryptography.RNGCryptoServiceProvider r = new System.Security.Cryptography.RNGCryptoServiceProvider()) r.GetBytes(b);
        return BitConverter.ToString(b).Replace("-", "").ToLowerInvariant();
    }

    /// Сравнение за постоянное время.
    static bool Same(string a, string b)
    {
        if (a == null || b == null || a.Length != b.Length) return false;
        int d = 0;
        for (int i = 0; i < a.Length; i++) d |= a[i] ^ b[i];
        return d == 0;
    }
}

/// Сохранённый компьютер: имя, адрес в домашней сети (http), постоянный адрес
/// (https) и пропуск.
sealed class Pc
{
    public string Name = "", Lan = "", Home = "", Token = "";
    /// Адрес своего сервера (труба на VPS) вместе с отпечатком ключа этого ПК, как его ввели:
    /// «https://203.0.113.7#k=…» (запись Url.ToString). Через него пускает только ПК с этим
    /// ключом (Net.Tls). Пусто — своего сервера нет.
    public string Relay = "";
    public long Last;
    /// Этот компьютер хоть раз подтвердил себя подписью при поиске: значит, на
    /// нём новая программа, и ответ без подписи от его адреса — уже не он.
    public bool Sig;
    /// Пропуск в файле не расшифровался (DPAPI: другая учётка, другой ноутбук,
    /// сброшенный профиль). Запись не теряем — просим код заново. Blob — тот
    /// самый зашифрованный пропуск: пишем его обратно, пока не войдут снова.
    public bool Lost;
    public string Blob = "";

    public Pc() { }

    public Pc(string name, string lan, string home, string token)
    {
        Name = name ?? ""; Lan = lan ?? ""; Home = home ?? ""; Token = token ?? "";
    }

    /// Тот же компьютер? Совпал адрес в сети или постоянный адрес. Только для
    /// адресов, которым верим (сохранённые, введённые руками, из /stat), — не для
    /// ответа на поиск: его подделает любое устройство в сети (М-1, КН-1).
    public bool Same(string lanAddr, string homeAddr) { return Same(lanAddr, homeAddr, ""); }

    /// То же и по адресу своего сервера — вместе с отпечатком: тот же IP с другим ключом —
    /// другой компьютер (или переустановленный), и прежняя запись с её пропуском ему не отходит.
    public bool Same(string lanAddr, string homeAddr, string relayAddr)
    {
        return (Lan.Length > 0 && Norm(Lan) == Norm(lanAddr)) || (Home.Length > 0 && Norm(Home) == Norm(homeAddr))
            || (Relay.Length > 0 && Norm(Relay) == Norm(relayAddr));
    }

    /// Найденный в сети — этот компьютер? Новая программа на компьютере доказывает
    /// это подписью нашим пропуском (docs\poisk.md). Прежняя подписи не даёт — тогда
    /// только совпадение адреса IP:порт с сохранённым, и то если запись ни разу не
    /// подтверждалась подписью. По имени и постоянному адресу из ответа — никогда.
    public bool Mine(Found f)
    {
        if (Token.Length > 0 && f.Signed.Contains(Token)) return true;
        if (f.Sig || Sig) return false;
        return Lan.Length > 0 && Norm(Lan) == Norm(f.Lan);
    }

    public static string Norm(string a)
    {
        if (string.IsNullOrEmpty(a)) return "";
        try { return Url.Parse(a).ToString(); } catch { return a.Trim(); }
    }

    /// В старой записи тот же сервер мог остаться вторым адресом без отпечатка.
    /// После отказа нельзя повторять вход на том же хосте и порту без проверки ключа.
    public static string OtherAddress(string addr, string relay)
    {
        if (string.IsNullOrEmpty(addr) || string.IsNullOrEmpty(relay)) return addr;
        int fragment = relay.IndexOf('#');
        if (fragment < 0) return addr;
        try
        {
            // Хост с портом сравниваем даже при испорченном #k=. Подключаться можно только
            // по исходной записи Relay, где Url.Parse проверит и сам отпечаток.
            string endpoint = relay.Substring(0, fragment);
            Url v = Url.Parse(endpoint.Contains("://") ? endpoint : "https://" + endpoint);
            Url u = Url.Parse(addr);
            if (u.Key.Length == 0 && u.Host.TrimEnd('.') == v.Host.TrimEnd('.') && u.Port == v.Port) return "";
        }
        catch (IOException) { } // Неверный адрес отсеет сам разбор при подключении.
        return addr;
    }

    /// Какие адреса пробовать и в каком порядке. Нашёлся в сети и подтвердился
    /// (Mine) — сначала адрес в сети (он быстрее, и это точно этот компьютер);
    /// запасным — постоянный https. Не нашёлся — только https: сохранённый http-адрес
    /// вне дома ведёт в чужую сеть, и пропуск ушёл бы туда открытым текстом (КС-2).
    /// Дома, где роутер глушит поиск, остаётся «Ввести адрес» руками.
    /// Порядок: дом → свой сервер (с отпечатком ключа) → прочие (постоянный адрес роутера).
    public List<Url> Order(string foundLan)
    {
        List<Url> r = new List<Url>();
        AddUrl(r, OtherAddress(foundLan, Relay));
        AddUrl(r, Relay);
        AddUrl(r, OtherAddress(Home, Relay));
        return r;
    }

    static void AddUrl(List<Url> r, string a)
    {
        if (string.IsNullOrEmpty(a)) return;
        try { Url u = Url.Parse(a); if (!r.Contains(u)) r.Add(u); } catch { }
    }

    public Dictionary<string, object> ToMap()
    {
        Dictionary<string, object> m = new Dictionary<string, object>();
        m["name"] = Name; m["lan"] = Lan; m["home"] = Home; m["last"] = Last;
        if (Relay.Length > 0) m["relay"] = Relay;
        // Пропуск — под DPAPI этой учётки Windows (КН-3): копия settings.json на
        // другом компьютере или под другой учёткой его не раскроет. Открытым
        // текстом он больше не пишется.
        string enc = Token.Length > 0 ? Protect(Token) : (Lost ? Blob : "");
        if (enc.Length > 0) m["tokd"] = enc;
        if (Sig) m["sig"] = true;
        return m;
    }

    /// needSave — в записи был пропуск открытым текстом (прежние версии): его
    /// надо один раз переписать зашифрованным.
    public static Pc FromMap(Dictionary<string, object> m, out bool needSave)
    {
        Pc p = new Pc(Js.Str(m, "name", ""), Js.Str(m, "lan", ""), Js.Str(m, "home", ""), "");
        p.Relay = Js.Str(m, "relay", "");
        p.Last = (long)Js.Num(m, "last", 0);
        p.Sig = Js.Num(m, "sig", 0) != 0;
        string enc = Js.Str(m, "tokd", ""), plain = Js.Str(m, "token", "");
        needSave = false;
        if (enc.Length > 0)
        {
            p.Token = Unprotect(enc);
            if (p.Token.Length == 0)
            {
                p.Lost = true;
                p.Blob = enc;
                Diag.Log("пропуск компьютера «" + p.Name + "» не расшифровался (другая учётка Windows или другой ноутбук?) — попрошу код заново");
            }
        }
        else if (plain.Length > 0) { p.Token = plain; needSave = true; }
        return p;
    }

#if RYADOM_STEND && !RYADOM_PROFILE_TEST
    // Стенд держит пропуск в памяти и не обращается к DPAPI реального пользователя.
    static string Protect(string s) { return ""; }
    static string Unprotect(string s) { return ""; }
#else
    static readonly byte[] Salt = Encoding.ASCII.GetBytes("ryadom-pc-token");

    static string Protect(string s)
    {
        try
        {
            return "d1:" + Convert.ToBase64String(System.Security.Cryptography.ProtectedData.Protect(Encoding.UTF8.GetBytes(s), Salt,
                System.Security.Cryptography.DataProtectionScope.CurrentUser));
        }
        catch (Exception e)
        {
            // DPAPI не сработал — пропуск в файл не пишем вовсе: войти кодом ещё раз
            // лучше, чем держать его открытым.
            Diag.Log("пропуск не зашифровался: " + e.Message + " — в настройки он не попадёт");
            return "";
        }
    }

    static string Unprotect(string s)
    {
        if (!s.StartsWith("d1:")) return "";
        try
        {
            string t = Encoding.UTF8.GetString(System.Security.Cryptography.ProtectedData.Unprotect(Convert.FromBase64String(s.Substring(3)), Salt,
                System.Security.Cryptography.DataProtectionScope.CurrentUser));
            return t;
        }
        catch { return ""; }
    }
#endif
}

/// Сохранённые компьютеры и мелкие настройки. Лежат в %LOCALAPPDATA%\Компьютер
/// рядом\settings.json — не в Roaming: пропуск привязан к этому ноутбуку, и
/// разъезжаться по чужим машинам вместе с профилем ему незачем.
sealed class Store
{
    readonly string file;
    List<Pc> pcs = new List<Pc>();
    public bool Sound = true, AllKeys = true;
    /// Обновлять автоматически (по умолчанию да) и версия, которая не встала: сама
    /// больше не ставится, иначе каждое подключение заново упиралось бы в ту же
    /// ошибку. «Проверить обновления» её не слушает.
    public bool UpdAuto = true;
    public volatile bool UpdPublic;
    public int UpdSkip;
    /// Качество трансляции (Q): 0 — Экономно, 1 — Обычно, 2 — Максимум.
    public int Quality = 1;
    /// Микрофон на компьютер: клавиша (код VK, по умолчанию правый Ctrl — на
    /// ноутбуке он почти ни для чего не нужен), «держи, чтобы говорить» вместо
    /// «нажал — вкл/выкл» и глушить ли звук компьютера, пока микрофон включён.
    public int MicVk = 0xA3;
    public bool MicHold, MicEcho = true;
    /// Захватывать мышь, когда игра прячет курсор (и отпускать в меню).
    public bool AutoCapture = true;
    /// «Плавная мышь» в захвате: компьютер раздаёт сдвиги шагами (на кадр позже, но ровно).
    public bool SmoothMouse = true;
    /// Записывать для проверки (docs\proverka.md): цифры звука и картинки раз в 10 с
    /// уходят на компьютер в txt\diag. По умолчанию да — как на Android.
    public bool DiagOn = true;
    /// Край окна просмотра, у которого выезжает панель: top, bottom, left, right.
    /// Сверху (как у «Подключения к удалённому рабочему столу») она закрывала
    /// вкладки браузера на компьютере — его слово 03.10.2026.
    public string BarSide = "top";
    /// Путь картинки: пусто — Direct3D (с откатом на WPF, если не поднялся);
    /// «wpf» — по-старому, через WPF. Ручной выход на случай, если на каком-то
    /// ноутбуке новый вывод покажет картинку неправильно. В окне настроек его нет.
    public string Render = "";
    /// Наборы качества «Дома» и «В дороге» (QSet.Save); пусто — по умолчанию.
    public string QHome = "", QRoad = "";
    readonly object lk = new object();
    // Н-9: settings.json при запуске не прочитался (занят, нет прав) — поверх не
    // пишем до перезапуска: иначе первое же сохранение затёрло бы список
    // компьютеров пустым. Прежняя копия — settings.bak.json рядом.
    bool hold;

    public Store(string dir)
    {
        file = dir == null ? null : System.IO.Path.Combine(dir, "settings.json");
        Load();
    }

    string Bak { get { return System.IO.Path.Combine(System.IO.Path.GetDirectoryName(file), "settings.bak.json"); } }

    public static string DefaultDir()
    {
#if RYADOM_STEND
        if (string.IsNullOrEmpty(Program.NoteDir)) throw new InvalidOperationException("Для стенда нужна отдельная папка");
        return Program.NoteDir;
#else
        return System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Компьютер рядом");
#endif
    }

    /// Край панели из файла: незнакомое значение — сверху, как было всегда.
    public static string SideOk(string s)
    {
        return s == "bottom" || s == "left" || s == "right" ? s : "top";
    }

    void Load()
    {
        if (file == null) return;
        if (!File.Exists(file))
        {
            // Н-9: settings.json пропал, а копия осталась (прошлое сохранение после
            // порчи не удалось или File.Replace упал на полпути) — берём копию и
            // возвращаем файл на место, иначе следующие сохранения затрут и её.
            Dictionary<string, object> nb = ReadBak();
            if (nb == null) return;
            Diag.Log("настройки: settings.json нет — взял прежнюю копию settings.bak.json");
            Apply(nb);
            Save();
            return;
        }
        string text = null;
        Exception err = null;
        // Антивирус или синхронизация иногда держат файл долю секунды — пробуем ещё.
        for (int i = 0; i < 5; i++)
        {
            try { text = File.ReadAllText(file, Encoding.UTF8); err = null; break; }
            catch (Exception e) { err = e; Thread.Sleep(200); }
        }
        if (err != null)
        {
            hold = true;
            Diag.Log("настройки: settings.json не читается — " + err.Message + "; беру прежнюю копию, а сам файл до перезапуска не перезаписываю");
            Dictionary<string, object> b = ReadBak();
            if (b != null) Apply(b);
            return;
        }
        Dictionary<string, object> m = Js.Obj(text);
        if (m != null) { Apply(m); return; }
        // Испорчен: откладываем в сторону (его можно разобрать руками) и берём
        // прежнюю копию. Поверх испорченного не сохраняем.
        string bad = System.IO.Path.Combine(System.IO.Path.GetDirectoryName(file), "settings.bad-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ".json");
        try { File.Move(file, bad); }
        catch (Exception e)
        {
            hold = true;
            Diag.Log("настройки: settings.json испорчен и не откладывается в сторону (" + e.Message + ") — до перезапуска его не перезаписываю");
            Dictionary<string, object> hb = ReadBak();
            if (hb != null) Apply(hb);
            return;
        }
        Dictionary<string, object> bm = ReadBak();
        Diag.Log("настройки: settings.json испорчен — отложен в " + System.IO.Path.GetFileName(bad) +
                 (bm != null ? ", список взят из прежней копии" : ", прежней копии нет — начинаю с настроек по умолчанию"));
        if (bm != null)
        {
            Apply(bm);
            Save();   // вернуть settings.json на место — иначе при следующем запуске его не будет
        }
    }

    /// Прежняя копия настроек (её оставляет каждое сохранение); нет или испорчена — null.
    Dictionary<string, object> ReadBak()
    {
        try { return File.Exists(Bak) ? Js.Obj(File.ReadAllText(Bak, Encoding.UTF8)) : null; }
        catch { return null; }
    }

    void Apply(Dictionary<string, object> m)
    {
        Sound = Js.Num(m, "sound", 1) != 0;
        AllKeys = Js.Num(m, "allkeys", 1) != 0;
        UpdAuto = Js.Num(m, "updauto", 1) != 0;
        UpdPublic = Js.Num(m, "updpublic", 0) != 0;
        UpdSkip = (int)Js.Num(m, "updskip", 0);
        Quality = Q.Clamp((int)Js.Num(m, "quality", 1));
        MicVk = (int)Js.Num(m, "mickey", 0xA3);
        if (MicVk <= 0 || MicVk > 254) MicVk = 0xA3;
        MicHold = Js.Num(m, "michold", 0) != 0;
        MicEcho = Js.Num(m, "micecho", 1) != 0;
        AutoCapture = Js.Num(m, "autocap", 1) != 0;
        SmoothMouse = Js.Num(m, "smooth", 1) != 0;
        DiagOn = Js.Num(m, "diag", 1) != 0;
        BarSide = SideOk(Js.Str(m, "barside", "top"));
        Render = Js.Str(m, "render", "");
        QHome = Js.Str(m, "qhome", "");
        QRoad = Js.Str(m, "qroad", "");
        object l;
        bool plain = false;
        if (m.TryGetValue("pcs", out l) && l is object[])
            foreach (object o in (object[])l)
            {
                Dictionary<string, object> pm = o as Dictionary<string, object>;
                bool ns;
                if (pm != null) { pcs.Add(Pc.FromMap(pm, out ns)); plain |= ns; }
            }
        // Пропуска от прежней версии лежат открытым текстом — один раз переписать
        // файл зашифрованными (КН-3).
        if (plain) SaveCopies(true);
    }

    public void Save() { SaveCopies(false); }

    // При удалении и переносе старых пропусков нельзя оставлять предыдущий
    // список в копии, из которой клиент автоматически восстанавливается.
    bool refreshBackup;
    bool SaveCopies(bool forget)
    {
        if (file == null) return true;
        if (hold) { Diag.Rare("настройки запись", "настройки: не сохраняю — settings.json при запуске не прочитался, затирать его не буду"); return false; }
        lock (lk)
        {
            string tmp = file + "." + Guid.NewGuid().ToString("N") + ".new";
            try
            {
                refreshBackup |= forget;
                Directory.CreateDirectory(System.IO.Path.GetDirectoryName(file));
                List<object> l = new List<object>();
                foreach (Pc p in pcs) l.Add(p.ToMap());
                Dictionary<string, object> m = new Dictionary<string, object>();
                m["pcs"] = l; m["sound"] = Sound; m["allkeys"] = AllKeys;
                m["updauto"] = UpdAuto; m["updskip"] = UpdSkip; m["quality"] = Quality;
                m["updpublic"] = UpdPublic ? 1 : 0;
                m["mickey"] = MicVk; m["michold"] = MicHold; m["micecho"] = MicEcho;
                m["barside"] = BarSide;
                m["autocap"] = AutoCapture;
                m["smooth"] = SmoothMouse;
                m["diag"] = DiagOn;
                if (Render.Length > 0) m["render"] = Render;
                if (QHome.Length > 0) m["qhome"] = QHome;
                if (QRoad.Length > 0) m["qroad"] = QRoad;
                // Сначала во временный файл: оборвись запись посередине — список не пропадёт.
                string json = Js.Write(m);
                File.WriteAllText(tmp, json, new UTF8Encoding(false));
                if (refreshBackup)
                {
                    // Сначала резервная копия. Если она занята, основной файл
                    // остаётся на месте, а в окне можно повторить удаление.
                    string alt = tmp + ".bak";
                    try
                    {
                        File.WriteAllText(alt, json, new UTF8Encoding(false));
                        if (File.Exists(Bak)) File.Replace(alt, Bak, null);
                        else File.Move(alt, Bak);
                    }
                    finally { try { File.Delete(alt); } catch { } }
                }
                if (File.Exists(file)) File.Replace(tmp, file, refreshBackup ? null : Bak);
                else File.Move(tmp, file);
                refreshBackup = false;
                return true;
            }
            catch (Exception e)
            {
                try { File.Delete(tmp); } catch { }
                Diag.Rare("настройки запись", "настройки: settings.json не записался — " + e.GetType().Name);
                return false;
            }
        }
    }

    public List<Pc> Pcs() { lock (lk) return new List<Pc>(pcs); }

    /// Пропуска сохранённых компьютеров, свежие первыми — для подписи поиска.
    public List<string> Tokens()
    {
        List<string> r = new List<string>();
        lock (lk) foreach (Pc p in pcs) if (p.Token.Length > 0) r.Add(p.Token);
        return r;
    }

    public Pc Put(Pc n) { return Put(n, null); }

    /// Добавить или обновить: пустые поля нового не затирают сохранённое. into —
    /// какую запись обновить, если это известно (вход в сохранённый компьютер):
    /// тогда её не ищут по адресам. Сама запись из списка — обновляется она же.
    public Pc Put(Pc n, Pc into)
    {
        Pc hit = null;
        lock (lk)
        {
            if (into != null && pcs.Contains(into)) hit = into;
            else if (pcs.Contains(n)) hit = n;
            else foreach (Pc p in pcs) if (p.Same(n.Lan, n.Home, n.Relay)) { hit = p; break; }
            if (hit == null) { hit = new Pc(); pcs.Insert(0, hit); }
            if (hit != n)
            {
                if (n.Name.Length > 0) hit.Name = n.Name;
                if (n.Lan.Length > 0) hit.Lan = Pc.Norm(n.Lan);
                if (n.Home.Length > 0) hit.Home = Pc.Norm(n.Home);
                if (n.Relay.Length > 0) hit.Relay = Pc.Norm(n.Relay);
                if (n.Token.Length > 0)
                {
                    // Новый пропуск — подпись им ещё не проверяли.
                    if (hit.Token != n.Token) hit.Sig = false;
                    hit.Token = n.Token;
                    hit.Lost = false; hit.Blob = "";
                }
                if (n.Last > 0) hit.Last = n.Last;
            }
            pcs.Sort(delegate(Pc a, Pc b) { return b.Last.CompareTo(a.Last); });   // свежие — выше
        }
        Save();
        return hit;
    }

    // Если пользователь удалил запись или сбросил вход, фоновый ответ
    // старого запроса уже не может создать её снова, даже по тому же адресу.
    long loginEpoch;
    public long LoginEpoch { get { lock (lk) return loginEpoch; } }
    public bool PutDelayed(Pc n, Pc into, long epoch)
    {
        lock (lk)
        {
            if (epoch != loginEpoch || (into != null && !pcs.Contains(into))) return false;
            Put(n, into);
            return true;
        }
    }

    public bool Remove(Pc x)
    {
        lock (lk)
        {
            int i = pcs.IndexOf(x);
            if (i < 0) return true;
            pcs.RemoveAt(i);
            if (SaveCopies(true)) { loginEpoch++; return true; }
            pcs.Insert(i, x);
            return false;
        }
    }

    /// Пропуск больше не принимают — забываем его, но сам компьютер оставляем.
    public bool DropToken(Pc x)
    {
        lock (lk)
        {
            loginEpoch++;
            x.Token = ""; x.Lost = false; x.Blob = "";
            return SaveCopies(true);
        }
    }

    /// Компьютер подтвердил себя подписью: отныне ответ без подписи от его адреса
    /// не засчитывается (docs\poisk.md).
    public void MarkSig(Pc x)
    {
        if (x.Sig) return;
        lock (lk) x.Sig = true;
        Save();
    }

    /// Свежие адреса компьютера из /stat — ответа, полученного с действующим
    /// пропуском. Только отсюда меняются адреса сохранённой записи, а не из ответа
    /// на поиск (КС-1, КН-1). Прежняя программа на компьютере их не даёт — тогда
    /// ничего не меняем.
    public void Readdr(Pc x, string lan, string home)
    {
        bool ch = false;
        lock (lk)
        {
            // Адреса в /stat даёт только новая программа, а она подписывает ответ на
            // поиск этим пропуском. Значит, запись отныне «подтверждалась подписью»,
            // даже если дома её после обновления ещё не искали: кто входит только из
            // интернета, иначе так и узнавал бы по одному IP:порт подставного в
            // чужой Wi-Fi с той же подсетью и слал бы ему пропуск по http (КС-1, КС-2).
            if (!string.IsNullOrEmpty(lan) && !x.Sig) { x.Sig = true; ch = true; }
            try
            {
                Url lu = Url.Parse(lan ?? "");
                if (!lu.Tls && !lu.Host.StartsWith("127.") && Pc.Norm(lan) != Pc.Norm(x.Lan)) { x.Lan = Pc.Norm(lan); ch = true; }
            }
            catch { }
            try
            {
                Url hu = Url.Parse(home ?? "");
                if (hu.Tls && Pc.Norm(home) != Pc.Norm(x.Home)) { x.Home = Pc.Norm(home); ch = true; }
            }
            catch { }
        }
        if (ch) Save();
    }
}

/// Название клавиши по-человечески — «Правый Ctrl», а не «RightCtrl»: его
/// видно в настройках и в подсказках окна просмотра.
static class KeyName
{
    public static string Of(int vk)
    {
        switch (vk)
        {
            case 0xA0: return "Левый Shift";
            case 0xA1: return "Правый Shift";
            case 0xA2: return "Левый Ctrl";
            case 0xA3: return "Правый Ctrl";
            case 0xA4: return "Левый Alt";
            case 0xA5: return "Правый Alt";
            case 0x5B: return "Левый Win";
            case 0x5C: return "Правый Win";
            case 0x5D: return "Меню";
            case 0x14: return "Caps Lock";
            case 0x91: return "Scroll Lock";
            case 0x90: return "Num Lock";
            case 0x13: return "Pause";
            case 0x2C: return "Print Screen";
            case 0x2D: return "Insert";
            case 0x2E: return "Delete";
            case 0x24: return "Home";
            case 0x23: return "End";
            case 0x21: return "Page Up";
            case 0x22: return "Page Down";
            case 0x20: return "Пробел";
            case 0x09: return "Tab";
            case 0x0D: return "Enter";
            case 0x08: return "Backspace";
            case 0xC0: return "Ё (~)";
        }
        if (vk >= 0x70 && vk <= 0x87) return "F" + (vk - 0x6F);
        if ((vk >= 0x30 && vk <= 0x39) || (vk >= 0x41 && vk <= 0x5A)) return ((char)vk).ToString();
        if (vk >= 0x60 && vk <= 0x69) return "Num " + (vk - 0x60);
        Key k = KeyInterop.KeyFromVirtualKey(vk);
        return k == Key.None ? "Клавиша " + vk : k.ToString();
    }
}

// ======================================================================
// Картинка и звук. Декодеры — из Media Foundation, который есть в каждой
// Windows 10/11: ставить ffmpeg на ноутбук не нужно. Вызовы идут через COM
// напрямую, без обёрток; описания интерфейсов — только до нужного места
// таблицы методов, лишние места заняты пустышками в том же порядке.
// ======================================================================

[StructLayout(LayoutKind.Sequential)]
struct MftInputInfo { public long MaxLatency; public int Flags, Size, MaxLookahead, Alignment; }

[StructLayout(LayoutKind.Sequential)]
struct MftOutputInfo { public int Flags, Size, Alignment; }

[StructLayout(LayoutKind.Sequential)]
struct MftOutBuf { public int StreamId; public IntPtr Sample; public int Status; public IntPtr Events; }

[StructLayout(LayoutKind.Sequential)]
class MftTypeInfo
{
    public Guid Major, Sub;
    public MftTypeInfo(Guid major, Guid sub) { Major = major; Sub = sub; }
}

[ComImport, Guid("2cd2d921-c447-44a7-a13c-4adabfc247e3"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMFAttributes
{
    void _GetItem(); void _GetItemType(); void _CompareItem(); void _Compare();
    [PreserveSig] int GetUINT32([In] ref Guid k, out int v);
    [PreserveSig] int GetUINT64([In] ref Guid k, out long v);
    void _GetDouble();
    [PreserveSig] int GetGUID([In] ref Guid k, out Guid v);
    void _GetStringLength(); void _GetString();
    [PreserveSig] int GetAllocatedString([In] ref Guid k, [MarshalAs(UnmanagedType.LPWStr)] out string v, out int len);
    void _GetBlobSize();
    [PreserveSig] int GetBlob([In] ref Guid k, [Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] buf, int size, out int got);
    void _GetAllocatedBlob(); void _GetUnknown(); void _SetItem(); void _DeleteItem(); void _DeleteAllItems();
    [PreserveSig] int SetUINT32([In] ref Guid k, int v);
    [PreserveSig] int SetUINT64([In] ref Guid k, long v);
    void _SetDouble();
    [PreserveSig] int SetGUID([In] ref Guid k, [In] ref Guid v);
    void _SetString();
    [PreserveSig] int SetBlob([In] ref Guid k, [In, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] buf, int size);
}

[ComImport, Guid("44ae0fa8-ea31-4109-8d2e-4cae4997c555"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMFMediaType
{
    void _GetItem(); void _GetItemType(); void _CompareItem(); void _Compare();
    [PreserveSig] int GetUINT32([In] ref Guid k, out int v);
    [PreserveSig] int GetUINT64([In] ref Guid k, out long v);
    void _GetDouble();
    [PreserveSig] int GetGUID([In] ref Guid k, out Guid v);
    void _GetStringLength(); void _GetString(); void _GetAllocatedString();
    void _GetBlobSize();
    [PreserveSig] int GetBlob([In] ref Guid k, [Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] buf, int size, out int got);
    void _GetAllocatedBlob(); void _GetUnknown(); void _SetItem(); void _DeleteItem(); void _DeleteAllItems();
    [PreserveSig] int SetUINT32([In] ref Guid k, int v);
    [PreserveSig] int SetUINT64([In] ref Guid k, long v);
    void _SetDouble();
    [PreserveSig] int SetGUID([In] ref Guid k, [In] ref Guid v);
    void _SetString();
    [PreserveSig] int SetBlob([In] ref Guid k, [In, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] buf, int size);
}

[ComImport, Guid("c40a00f2-b93a-4d80-ae8c-5a1c634f58e4"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMFSample
{
    void _GetItem(); void _GetItemType(); void _CompareItem(); void _Compare();
    void _GetUINT32(); void _GetUINT64(); void _GetDouble(); void _GetGUID();
    void _GetStringLength(); void _GetString(); void _GetAllocatedString();
    void _GetBlobSize(); void _GetBlob(); void _GetAllocatedBlob(); void _GetUnknown();
    void _SetItem(); void _DeleteItem(); void _DeleteAllItems();
    [PreserveSig] int SetUINT32([In] ref Guid k, int v);
    void _SetUINT64(); void _SetDouble(); void _SetGUID(); void _SetString(); void _SetBlob(); void _SetUnknown();
    void _LockStore(); void _UnlockStore(); void _GetCount(); void _GetItemByIndex(); void _CopyAllItems();
    [PreserveSig] int GetSampleFlags(out int f);
    [PreserveSig] int SetSampleFlags(int f);
    [PreserveSig] int GetSampleTime(out long t);
    [PreserveSig] int SetSampleTime(long t);
    [PreserveSig] int GetSampleDuration(out long d);
    [PreserveSig] int SetSampleDuration(long d);
    [PreserveSig] int GetBufferCount(out int n);
    [PreserveSig] int GetBufferByIndex(int i, out IMFMediaBuffer b);
    [PreserveSig] int ConvertToContiguousBuffer(out IMFMediaBuffer b);
    [PreserveSig] int AddBuffer(IMFMediaBuffer b);
    [PreserveSig] int RemoveBufferByIndex(int i);
    [PreserveSig] int RemoveAllBuffers();
    [PreserveSig] int GetTotalLength(out int n);
}

[ComImport, Guid("045FA593-8799-42b8-BC8D-8968C6453507"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMFMediaBuffer
{
    [PreserveSig] int Lock(out IntPtr p, out int max, out int cur);
    [PreserveSig] int Unlock();
    [PreserveSig] int GetCurrentLength(out int n);
    [PreserveSig] int SetCurrentLength(int n);
    [PreserveSig] int GetMaxLength(out int n);
}

[ComImport, Guid("7FEE9E9A-4A89-47a6-899C-B6A53A70FB67"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMFActivate
{
    void _GetItem(); void _GetItemType(); void _CompareItem(); void _Compare();
    void _GetUINT32(); void _GetUINT64(); void _GetDouble(); void _GetGUID();
    void _GetStringLength(); void _GetString();
    [PreserveSig] int GetAllocatedString([In] ref Guid k, [MarshalAs(UnmanagedType.LPWStr)] out string v, out int len);
    void _GetBlobSize(); void _GetBlob(); void _GetAllocatedBlob(); void _GetUnknown();
    void _SetItem(); void _DeleteItem(); void _DeleteAllItems();
    void _SetUINT32(); void _SetUINT64(); void _SetDouble(); void _SetGUID(); void _SetString(); void _SetBlob(); void _SetUnknown();
    void _LockStore(); void _UnlockStore(); void _GetCount(); void _GetItemByIndex(); void _CopyAllItems();
    [PreserveSig] int ActivateObject([In] ref Guid iid, [MarshalAs(UnmanagedType.IUnknown)] out object o);
    [PreserveSig] int ShutdownObject();
    [PreserveSig] int DetachObject();
}

[ComImport, Guid("bf94c121-5b05-4e6f-8000-ba598961414d"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMFTransform
{
    [PreserveSig] int GetStreamLimits(out int inMin, out int inMax, out int outMin, out int outMax);
    [PreserveSig] int GetStreamCount(out int inN, out int outN);
    [PreserveSig] int GetStreamIDs(int inSize, [Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 0)] int[] inIds, int outSize, [Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] int[] outIds);
    [PreserveSig] int GetInputStreamInfo(int id, out MftInputInfo info);
    [PreserveSig] int GetOutputStreamInfo(int id, out MftOutputInfo info);
    [PreserveSig] int GetAttributes(out IMFAttributes a);
    [PreserveSig] int GetInputStreamAttributes(int id, out IMFAttributes a);
    [PreserveSig] int GetOutputStreamAttributes(int id, out IMFAttributes a);
    [PreserveSig] int DeleteInputStream(int id);
    [PreserveSig] int AddInputStreams(int n, [In, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 0)] int[] ids);
    [PreserveSig] int GetInputAvailableType(int id, int idx, out IMFMediaType t);
    [PreserveSig] int GetOutputAvailableType(int id, int idx, out IMFMediaType t);
    [PreserveSig] int SetInputType(int id, IMFMediaType t, int flags);
    [PreserveSig] int SetOutputType(int id, IMFMediaType t, int flags);
    [PreserveSig] int GetInputCurrentType(int id, out IMFMediaType t);
    [PreserveSig] int GetOutputCurrentType(int id, out IMFMediaType t);
    [PreserveSig] int GetInputStatus(int id, out int flags);
    [PreserveSig] int GetOutputStatus(out int flags);
    [PreserveSig] int SetOutputBounds(long lower, long upper);
    [PreserveSig] int ProcessEvent(int id, IntPtr evt);
    [PreserveSig] int ProcessMessage(int msg, IntPtr param);
    [PreserveSig] int ProcessInput(int id, IMFSample s, int flags);
    [PreserveSig] int ProcessOutput(int flags, int count, [In, Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 1)] MftOutBuf[] bufs, out int status);
}

[ComImport, Guid("901db4c7-31ce-41a2-85dc-8fa0bf41b8da"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface ICodecAPI
{
    [PreserveSig] int IsSupported([In] ref Guid api);
    [PreserveSig] int IsModifiable([In] ref Guid api);
    void _GetParameterRange(); void _GetParameterValues(); void _GetDefaultValue();
    [PreserveSig] int GetValue([In] ref Guid api, out object v);
    [PreserveSig] int SetValue([In] ref Guid api, [In] ref object v);
}

static class Mf
{
    [DllImport("mfplat.dll")] static extern int MFStartup(int version, int flags);
    [DllImport("mfplat.dll")] public static extern int MFCreateMediaType(out IMFMediaType t);
    [DllImport("mfplat.dll")] public static extern int MFCreateSample(out IMFSample s);
    [DllImport("mfplat.dll")] public static extern int MFCreateMemoryBuffer(int max, out IMFMediaBuffer b);
    [DllImport("mfplat.dll")] static extern int MFTEnumEx(Guid cat, int flags, MftTypeInfo inType, MftTypeInfo outType, out IntPtr acts, out int n);

    public static Guid Video = new Guid("73646976-0000-0010-8000-00AA00389B71");
    public static Guid Audio = new Guid("73647561-0000-0010-8000-00AA00389B71");
    public static Guid H264 = new Guid("34363248-0000-0010-8000-00AA00389B71");
    // MFVideoFormat_AV1 — FOURCC 'AV01'. Декодер даёт бесплатное расширение
    // «AV1 Video Extension» из Microsoft Store; в чистой Windows его может не быть.
    public static Guid AV1 = new Guid("31305641-0000-0010-8000-00AA00389B71");
    public static Guid NV12 = new Guid("3231564E-0000-0010-8000-00AA00389B71");
    public static Guid Float = new Guid("00000003-0000-0010-8000-00AA00389B71");
    public static Guid Pcm = new Guid("00000001-0000-0010-8000-00AA00389B71");
    public static Guid Opus = new Guid("0000704F-0000-0010-8000-00AA00389B71");
    public static Guid MajorType = new Guid("48eba18e-f8c9-4687-bf11-0a74c9f96a8f");
    public static Guid SubType = new Guid("f7e34c9a-42e8-4714-b74b-cb29d72c35e5");
    public static Guid FrameSize = new Guid("1652c33d-d6b2-4012-b834-72030849a37d");
    public static Guid FrameRate = new Guid("c459a2e8-3d2c-4e44-b132-fee5156c7bb0");
    public static Guid DefaultStride = new Guid("644b4e48-1e02-4516-b0eb-c01ca9d49ac6");
    public static Guid Aperture = new Guid("d7388766-18fe-48c6-a177-ee894867c8c4");
    public static Guid Channels = new Guid("37e48bf5-645e-4c5b-89de-ada9e29b696a");
    public static Guid Rate = new Guid("5faeeae7-0290-4c31-9e8a-c534f68d9dba");
    public static Guid Bits = new Guid("f2deb57f-40fa-4764-aa33-ed4f2d1ff669");
    public static Guid BlockAlign = new Guid("322de230-9eeb-43bd-ab7a-ff412251541d");
    public static Guid AvgBytes = new Guid("1aab75c8-cfef-451c-ab95-ac034b8e1731");
    public static Guid UserData = new Guid("b6bc765f-4c3b-40a4-bd51-2535b66fe09d");
    public static Guid CleanPoint = new Guid("9cdf01d8-a0f0-43ba-b077-eaa06cbd728a");
    // MF_LOW_LATENCY и CODECAPI_AVLowLatencyMode — один и тот же ключ.
    public static Guid LowLatency = new Guid("9c27891a-ed7a-40e1-88e8-b22727a024ee");
    public static Guid FriendlyName = new Guid("314ffbae-5b41-4c95-9c19-4e7d586face3");
    public static Guid CatVideoDec = new Guid("d6c02d4b-6833-45b4-971a-05a4b04bab91");
    public static Guid CatAudioDec = new Guid("9ea73fb4-ef7a-4559-8d5d-719d8f0426c7");
    public static Guid ClsidH264Dec = new Guid("62CE7E72-4C71-4d20-B15D-452831A87D9D");
    public static Guid IidTransform = new Guid("bf94c121-5b05-4e6f-8000-ba598961414d");

    public const int NeedMoreInput = unchecked((int)0xC00D6D72);
    public const int StreamChange = unchecked((int)0xC00D6D61);
    public const int NotAccepting = unchecked((int)0xC00D36B5);
    public const int ProvidesSamples = 0x100;
    public const int MsgFlush = 0, MsgBeginStreaming = 0x10000000, MsgStartOfStream = 0x10000003;
    public const int EnumSync = 0x1, EnumLocal = 0x10, EnumSort = 0x40;

    static readonly object lk = new object();
    static bool started;
    public static string StartError = "";

    /// Включить Media Foundation. Один раз на процесс; true — можно пользоваться.
    public static bool Start()
    {
        lock (lk)
        {
            if (started) return true;
            try
            {
                int hr = MFStartup(0x20070, 0);
                if (hr < 0) { StartError = "MFStartup 0x" + hr.ToString("X8"); return false; }
                started = true;
                return true;
            }
            catch (Exception e)
            {
                // В редакциях Windows «N» Media Foundation нет вовсе.
                StartError = e.Message;
                return false;
            }
        }
    }

    /// Найти преобразователи по типу входа (и выхода). Имена — для отчёта.
    public static List<IMFActivate> Enum(Guid cat, int flags, Guid major, Guid inSub, Guid outSub, List<string> names)
    {
        List<IMFActivate> r = new List<IMFActivate>();
        IntPtr arr;
        int n;
        MftTypeInfo o = outSub == Guid.Empty ? null : new MftTypeInfo(major, outSub);
        int hr = MFTEnumEx(cat, flags, new MftTypeInfo(major, inSub), o, out arr, out n);
        if (hr < 0 || arr == IntPtr.Zero) return r;
        for (int i = 0; i < n; i++)
        {
            IntPtr p = Marshal.ReadIntPtr(arr, i * IntPtr.Size);
            if (p == IntPtr.Zero) continue;
            IMFActivate a = (IMFActivate)Marshal.GetObjectForIUnknown(p);
            Marshal.Release(p);
            if (names != null) names.Add(NameOf(a));
            r.Add(a);
        }
        Marshal.FreeCoTaskMem(arr);
        return r;
    }

    public static string NameOf(IMFActivate a)
    {
        string s;
        int len;
        Guid g = FriendlyName;
        try { if (a.GetAllocatedString(ref g, out s, out len) == 0 && s != null) return s; } catch { }
        return "без имени";
    }

    public static void Free(object o)
    {
        if (o != null && Marshal.IsComObject(o)) { try { Marshal.ReleaseComObject(o); } catch { } }
    }

    public static IMFMediaType NewType(Guid major, Guid sub)
    {
        IMFMediaType t;
        Marshal.ThrowExceptionForHR(MFCreateMediaType(out t));
        t.SetGUID(ref MajorType, ref major);
        t.SetGUID(ref SubType, ref sub);
        return t;
    }

    public static IMFSample SampleWith(byte[] b, int off, int len, out IMFMediaBuffer mb)
    {
        Marshal.ThrowExceptionForHR(MFCreateMemoryBuffer(Math.Max(1, len), out mb));
        IntPtr p;
        int max, cur;
        Marshal.ThrowExceptionForHR(mb.Lock(out p, out max, out cur));
        try { Marshal.Copy(b, off, p, len); }
        finally { mb.Unlock(); }
        mb.SetCurrentLength(len);
        IMFSample s;
        Marshal.ThrowExceptionForHR(MFCreateSample(out s));
        s.AddBuffer(mb);
        return s;
    }
}

/// Общая часть синхронного преобразователя: отдать кусок, забрать всё готовое.
/// Выходной буфер — свой, если преобразователь не выдаёт свои (так у декодера
/// H.264 без видеокарты): один на всё время, чтобы не выделять 5 МБ на кадр.
abstract class MftBase : IDisposable
{
    protected IMFTransform Mft;
    protected bool Provides;
    IMFSample outSample;
    IMFMediaBuffer outBuf;
    int outCap;
    protected long Pts;
    public int Errors, Changes;
    public string Name = "";

    protected void StreamInfo()
    {
        MftOutputInfo oi;
        if (Mft.GetOutputStreamInfo(0, out oi) < 0) oi = new MftOutputInfo();
        Provides = (oi.Flags & Mf.ProvidesSamples) != 0;
        int need = Math.Max(oi.Size, MinOut());
        if (!Provides && (outSample == null || outCap < need))
        {
            Mf.Free(outSample); Mf.Free(outBuf);
            outSample = null; outBuf = null;
            Marshal.ThrowExceptionForHR(Mf.MFCreateMemoryBuffer(need, out outBuf));
            Marshal.ThrowExceptionForHR(Mf.MFCreateSample(out outSample));
            outSample.AddBuffer(outBuf);
            outCap = need;
        }
    }

    protected virtual int MinOut() { return 0; }

    /// Выбрать выходной тип заново — после смены размера кадра или формата.
    protected abstract bool PickOutput();

    /// Готовый кусок: указатель и длина действительны только внутри вызова.
    protected abstract void OnOutput(IntPtr p, int len);

    protected int Feed(byte[] b, int off, int len, long dur, bool key)
    {
        IMFMediaBuffer mb;
        IMFSample s = Mf.SampleWith(b, off, len, out mb);
        int n = 0;
        try
        {
            s.SetSampleTime(Pts);
            s.SetSampleDuration(dur);
            Pts += dur;
            if (key) s.SetUINT32(ref Mf.CleanPoint, 1);
            int hr = Mft.ProcessInput(0, s, 0);
            if (hr == Mf.NotAccepting)
            {
                // Декодер ещё держит готовое — забрать и повторить.
                int d = Drain();
                if (d > 0) n += d;
                hr = Mft.ProcessInput(0, s, 0);
            }
            if (hr < 0) { Errors++; return -1; }
        }
        finally { Mf.Free(s); Mf.Free(mb); }
        int k = Drain();
        if (k < 0) return n > 0 ? n : -1;
        return n + k;
    }

    int Drain()
    {
        int n = 0;
        for (int guard = 0; guard < 16; guard++)
        {
            int hr = PullOne();
            if (hr == 0) { n++; continue; }
            if (hr == Mf.NeedMoreInput) return n;
            if (hr == Mf.StreamChange)
            {
                // Сменился размер куска экрана — пересогласовать выход.
                Changes++;
                if (!PickOutput()) { Errors++; return -1; }
                continue;
            }
            Errors++;
            return n > 0 ? n : -1;
        }
        return n;
    }

    int PullOne()
    {
        MftOutBuf[] ob = new MftOutBuf[1];
        IntPtr sp = IntPtr.Zero;
        if (!Provides)
        {
            outBuf.SetCurrentLength(0);
            sp = Marshal.GetComInterfaceForObject(outSample, typeof(IMFSample));
            ob[0].Sample = sp;
        }
        int status, hr;
        try { hr = Mft.ProcessOutput(0, 1, ob, out status); }
        finally { if (sp != IntPtr.Zero) Marshal.Release(sp); }
        if (ob[0].Events != IntPtr.Zero) Marshal.Release(ob[0].Events);
        if (Provides)
        {
            if (ob[0].Sample == IntPtr.Zero) return hr == 0 ? Mf.NeedMoreInput : hr;
            IMFSample got = (IMFSample)Marshal.GetObjectForIUnknown(ob[0].Sample);
            Marshal.Release(ob[0].Sample);
            try
            {
                if (hr != 0) return hr;
                IMFMediaBuffer mb;
                if (got.ConvertToContiguousBuffer(out mb) < 0 || mb == null) return 0;
                try { Emit(mb); } finally { Mf.Free(mb); }
            }
            finally { Mf.Free(got); }
            return 0;
        }
        if (hr != 0) return hr;
        Emit(outBuf);
        return 0;
    }

    protected virtual void Emit(IMFMediaBuffer mb)
    {
        IntPtr p;
        int max, cur;
        if (mb.Lock(out p, out max, out cur) < 0) return;
        try { if (cur > 0) OnOutput(p, cur); }
        finally { mb.Unlock(); }
    }

    public void Flush()
    {
        try { if (Mft != null) Mft.ProcessMessage(Mf.MsgFlush, IntPtr.Zero); } catch { }
    }

    public virtual void Dispose()
    {
        Mf.Free(outSample); Mf.Free(outBuf); Mf.Free(Mft);
        outSample = null; outBuf = null; Mft = null;
    }
}

/// Разбор SPS: размер кадра и, главное, какой матрицей кодер переводил цвета
/// (VUI). Ошибиться с матрицей — значит показать все цвета чуть не такими.
static class H264
{
    public sealed class Sps { public int W, H, Matrix = 2; public bool Full, Vui, Signal; }

    /// Первый NAL нужного типа: начало (после стартового кода) и конец. -1 — нет.
    public static int FindNal(byte[] b, int off, int len, int type, out int end)
    {
        end = -1;
        int stop = off + len, i = off, cur = -1;
        while (i + 2 < stop)
        {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1)
            {
                int sc = (i > off && b[i - 1] == 0) ? i - 1 : i;
                if (cur >= 0) { end = sc; return cur; }
                if (i + 3 < stop && (b[i + 3] & 0x1F) == type) cur = i + 3;
                i += 3;
            }
            else i++;
        }
        if (cur >= 0) { end = stop; return cur; }
        return -1;
    }

    // Открыт и для разбора AV1: там те же чтения по битам, только без экранирования.
    public sealed class Bits
    {
        readonly byte[] b; int pos;
        public Bits(byte[] b) { this.b = b; }
        public int U(int n)
        {
            int v = 0;
            for (int k = 0; k < n; k++)
            {
                if (pos >= b.Length * 8) throw new IndexOutOfRangeException();
                v = (v << 1) | ((b[pos >> 3] >> (7 - (pos & 7))) & 1);
                pos++;
            }
            return v;
        }
        public int Ue()
        {
            int z = 0;
            while (U(1) == 0) if (++z > 31) throw new InvalidDataException();
            return z == 0 ? 0 : (1 << z) - 1 + U(z);
        }
        public int Se() { int k = Ue(); return (k & 1) == 1 ? (k + 1) / 2 : -(k / 2); }
    }

    static byte[] Unescape(byte[] b, int off, int len)
    {
        byte[] o = new byte[len];
        int n = 0, zeros = 0;
        for (int i = off; i < off + len; i++)
        {
            int c = b[i];
            if (zeros >= 2 && c == 3) { zeros = 0; continue; }
            o[n++] = (byte)c;
            zeros = c == 0 ? zeros + 1 : 0;
        }
        Array.Resize(ref o, n);
        return o;
    }

    /// SPS из ключевого кадра (Annex B). null — не нашли или не разобрали.
    public static Sps ParseSps(byte[] b, int off, int len)
    {
        int end;
        int st = FindNal(b, off, len, 7, out end);
        if (st < 0) return null;
        try
        {
            Bits r = new Bits(Unescape(b, st + 1, end - st - 1));
            Sps s = new Sps();
            int profile = r.U(8);
            r.U(16);
            r.Ue();
            int chroma = 1;
            if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83
                || profile == 86 || profile == 118 || profile == 128 || profile == 138 || profile == 139 || profile == 134 || profile == 135)
            {
                chroma = r.Ue();
                if (chroma == 3) r.U(1);
                r.Ue(); r.Ue(); r.U(1);
                if (r.U(1) == 1)
                {
                    int cnt = chroma != 3 ? 8 : 12;
                    for (int k = 0; k < cnt; k++)
                        if (r.U(1) == 1)
                        {
                            int size = k < 6 ? 16 : 64, last = 8, next = 8;
                            for (int j = 0; j < size; j++)
                            {
                                if (next != 0) next = (last + r.Se() + 256) % 256;
                                last = next == 0 ? last : next;
                            }
                        }
                }
            }
            r.Ue();
            int poc = r.Ue();
            if (poc == 0) r.Ue();
            else if (poc == 1) { r.U(1); r.Se(); r.Se(); int n = r.Ue(); for (int k = 0; k < n; k++) r.Se(); }
            r.Ue(); r.U(1);
            int wmb = r.Ue() + 1, hmu = r.Ue() + 1;
            int frameMbsOnly = r.U(1);
            if (frameMbsOnly == 0) r.U(1);
            r.U(1);
            int w = wmb * 16, h = (2 - frameMbsOnly) * hmu * 16;
            if (r.U(1) == 1)
            {
                int cl = r.Ue(), cr = r.Ue(), ct = r.Ue(), cb = r.Ue();
                int cx = (chroma == 1 || chroma == 2) ? 2 : 1;
                int cy = (chroma == 1 ? 2 : 1) * (2 - frameMbsOnly);
                if (chroma == 0) { cx = 1; cy = 2 - frameMbsOnly; }
                w -= (cl + cr) * cx;
                h -= (ct + cb) * cy;
            }
            s.W = w; s.H = h;
            try
            {
                if (r.U(1) == 1)
                {
                    s.Vui = true;
                    if (r.U(1) == 1) { if (r.U(8) == 255) { r.U(16); r.U(16); } }
                    if (r.U(1) == 1) r.U(1);
                    if (r.U(1) == 1)
                    {
                        s.Signal = true;
                        r.U(3);
                        s.Full = r.U(1) == 1;
                        if (r.U(1) == 1) { r.U(8); r.U(8); s.Matrix = r.U(8); }
                    }
                }
            }
            catch { }
            return s;
        }
        catch { return null; }
    }
}

/// Разбор заголовка последовательности AV1 (OBU_SEQUENCE_HEADER) — ради того же,
/// ради чего у H.264 разбираем VUI: какой матрицей и в каком диапазоне кодер
/// переводил цвета. Всё, что стоит до color_config, читаем только чтобы пройти.
static class Av1
{
    public sealed class Seq { public int W, H, Matrix = 2, Depth = 8; public bool Full, Signal, Mono; }

    /// Заголовок последовательности из temporal unit. null — не нашли или не разобрали.
    public static Seq ParseSeq(byte[] b, int off, int len)
    {
        int p = off, stop = off + len;
        while (p < stop)
        {
            int hd = b[p];
            int type = (hd >> 3) & 15;
            bool ext = (hd & 4) != 0, sized = (hd & 2) != 0;
            int o = p + 1 + (ext ? 1 : 0);
            long n = stop - o;
            if (sized)
            {
                n = 0;
                for (int i = 0; i < 8; i++)
                {
                    if (o >= stop) return null;
                    int c = b[o++];
                    n |= (long)(c & 0x7F) << (7 * i);
                    if ((c & 0x80) == 0) break;
                }
            }
            if (n < 0 || o + n > stop) return null;
            if (type == 1)
            {
                byte[] pl = new byte[n];
                Buffer.BlockCopy(b, o, pl, 0, (int)n);
                try { return Read(new H264.Bits(pl)); }
                catch { return null; }
            }
            p = o + (int)n;
        }
        return null;
    }

    static Seq Read(H264.Bits r)
    {
        Seq s = new Seq();
        int profile = r.U(3);
        r.U(1);
        bool reduced = r.U(1) == 1, model = false, delay = false;
        int dl = 0;
        if (reduced) r.U(5);
        else
        {
            if (r.U(1) == 1)
            {
                // timing_info, потом decoder_model_info
                r.U(32); r.U(32);
                if (r.U(1) == 1) Uvlc(r);
                model = r.U(1) == 1;
                if (model) { dl = r.U(5) + 1; r.U(32); r.U(5); r.U(5); }
            }
            delay = r.U(1) == 1;
            int ops = r.U(5) + 1;
            for (int i = 0; i < ops; i++)
            {
                r.U(12);
                if (r.U(5) > 7) r.U(1);
                if (model && r.U(1) == 1) { r.U(dl); r.U(dl); r.U(1); }
                if (delay && r.U(1) == 1) r.U(4);
            }
        }
        int wb = r.U(4) + 1, hb = r.U(4) + 1;
        s.W = r.U(wb) + 1; s.H = r.U(hb) + 1;
        if (!reduced && r.U(1) == 1) { r.U(4); r.U(3); }
        r.U(3);
        if (!reduced)
        {
            r.U(4);
            bool hint = r.U(1) == 1;
            if (hint) r.U(2);
            // seq_choose_screen_content_tools: 1 — «решать покадрово» (2), иначе флаг.
            int screen = r.U(1) == 1 ? 2 : r.U(1);
            if (screen > 0 && r.U(1) == 0) r.U(1);
            if (hint) r.U(3);
        }
        r.U(3);
        // color_config
        bool high = r.U(1) == 1;
        s.Depth = profile == 2 && high ? (r.U(1) == 1 ? 12 : 10) : (high ? 10 : 8);
        s.Mono = profile != 1 && r.U(1) == 1;
        int cp = 2, tc = 2;
        if (r.U(1) == 1) { s.Signal = true; cp = r.U(8); tc = r.U(8); s.Matrix = r.U(8); }
        // sRGB без матрицы — диапазон всегда полный и в потоке не пишется.
        if (!s.Mono && cp == 1 && tc == 13 && s.Matrix == 0) s.Full = true;
        else s.Full = r.U(1) == 1;
        return s;
    }

    static void Uvlc(H264.Bits r)
    {
        int z = 0;
        while (r.U(1) == 0) if (++z >= 32) return;
        if (z > 0) r.U(z);
    }
}

// Путь через видеокарту. Все типы COM приватны для декодера.
static class VideoDX
{
    [ComImport, Guid("eb533d5d-2db6-40f8-97a9-494692014f07"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IManager
    {
        void _Close(); void _Service(); void _Lock(); void _Open();
        [PreserveSig] int ResetDevice(IntPtr device, uint token);
    }
    [ComImport, Guid("9b7e4e00-342c-4106-a19f-4f2704f689f0"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMulti
    {
        void _Enter(); void _Leave();
        [PreserveSig] int SetMultithreadProtected(int enable);
        [PreserveSig] int GetMultithreadProtected();
    }
    [DllImport("mfplat.dll")] static extern int MFCreateDXGIDeviceManager(out uint token, out IManager dev);
    [DllImport("d3d11.dll")] static extern int D3D11CreateDevice(IntPtr adapter, int type, IntPtr soft, int flags,
        IntPtr levels, int count, int sdk, out IntPtr dev, out int lvl, out IntPtr ctx);

    public static bool TryEnable(IMFTransform decoder, IMFAttributes a)
    {
        IntPtr device = IntPtr.Zero, context = IntPtr.Zero, ptr = IntPtr.Zero;
        IManager mgr = null;
        object wrapper = null;
        try
        {
            Guid aware = new Guid("206b4fc8-fcf9-4c51-afe3-9764369e33a0");
            int value, level;
            if (a.GetUINT32(ref aware, out value) != 0 || value == 0) return false;
            // Только штатный видеодрайвер. Без программного D3D и без
            // общего контекста с потоком показа. 0x800 VIDEO_SUPPORT, 0x20 BGRA.
            uint token;
            if (MFCreateDXGIDeviceManager(out token, out mgr) != 0 || mgr == null) return false;
            if (D3D11CreateDevice(IntPtr.Zero, 1, IntPtr.Zero, 0x820, IntPtr.Zero, 0, 7, out device, out level, out context) != 0) return false;
            wrapper = Marshal.GetObjectForIUnknown(context);
            IMulti multi = wrapper as IMulti;
            if (multi == null) return false;
            multi.SetMultithreadProtected(1);
            if (multi.GetMultithreadProtected() == 0 || mgr.ResetDevice(device, token) != 0) return false;
            ptr = Marshal.GetIUnknownForObject(mgr);
            // MFT_MESSAGE_SET_D3D_MANAGER до согласования типов.
            return decoder.ProcessMessage(2, ptr) == 0;
        }
        catch { return false; }
        finally
        {
            if (ptr != IntPtr.Zero) Marshal.Release(ptr);
            Mf.Free(mgr); Mf.Free(wrapper);
            if (context != IntPtr.Zero) Marshal.Release(context);
            if (device != IntPtr.Zero) Marshal.Release(device);
        }
    }
}

/// Декодер картинки из Media Foundation: H.264 или AV1. Выход — NV12 в оперативной памяти.
/// Режим низкой задержки обязателен: без него декодер копит несколько кадров,
/// прежде чем отдать первый, и картинка отстаёт на лишние 100–200 мс.
/// AV1 даёт бесплатное расширение из Microsoft Store — есть оно не везде, поэтому
/// H.264 остаётся основным и запасным путём, а AV1 просим, только найдя декодер.
sealed class VideoDec : MftBase
{
    public bool LowLatency, Av1, D3D11;
    public string How = "";
    public string Codec { get { return Av1 ? "AV1" : "H.264"; } }
    // Раскладка NV12 в выходном буфере: ширина строки, высота плоскости яркости
    // (у декодера она выровнена до 16 — 1088 при кадре 1080) и видимая часть.
    public int W, H, Stride, VisX, VisY, VisW, VisH;
    public Action<IntPtr, int> Out;

    public static VideoDec Create(out string err) { return Create(false, out err); }

    public static VideoDec Create(bool gpu, out string err)
    {
        err = "";
        if (!Mf.Start()) { err = "Media Foundation недоступна: " + Mf.StartError; return null; }
        IMFTransform t = null;
        string name = "", how = "";
        try
        {
            t = (IMFTransform)Activator.CreateInstance(Type.GetTypeFromCLSID(Mf.ClsidH264Dec));
            name = "Microsoft H264 Video Decoder MFT";
            how = "CLSID_CMSH264DecoderMFT";
        }
        catch (Exception e) { err = e.Message; }
        if (t == null)
        {
            List<string> names = new List<string>();
            List<IMFActivate> l = Mf.Enum(Mf.CatVideoDec, Mf.EnumSync | Mf.EnumLocal | Mf.EnumSort, Mf.Video, Mf.H264, Mf.NV12, names);
            for (int i = 0; i < l.Count && t == null; i++)
            {
                object o;
                Guid iid = Mf.IidTransform;
                if (l[i].ActivateObject(ref iid, out o) == 0) { t = o as IMFTransform; name = names[i]; how = "MFTEnumEx"; }
            }
            foreach (IMFActivate a in l) Mf.Free(a);
        }
        if (t == null)
        {
            err = "в системе нет декодера H.264 (редакция Windows «N» без пакета мультимедиа?)" + (err.Length > 0 ? ": " + err : "");
            return null;
        }
        VideoDec d = new VideoDec();
        d.Mft = t; d.Name = name; d.How = how;
        try
        {
            d.Setup(Mf.H264, 0, 0, gpu);
            return d;
        }
        catch (Exception e)
        {
            err = "декодер не настроился: " + e.Message;
            d.Dispose();
            return null;
        }
    }

    // Есть ли декодер AV1, узнаём один раз за запуск: адрес канала картинки
    // спрашивается при каждом подключении, а перебор MFTEnumEx небыстрый.
    // Только синхронные: с асинхронными аппаратными MftBase работать не умеет.
    const int Av1Flags = Mf.EnumSync | Mf.EnumLocal | Mf.EnumSort;
    static readonly object av1Lk = new object();
    static bool av1Probed;
    static List<string> av1Names = new List<string>();
    /// AV1 подвёл — просим только H.264. Не до конца запуска, а на десять
    /// минут: сбой бывает разовым (переход компьютера на экран блокировки), а один
    /// зритель без AV1 держит на H.264 всех, кто смотрит, — и телефон тоже.
    public static volatile bool Av1Broken;
    public static volatile string Av1Why = "";
    static int av1BrokenAt;

    /// Имена найденных декодеров AV1; пусто — нет ни одного.
    public static List<string> Av1Found()
    {
        lock (av1Lk)
        {
            if (!av1Probed)
            {
                av1Probed = true;
                if (Mf.Start())
                {
                    List<string> names = new List<string>();
                    try { foreach (IMFActivate a in Mf.Enum(Mf.CatVideoDec, Av1Flags, Mf.Video, Mf.AV1, Mf.NV12, names)) Mf.Free(a); }
                    catch { names.Clear(); }
                    av1Names = names;
                }
            }
            return new List<string>(av1Names);
        }
    }

    public static bool Av1Usable()
    {
        if (Av1Broken && Environment.TickCount - av1BrokenAt > 600000) { Av1Broken = false; Av1Why = ""; }
        return !Av1Broken && Av1Found().Count > 0;
    }

    public static void Av1Fail(string why) { Av1Why = why; av1BrokenAt = Environment.TickCount; Av1Broken = true; }

    /// Декодер AV1. w×h — размер кадра из заголовка сообщения: без размера
    /// во входном типе декодеры AV1 тип не принимают (у H.264 размер берётся
    /// из SPS). Сменится размер — придёт новый заголовок последовательности
    /// и смена формата на выходе, как у H.264.
    public static VideoDec CreateAv1(int w, int h, out string err) { return CreateAv1(w, h, false, out err); }

    public static VideoDec CreateAv1(int w, int h, bool gpu, out string err)
    {
        err = "";
        if (!Mf.Start()) { err = "Media Foundation недоступна: " + Mf.StartError; return null; }
        List<string> names = new List<string>();
        List<IMFActivate> l = Mf.Enum(Mf.CatVideoDec, Av1Flags, Mf.Video, Mf.AV1, Mf.NV12, names);
        VideoDec d = null;
        for (int i = 0; i < l.Count && d == null; i++)
        {
            object o;
            Guid iid = Mf.IidTransform;
            if (l[i].ActivateObject(ref iid, out o) != 0) continue;
            IMFTransform t = o as IMFTransform;
            if (t == null) continue;
            VideoDec x = new VideoDec();
            x.Mft = t; x.Name = names[i]; x.How = "MFTEnumEx"; x.Av1 = true;
            try { x.Setup(Mf.AV1, w, h, gpu); d = x; }
            catch (Exception e) { err = "«" + names[i] + "» не настроился: " + e.Message; x.Dispose(); }
        }
        foreach (IMFActivate a in l) Mf.Free(a);
        if (d == null && l.Count == 0) err = "в Windows нет декодера AV1 (расширение «AV1 Video Extension» из Microsoft Store)";
        return d;
    }

    void Setup(Guid sub, int w, int h, bool gpu)
    {
        IMFAttributes a;
        if (Mft.GetAttributes(out a) == 0 && a != null)
        {
            try
            {
                a.SetUINT32(ref Mf.LowLatency, 1);
                if (gpu) D3D11 = VideoDX.TryEnable(Mft, a);
            }
            finally { Mf.Free(a); }
        }
        ICodecAPI c = Mft as ICodecAPI;
        if (c != null)
        {
            object v = (uint)1;
            Guid g = Mf.LowLatency;
            try { LowLatency = c.SetValue(ref g, ref v) == 0; } catch { }
        }
        IMFMediaType it = Mf.NewType(Mf.Video, sub);
        try
        {
            // Размер (и частота — та же 1/60 с, что в длительности кусков) — только для AV1.
            if (w > 0 && h > 0)
            {
                it.SetUINT64(ref Mf.FrameSize, ((long)w << 32) | (uint)h);
                it.SetUINT64(ref Mf.FrameRate, (60L << 32) | 1);
            }
            Marshal.ThrowExceptionForHR(Mft.SetInputType(0, it, 0));
        }
        finally { Mf.Free(it); }
        if (!PickOutput()) throw new IOException("декодер не отдаёт NV12");
        Mft.ProcessMessage(Mf.MsgBeginStreaming, IntPtr.Zero);
        Mft.ProcessMessage(Mf.MsgStartOfStream, IntPtr.Zero);
    }

    protected override bool PickOutput()
    {
        for (int i = 0; i < 64; i++)
        {
            IMFMediaType t;
            if (Mft.GetOutputAvailableType(0, i, out t) != 0 || t == null) return false;
            try
            {
                Guid sub;
                if (t.GetGUID(ref Mf.SubType, out sub) != 0 || sub != Mf.NV12) continue;
                if (Mft.SetOutputType(0, t, 0) != 0) continue;
                Layout(t);
                StreamInfo();
                return true;
            }
            finally { Mf.Free(t); }
        }
        return false;
    }

    void Layout(IMFMediaType t)
    {
        long fs;
        if (t.GetUINT64(ref Mf.FrameSize, out fs) == 0) { W = (int)(fs >> 32); H = (int)(fs & 0xFFFFFFFF); }
        int st;
        Stride = t.GetUINT32(ref Mf.DefaultStride, out st) == 0 && st != 0 ? Math.Abs(st) : W;
        byte[] ap = new byte[16];
        int got;
        VisX = 0; VisY = 0; VisW = W; VisH = H;
        if (t.GetBlob(ref Mf.Aperture, ap, 16, out got) == 0 && got >= 16)
        {
            // MFVideoArea: смещения {дробь, целое} по 16 бит, потом размер.
            int ox = BitConverter.ToInt16(ap, 2), oy = BitConverter.ToInt16(ap, 6);
            int cx = BitConverter.ToInt32(ap, 8), cy = BitConverter.ToInt32(ap, 12);
            if (cx > 0 && cy > 0 && ox >= 0 && oy >= 0 && ox + cx <= W && oy + cy <= H) { VisX = ox; VisY = oy; VisW = cx; VisH = cy; }
        }
    }

    // На видеокарте обычный Lock допускает запись и обратную копию.
    // Запрашиваем только чтение и только для проверенной раскладки NV12.
    [ComImport, Guid("33ae5ea6-4316-436f-8ddd-d73d22f829ec"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IBuffer2
    {
        void _Lock2D();
        [PreserveSig] int Unlock2D();
        void _Scan(); void _Format(); void _Length(); void _CopyTo(); void _CopyFrom();
        [PreserveSig] int Lock2DSize(int flags, out IntPtr scan, out int pitch, out IntPtr start, out uint length);
    }

    protected override void Emit(IMFMediaBuffer mb)
    {
        IBuffer2 surface = D3D11 ? mb as IBuffer2 : null;
        IntPtr scan, start;
        int pitch;
        uint size;
        if (surface != null && surface.Lock2DSize(1, out scan, out pitch, out start, out size) == 0)
        {
            try
            {
                if (scan != IntPtr.Zero && scan == start && pitch == Stride && pitch >= W && W > 0 && H > 0
                    && (H & 1) == 0 && size <= int.MaxValue && (long)pitch * H / 2 * 3 == size)
                {
                    OnOutput(scan, (int)size);
                    return;
                }
            }
            finally { surface.Unlock2D(); }
        }
        base.Emit(mb);
    }

    protected override int MinOut() { return Stride * H * 3 / 2; }

    public int Decode(byte[] b, int off, int len, bool key) { return Feed(b, off, len, 166667, key); }

    protected override void OnOutput(IntPtr p, int len)
    {
        Action<IntPtr, int> o = Out;
        if (o != null) o(p, len);
    }

    /// Где в буфере начинается плоскость цвета. Берём высоту из длины данных:
    /// так не важно, выровнял ли декодер высоту до 16 и сказал ли об этом.
    public int PlaneH(int len)
    {
        if (Stride <= 0) return H;
        long ph = (long)len * 2 / 3 / Stride;
        if ((long)Stride * ph * 3 / 2 == len && ph >= VisY + VisH) return (int)ph;
        return H;
    }
}

/// Перевод NV12 → BGRA. Таблицы на 1024 долях вместо умножений с плавающей
/// точкой, строки делятся между ядрами: кадр 2560×1440 — несколько миллисекунд.
static unsafe class Yuv
{
    public sealed class Tab
    {
        public int[] Y = new int[256], RV = new int[256], GU = new int[256], GV = new int[256], BU = new int[256];
        public bool Bt709, Full;
        public string Name { get { return (Bt709 ? "BT.709" : "BT.601") + (Full ? ", полный диапазон" : ", ограниченный диапазон"); } }
    }

    static readonly Tab[] tabs = new Tab[4];

    public static Tab Get(bool bt709, bool full)
    {
        int i = (bt709 ? 1 : 0) + (full ? 2 : 0);
        lock (tabs)
        {
            if (tabs[i] == null) tabs[i] = Make(bt709, full);
            return tabs[i];
        }
    }

    static Tab Make(bool bt709, bool full)
    {
        Tab t = new Tab();
        t.Bt709 = bt709; t.Full = full;
        double kr = bt709 ? 0.2126 : 0.299, kb = bt709 ? 0.0722 : 0.114, kg = 1 - kr - kb;
        double ys = full ? 1.0 : 255.0 / 219.0, cs = full ? 1.0 : 255.0 / 224.0;
        int yo = full ? 0 : 16;
        double rv = 2 * (1 - kr) * cs, bu = 2 * (1 - kb) * cs;
        double gu = -2 * (1 - kb) * kb / kg * cs, gv = -2 * (1 - kr) * kr / kg * cs;
        for (int i = 0; i < 256; i++)
        {
            t.Y[i] = (int)Math.Round((i - yo) * ys * 1024) + 512;
            t.RV[i] = (int)Math.Round((i - 128) * rv * 1024);
            t.GU[i] = (int)Math.Round((i - 128) * gu * 1024);
            t.GV[i] = (int)Math.Round((i - 128) * gv * 1024);
            t.BU[i] = (int)Math.Round((i - 128) * bu * 1024);
        }
        return t;
    }

    /// Уплотнённый NV12 (строки яркости ровно по w, потом строки цвета по чётной ширине).
    public static int Size(int w, int h) { return w * h + ((w + 1) & ~1) * ((h + 1) / 2); }

    public static void Convert(byte[] src, int w, int h, IntPtr dst, int dstStride, Tab t)
    {
        GCHandle hs = GCHandle.Alloc(src, GCHandleType.Pinned);
        GCHandle[] ht = new GCHandle[] {
            GCHandle.Alloc(t.Y, GCHandleType.Pinned), GCHandle.Alloc(t.RV, GCHandleType.Pinned), GCHandle.Alloc(t.GU, GCHandleType.Pinned),
            GCHandle.Alloc(t.GV, GCHandleType.Pinned), GCHandle.Alloc(t.BU, GCHandleType.Pinned) };
        try
        {
            IntPtr ps = hs.AddrOfPinnedObject();
            IntPtr py = ht[0].AddrOfPinnedObject(), prv = ht[1].AddrOfPinnedObject(), pgu = ht[2].AddrOfPinnedObject();
            IntPtr pgv = ht[3].AddrOfPinnedObject(), pbu = ht[4].AddrOfPinnedObject();
            int pairs = (h + 1) / 2;
            int bands = Math.Max(1, Math.Min(pairs, Environment.ProcessorCount * 2));
            int cw = (w + 1) & ~1;
            Parallel.For(0, bands, delegate(int band)
            {
                int p0 = (int)((long)pairs * band / bands), p1 = (int)((long)pairs * (band + 1) / bands);
                byte* s = (byte*)ps;
                int* Y = (int*)py, RV = (int*)prv, GU = (int*)pgu, GV = (int*)pgv, BU = (int*)pbu;
                byte* uvBase = s + (long)w * h;
                for (int p = p0; p < p1; p++)
                {
                    byte* uv = uvBase + (long)p * cw;
                    for (int dy = 0; dy < 2; dy++)
                    {
                        int y = p * 2 + dy;
                        if (y >= h) break;
                        byte* ys = s + (long)y * w;
                        uint* d = (uint*)((byte*)dst + (long)y * dstStride);
                        for (int x = 0; x < w; x += 2)
                        {
                            int u = uv[x], v = uv[x + 1];
                            int rv = RV[v], guv = GU[u] + GV[v], bu = BU[u];
                            int yy = Y[ys[x]];
                            d[x] = Px(yy + rv, yy + guv, yy + bu);
                            if (x + 1 < w)
                            {
                                yy = Y[ys[x + 1]];
                                d[x + 1] = Px(yy + rv, yy + guv, yy + bu);
                            }
                        }
                    }
                }
            });
        }
        finally
        {
            hs.Free();
            foreach (GCHandle g in ht) g.Free();
        }
    }

    static uint Px(int r, int g, int b)
    {
        r >>= 10; g >>= 10; b >>= 10;
        if ((uint)r > 255) r = r < 0 ? 0 : 255;
        if ((uint)g > 255) g = g < 0 ? 0 : 255;
        if ((uint)b > 255) b = b < 0 ? 0 : 255;
        return 0xFF000000u | ((uint)r << 16) | ((uint)g << 8) | (uint)b;
    }

    /// Один пиксель — для проверки цветов против снимка экрана.
    public static void One(byte[] src, int w, int h, int x, int y, Tab t, out int r, out int g, out int b)
    {
        int cw = (w + 1) & ~1;
        int yy = t.Y[src[y * w + x]];
        int o = w * h + (y / 2) * cw + (x & ~1);
        int u = src[o], v = src[o + 1];
        r = Math.Max(0, Math.Min(255, (yy + t.RV[v]) >> 10));
        g = Math.Max(0, Math.Min(255, (yy + t.GU[u] + t.GV[v]) >> 10));
        b = Math.Max(0, Math.Min(255, (yy + t.BU[u]) >> 10));
    }

    public static void CopyRows(IntPtr dst, int dstStride, byte[] src, int w, int h)
    {
        int row = w * 4;
        for (int y = 0; y < h; y++) Marshal.Copy(src, y * row, dst + y * dstStride, row);
    }
}

// ======================================================================
// Вывод картинки мимо WPF — Direct3D 11, как у Moonlight (docs\zaderzhka\
// moonlight.md, 3.2 и 5.2). Через WPF кадр шёл так: процессор переводил NV12
// в BGRA, WriteableBitmap отдавал его потоку отрисовки WPF, тот на своём такте
// выгружал картинку в видеокарту и сдавал композитору Windows — лишняя копия и,
// по оценке, кадр-два задержки. Здесь кадр сразу уходит в текстуру, цвет
// переводит видеокарта, и Present(0) отдаёт его композитору без очереди WPF.
//
// Почему отдельное окно-подложка, а не DirectComposition в самом окне.
// Проверено опытом 16.10.2026: визуал DirectComposition всегда ложится ПОВЕРХ
// содержимого окна WPF (и с topmost=FALSE — тот только ставит его под дочерние
// окна), то есть закрыл бы панель, подсказки, статистику и курсор. Дочернее
// окно с видео сделало бы то же самое и вдобавок отняло бы мышь. Поэтому видео
// живёт в своём окне без рамки ровно под окном просмотра, а окно просмотра
// сделано прозрачным там, где ничего не нарисовано (DwmEnableBlurBehindWindow
// с пустой областью — приём Chromium и mpv; «стекло» DwmExtendFrameIntoClientArea
// в Windows 11 заливает такие места цветом рамки). Мышь и клавиатура остаются
// у WPF как были: окно просмотра по-прежнему целое и ловит ввод всей площадью,
// а подложка выключена (WS_DISABLED) и фокуса не берёт.
//
// Все вызовы — напрямую по таблице методов COM (без RCW): так объекты Direct3D
// не попадают в правила потоков COM у .NET, и всё живёт в потоке показа.
// ======================================================================

[StructLayout(LayoutKind.Sequential)] struct GTexDesc { public int W, H, Mips, Array, Format, SampleCount, SampleQuality, Usage, Bind, Cpu, Misc; }
[StructLayout(LayoutKind.Sequential)] struct GBufDesc { public int Size, Usage, Bind, Cpu, Misc, Stride; }
[StructLayout(LayoutKind.Sequential)] struct GSamplerDesc { public int Filter, U, V, W; public float Bias; public int Aniso, Cmp; public float B0, B1, B2, B3, MinLod, MaxLod; }
[StructLayout(LayoutKind.Sequential)] struct GViewport { public float X, Y, W, H, MinZ, MaxZ; }
[StructLayout(LayoutKind.Sequential)] struct GSwapDesc { public int W, H, Format, Stereo, SampleCount, SampleQuality, Usage, Buffers, Scaling, Effect, Alpha, Flags; }
[StructLayout(LayoutKind.Sequential)] struct GRect { public int L, T, R, B; }
[StructLayout(LayoutKind.Sequential)] struct GPoint { public int X, Y; }

/// Журнал программы (правило владельца «всегда вести журнал»): запуск, поиск и
/// вход, каждое открытие и обрыв канала с причиной, качество и кодек,
/// обновление, все сбои. По нему разбирают и поломки, и попытки чужого входа.
/// Лежит рядом с настройками (view.log — имя прежнее, чтобы не искать заново);
/// дорос до 512 КБ — уходит в view.old.log, и журнал начинается заново.
/// Секретов здесь нет и быть не должно: ни кода, ни пропуска, ни адресов со
/// входом — только адрес компьютера (хост и порт) и текст ошибки.
/// Не записалось — молча: из-за журнала программа падать не должна.
static class Diag
{
    static readonly object lk = new object();
    const long MaxBytes = 512 * 1024;
    /// Снимки (--shot): выдуманные компьютеры в настоящий журнал не пишем.
    public static bool Off;
    // Частые события — не чаще раза в минуту на ключ, остальное счётом.
    static readonly Dictionary<string, long> rareAt = new Dictionary<string, long>();
    static readonly Dictionary<string, int> rareSkip = new Dictionary<string, int>();

    public static string File()
    {
        return System.IO.Path.Combine(Program.NoteDir ?? Store.DefaultDir(), "view.log");
    }

    public static string OldFile()
    {
        return System.IO.Path.Combine(Program.NoteDir ?? Store.DefaultDir(), "view.old.log");
    }

    public static void Log(string s)
    {
        if (Off) return;
#if RYADOM_STEND
        if (string.IsNullOrEmpty(Program.NoteDir)) return;
#endif
        // В строку попадает и то, что прислала сеть (имя ПК из ответа поиска, текст
        // отказа входа): перевод строки внутри записи — только с отступом, чтобы
        // нельзя было подделать отдельную строку журнала; длина — с потолком.
        s = (s ?? "").Replace("\r\n", "\n").Replace('\r', '\n');
        if (s.Length > 8000) s = s.Substring(0, 8000) + "…";
        s = s.Replace("\n", "\r\n    ");
        try
        {
            lock (lk)
            {
                string f = File();
                Directory.CreateDirectory(System.IO.Path.GetDirectoryName(f));
                FileInfo fi = new FileInfo(f);
                if (fi.Exists && fi.Length > MaxBytes)
                {
                    string o = OldFile();
                    if (System.IO.File.Exists(o)) System.IO.File.Delete(o);
                    System.IO.File.Move(f, o);
                }
                System.IO.File.AppendAllText(f, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff ") + "v" + Program.Version + " " + s + "\r\n", Encoding.UTF8);
            }
        }
        catch { }
    }

    /// Событие, которое может сыпаться (канал переподключается каждые 2 с, пока
    /// компьютер выключен): первое пишется сразу, дальше по ключу — не чаще раза
    /// в минуту, с числом пропущенных за это время.
    public static void Rare(string key, string s)
    {
        int skipped;
        List<string> over = null;
        lock (rareAt)
        {
            long now = Clock.Ms, at;
            // Ключи с адресом из сети (поиск) могли бы расти без конца — после
            // 500 счёт сбрасывается целиком, недосчитанное дописывается ниже.
            if (rareAt.Count > 500) over = TakeLocked();
            if (rareAt.TryGetValue(key, out at) && now - at < 60000)
            {
                rareSkip.TryGetValue(key, out skipped);
                rareSkip[key] = skipped + 1;
                rareLast[key] = s;
                skipped = -1;
            }
            else
            {
                rareAt[key] = now;
                rareSkip.TryGetValue(key, out skipped);
                rareSkip[key] = 0;
            }
        }
        if (over != null) foreach (string l in over) Log(l);
        if (skipped >= 0) Log(s + (skipped > 0 ? " (и ещё " + skipped + " " + Raz(skipped) + " за минуту до этого)" : ""));
    }

    /// «раз» / «раза» по числу: 1 раз, 2 раза, 5 раз, 12 раз, 22 раза.
    static string Raz(int n)
    {
        int d = n % 10, h = n % 100;
        return d >= 2 && d <= 4 && (h < 12 || h > 14) ? "раза" : "раз";
    }

    /// Недосчитанное строками и чистый лист: под lock (rareAt).
    static List<string> TakeLocked()
    {
        List<string> lines = new List<string>();
        foreach (KeyValuePair<string, int> k in rareSkip)
        {
            if (k.Value == 0) continue;
            string last;
            rareLast.TryGetValue(k.Key, out last);
            lines.Add("ещё " + k.Value + " " + Raz(k.Value) + " за последнюю минуту, последнее: " + last);
        }
        rareAt.Clear(); rareSkip.Clear(); rareLast.Clear();
        return lines;
    }

    static readonly Dictionary<string, string> rareLast = new Dictionary<string, string>();

    /// Дописать счёт пропущенного, которое так и не повторилось после минуты:
    /// при закрытии окна просмотра и выходе — иначе он пропал бы.
    /// Счёт заодно обнуляется: следующий сеанс просмотра пишет свои «открыт» и
    /// «связь есть» сразу, а не в счёт прошлого.
    public static void Flush()
    {
        List<string> lines;
        lock (rareAt) lines = TakeLocked();
        foreach (string l in lines) Log(l);
    }

    /// Сбой, которого быть не должно, — с полной трассой, не чаще раза в минуту на место.
    public static void Fail(string where, Exception e)
    {
        Rare("сбой " + where, "СБОЙ (" + where + "): " + (e != null ? e.ToString() : "неизвестно"));
    }

    [DllImport("user32.dll")] static extern bool EnumDisplayMonitors(IntPtr dc, IntPtr clip, MonProc cb, IntPtr d);
    delegate bool MonProc(IntPtr mon, IntPtr dc, ref GRect r, IntPtr d);
    [DllImport("shcore.dll")] static extern int GetDpiForMonitor(IntPtr mon, int type, out uint x, out uint y);

    /// Первая строка запуска: версия, Windows, разрядность, .NET, мониторы с
    /// масштабом. Без этого по журналу не понять, на чём всё случилось.
    public static void Start(string mode)
    {
        if (Off) return;
        StringBuilder b = new StringBuilder();
        b.Append("=== запуск").Append(mode.Length > 0 ? " (" + mode + ")" : "").Append(": «Компьютер рядом» для Windows, версия ").Append(Program.Version);
        try
        {
            using (Microsoft.Win32.RegistryKey k = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SOFTWARE\Microsoft\Windows NT\CurrentVersion"))
                if (k != null)
                {
                    // Windows 11 в реестре до сих пор зовёт себя «Windows 10» — отличаем по сборке.
                    string prod = "" + k.GetValue("ProductName", "Windows"), build = "" + k.GetValue("CurrentBuild", "?");
                    int bn;
                    if (int.TryParse(build, out bn) && bn >= 22000) prod = prod.Replace("Windows 10", "Windows 11");
                    b.Append("; ").Append(prod).Append(' ').Append(k.GetValue("DisplayVersion", k.GetValue("ReleaseId", "")))
                     .Append(", сборка ").Append(build).Append('.').Append(k.GetValue("UBR", "0"));
                }
        }
        catch { b.Append("; ").Append(Environment.OSVersion.VersionString); }
        b.Append(", ").Append(Environment.Is64BitOperatingSystem ? "64" : "32").Append("-бит Windows, процесс ").Append(IntPtr.Size * 8).Append(" бит");
        try
        {
            using (Microsoft.Win32.RegistryKey k = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SOFTWARE\Microsoft\NET Framework Setup\NDP\v4\Full"))
                b.Append(", .NET 4 выпуск ").Append(k != null ? k.GetValue("Release", "?") : "?");
        }
        catch { }
        b.Append("; масштаб ").Append(Program.PerMonitor ? "свой у каждого монитора" : "как у основного монитора");
        try
        {
            List<string> mons = new List<string>();
            EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, delegate(IntPtr m, IntPtr dc, ref GRect r, IntPtr d)
            {
                uint x = 96, y;
                try { GetDpiForMonitor(m, 0, out x, out y); } catch { }   // Windows 8.1 и новее
                mons.Add((r.R - r.L) + "×" + (r.B - r.T) + " " + Math.Round(x * 100.0 / 96) + " %" + (r.L == 0 && r.T == 0 ? " (основной)" : ""));
                return true;
            }, IntPtr.Zero);
            b.Append("; мониторы: ").Append(mons.Count > 0 ? string.Join(", ", mons.ToArray()) : "не узнал");
        }
        catch { }
        try { b.Append("; папка программы: ").Append(System.IO.Path.GetDirectoryName(System.Reflection.Assembly.GetEntryAssembly().Location)); } catch { }
        Log(b.ToString());
    }
}

/// Запись проверки (20.10.2026, docs\proverka.md) — как в приложении для Android
/// (Diag.java): раз в секунду строка с цифрами звука, картинки и сети, раз в 10 с —
/// пачкой на компьютер (POST /diag), он кладёт их в txt\diag рядом со своими
/// цифрами за те же секунды. Владелец ничего не пересылает сам. Не дошло — копим
/// до двух минут и шлём следующей пачкой.
sealed class DiagSend
{
    const int MaxLines = 120;
    readonly StringBuilder buf = new StringBuilder();
    int lines;
    long sentAt = -100000;
    volatile bool busy;
    volatile string net = "";
    long netAt = -100000;
    volatile bool netBusy;

    /// Строка за секунду; время и сеть дописываются здесь.
    public void Add(string line)
    {
        lock (buf)
        {
            if (lines >= MaxLines)
            {
                buf.Remove(0, buf.ToString().IndexOf('\n') + 1);
                lines--;
            }
            buf.Append(DateTime.Now.ToString("HH:mm:ss")).Append(' ').Append(Net()).Append(" | ").Append(line).Append('\n');
            lines++;
        }
    }

    /// Пора — отправить накопленное (в своём потоке).
    public void MaybeSend(Url u, string token, string note)
    {
        long now = Clock.Ms;
        if (busy || u == null || now - sentAt < 10000) return;
        string body;
        int sent;
        lock (buf)
        {
            if (lines == 0) return;
            body = (string.IsNullOrEmpty(note) ? "" : "# " + note + "\n") + buf;
            sent = lines;
        }
        sentAt = now;
        busy = true;
        ThreadPool.QueueUserWorkItem(delegate
        {
            try
            {
                Resp r = Http.Post(u, "/diag?d=Windows", token, Encoding.UTF8.GetBytes(body), 8000);
                if (r.Code == 204)
                    lock (buf)
                    {
                        // Отдаём ровно то, что ушло: за время отправки могли прийти новые строки.
                        string s = buf.ToString();
                        int cut = 0;
                        for (int i = 0; i < sent && cut >= 0; i++) cut = s.IndexOf('\n', cut) + 1;
                        if (cut > 0) buf.Remove(0, cut);
                        lines = Math.Max(0, lines - sent);
                    }
            }
            catch { }
            finally { busy = false; }
        });
    }

    /// Wi-Fi или кабель и скорость подключения, как её видит Windows; +vpn — если
    /// поднят туннель. Спрашиваем Windows раз в 10 с: список сетей не бесплатный.
    /// Add зовётся из потока окна, где живёт перехват клавиатуры: список сетей
    /// собирается в фоне (Н-15), а в строку идёт последний готовый — задержись
    /// поток окна, Windows молча сняла бы перехват.
    string Net()
    {
        long now = Clock.Ms;
        if (now - netAt < 10000 || netBusy) return net;
        netAt = now;
        netBusy = true;
        ThreadPool.QueueUserWorkItem(delegate
        {
            try { net = NetNow(); }
            finally { netBusy = false; }
        });
        return net;
    }

    static string NetNow()
    {
        string net;
        try
        {
            string kind = "", vpn = "";
            long speed = 0;
            foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                // Tunnel — это Teredo и прочие служебные туннели Windows, они подняты всегда.
                if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback
                    || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                string d = (ni.Description + " " + ni.Name).ToLowerInvariant();
                bool tun = d.Contains("vpn") || d.Contains("tap-") || d.Contains("wintun") || d.Contains("wireguard")
                           || d.Contains("sing-box") || d.Contains("karing");
                if (tun) { vpn = "+vpn"; continue; }
                if (ni.GetIPProperties().GatewayAddresses.Count == 0 || kind.Length > 0) continue;
                kind = ni.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 ? "wifi"
                     : ni.NetworkInterfaceType == NetworkInterfaceType.Ethernet ? "кабель"
                     : ni.NetworkInterfaceType == NetworkInterfaceType.Wwanpp || ni.NetworkInterfaceType == NetworkInterfaceType.Wwanpp2 ? "моб" : "другая";
                speed = ni.Speed;
            }
            net = kind.Length == 0 ? "сети нет" : kind + vpn + (speed > 0 ? " " + speed / 1000000 + "Мбит" : "");
        }
        catch { net = "сеть ?"; }
        return net;
    }
}

/// Окно-подложка под окном просмотра: в нём рисует Direct3D. Без рамки, без
/// кнопки на панели задач, без фокуса и без ввода. Окно просмотра — «во
/// владении» подложки: Windows держит владеемое окно всегда над владельцем,
/// так что подложка не вылезет наверх и не потеряется под чужими окнами.
sealed class VideoLayer
{
    delegate IntPtr WndProcD(IntPtr h, int m, IntPtr w, IntPtr l);
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    struct WNDCLASSEX { public int Size, Style; public WndProcD Proc; public int ClsExtra, WndExtra; public IntPtr Inst, Icon, Cursor, Bg; public string Menu, Name; public IntPtr IconSm; }
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern ushort RegisterClassEx(ref WNDCLASSEX c);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern IntPtr CreateWindowEx(int ex, string cls, string name, int style, int x, int y, int w, int h, IntPtr parent, IntPtr menu, IntPtr inst, IntPtr p);
    [DllImport("user32.dll")] static extern IntPtr DefWindowProc(IntPtr h, int m, IntPtr w, IntPtr l);
    [DllImport("user32.dll")] static extern bool DestroyWindow(IntPtr h);
    [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, int f);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int cmd);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr h);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out GRect r);
    [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, int a, out GRect r, int size);
    [DllImport("dwmapi.dll")] static extern int DwmSetWindowAttribute(IntPtr h, int a, ref int v, int s);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)] static extern IntPtr GetModuleHandle(string n);

    const string Cls = "ryadom-video-layer";
    static WndProcD proc;
    static bool registered;
    public IntPtr Hwnd;
    bool shown;
    int corner = -1;
    GRect last;

    static IntPtr Proc(IntPtr h, int m, IntPtr w, IntPtr l)
    {
        if (m == 0x0021) return (IntPtr)3;    // WM_MOUSEACTIVATE → MA_NOACTIVATE
        if (m == 0x0084) return (IntPtr)(-1); // WM_NCHITTEST → HTTRANSPARENT
        if (m == 0x0014) return (IntPtr)1;    // WM_ERASEBKGND: рисует только Direct3D
        return DefWindowProc(h, m, w, l);
    }

    /// Создать в потоке окон (у окна свой поток сообщений — поток WPF).
    public static VideoLayer Create(out string err)
    {
        err = "";
        try
        {
            IntPtr inst = GetModuleHandle(null);
            if (!registered)
            {
                proc = Proc;   // держим ссылку: иначе сборщик мусора съест обработчик
                WNDCLASSEX c = new WNDCLASSEX();
                c.Size = Marshal.SizeOf(typeof(WNDCLASSEX));
                c.Proc = proc; c.Inst = inst; c.Name = Cls;
                RegisterClassEx(ref c);
                registered = true;
            }
            // WS_POPUP | WS_DISABLED; WS_EX_NOREDIRECTIONBITMAP — у окна нет своей
            // картинки в памяти, всё содержимое — swapchain; TOOLWINDOW — не на
            // панели задач и не в Alt+Tab; NOACTIVATE — не забирает фокус.
            IntPtr h = CreateWindowEx(0x00200000 | 0x80 | 0x08000000, Cls, "Компьютер рядом — видео",
                                      unchecked((int)0x80000000) | 0x08000000, 0, 0, 16, 16, IntPtr.Zero, IntPtr.Zero, inst, IntPtr.Zero);
            if (h == IntPtr.Zero) { err = "CreateWindowEx: ошибка " + Marshal.GetLastWin32Error(); return null; }
            // Без светлой обводки Windows 11 — как у самого окна просмотра.
            int none = unchecked((int)0xFFFFFFFE);
            try { DwmSetWindowAttribute(h, 34, ref none, 4); } catch { }
            VideoLayer v = new VideoLayer();
            v.Hwnd = h;
            return v;
        }
        catch (Exception e) { err = e.Message; return null; }
    }

    /// Встать ровно под окном view — всем его видимым прямоугольником, вместе с
    /// заголовком: так у подложки те же скруглённые углы, что у окна, и по углам
    /// ничего не выглядывает. Окно свёрнуто или спрятано — спрятаться тоже.
    public void Follow(IntPtr view, bool show)
    {
        if (Hwnd == IntPtr.Zero) return;
        if (!show || view == IntPtr.Zero || IsIconic(view) || !IsWindowVisible(view)) { Hide(); return; }
        GRect r;
        // Видимые границы — без невидимых полей для растягивания мышью, которые
        // GetWindowRect включает в Windows 10 и 11.
        if (DwmGetWindowAttribute(view, 9, out r, 16) != 0 && !GetWindowRect(view, out r)) return;
        if (r.R - r.L <= 0 || r.B - r.T <= 0) { Hide(); return; }
        // Углы — как у окна: развёрнутое во весь экран не скругляется.
        int c = IsZoomed(view) ? 1 : 2;
        if (c != corner) { corner = c; try { DwmSetWindowAttribute(Hwnd, 33, ref c, 4); } catch { } }
        if (shown && r.L == last.L && r.T == last.T && r.R == last.R && r.B == last.B) return;
        last = r;
        // SWP_NOACTIVATE | SWP_NOZORDER (место в стопке держит владение) | SWP_SHOWWINDOW
        SetWindowPos(Hwnd, IntPtr.Zero, r.L, r.T, r.R - r.L, r.B - r.T, 0x10 | 0x4 | 0x40);
        shown = true;
    }

    public void Hide()
    {
        if (Hwnd == IntPtr.Zero || !shown) return;
        ShowWindow(Hwnd, 0);
        shown = false;
    }

    public void Destroy()
    {
        IntPtr h = Hwnd;
        Hwnd = IntPtr.Zero;
        if (h != IntPtr.Zero) DestroyWindow(h);
    }
}

/// Direct3D 11: кадр NV12 (или BGRA запасного jpeg) → текстуры → шейдер перевода
/// цвета → swapchain модели flip → Present(0). Живёт целиком в потоке показа.
sealed class Gpu
{
    [DllImport("d3d11.dll")] static extern int D3D11CreateDevice(IntPtr adapter, int type, IntPtr soft, int flags, int[] levels, int n, int sdk, out IntPtr dev, out int level, out IntPtr ctx);
    [DllImport("d3dcompiler_47.dll")] static extern int D3DCompile(byte[] src, IntPtr len, string name, IntPtr defs, IntPtr inc, string entry, string target, int f1, int f2, out IntPtr code, out IntPtr errs);
    [DllImport("user32.dll")] static extern bool GetClientRect(IntPtr h, out GRect r);
    [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out GRect r);
    [DllImport("user32.dll")] static extern bool ClientToScreen(IntPtr h, ref GPoint p);

    // Методы COM по номерам мест в таблице (порядок — из заголовков d3d11.h, dxgi1_2.h).
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnOut(IntPtr s, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnGetParent(IntPtr s, ref Guid iid, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnAssoc(IntPtr s, IntPtr hwnd, int flags);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnSwapHwnd(IntPtr s, IntPtr dev, IntPtr hwnd, ref GSwapDesc d, IntPtr fs, IntPtr restrict, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnGetBuf(IntPtr s, int i, ref Guid iid, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnResize(IntPtr s, int n, int w, int h, int fmt, int flags);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnPresent(IntPtr s, int sync, int flags);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnCreateTex(IntPtr s, ref GTexDesc d, IntPtr init, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnCreateBuf(IntPtr s, ref GBufDesc d, IntPtr init, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnCreateView(IntPtr s, IntPtr res, IntPtr desc, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnCreateShader(IntPtr s, IntPtr code, IntPtr len, IntPtr link, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnCreateSampler(IntPtr s, ref GSamplerDesc d, out IntPtr o);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int FnInt(IntPtr s);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate IntPtr FnPtr(IntPtr s);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnSetShader(IntPtr s, IntPtr sh, IntPtr ci, int n);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnSetArr(IntPtr s, int start, int n, IntPtr[] a);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnDraw(IntPtr s, int n, int start);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnSetInt(IntPtr s, int v);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnSetRT(IntPtr s, int n, IntPtr[] rtv, IntPtr dsv);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnViewport(IntPtr s, int n, ref GViewport v);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnUpdate(IntPtr s, IntPtr res, int sub, IntPtr box, IntPtr data, int row, int depth);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void FnClear(IntPtr s, IntPtr rtv, float[] c);

    static T M<T>(IntPtr o, int slot) where T : class
    {
        IntPtr vt = Marshal.ReadIntPtr(o);
        return (T)(object)Marshal.GetDelegateForFunctionPointer(Marshal.ReadIntPtr(vt, slot * IntPtr.Size), typeof(T));
    }

    static void Ok(int hr, string what)
    {
        if (hr < 0) throw new IOException(what + ": 0x" + hr.ToString("X8"));
    }

    static void Rel(ref IntPtr p)
    {
        if (p != IntPtr.Zero) { try { Marshal.Release(p); } catch { } p = IntPtr.Zero; }
    }

    // Вершины не нужны: четыре угла прямоугольника берутся из номера вершины.
    // Цвет — те же формулы, что в Yuv.Make (матрица и диапазон из SPS/VUI кадра),
    // только в долях единицы: k0 = (растяжка Y, сдвиг Y, V→R, U→B),
    // k1 = (U→G, V→G, доля затемнения, —), k2 = (доля ширины и высоты цвета).
    const string Hlsl = @"
Texture2D<float> ty : register(t0);
Texture2D<float2> tc : register(t1);
Texture2D<float4> trgb : register(t2);
SamplerState sm : register(s0);
cbuffer K : register(b0) { float4 k0; float4 k1; float4 k2; float4 bg; };
struct V { float4 p : SV_Position; float2 t : TEXCOORD0; };
V vs(uint i : SV_VertexID)
{
    V o;
    o.t = float2(i & 1, i >> 1);
    o.p = float4(o.t.x * 2 - 1, 1 - o.t.y * 2, 0, 1);
    return o;
}
float4 fin(float3 c) { return float4(lerp(saturate(c), bg.rgb, k1.z), 1); }
float4 psYuv(V i) : SV_Target
{
    float y = (ty.Sample(sm, i.t) - k0.y) * k0.x;
    float2 c = tc.Sample(sm, i.t * k2.xy) - 0.5019608;
    return fin(float3(y + k0.z * c.y, y + k1.x * c.x + k1.y * c.y, y + k0.w * c.x));
}
float4 psRgb(V i) : SV_Target { return fin(trgb.Sample(sm, i.t).rgb); }
";

    IntPtr dev, ctx, swap, rtv, vs, psYuv, psRgb, smp, cb;
    IntPtr texY, texC, texRgb, srvY, srvC, srvRgb;
    // Аргументы D3D принадлежат одному потоку показа. Заполняем их заново при каждом Draw.
    readonly IntPtr[] renderTargets = new IntPtr[1];
    readonly IntPtr[] shaderViews = new IntPtr[3];
    readonly IntPtr[] samplers = new IntPtr[1];
    readonly IntPtr[] constantBuffers = new IntPtr[1];
    IntPtr layer, view;
    int tw, th, tkind, bw, bh, cw;
    Yuv.Tab tab;
    float lastDim = -1;
    int lastOx = -1, lastOy = -1, lastVw = -1, lastVh = -1;
    public string Info = "";
    // Фон окна просмотра (#0D0E10): поля вокруг картинки и затемнение под плашкой.
    static readonly float[] Bg = new float[] { 13 / 255f, 14 / 255f, 16 / 255f, 1 };

    FnPresent present; FnResize resize; FnGetBuf getBuf;
    FnCreateView createRtv, createSrv; FnCreateTex createTex;
    FnSetShader vsSet, psSet; FnSetArr psRes, psSmp, psCb; FnDraw draw; FnSetInt topo;
    FnSetRT omSet; FnViewport rsVp; FnUpdate update; FnClear clear; FnInt removed;

    /// Устройство, шейдеры и swapchain на окне-подложке layer; view — окно
    /// просмотра (по его клиентской части считается место картинки).
    public static Gpu Create(IntPtr layer, IntPtr view, out string err)
    {
        err = "";
        Gpu g = new Gpu();
        g.layer = layer; g.view = view;
        try { g.Init(); return g; }
        catch (DllNotFoundException e) { err = "нет библиотеки: " + e.Message; }
        catch (EntryPointNotFoundException e) { err = e.Message; }
        catch (Exception e) { err = e.Message; }
        g.Dispose();
        return null;
    }

    void Init()
    {
        int lvl;
        // Уровень 10_0 и выше — нужен номер вершины в шейдере (SV_VertexID).
        // BGRA_SUPPORT — для swapchain в BGRA, как у WPF и композитора.
        int hr = D3D11CreateDevice(IntPtr.Zero, 1, IntPtr.Zero, 0x20, new int[] { 0xb100, 0xb000, 0xa100, 0xa000 }, 4, 7, out dev, out lvl, out ctx);
        if (hr == unchecked((int)0x80070057))   // 11_1 неизвестен системе
            hr = D3D11CreateDevice(IntPtr.Zero, 1, IntPtr.Zero, 0x20, new int[] { 0xb000, 0xa100, 0xa000 }, 3, 7, out dev, out lvl, out ctx);
        Ok(hr, "D3D11CreateDevice");

        createTex = M<FnCreateTex>(dev, 5);
        createSrv = M<FnCreateView>(dev, 7);
        createRtv = M<FnCreateView>(dev, 9);
        removed = M<FnInt>(dev, 39);
        vsSet = M<FnSetShader>(ctx, 11);
        psSet = M<FnSetShader>(ctx, 9);
        psRes = M<FnSetArr>(ctx, 8);
        psSmp = M<FnSetArr>(ctx, 10);
        psCb = M<FnSetArr>(ctx, 16);
        draw = M<FnDraw>(ctx, 13);
        topo = M<FnSetInt>(ctx, 24);
        omSet = M<FnSetRT>(ctx, 33);
        rsVp = M<FnViewport>(ctx, 44);
        update = M<FnUpdate>(ctx, 48);
        clear = M<FnClear>(ctx, 50);

        // Шейдеры — компилятор Windows (d3dcompiler_47 есть в 10 и 11).
        vs = Shader(12, "vs", "vs_4_0");
        psYuv = Shader(15, "psYuv", "ps_4_0");
        psRgb = Shader(15, "psRgb", "ps_4_0");

        GSamplerDesc sd = new GSamplerDesc();
        sd.Filter = 0x15; sd.U = 3; sd.V = 3; sd.W = 3; sd.Aniso = 1; sd.Cmp = 1; sd.MaxLod = float.MaxValue;
        Ok(M<FnCreateSampler>(dev, 23)(dev, ref sd, out smp), "CreateSamplerState");
        GBufDesc bd = new GBufDesc();
        bd.Size = 64; bd.Bind = 4;
        Ok(M<FnCreateBuf>(dev, 3)(dev, ref bd, IntPtr.Zero, out cb), "CreateBuffer");

        // Фабрика — та, что создала устройство: иначе swapchain не сделать.
        Guid iidDxgiDev = new Guid("54ec77fa-1377-44e6-8c32-88fd5f44c84c");
        Guid iidFactory2 = new Guid("50c83a1c-e072-4c48-87b0-3630fa36a6d0");
        IntPtr dxgi = IntPtr.Zero, adapter = IntPtr.Zero, fac = IntPtr.Zero;
        try
        {
            Ok(Marshal.QueryInterface(dev, ref iidDxgiDev, out dxgi), "IDXGIDevice");
            Ok(M<FnOut>(dxgi, 7)(dxgi, out adapter), "GetAdapter");
            Ok(M<FnGetParent>(adapter, 6)(adapter, ref iidFactory2, out fac), "IDXGIFactory2");
            GRect r;
            GetClientRect(layer, out r);
            GSwapDesc d = new GSwapDesc();
            d.W = Math.Max(1, r.R); d.H = Math.Max(1, r.B);
            d.Format = 87;          // B8G8R8A8_UNORM
            d.SampleCount = 1;
            d.Usage = 0x20;         // RENDER_TARGET_OUTPUT
            // Как у Moonlight: модель flip, кадр не копируется композитором, а
            // Present(0) не ждёт обратного хода луча — новый кадр заменяет
            // ещё не показанный. SetMaximumFrameLatency(1) нарочно НЕ зовём:
            // с ним Present(0) начинает ждать композитор (d3d11va.cpp 568-574).
            d.Buffers = 3;
            d.Scaling = 0;          // STRETCH: пока размер не догнал окно — растянуть, а не обрезать
            d.Effect = 4;           // FLIP_DISCARD (Windows 10+)
            FnSwapHwnd mk = M<FnSwapHwnd>(fac, 15);
            hr = mk(fac, dev, layer, ref d, IntPtr.Zero, IntPtr.Zero, out swap);
            if (hr < 0) { d.Effect = 3; hr = mk(fac, dev, layer, ref d, IntPtr.Zero, IntPtr.Zero, out swap); }   // FLIP_SEQUENTIAL
            Ok(hr, "CreateSwapChainForHwnd");
            Info = "Direct3D 11 (уровень " + (lvl >> 12) + "_" + ((lvl >> 8) & 15) + "), " + (d.Effect == 4 ? "FLIP_DISCARD" : "FLIP_SEQUENTIAL") + ", Present(0)";
            // Окно — не дело DXGI: Alt+Enter и прочее не трогать (как у Moonlight).
            M<FnAssoc>(fac, 8)(fac, layer, 1 | 2);
            bw = d.W; bh = d.H;
        }
        finally { Rel(ref fac); Rel(ref adapter); Rel(ref dxgi); }
        present = M<FnPresent>(swap, 8);
        getBuf = M<FnGetBuf>(swap, 9);
        resize = M<FnResize>(swap, 13);
        MakeRtv();
        // Сразу — пустой фон: подложку показывают по первому кадру, но пусть
        // и до него в ней не будет мусора.
        clear(ctx, rtv, Bg);
        Ok(present(swap, 0, 0), "Present");
    }

    IntPtr Shader(int slot, string entry, string target)
    {
        IntPtr code, errs;
        byte[] src = Encoding.ASCII.GetBytes(Hlsl);
        int hr = D3DCompile(src, (IntPtr)src.Length, "ryadom", IntPtr.Zero, IntPtr.Zero, entry, target, 1 << 15, 0, out code, out errs);
        try
        {
            if (hr < 0)
            {
                string msg = "";
                if (errs != IntPtr.Zero) msg = Marshal.PtrToStringAnsi(M<FnPtr>(errs, 3)(errs), (int)M<FnPtr>(errs, 4)(errs));
                throw new IOException("шейдер " + entry + ": 0x" + hr.ToString("X8") + " " + msg.Trim());
            }
            IntPtr sh;
            Ok(M<FnCreateShader>(dev, slot)(dev, M<FnPtr>(code, 3)(code), M<FnPtr>(code, 4)(code), IntPtr.Zero, out sh), "Create" + entry);
            return sh;
        }
        finally { Rel(ref code); Rel(ref errs); }
    }

    void MakeRtv()
    {
        Guid iidTex = new Guid("6f15aaf2-d208-4e89-9ab4-489535d34f9c");
        IntPtr bb;
        Ok(getBuf(swap, 0, ref iidTex, out bb), "GetBuffer");
        try { Ok(createRtv(dev, bb, IntPtr.Zero, out rtv), "CreateRenderTargetView"); }
        finally { Rel(ref bb); }
    }

    IntPtr Tex(int w, int h, int fmt, out IntPtr srv)
    {
        GTexDesc d = new GTexDesc();
        d.W = w; d.H = h; d.Mips = 1; d.Array = 1; d.Format = fmt; d.SampleCount = 1; d.Bind = 8;
        IntPtr t;
        Ok(createTex(dev, ref d, IntPtr.Zero, out t), "CreateTexture2D");
        try
        {
            Ok(createSrv(dev, t, IntPtr.Zero, out srv), "CreateShaderResourceView");
            return t;
        }
        catch
        {
            // При ошибке Tex ещё не вернул t владельцу, FreeTex его не увидит.
            Rel(ref t);
            throw;
        }
    }

    void FreeTex()
    {
        Rel(ref srvY); Rel(ref srvC); Rel(ref srvRgb);
        Rel(ref texY); Rel(ref texC); Rel(ref texRgb);
        tkind = 0;
    }

    /// Загрузить кадр в текстуры: NV12 — яркость R8 и цвет R8G8 (половинного
    /// размера), так у кадра нечётной ширины ничего не съезжает; jpeg — BGRA.
    void Upload(Presenter.Frm f)
    {
        int kind = f.Nv12 ? 1 : 2;
        if (kind != tkind || f.W != tw || f.H != th)
        {
            FreeTex();
            if (kind == 1)
            {
                texY = Tex(f.W, f.H, 61, out srvY);                              // R8_UNORM
                texC = Tex(((f.W + 1) & ~1) / 2, (f.H + 1) / 2, 49, out srvC);   // R8G8_UNORM
            }
            else texRgb = Tex(f.W, f.H, 87, out srvRgb);                          // B8G8R8A8_UNORM
            tkind = kind; tw = f.W; th = f.H; cw = (f.W + 1) & ~1;
            tab = null;
            lastDim = -1;
        }
        GCHandle hd = GCHandle.Alloc(f.Data, GCHandleType.Pinned);
        try
        {
            IntPtr p = hd.AddrOfPinnedObject();
            if (kind == 1)
            {
                update(ctx, texY, 0, IntPtr.Zero, p, f.W, 0);
                update(ctx, texC, 0, IntPtr.Zero, p + f.W * f.H, cw, 0);
            }
            else update(ctx, texRgb, 0, IntPtr.Zero, p, f.W * 4, 0);
        }
        finally { hd.Free(); }
        if (kind == 1 && f.Tab != tab) { tab = f.Tab; lastDim = -1; }
    }

    void Constants(float dim)
    {
        float[] k = new float[16];
        Yuv.Tab t = tab ?? Yuv.Get(false, false);
        double kr = t.Bt709 ? 0.2126 : 0.299, kb = t.Bt709 ? 0.0722 : 0.114, kg = 1 - kr - kb;
        double ys = t.Full ? 1.0 : 255.0 / 219.0, cs = t.Full ? 1.0 : 255.0 / 224.0;
        k[0] = (float)ys;
        k[1] = t.Full ? 0 : 16f / 255f;
        k[2] = (float)(2 * (1 - kr) * cs);
        k[3] = (float)(2 * (1 - kb) * cs);
        k[4] = (float)(-2 * (1 - kb) * kb / kg * cs);
        k[5] = (float)(-2 * (1 - kr) * kr / kg * cs);
        k[6] = dim;
        k[8] = tkind == 1 ? (float)tw / cw : 1;
        k[9] = tkind == 1 ? (float)th / (2 * ((th + 1) / 2)) : 1;
        k[12] = Bg[0]; k[13] = Bg[1]; k[14] = Bg[2];
        GCHandle h = GCHandle.Alloc(k, GCHandleType.Pinned);
        try { update(ctx, cb, 0, IntPtr.Zero, h.AddrOfPinnedObject(), 0, 0); }
        finally { h.Free(); }
        lastDim = dim;
    }

    /// Показать кадр (f == null — перерисовать прежний, если сменился размер
    /// окна или затемнение). dim — доля фона поверх картинки (0,55 — как
    /// прозрачность 0,45 у картинки WPF под плашкой). Ложь — устройство
    /// потеряно или вызов не прошёл: дальше работать по-старому.
    public bool Presented { get; private set; }
    public bool Draw(Presenter.Frm f, float dim, out string err)
    {
        Presented = false;
        err = "";
        try
        {
            if (f != null) Upload(f);
            GRect lr, vr;
            if (!GetClientRect(layer, out lr) || !GetClientRect(view, out vr)) return true;
            int w = lr.R, h = lr.B;
            if (w <= 0 || h <= 0 || vr.R <= 0 || vr.B <= 0) return true;   // свёрнуто
            // Где клиентская часть окна просмотра внутри подложки (подложка
            // накрывает и заголовок окна).
            GRect wr;
            GPoint o = new GPoint();
            GetWindowRect(layer, out wr);
            ClientToScreen(view, ref o);
            int cx = o.X - wr.L, cy = o.Y - wr.T;
            int ox = cx, oy = cy, vw = vr.R, vh = vr.B;
            if (tkind != 0)
            {
                // Вписать с полями, как Stretch.Uniform у картинки WPF.
                double sc = Math.Min((double)vr.R / tw, (double)vr.B / th);
                vw = (int)Math.Round(tw * sc); vh = (int)Math.Round(th * sc);
                ox = cx + (vr.R - vw) / 2; oy = cy + (vr.B - vh) / 2;
            }
            bool resized = w != bw || h != bh;
            if (f == null && !resized && dim == lastDim && ox == lastOx && oy == lastOy && vw == lastVw && vh == lastVh) return true;
            if (resized)
            {
                Rel(ref rtv);
                omSet(ctx, 0, null, IntPtr.Zero);
                Ok(resize(swap, 0, w, h, 0, 0), "ResizeBuffers");
                bw = w; bh = h;
                MakeRtv();
            }
            if (dim != lastDim) Constants(dim);
            clear(ctx, rtv, Bg);
            if (tkind != 0)
            {
                renderTargets[0] = rtv;
                omSet(ctx, 1, renderTargets, IntPtr.Zero);
                GViewport v = new GViewport();
                v.X = ox; v.Y = oy; v.W = vw; v.H = vh; v.MaxZ = 1;
                rsVp(ctx, 1, ref v);
                topo(ctx, 5);   // TRIANGLESTRIP
                vsSet(ctx, vs, IntPtr.Zero, 0);
                psSet(ctx, tkind == 1 ? psYuv : psRgb, IntPtr.Zero, 0);
                shaderViews[0] = srvY; shaderViews[1] = srvC; shaderViews[2] = srvRgb;
                samplers[0] = smp; constantBuffers[0] = cb;
                psRes(ctx, 0, 3, shaderViews);
                psSmp(ctx, 0, 1, samplers);
                psCb(ctx, 0, 1, constantBuffers);
                draw(ctx, 4, 0);
            }
            lastOx = ox; lastOy = oy; lastVw = vw; lastVh = vh;
            if (f != null && !f.Current) return true;
            int hr = present(swap, 0, 0);
            Presented = hr == 0;
            if (hr < 0)
            {
                int why = removed(dev);
                err = "Present: 0x" + hr.ToString("X8") + (why < 0 ? ", причина 0x" + why.ToString("X8") : "");
                return false;
            }
            return true;
        }
        catch (Exception e) { err = e.Message; return false; }
    }

    public void Dispose()
    {
        FreeTex();
        Rel(ref rtv); Rel(ref swap); Rel(ref cb); Rel(ref smp);
        Rel(ref vs); Rel(ref psYuv); Rel(ref psRgb);
        Rel(ref ctx); Rel(ref dev);
    }
}

interface IFrameTarget
{
    /// Показать кадр. Зовётся из потока показа; кадр после возврата переиспользуется.
    void Show(Presenter.Frm f);
    /// Нового кадра нет, а поток показа проснулся: сам (раз в 250 мс) или его
    /// разбудили (Presenter.Poke) — сменился размер окна или затемнение, и
    /// прежний кадр надо перерисовать.
    void Idle();
    /// Поток показа закончился — отпустить то, что живёт в нём (Direct3D).
    void Done();
}

/// Поток показа. Декодер кладёт готовый кадр сюда и сразу берётся за следующий;
/// показ забирает самый свежий. Если показ не успел — старый кадр выкидывается,
/// а не встаёт в очередь: лучше пропустить кадр, чем отстать на секунду.
sealed class Presenter
{
    public sealed class Frm
    {
        internal Presenter Owner;
        internal int Epoch;
        internal bool Current { get { return Owner == null || Owner.Current(Epoch); } }
        public byte[] Data;
        public int W, H;
        public bool Nv12;
        public Yuv.Tab Tab;
    }

    readonly object lk = new object();
    readonly AutoResetEvent ev = new AutoResetEvent(false);
    Frm pending;
    int sourceEpoch;
    internal bool Current(int epoch) { return epoch == Volatile.Read(ref sourceEpoch); }
    internal int Epoch { get { return Volatile.Read(ref sourceEpoch); } }

    // После разрыва кадр из прежнего потока больше не отдаём на показ.
    public void DiscardPending()
    {
        lock (lk)
        {
            Interlocked.Increment(ref sourceEpoch);
            if (pending != null) { Dropped++; Back(pending); pending = null; }
        }
    }
    // Свободные кадры (Н-4). В ходу одновременно не больше трёх: в один пишет
    // декодер, второй ждёт показа, третий показывается. Каждый отработанный —
    // и показанный, и выкинутый непоказанным — возвращается сюда. Прежде запасной
    // был один, и когда декодер обгонял показ, на каждый показанный кадр
    // выделялся новый буфер (1080p — 3 МБ в куче больших объектов).
    const int PoolMax = 3;
    readonly Stack<Frm> free = new Stack<Frm>(PoolMax);
    volatile bool stop;
    Thread th;
    public volatile IFrameTarget Target;
    public long Shown, Dropped, Allocs;

    public Frm Take(int size)
    {
        Frm f = null;
        lock (lk) { if (free.Count > 0) f = free.Pop(); }
        if (f == null) f = new Frm();
        if (f.Data == null || f.Data.Length < size) { f.Data = new byte[size]; Allocs++; }
        return f;
    }

    /// Кадр отработан — обратно в пул. Только под lk.
    void Back(Frm f)
    {
        if (free.Count < PoolMax) free.Push(f);
    }

    public void Commit(Frm f)
    {
        lock (lk)
        {
            if (pending != null) { Dropped++; Back(pending); }
            f.Owner = this;
            f.Epoch = sourceEpoch;
            pending = f;
        }
        ev.Set();
    }

    public void Start()
    {
        lock (lk)
        {
            if (th != null) return;
            stop = false;
            th = new Thread(Loop);
            th.Name = "ryadom-present";
            th.IsBackground = true;
            // Как поток рендера у Moonlight (pacer.cpp 141): кадр не должен ждать,
            // пока планировщик отдаст ядро фоновым делам ноутбука.
            th.Priority = ThreadPriority.AboveNormal;
            th.Start();
        }
    }

    public void Stop() { stop = true; ev.Set(); }

    /// Разбудить поток показа без нового кадра: прежний перерисуется (Idle).
    public void Poke() { ev.Set(); }

    void Loop()
    {
        while (!stop)
        {
            ev.WaitOne(250);
            if (stop) break;
            Frm f;
            int epoch;
            lock (lk) { f = pending; pending = null; epoch = sourceEpoch; }
            IFrameTarget t = Target;
            if (f == null)
            {
                try { if (t != null) t.Idle(); } catch { }
                continue;
            }
            lock (lk)
            {
                if (epoch != sourceEpoch) { Dropped++; Back(f); continue; }
            }
            try { if (t != null) { t.Show(f); Shown++; } }
            catch { }
            lock (lk) Back(f);
        }
        IFrameTarget d = Target;
        try { if (d != null) d.Done(); } catch { }
    }
}

/// Путь картинки: кадр из сети → декодер → уплотнённый NV12 → показ.
/// Живёт в потоке канала картинки: там же создаётся и там же освобождается
/// декодер — у объектов Media Foundation свои правила про потоки.
/// Кодек может смениться посреди соединения (пришёл или ушёл зритель без AV1):
/// смена всегда начинается с ключевого кадра нового типа, поэтому по первому же
/// кадру другого типа старый декодер выкидываем и ждём ключевой.
sealed class VideoPipe : IVideoSink
{
    public readonly Presenter Pres = new Presenter();
    VideoDec dec;
    bool decTried, waitKey = true, av1;
    // Отказ конкретного пути действует только до конца просмотра.
    bool noDxH264, noDxAv1;
    int submittedNv12, emptyFrames;
    int slowDxFrames;
    public Func<bool> PreferH264;
    DecodeLoad decodeLoad;

    // Считаем только время обработки кадра, не задержку прихода пакетов.
    // Защита нужна, даже когда декодер работает прямо в потоке чтения:
    // тогда очередь сокета растёт, а f.RecvAt ещё почти равен началу Decode.
    internal struct DecodeLoad
    {
        bool begun;
        long last;
        double start, cost;
        int samples, span, expensive;

        public bool Behind(long stamp, double now, double ms, double backlog)
        {
            int step = unchecked((int)(stamp - last));
            if (!begun || stamp < 0 || step < 0 || step > 80 || ms < 0 || ms > 500)
            {
                this = new DecodeLoad();
                last = stamp;
                begun = stamp >= 0;
                return false;
            }
            last = stamp;
            if (samples == 0) start = now;
            span += step;
            samples++;
            // Один долгий кадр, прогрев или пауза GC не меняют кодек.
            cost += Math.Min(ms, 48);
            const int gameFps = 60;
            if (ms > 1000.0 / gameFps) expensive++;
            if (samples < 18) return false;
            // Группа одинаковых меток не сокращает бюджет 60 кадров/с.
            // Рост задержки в синхронном пути проверяем по местным часам.
            double budget = 1000.0 * samples / gameFps;
            double debt = cost - Math.Max(budget, span);
            bool behind = debt >= 100 && expensive >= 10 &&
                          (now + ms - start - budget >= 80 || backlog >= 80);
            if (behind || debt <= 0 || samples >= 512)
            {
                samples = span = expensive = 0;
                cost = 0;
            }
            return behind;
        }
    }

    // Не реагируем на опоздание сети, одиночную компиляцию шейдера
    // или смену сцены. Резерв только при устойчиво медленном декодировании
    // и нарастающей очереди. BlockDx ограничивает переход одним на кодек.
    internal static bool DxBehind(bool game, bool dx, int produced, double cost, double backlog, ref int slow)
    {
        if (!game || !dx || produced != 1 || cost < 32 || backlog < 100) slow = 0;
        else if (++slow >= 10) { slow = 0; return true; }
        return false;
    }
    // Не больше двух ещё не показанных кадров с начала GOP.
    // Их можно отдать прежнему декодеру, не дожидаясь нового ключевого.
    readonly List<Frame> dxStart = new List<Frame>(2);

    void ForgetStart()
    {
        dxStart.Clear();
        emptyFrames = 0;
    }

    void RetryWithoutDx(Frame f, bool blank, bool slow = false)
    {
        BlockDx();
        dec.Dispose(); dec = null; decTried = false;
        waitKey = true;
        Resets++;
        Diag.Rare("резерв декодера", slow ? "картинка: D3D11 не успевает за потоком, повторяю без ускорения"
                                         : "картинка: D3D11 не отдал кадр, повторяю без ускорения на том же кодеке");
        Frame[] saved = dxStart.ToArray();
        ForgetStart();
        if (!blank || (!f.Key && saved.Length == 0))
        {
            Action ask = NeedKey;
            if (ask != null) ask();
            return;
        }
        // Для этого кодека ускорение уже отключено. Повтор возможен один раз.
        if (!f.Key) foreach (Frame earlier in saved)
        {
            OnFrame(earlier);
            if (dec == null || waitKey) return;
        }
        OnFrame(f);
    }

    void BlockDx()
    {
        if (av1) noDxAv1 = true; else noDxH264 = true;
    }
    // Сколько кадров AV1 отдано декодеру с последнего ключевого и сколько вышло.
    int av1In, av1Out;
    public volatile string DecName = "", DecError = "", ColorInfo = "", Codec = "", Av1Error = "";
    public volatile bool LowLatency;
    public long Switches;
    Yuv.Tab tab = Yuv.Get(false, false);
    public volatile int[] Geom = new int[6];
    public volatile bool TilesMode;
    public long Decoded, Skipped, Resets;
    public volatile int OutW, OutH, OutStride, OutPlaneH, OutCodedH;
    public Action NeedKey;
    readonly object slk = new object();
    double decSum, decMax, allSum, allMax;
    int decN;
    long allN;
    byte[] canvas;
    int canvasW, canvasH;

    public void OnVideoOpen()
    {
        Pres.DiscardPending();
        slowDxFrames = 0;
        decodeLoad = new DecodeLoad();
        waitKey = true;
        ForgetStart();
        if (dec != null) dec.Flush();
        else decTried = false;
    }

    public void OnVideoFinished()
    {
        if (dec != null) { dec.Dispose(); dec = null; }
        decTried = false;
        ForgetStart();
    }

    public void OnFrame(Frame f)
    {
        int[] g = Geom;
        if (g[0] != f.Vx || g[1] != f.Vy || g[2] != f.Vw || g[3] != f.Vh || g[4] != f.Sw || g[5] != f.Sh || TilesMode)
        {
            Geom = new int[] { f.Vx, f.Vy, f.Vw, f.Vh, f.Sw, f.Sh };
            TilesMode = false;
        }
        // AV1 уже признан сломанным, а до переподключения на H.264 ещё
        // долетают его кадры — просто пропускаем (подтверждение уйдёт всё равно).
        if (f.Av1 && VideoDec.Av1Broken) { Skipped++; return; }
        if (f.Av1 != av1)
        {
            if (dec != null || decTried)
            {
                Switches++;
                Diag.Rare("кодек смена", "картинка: компьютер перешёл с " + (av1 ? "AV1" : "H.264") + " на " + (f.Av1 ? "AV1" : "H.264"));
            }
            if (dec != null) { dec.Dispose(); dec = null; }
            decTried = false;
            av1 = f.Av1;
            slowDxFrames = 0;
            decodeLoad = new DecodeLoad();
            waitKey = true;
        }
        if (f.Key)
        {
            // Матрица из VUI (у AV1 — из color_config); если кодер её не указал —
            // BT.601: так переводит RGB в YUV и NVENC, и программный libx264 у компьютера.
            int matrix = -1;
            bool full = false, signal = false;
            if (f.Av1)
            {
                Av1.Seq q = Av1.ParseSeq(f.Buf, f.Off, f.Len);
                if (q != null) { matrix = q.Matrix; full = q.Full; signal = q.Signal; }
            }
            else
            {
                H264.Sps s = H264.ParseSps(f.Buf, f.Off, f.Len);
                if (s != null) { matrix = s.Matrix; full = s.Full; signal = s.Signal; }
            }
            if (matrix >= 0)
            {
                bool bt709 = matrix == 1;
                tab = Yuv.Get(bt709, full);
                ColorInfo = tab.Name + (signal ? "" : " (кодер не указал, взято по умолчанию)") + ", matrix_coefficients=" + matrix;
            }
        }
        if (dec == null)
        {
            if (decTried) return;
            decTried = true;
            string e;
            bool gpu = !(av1 ? noDxAv1 : noDxH264);
            dec = av1 ? VideoDec.CreateAv1(f.Vw, f.Vh, gpu, out e) : VideoDec.Create(gpu, out e);
            // Драйвер может принять менеджер, но отклонить формат.
            if (gpu && dec == null)
            {
                BlockDx();
                dec = av1 ? VideoDec.CreateAv1(f.Vw, f.Vh, out e) : VideoDec.Create(out e);
            }
            ForgetStart();
            if (dec == null)
            {
                if (av1) { Av1Broke("не создался: " + e); return; }
                DecError = e;
                Diag.Log("картинка: декодер H.264 не создался — " + e);
                return;
            }
            DecError = "";
            if (dec.D3D11) dec.Name += " · D3D11";
            Diag.Rare("декодер " + (av1 ? "av1" : "h264"), "картинка: декодер " + (av1 ? "AV1" : "H.264") + " «" + dec.Name + "», "
                      + f.Vw + "×" + f.Vh + (dec.LowLatency ? ", низкая задержка" : ", низкая задержка НЕ подтверждена"));
            dec.Out = OnNv12;
            DecName = dec.Name;
            Codec = dec.Codec;
            LowLatency = dec.LowLatency;
            av1In = 0; av1Out = 0;
        }
        if (waitKey && !f.Key) { Skipped++; return; }
        double t0 = Clock.MsF;
        int before = submittedNv12;
        int n;
        try { n = dec.Decode(f.Buf, f.Off, f.Len, f.Key); }
        catch (COMException) { n = -1; }
        catch (InvalidComObjectException) { n = -1; }
        // Успех MFT ещё не гарантирует, что буфер доступен и кадр
        // действительно передан на показ. NEED_MORE_INPUT сам по себе нормален.
        int delivered = unchecked(submittedNv12 - before);
        if (delivered > 0) ForgetStart();
        else
        {
            emptyFrames++;
            if (f.Key) dxStart.Clear();
            if (n > 0 || emptyFrames >= 30) n = -1;
        }
        if (dec.D3D11 && delivered == 0 && n == 0 && emptyFrames < 6 && (f.Key || dxStart.Count != 0))
        {
            if (dxStart.Count < 2 && f.Buf.Length <= 4 * 1024 * 1024)
            {
                // Повтор старта D3D11 читает эти данные после выхода из OnFrame.
                // Отделяем не более двух кадров от повторно используемых буферов.
                f.KeepBuffer();
                dxStart.Add(f);
            }
            else n = -1;
        }
        if (dec.D3D11 && (n < 0 || emptyFrames >= 6))
        {
            RetryWithoutDx(f, delivered == 0);
            return;
        }
        if (n >= 0) n = delivered;
        double dt = Clock.MsF - t0;
        if (n < 0 && !av1) Diag.Rare("декодер сброс", "картинка: декодер H.264 сбился на кадре — сбрасываю и прошу опорный кадр");
        if (av1 && n >= 0)
        {
            if (f.Key) { av1In = 0; av1Out = 0; }
            av1In++; av1Out += n;
            // Декодер ест кадры без ошибок, но ничего не отдаёт: так ведут себя
            // декодеры, которым нужна видеокарта. Полсекунды тишины — AV1 не наш.
            if (av1Out == 0 && av1In >= 30) n = -1;
        }
        if (n < 0 && av1)
        {
            // AV1 — не единственный путь: вместо сброса на том же кодеке
            // переходим на H.264 до конца запуска, он есть в любой Windows.
            Av1Broke(dec.Errors > 0 ? "ошибка декодера на кадре" : "за " + av1In + " кадров ни одного готового");
            return;
        }
        if (n < 0)
        {
            // Декодер сломался на этом кадре — сбросить и попросить ключевой кадр:
            // без него следующие кадры ссылаются на то, чего у декодера нет.
            Resets++;
            ForgetStart();
            dec.Flush();
            waitKey = true;
            Action nk = NeedKey;
            if (nk != null) nk();
            return;
        }
        waitKey = false;
        Decoded += n;
        double backlog = f.RecvAt == 0 ? 0 : t0 - f.RecvAt;
        if (av1 && Pacer.Game && VideoLink.Codec == 0 && !dec.D3D11 && n == 1 && NeedKey != null && PreferH264 != null)
        {
            if (decodeLoad.Behind(f.Ts, t0, dt, backlog) && PreferH264())
            {
                Resets++;
                waitKey = true;
                ForgetStart();
                Diag.Log("картинка: программный AV1 отстаёт в игровом режиме, прошу H.264 для этого просмотра");
                NeedKey();
                return;
            }
        }
        else decodeLoad = new DecodeLoad();
        if (NeedKey != null && DxBehind(Pacer.Game, dec.D3D11, n, dt, backlog, ref slowDxFrames))
        {
            RetryWithoutDx(f, false, true);
            return;
        }
        lock (slk)
        {
            decSum += dt; decN++; if (dt > decMax) decMax = dt;
            allSum += dt; allN++; if (dt > allMax) allMax = dt;
        }
    }

    /// AV1 подвёл: запомнить до конца запуска и переподключиться — новый адрес
    /// канала попросит только H.264, и компьютер сам перейдёт на него.
    // Сбои AV1 за последние пять минут: первый переживаем сбросом декодера,
    // второй подряд — уже повод перейти на H.264.
    readonly List<int> av1Fails = new List<int>();

    void Av1Broke(string why)
    {
        int now = Environment.TickCount;
        av1Fails.RemoveAll(delegate(int t) { return now - t > 300000; });
        av1Fails.Add(now);
        if (av1Fails.Count < 2)
        {
            Diag.Log("картинка: AV1 сбился (" + why + ") — сбрасываю декодер, второй сбой за 5 мин переведёт на H.264");
            Resets++;
            if (dec != null) { dec.Dispose(); dec = null; }
            decTried = false;
            waitKey = true;
            Action k = NeedKey;
            if (k != null) k();
            return;
        }
        Av1Error = why;
        Diag.Log("картинка: AV1 сбился второй раз за 5 мин (" + why + ") — 10 минут прошу только H.264");
        VideoDec.Av1Fail(why);
        if (dec != null) { dec.Dispose(); dec = null; }
        decTried = false;
        waitKey = true;
        Action nk = NeedKey;
        if (nk != null) nk();
    }

    /// Средняя и наибольшая длительность декодирования с прошлого вызова.
    public void TakeDec(out double avg, out double max)
    {
        lock (slk)
        {
            avg = decN > 0 ? decSum / decN : 0; max = decMax;
            decSum = 0; decMax = 0; decN = 0;
        }
    }

    public void AllDec(out double avg, out double max, out long n)
    {
        lock (slk) { avg = allN > 0 ? allSum / allN : 0; max = allMax; n = allN; }
    }

    void OnNv12(IntPtr p, int len)
    {
        VideoDec d = dec;
        int w = d.VisW, h = d.VisH, stride = d.Stride;
        if (p == IntPtr.Zero || w <= 0 || h <= 0 || stride < w
            || d.VisX < 0 || d.VisX > stride - w || d.VisY < 0) return;
        int ph = d.PlaneH(len);
        if (ph < h || d.VisY > ph - h) return;
        OutW = w; OutH = h; OutStride = stride; OutPlaneH = ph; OutCodedH = d.H;
        // Хватает ли данных до последней строки цвета — иначе это был бы мусор снизу.
        long need = (long)stride * (ph + ((long)d.VisY + h + 1) / 2);
        if (need > len) return;
        int cw = (w + 1) & ~1;
        int ch = (h + 1) / 2;
        if ((long)w * h + (long)cw * ch > int.MaxValue) return;
        int size = Yuv.Size(w, h);
        Presenter.Frm f = Pres.Take(size);
        if (d.VisX == 0 && d.VisY == 0 && stride == w && cw == w && (h & 1) == 0)
        {
            // Для плотно упакованного NV12 достаточно одной копии. При выравнивании
            // высоты (например, 1080 → 1088) пропускаем лишние строки между Y и UV.
            if (ph == h) Marshal.Copy(p, f.Data, 0, size);
            else
            {
                Marshal.Copy(p, f.Data, 0, w * h);
                Marshal.Copy(p + stride * ph, f.Data, w * h, cw * ch);
            }
        }
        else
        {
            for (int y = 0; y < h; y++)
                Marshal.Copy(p + (d.VisY + y) * stride + d.VisX, f.Data, y * w, w);
            IntPtr uv = p + stride * ph;
            for (int y = 0; y < ch; y++)
                Marshal.Copy(uv + (d.VisY / 2 + y) * stride + (d.VisX & ~1), f.Data, w * h + y * cw, Math.Min(cw, stride - (d.VisX & ~1)));
        }
        f.W = w; f.H = h; f.Nv12 = true; f.Tab = tab;
        Pres.Commit(f);
        submittedNv12++;
    }

    /// Запасной путь: плитки jpeg складываем в свой холст и показываем целиком.
    public void OnTiles(Tiles t)
    {
        if (t.W <= 0 || t.H <= 0) return;
        if (canvas == null || canvasW != t.W || canvasH != t.H)
        {
            canvas = new byte[t.W * t.H * 4];
            canvasW = t.W; canvasH = t.H;
        }
        if (!TilesMode || Geom[4] != t.W || Geom[5] != t.H)
        {
            Geom = new int[] { 0, 0, t.W, t.H, t.W, t.H };
            TilesMode = true;
        }
        for (int k = 0; k < t.Idx.Length; k++)
        {
            try
            {
                BitmapDecoder bd = BitmapDecoder.Create(new MemoryStream(t.Buf, t.Off[k], t.Len[k]),
                    BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
                BitmapSource bs = bd.Frames[0];
                if (bs.Format != PixelFormats.Bgr32 && bs.Format != PixelFormats.Bgra32)
                    bs = new FormatConvertedBitmap(bs, PixelFormats.Bgr32, null, 0);
                int x = t.Idx[k] < 0 ? 0 : t.TileX(t.Idx[k]);
                int y = t.Idx[k] < 0 ? 0 : t.TileY(t.Idx[k]);
                int cw = Math.Min(bs.PixelWidth, t.W - x), chh = Math.Min(bs.PixelHeight, t.H - y);
                if (cw <= 0 || chh <= 0) continue;
                bs.CopyPixels(new Int32Rect(0, 0, cw, chh), canvas, t.W * 4, (y * t.W + x) * 4);
            }
            catch { }
        }
        Decoded++;
        Presenter.Frm f = Pres.Take(canvas.Length);
        Buffer.BlockCopy(canvas, 0, f.Data, 0, canvas.Length);
        f.W = t.W; f.H = t.H; f.Nv12 = false; f.Tab = null;
        Pres.Commit(f);
    }
}

/// Декодер Opus из Media Foundation. Есть в Windows 10 и 11; если на машине его
/// нет — звук недоступен, свой декодер Opus в программу не тащим.
sealed class OpusDec : MftBase
{
    public bool IsFloat;
    public int Rate, Ch;
    public Action<IntPtr, int> Out;
    public static List<string> Seen = new List<string>();

    public static OpusDec Create(int rate, int ch, out string err)
    {
        err = "";
        if (!Mf.Start()) { err = "Media Foundation недоступна: " + Mf.StartError; return null; }
        List<string> names = new List<string>();
        List<IMFActivate> l = Mf.Enum(Mf.CatAudioDec, Mf.EnumSync | Mf.EnumLocal | Mf.EnumSort, Mf.Audio, Mf.Opus, Guid.Empty, names);
        lock (Seen) { Seen.Clear(); Seen.AddRange(names); }
        OpusDec d = null;
        for (int i = 0; i < l.Count && d == null; i++)
        {
            object o;
            Guid iid = Mf.IidTransform;
            if (l[i].ActivateObject(ref iid, out o) != 0) continue;
            IMFTransform t = o as IMFTransform;
            if (t == null) continue;
            OpusDec x = new OpusDec();
            x.Mft = t; x.Name = names[i]; x.Rate = rate; x.Ch = ch;
            try
            {
                if (x.Setup()) d = x;
                else { err = "декодер Opus «" + names[i] + "» не принял поток"; x.Dispose(); }
            }
            catch (Exception e) { err = e.Message; x.Dispose(); }
        }
        foreach (IMFActivate a in l) Mf.Free(a);
        if (d == null && l.Count == 0) err = "в этой Windows нет декодера Opus";
        return d;
    }

    bool Setup()
    {
        // Сначала с заголовком OpusHead (так его ждёт большинство декодеров), потом без.
        for (int pass = 0; pass < 2; pass++)
        {
            IMFMediaType it = Mf.NewType(Mf.Audio, Mf.Opus);
            try
            {
                it.SetUINT32(ref Mf.Rate, Rate);
                it.SetUINT32(ref Mf.Channels, Ch);
                if (pass == 0)
                {
                    byte[] head = OpusHead(Rate, Ch);
                    it.SetBlob(ref Mf.UserData, head, head.Length);
                }
                if (Mft.SetInputType(0, it, 0) != 0) continue;
            }
            finally { Mf.Free(it); }
            if (!PickOutput()) return false;
            Mft.ProcessMessage(Mf.MsgBeginStreaming, IntPtr.Zero);
            Mft.ProcessMessage(Mf.MsgStartOfStream, IntPtr.Zero);
            return true;
        }
        return false;
    }

    static byte[] OpusHead(int rate, int ch)
    {
        byte[] h = new byte[19];
        Encoding.ASCII.GetBytes("OpusHead").CopyTo(h, 0);
        h[8] = 1; h[9] = (byte)ch;
        h[10] = 312 & 255; h[11] = 312 >> 8;
        h[12] = (byte)rate; h[13] = (byte)(rate >> 8); h[14] = (byte)(rate >> 16); h[15] = (byte)(rate >> 24);
        return h;
    }

    protected override bool PickOutput()
    {
        // Числа с плавающей точкой лучше: WASAPI смешивает в них же.
        for (int want = 0; want < 2; want++)
        {
            for (int i = 0; i < 64; i++)
            {
                IMFMediaType t;
                if (Mft.GetOutputAvailableType(0, i, out t) != 0 || t == null) break;
                try
                {
                    Guid sub;
                    int bits = 0, chs = 0, rate = 0;
                    t.GetGUID(ref Mf.SubType, out sub);
                    t.GetUINT32(ref Mf.Bits, out bits);
                    t.GetUINT32(ref Mf.Channels, out chs);
                    t.GetUINT32(ref Mf.Rate, out rate);
                    bool ok = want == 0 ? (sub == Mf.Float && bits == 32) : (sub == Mf.Pcm && bits == 16);
                    if (!ok) continue;
                    if (Mft.SetOutputType(0, t, 0) != 0) continue;
                    IsFloat = sub == Mf.Float;
                    if (chs > 0) Ch = chs;
                    if (rate > 0) Rate = rate;
                    StreamInfo();
                    return true;
                }
                finally { Mf.Free(t); }
            }
        }
        return false;
    }

    protected override int MinOut() { return Rate * Ch * 4 / 5; }   // 200 мс с запасом

    public int Decode(byte[] b, int off, int len) { return Feed(b, off, len, 200000, true); }

    protected override void OnOutput(IntPtr p, int len)
    {
        Action<IntPtr, int> o = Out;
        if (o != null) o(p, len);
    }
}

[ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDeviceEnumerator
{
    void _EnumAudioEndpoints();
    [PreserveSig] int GetDefaultAudioEndpoint(int flow, int role, out IMMDevice dev);
}

[ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDevice
{
    [PreserveSig] int Activate([In] ref Guid iid, int ctx, IntPtr prm, [MarshalAs(UnmanagedType.IUnknown)] out object o);
    [PreserveSig] int OpenPropertyStore(int access, out IPropertyStore ps);
}

[StructLayout(LayoutKind.Sequential)]
struct PropKey { public Guid Fmt; public int Pid; }

// Только ради имени устройства: «Микрофон (Realtek…)» в статистике и самопроверке.
[ComImport, Guid("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IPropertyStore
{
    [PreserveSig] int GetCount(out int n);
    [PreserveSig] int GetAt(int i, out PropKey k);
    [PreserveSig] int GetValue([In] ref PropKey k, IntPtr pv);
}

[ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IAudioCaptureClient
{
    [PreserveSig] int GetBuffer(out IntPtr data, out int frames, out int flags, out long devPos, out long qpcPos);
    [PreserveSig] int ReleaseBuffer(int frames);
    [PreserveSig] int GetNextPacketSize(out int frames);
}

[ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IAudioClient
{
    [PreserveSig] int Initialize(int share, int flags, long dur, long period, IntPtr fmt, IntPtr session);
    [PreserveSig] int GetBufferSize(out int frames);
    [PreserveSig] int GetStreamLatency(out long lat);
    [PreserveSig] int GetCurrentPadding(out int pad);
    [PreserveSig] int IsFormatSupported(int share, IntPtr fmt, out IntPtr closest);
    [PreserveSig] int GetMixFormat(out IntPtr fmt);
    [PreserveSig] int GetDevicePeriod(out long def, out long min);
    [PreserveSig] int Start();
    [PreserveSig] int Stop();
    [PreserveSig] int Reset();
    [PreserveSig] int SetEventHandle(IntPtr h);
    [PreserveSig] int GetService([In] ref Guid iid, [MarshalAs(UnmanagedType.IUnknown)] out object o);
}

[ComImport, Guid("F294ACFC-3146-4483-A7BF-ADDCA7C260E2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IAudioRenderClient
{
    [PreserveSig] int GetBuffer(int frames, out IntPtr data);
    [PreserveSig] int ReleaseBuffer(int frames, int flags);
}

/// Вывод звука через WASAPI (общий режим). С 20.10.2026 запас подстраивается сам —
/// как джиттер-буфер в WebRTC (NetEq) и как в приложении для Android (AudioOut.java):
/// начинаем с 60 мс (или с запаса прошлого подключения); опустел (сеть задержала
/// пакеты) — цель сразу до нынешнего разброса дороги + 20 мс, не меньше прежней
/// + 20, до 300; 15 секунд без провалов — цель −10 мс, до 40. Дома запас сам
/// ужимается до малого, в мобильной сети растёт ровно настолько, насколько она
/// дёргается. До 20.10 запас был жёсткий 50–70 мс: в мобильной сети звук то и
/// дело опустевал и начинался заново — щелчки и провалы.
///
/// Лишнее (наименьший запас за секунду выше цели на 20 мс) выбрасываем по пакету,
/// только тихий: выброс посреди звука щёлкает. Тишины нет 3 с, а лишнего больше
/// 60 мс — любой. Больше 800 мс (сеть стояла и выдала пачкой) — сброс и заново.
sealed class AudioOut : IDisposable
{
    const int StartMs = 60, MinMs = 40, MaxTarget = 300, HardMs = 800;
    const int UpMs = 20, DownMs = 10, CalmMs = 15000, SlackMs = 20, ForceMs = 60;
    /// Пик тише −30 дБ — пакет можно выбросить без щелчка.
    const float Quiet = 1036f / 32768f;
    // Запас прошлого подключения: при переподключении не начинаем снова с 60 мс.
    static volatile int lastTarget = StartMs;
    /// Режим звука (docs\kachestvo.md): 0 — авто, 1 — без заминок (150–500 мс),
    /// 2 — вплотную (20–80 мс). Меняется на ходу.
    public static volatile int Mode;
    static int Lo { get { int m = Mode; return m == 1 ? 150 : m == 2 ? 20 : MinMs; } }
    static int Hi { get { int m = Mode; return m == 1 ? 500 : m == 2 ? 80 : MaxTarget; } }
    readonly int rate, ch;
    readonly float[] ring;
    int rPos, rCount;
    readonly object lk = new object();
    bool playing, excess, starved;
    int target, winMin = int.MaxValue;
    long winAt, calmAt, excessSince;
    volatile int padFrames;
    volatile bool stop;
    Thread th;
    public volatile int AheadMs, TargetMs;
    public long Packets, Flushes, Underruns, Trims;
    // Для записи проверки: за секунду (сбрасывает Diag()).
    int dMin = int.MaxValue, dMax, dGap, dJmin = int.MaxValue, dJmax = int.MinValue;
    long lastIn, played;
    // Разброс времени в пути за последние 1–2 с — подстройка запаса после провала.
    int jCurMin = int.MaxValue, jCurMax = int.MinValue, jPrev;
    long jAt;
    public volatile string Error = "";
    public volatile bool Ready;
    /// Эхо от микрофона: пока говорим, звук компьютера не играем (AUDCLNT_BUFFERFLAGS_SILENT).
    public volatile bool Mute;

    public AudioOut(int rate, int ch)
    {
        this.rate = rate > 0 ? rate : 48000;
        this.ch = ch > 0 ? ch : 2;
        ring = new float[this.rate * this.ch];   // секунда
        target = TargetMs = Math.Max(Lo, Math.Min(Hi, Math.Max(StartMs, lastTarget)));
    }

    public void Start()
    {
        th = new Thread(Render);
        th.Name = "ryadom-audio-out";
        th.IsBackground = true;
        th.Priority = ThreadPriority.AboveNormal;
        th.Start();
    }

    /// Пакет пришёл из сети (до декодера); ts — время отправки по часам компьютера.
    public void Arrive(long ts)
    {
        long now = Clock.Ms;
        lock (lk)
        {
            if (lastIn > 0) dGap = Math.Max(dGap, (int)(now - lastIn));
            lastIn = now;
            // Время в пути минус постоянный сдвиг часов; ts идёт по кругу в 32 битах.
            int tr = unchecked((int)(now - ts));
            if (tr < dJmin) dJmin = tr;
            if (tr > dJmax) dJmax = tr;
            if (now - jAt >= 1000)
            {
                jPrev = jCurMax >= jCurMin ? jCurMax - jCurMin : 0;
                jCurMin = int.MaxValue;
                jCurMax = int.MinValue;
                jAt = now;
            }
            if (tr < jCurMin) jCurMin = tr;
            if (tr > jCurMax) jCurMax = tr;
        }
    }

    /// Отсчёты после декодера (чередуются по каналам). Решаем: играть, выкинуть или начать заново.
    public void Feed(float[] pcm, int samples)
    {
        lock (lk)
        {
            Packets++;
            long now = Clock.Ms;
            int ahead = (int)((long)(rCount / ch + padFrames) * 1000 / rate);
            AheadMs = Math.Max(0, ahead);
            if (playing)
            {
                if (ahead < dMin) dMin = ahead;
                if (ahead > dMax) dMax = ahead;
                if (ahead > HardMs)
                {
                    // Сеть стояла и выдала пачкой — начинаем заново.
                    rCount = 0;
                    playing = false;
                    excess = false;
                    calmAt = now;
                    Flushes++;
                }
                else
                {
                    if (target > Hi) target = Hi;
                    if (target < Lo) target = Lo;
                    if (now - calmAt >= CalmMs && target > Lo)
                    {
                        target = Math.Max(Lo, target - DownMs);
                        calmAt = now;
                    }
                    if (ahead < winMin) winMin = ahead;
                    if (now - winAt >= 1000)
                    {
                        bool ex = winMin > target + SlackMs;
                        if (ex && !excess) excessSince = now;
                        excess = ex;
                        winMin = int.MaxValue;
                        winAt = now;
                    }
                    if (excess && ahead > target + SlackMs / 2
                        && (IsQuiet(pcm, samples) || (now - excessSince > 3000 && ahead > target + ForceMs)))
                    {
                        Trims++;
                        return;
                    }
                }
            }
            if (starved)
            {
                // Сразу до того, насколько сеть дёргается сейчас: по +20 мс запас
                // догонял бы мобильную сеть (разброс 160–400 мс) минуту и успевал
                // опустеть много раз.
                starved = false;
                int j = Math.Max(jPrev, jCurMax >= jCurMin ? jCurMax - jCurMin : 0);
                target = Math.Min(Hi, Math.Max(target + UpMs, j + UpMs));
            }
            TargetMs = target;
            lastTarget = target;
            int n = Math.Min(samples, ring.Length);
            if (rCount + n > ring.Length)
            {
                int cut = rCount + n - ring.Length;
                rPos = (rPos + cut) % ring.Length;
                rCount -= cut;
            }
            int w = (rPos + rCount) % ring.Length;
            int first = Math.Min(n, ring.Length - w);
            Array.Copy(pcm, 0, ring, w, first);
            if (n > first) Array.Copy(pcm, first, ring, 0, n - first);
            rCount += n;
            if (!playing && (long)(rCount / ch) * 1000 / rate >= target)
            {
                playing = true;
                winMin = int.MaxValue;
                winAt = now;
                if (calmAt == 0) calmAt = now;
            }
        }
    }

    static bool IsQuiet(float[] d, int n)
    {
        for (int i = 0; i < n; i++) if (d[i] > Quiet || d[i] < -Quiet) return false;
        return true;
    }

    /// Опустели: сеть задержала звук дольше запаса — запас нужен больше. Насколько —
    /// решает первый пакет после провала (Feed): только в нём видно, на сколько
    /// сеть его задержала. Здесь опоздавший ещё не пришёл.
    void Underrun()
    {
        Underruns++;
        calmAt = Clock.Ms;
        playing = false;
        excess = false;
        starved = true;
    }

    /// Для записи проверки — за секунду с прошлого вызова: запас от–до, цель, самая
    /// долгая пауза между пакетами, разброс времени в пути и сколько звука ушло в колонки.
    public string Diag()
    {
        lock (lk)
        {
            string r = "запас " + (dMin == int.MaxValue ? "-" : dMin + "–" + dMax) + " цель " + TargetMs
                       + " пауза≤" + dGap + " разброс " + (dJmax >= dJmin ? dJmax - dJmin : 0)
                       + " проиграно " + played * 1000 / rate + "мс";
            played = 0;
            dMin = int.MaxValue;
            dMax = 0;
            dGap = 0;
            dJmin = int.MaxValue;
            dJmax = int.MinValue;
            return r;
        }
    }

    void Render()
    {
        while (!stop)
        {
            IAudioClient ac = null;
            IAudioRenderClient rc = null;
            IntPtr fmt = IntPtr.Zero;
            try
            {
                IMMDeviceEnumerator en = (IMMDeviceEnumerator)Activator.CreateInstance(
                    Type.GetTypeFromCLSID(new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")));
                IMMDevice dev;
                Marshal.ThrowExceptionForHR(en.GetDefaultAudioEndpoint(0, 1, out dev));
                object o;
                Guid iid = new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2");
                Marshal.ThrowExceptionForHR(dev.Activate(ref iid, 23, IntPtr.Zero, out o));
                ac = (IAudioClient)o;
                Mf.Free(dev); Mf.Free(en);
                // WAVEFORMATEX: числа с плавающей точкой, наша частота. Перевод в формат
                // устройства делает сам Windows (AUTOCONVERTPCM | SRC_DEFAULT_QUALITY).
                fmt = Marshal.AllocHGlobal(18);
                byte[] wf = new byte[18];
                BitConverter.GetBytes((short)3).CopyTo(wf, 0);
                BitConverter.GetBytes((short)ch).CopyTo(wf, 2);
                BitConverter.GetBytes(rate).CopyTo(wf, 4);
                BitConverter.GetBytes(rate * ch * 4).CopyTo(wf, 8);
                BitConverter.GetBytes((short)(ch * 4)).CopyTo(wf, 12);
                BitConverter.GetBytes((short)32).CopyTo(wf, 14);
                Marshal.Copy(wf, 0, fmt, 18);
                Marshal.ThrowExceptionForHR(ac.Initialize(0, unchecked((int)0x88000000), 300000, 0, fmt, IntPtr.Zero));
                int bufFrames;
                Marshal.ThrowExceptionForHR(ac.GetBufferSize(out bufFrames));
                Guid rid = new Guid("F294ACFC-3146-4483-A7BF-ADDCA7C260E2");
                Marshal.ThrowExceptionForHR(ac.GetService(ref rid, out o));
                rc = (IAudioRenderClient)o;
                Marshal.ThrowExceptionForHR(ac.Start());
                Ready = true;
                Error = "";
                while (!stop)
                {
                    Thread.Sleep(10);
                    int pad;
                    int hr = ac.GetCurrentPadding(out pad);
                    if (hr < 0) Marshal.ThrowExceptionForHR(hr);
                    padFrames = pad;
                    lock (lk)
                    {
                        if (!playing) continue;
                        // Устройство доиграло всё, а нового нет — провал.
                        if (pad == 0 && rCount == 0) { Underrun(); continue; }
                        int frames = Math.Min(bufFrames - pad, rCount / ch);
                        if (frames <= 0) continue;
                        IntPtr p;
                        if (rc.GetBuffer(frames, out p) < 0) continue;
                        int n = frames * ch;
                        int first = Math.Min(n, ring.Length - rPos);
                        Marshal.Copy(ring, rPos, p, first);
                        if (n > first) Marshal.Copy(ring, 0, p + first * 4, n - first);
                        // Заглушённый (говорим в микрофон) — очередь идёт своим ходом,
                        // но в колонки уходит тишина: после речи звук вернётся без
                        // сдвига и без скачка запаса.
                        rc.ReleaseBuffer(frames, Mute ? 2 : 0);
                        rPos = (rPos + n) % ring.Length;
                        rCount -= n;
                        played += frames;
                    }
                }
                ac.Stop();
            }
            catch (Exception e)
            {
                // Устройство пропало (выдернули наушники) — пересоздаём через секунду.
                Error = e.Message;
                Ready = false;
            }
            finally
            {
                Mf.Free(rc); Mf.Free(ac);
                if (fmt != IntPtr.Zero) Marshal.FreeHGlobal(fmt);
            }
            for (int i = 0; i < 10 && !stop; i++) Thread.Sleep(100);
        }
    }

    public void Dispose() { stop = true; }
}

/// Путь звука: пакет Opus → декодер → (если слушаем) WASAPI. Декодер создаётся в
/// потоке канала звука и там же освобождается. Без вывода (проверка) только
/// считает раскодированные отсчёты.
sealed class SoundPipe : IAudioSink
{
    readonly bool play;
    OpusDec dec;
    AudioOut outp;
    float[] buf = new float[48000];
    public volatile string Error = "", DecName = "";
    public volatile bool Off;
    public long Packets, Samples, DecErrors;
    public volatile int Rate, Ch;

    public SoundPipe(bool play) { this.play = play; }

    public AudioOut Out { get { return outp; } }

    // Вывод пересоздаётся при смене частоты — запоминаем здесь, чтобы новый
    // тоже родился заглушённым, если микрофон в это время включён.
    volatile bool mute;
    public bool Mute
    {
        get { return mute; }
        set { mute = value; AudioOut o = outp; if (o != null) o.Mute = value; }
    }

    public void OnConfig(int rate, int channels)
    {
        if (dec != null && Rate == rate && Ch == channels) return;
        Close();
        Rate = rate; Ch = channels;
        string e;
        dec = OpusDec.Create(rate > 0 ? rate : 48000, channels > 0 ? channels : 2, out e);
        if (dec == null) { Error = e; return; }
        Error = "";
        DecName = dec.Name;
        dec.Out = OnPcm;
        if (play)
        {
            outp = new AudioOut(dec.Rate, dec.Ch);
            outp.Mute = mute;
            outp.Start();
        }
    }

    public void OnOpus(long ts, byte[] b, int off, int len)
    {
        Packets++;
        AudioOut o = outp;
        if (o != null) o.Arrive(ts);
        if (dec == null) return;
        if (dec.Decode(b, off, len) < 0) { DecErrors++; dec.Flush(); }
    }

    void OnPcm(IntPtr p, int len)
    {
        int n = dec.IsFloat ? len / 4 : len / 2;
        if (buf.Length < n) buf = new float[n];
        if (dec.IsFloat) Marshal.Copy(p, buf, 0, n);
        else
        {
            short[] s = new short[n];
            Marshal.Copy(p, s, 0, n);
            for (int i = 0; i < n; i++) buf[i] = s[i] / 32768f;
        }
        Samples += n / Math.Max(1, dec.Ch);
        AudioOut o = outp;
        if (o != null) o.Feed(buf, n);
    }

    public void OnOff() { Off = true; }

    public void OnAudioFinished() { Close(); }

    void Close()
    {
        if (outp != null) { outp.Dispose(); outp = null; }
        if (dec != null) { dec.Dispose(); dec = null; }
    }
}

/// Микрофон ноутбука: захват WASAPI с устройства связи по умолчанию (eCapture,
/// eCommunications — его Windows отдаёт звонкам: есть гарнитура — возьмётся она,
/// а не встроенный микрофон), общий режим, по событию. Формат микшера любой
/// (float32, 16/24/32 бита, любые частота и каналы) → среднее по каналам →
/// 16 кГц линейной интерполяцией → s16, пакеты по 20 мс (320 отсчётов).
/// Перед интерполяцией — скользящее среднее длиной в шаг ресемпла: без него
/// всё выше 8 кГц (шипение, стук клавиш) зеркально сползало бы вниз, в голос.
/// Поток — выше обычного: во время игры процессор занят, а опоздавший буфер
/// захвата Windows перезаписывает, и в голосе щелчок.
sealed unsafe class MicCap : IDisposable
{
    public const int Rate = 16000, Frame = 320;
    [DllImport("ole32.dll")] static extern int PropVariantClear(IntPtr pv);

    readonly Action<byte[]> sink;
    volatile bool stop;
    Thread th;
    public volatile string Error = "", Device = "", Format = "";
    public volatile bool Ready;
    /// Не открылся ни разу (микрофона нет, доступ запрещён в параметрах
    /// конфиденциальности) — зовётся в потоке захвата, и поток заканчивается.
    public Action<string> Failed;
    public long Frames, Packets;

    // Перевод в 16 кГц: окно среднего, место следующего отсчёта и недобранный пакет.
    int srcRate, srcCh, bps;
    bool isFloat;
    double step, pos, boxSum;
    float[] box = new float[1];
    int boxI;
    float prev;
    readonly short[] pk = new short[Frame];
    int pkN;

    public MicCap(Action<byte[]> sink) { this.sink = sink; }

    public void Start()
    {
        th = new Thread(Run);
        th.Name = "ryadom-mic-cap";
        th.IsBackground = true;
        th.Priority = ThreadPriority.AboveNormal;
        th.Start();
    }

    /// Остановить. Поток сам отпустит устройство в пределах 200 мс — значок
    /// микрофона в трее Windows гаснет, как только выключили.
    public void Dispose() { stop = true; }

    void Run()
    {
        bool ever = false;
        while (!stop)
        {
            IMMDeviceEnumerator en = null;
            IMMDevice dev = null;
            IAudioClient ac = null;
            IAudioCaptureClient cc = null;
            IntPtr mf = IntPtr.Zero;
            AutoResetEvent ev = new AutoResetEvent(false);
            try
            {
                en = (IMMDeviceEnumerator)Activator.CreateInstance(
                    Type.GetTypeFromCLSID(new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")));
                Marshal.ThrowExceptionForHR(en.GetDefaultAudioEndpoint(1, 2, out dev));
                Device = Name(dev);
                object o;
                Guid iid = new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2");
                Marshal.ThrowExceptionForHR(dev.Activate(ref iid, 23, IntPtr.Zero, out o));
                ac = (IAudioClient)o;
                Marshal.ThrowExceptionForHR(ac.GetMixFormat(out mf));
                Setup(mf);
                // Буфер 100 мс: события приходят раз в период устройства (10 мс),
                // а запас нужен на случай, когда игра отняла процессор на десятки мс.
                Marshal.ThrowExceptionForHR(ac.Initialize(0, 0x00040000, 1000000, 0, mf, IntPtr.Zero));
                Marshal.ThrowExceptionForHR(ac.SetEventHandle(ev.SafeWaitHandle.DangerousGetHandle()));
                Guid cid = new Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317");
                Marshal.ThrowExceptionForHR(ac.GetService(ref cid, out o));
                cc = (IAudioCaptureClient)o;
                Marshal.ThrowExceptionForHR(ac.Start());
                Ready = true;
                ever = true;
                Error = "";
                while (!stop)
                {
                    ev.WaitOne(200);
                    for (;;)
                    {
                        int n;
                        int hr = cc.GetNextPacketSize(out n);
                        if (hr < 0) Marshal.ThrowExceptionForHR(hr);
                        if (n == 0) break;
                        IntPtr p;
                        int fr, fl;
                        long dp, qp;
                        hr = cc.GetBuffer(out p, out fr, out fl, out dp, out qp);
                        if (hr < 0) Marshal.ThrowExceptionForHR(hr);
                        if (hr != 0 || fr <= 0) break;   // AUDCLNT_S_BUFFER_EMPTY
                        // Флаг 2 — «тишина»: данные в буфере не читать (их там может не быть).
                        Feed(p, fr, (fl & 2) != 0);
                        cc.ReleaseBuffer(fr);
                        Frames += fr;
                    }
                }
                ac.Stop();
            }
            catch (Exception e)
            {
                // «Отказано в доступе» без подсказки непонятно: это выключенный
                // доступ к микрофону для классических программ в параметрах Windows.
                Error = e is UnauthorizedAccessException || Marshal.GetHRForException(e) == unchecked((int)0x80070005)
                    ? "Windows не даёт программам микрофон (Параметры → Конфиденциальность → Микрофон)" : e.Message;
                Ready = false;
                if (!ever)
                {
                    Action<string> f = Failed;
                    if (f != null) f(Error);
                    stop = true;
                }
            }
            finally
            {
                Mf.Free(cc); Mf.Free(ac); Mf.Free(dev); Mf.Free(en);
                if (mf != IntPtr.Zero) Marshal.FreeCoTaskMem(mf);
                ev.Close();
            }
            // Работал и пропал (выдернули гарнитуру) — через секунду берём то,
            // что теперь стоит по умолчанию.
            for (int i = 0; i < 10 && !stop; i++) Thread.Sleep(100);
        }
        Ready = false;
    }

    /// Формат микшера: WAVEFORMATEX или WAVEFORMATEXTENSIBLE (тогда вид
    /// отсчёта — первые 4 байта SubFormat: 1 — целые, 3 — с плавающей точкой).
    void Setup(IntPtr mf)
    {
        int tag = (ushort)Marshal.ReadInt16(mf, 0);
        srcCh = Marshal.ReadInt16(mf, 2);
        srcRate = Marshal.ReadInt32(mf, 4);
        int align = Marshal.ReadInt16(mf, 12), bits = Marshal.ReadInt16(mf, 14);
        int sub = tag;
        if (tag == 0xFFFE && Marshal.ReadInt16(mf, 16) >= 22) sub = Marshal.ReadInt32(mf, 24);
        isFloat = sub == 3;
        bps = srcCh > 0 ? align / srcCh : 0;
        if ((sub != 1 && sub != 3) || srcCh < 1 || srcRate < 4000 || bps < 1 || bps > 8 || (isFloat && bps != 4 && bps != 8))
            throw new IOException("непонятный формат микрофона (тег " + sub + ", " + bits + " бит, " + srcCh + " кан.)");
        step = srcRate / (double)Rate;
        box = new float[step >= 2 ? (int)step : 1];
        boxI = 0; boxSum = 0; pos = 0; prev = 0; pkN = 0;
        Format = (isFloat ? "float" : "PCM") + bits + ", " + srcRate + " Гц, " + srcCh + " кан.";
    }

    void Feed(IntPtr p, int frames, bool silent)
    {
        byte* b = (byte*)p;
        int stride = bps * srcCh;
        for (int i = 0; i < frames; i++)
        {
            float m = 0;
            if (!silent)
            {
                byte* f = b + i * stride;
                for (int c = 0; c < srcCh; c++, f += bps) m += Sample(f);
                m /= srcCh;
            }
            Step(m);
        }
    }

    float Sample(byte* f)
    {
        if (isFloat) return bps == 8 ? (float)*(double*)f : *(float*)f;
        switch (bps)
        {
            case 2: return *(short*)f / 32768f;
            case 3: return ((f[0] << 8 | f[1] << 16 | f[2] << 24) >> 8) / 8388608f;
            case 4: return *(int*)f / 2147483648f;   // 24 бита в 32 лежат у старшего края — то же деление
            default: return (f[0] - 128) / 128f;
        }
    }

    /// Один отсчёт исходной частоты: в окно среднего, потом те отсчёты 16 кГц,
    /// что легли между предыдущим и этим (pos — доля пути от prev к нему).
    void Step(float x)
    {
        boxSum += x - box[boxI];
        box[boxI] = x;
        if (++boxI == box.Length) boxI = 0;
        float y = (float)(boxSum / box.Length);
        while (pos < 1.0)
        {
            Emit(prev + (y - prev) * (float)pos);
            pos += step;
        }
        pos -= 1.0;
        prev = y;
    }

    void Emit(float v)
    {
        int s = (int)(v * 32767f + (v >= 0 ? 0.5f : -0.5f));
        if (s > 32767) s = 32767; else if (s < -32768) s = -32768;
        pk[pkN++] = (short)s;
        if (pkN < Frame) return;
        pkN = 0;
        byte[] b = new byte[5 + Frame * 2];
        uint ts = (uint)Clock.Ms;
        b[0] = 0xA8;
        b[1] = (byte)ts; b[2] = (byte)(ts >> 8); b[3] = (byte)(ts >> 16); b[4] = (byte)(ts >> 24);
        Buffer.BlockCopy(pk, 0, b, 5, Frame * 2);   // Windows на x86/x64 — младший байт первым, как и нужно
        Packets++;
        sink(b);
    }

    static string Name(IMMDevice dev)
    {
        IPropertyStore ps = null;
        IntPtr pv = Marshal.AllocCoTaskMem(32);   // PROPVARIANT: 16 байт в 32 битах, 24 — в 64
        try
        {
            for (int i = 0; i < 32; i++) Marshal.WriteByte(pv, i, 0);
            if (dev.OpenPropertyStore(0, out ps) < 0 || ps == null) return "";
            PropKey k = new PropKey();
            k.Fmt = new Guid("a45c254e-df1c-4efd-8020-67d146a850e0");   // PKEY_Device_FriendlyName
            k.Pid = 14;
            if (ps.GetValue(ref k, pv) < 0) return "";
            string s = Marshal.ReadInt16(pv, 0) == 31 ? Marshal.PtrToStringUni(Marshal.ReadIntPtr(pv, 8)) : null;
            PropVariantClear(pv);
            return s ?? "";
        }
        catch { return ""; }
        finally
        {
            Mf.Free(ps);
            Marshal.FreeCoTaskMem(pv);
        }
    }
}

// ======================================================================
// Выпуск GitHub или локальный канал ПК, как на Android. Новая версия качается в
// «<имя>.new». Пока идёт просмотр, его не трогаем; при возврате к списку
// компьютеров скачанная копия запускается с --replace, ждёт, пока эта выйдет,
// и встаёт на её место. Сама себя программа заменить не может: запущенный exe
// Windows перезаписать не даёт, поэтому подменяет другой процесс.
// ======================================================================

static class Upd
{
    internal const string Releases = "https://github.com/mrraketa/kompyuter-ryadom/releases/";
    internal static bool ReleaseUrl(Uri url)
    {
        if (url == null || !url.IsAbsoluteUri || url.Scheme != Uri.UriSchemeHttps || !url.IsDefaultPort ||
            url.UserInfo.Length != 0 || url.Fragment.Length != 0) return false;
        return (url.Host == "github.com" && url.AbsoluteUri.StartsWith(Releases, StringComparison.Ordinal)) ||
            url.Host == "release-assets.githubusercontent.com" || url.Host == "objects.githubusercontent.com";
    }

    // Не используем Http клиента: в запросах GitHub нет пропуска, параметров
    // домашнего подключения и исключений TLS. Каждый переход проверяется заново.
    static Resp Asset(string part, int limit)
    {
        ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
        Uri url = new Uri(Releases + part);
        Stopwatch timer = Stopwatch.StartNew();
        for (int i = 0; i < 5; i++)
        {
            if (!ReleaseUrl(url)) throw new IOException("неверный адрес выпуска");
            HttpWebRequest req = (HttpWebRequest)WebRequest.Create(url);
            req.AllowAutoRedirect = false;
            req.UseDefaultCredentials = false;
            req.Timeout = req.ReadWriteTimeout = 20000;
            req.CachePolicy = new System.Net.Cache.RequestCachePolicy(System.Net.Cache.RequestCacheLevel.NoCacheNoStore);
            req.UserAgent = "Kompyuter-Ryadom-Windows/" + Program.Version;
            HttpWebResponse response;
            try { response = (HttpWebResponse)req.GetResponse(); }
            catch (WebException e) { if (e.Response != null) e.Response.Close(); throw new IOException("GitHub не отвечает"); }
            using (response)
            {
                int status = (int)response.StatusCode;
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308)
                {
                    Uri next;
                    if (!Uri.TryCreate(url, response.Headers["Location"], out next)) throw new InvalidDataException();
                    url = next;
                    continue;
                }
                if (status != 200 || response.ContentLength > limit) throw new InvalidDataException();
                using (Stream stream = response.GetResponseStream())
                using (var data = new MemoryStream())
                {
                    byte[] buffer = new byte[32768];
                    int n;
                    while ((n = stream.Read(buffer,0,buffer.Length)) > 0)
                    {
                        if (data.Length + n > limit || timer.ElapsedMilliseconds > 90000) throw new InvalidDataException();
                        data.Write(buffer,0,n);
                    }
                    if (data.Length == 0 || (response.ContentLength >= 0 && data.Length != response.ContentLength))
                        throw new InvalidDataException();
                    return new Resp { Code = 200, Body = data.ToArray() };
                }
            }
        }
        throw new InvalidDataException();
    }

    internal static Dictionary<string,object> ReleaseInfo(string text)
    {
        var j = Js.Obj(text);
        int tag = (int)Js.Num(j,"release",0), code = (int)Js.Num(j,"laptop",0), size = (int)Js.Num(j,"laptopSize",0);
        if (tag < 42 || code < 1 || size < 1 || size > (16 << 20)) throw new InvalidDataException();
        return new Dictionary<string,object> { {"release",tag}, {"code",code}, {"size",size} };
    }
    // Итог подмены для следующего запуска — отдельным файлом, а не в
    // settings.json: подменяющий процесс не должен переписывать список
    // компьютеров — прочитай он его неудачно, сохранил бы пустой.
    const string NoteName = "update-note.json", LogName = "update.log", RetryName = "update-retry.txt";

    static int busy;
    static volatile int readyCode;
    /// Скачано и проверено: номер версии. Зовётся в фоновом потоке.
    public static event Action<int> Ready;

    public static int ReadyCode { get { return readyCode; } }
    public static bool Busy { get { return busy != 0; } }

    public static string Exe { get { return System.Reflection.Assembly.GetEntryAssembly().Location; } }
    public static string NewFile(string exe) { return System.IO.Path.ChangeExtension(exe, ".new"); }
    public static string OldFile(string exe) { return System.IO.Path.ChangeExtension(exe, ".old"); }
    static string NoteDir { get { return Program.NoteDir ?? Store.DefaultDir(); } }

    /// В фоне. Есть новее своей — {code, name, size, url}; нет — null;
    /// компьютер не ответил — исключение.
    public static Dictionary<string, object> Fetch(Url u, string token, Store store = null)
    {
        Resp r = u == null ? null : Http.Get(u, "/pc.json", null, Api.Timeout);
        bool github = r == null || r.Header("X-Ryadom-Updates") == "github";
        if (store != null && u != null && store.UpdPublic != github)
        {
            store.UpdPublic = github;
            store.Save();
        }
        Dictionary<string,object> m;
        if (github) m = ReleaseInfo(Asset("latest/download/clients.json", 4096).Text());
        else
        {
            if (r.Code != 200) return null;
            m = Js.Obj(r.Text());
            if (m != null) m.Remove("release");
        }
        return m != null && Js.Num(m, "code", 0) > Math.Max(Program.Version, Floor()) ? m : null;
    }

    /// При подключении, молча: ошибка сети — просто «обновления нет». Версию,
    /// которая уже не встала (skip), сами больше не качаем.
    public static void Auto(Url u, string token, int skip, Store store)
    {
        Thread t = new Thread(delegate()
        {
            try
            {
                Dictionary<string, object> info = Fetch(u, token, store);
                if (info == null) { Diag.Log("обновление: проверка при подключении (" + u.Short() + ") — новее нет"); return; }
                int code = (int)Js.Num(info, "code", 0);
                if (code == skip) { Diag.Log("обновление: на компьютере версия " + code + ", но она уже не встала однажды — сама не ставлю"); return; }
                Diag.Log("обновление: " + (info.ContainsKey("release") ? "GitHub" : "ПК") + ", версия " + code + " — скачиваю");
                try { Download(u, token, info); } catch { }   // причину Download уже записал
            }
            catch (Exception e) { Diag.Log("обновление: при подключении не вышло — " + e.Message); }
        });
        t.Name = "ryadom-update";
        t.IsBackground = true;
        t.Start();
    }

    /// В фоне. Скачать в «<имя>.new» и проверить; не вышло — IOException с
    /// понятным текстом. Вышло — Ready.
    public static void Download(Url u, string token, Dictionary<string, object> info)
    {
        int code = (int)Js.Num(info, "code", 0);
        // Два скачивания в один файл сразу (из просмотра и по кнопке) испортили бы его.
        if (Interlocked.CompareExchange(ref busy, 1, 0) != 0) throw new IOException("уже скачивается — подожди немного");
        try
        {
            string nf = NewFile(Exe);
            if (readyCode < code || !File.Exists(nf))
            {
                long want = (long)Js.Num(info, "size", -1);
                int tag = (int)Js.Num(info,"release",0);
                string prefix = "download/pc-" + tag + "/";
                // Подписанный своим ключом манифест: без него по открытому http в
                // домашней сети посредник подменил бы exe на свой, а с одной подписью
                // exe — на старую подписанную версию. /pc.sig остаётся для прежних версий.
                // Манифест — первым (Н-6): он в сотни байт, а exe — мегабайты. Без
                // подписи exe не качаем вовсе — раньше его качали при каждом
                // подключении и выбрасывали.
                Resp rs = tag > 0 ? Asset(prefix + "ryadom-pc.exe.man", 4096) : Http.Get(u, "/pc.man", null, 15000, 1 << 16);
                if (rs.Code == 404)
                    throw new IOException("у версии " + code + " на компьютере нет подписи — не ставлю, пока её не выложат подписанной");
                if (rs.Code != 200) throw new IOException("компьютер не отдал подпись обновления (ответ " + rs.Code + ")");
                // В журнал при отказе идёт номер, что обещал компьютер, — signed тогда не берём.
                int signed;
                long size;
                string sha;
                string why = ManifestHead(rs.Body, out signed, out size, out sha);
                if (why != null) throw new IOException(why);
                if (signed != code || size != want || size <= 0 || size > (16 << 20))
                    throw new IOException("номер или размер выпуска не совпал с подписью");
                Resp r = tag > 0 ? Asset(prefix + "ryadom-pc.exe", (int)size) : Http.Get(u, "/pc.exe", null, 60000, (int)size);
                if (r.Code != 200) throw new IOException("компьютер ответил " + r.Code);
                if (want > 0 && r.Body.Length != want) throw new IOException("файл скачался не целиком");
                if (!IsExe(r.Body)) throw new IOException("скачался не тот файл");
                why = ManifestBody(r.Body, size, sha);
                if (why != null) throw new IOException(why);
                code = signed;
                readyCode = 0;
                File.WriteAllBytes(nf, r.Body);
                readyCode = code;
                Diag.Log("обновление: версия " + code + " скачана с " + (tag > 0 ? "GitHub" : "ПК") + " (" + r.Body.Length + " байт), подпись и SHA-256 проверены");
            }
        }
        catch (UnauthorizedAccessException)
        {
            Diag.Log("обновление: версия " + code + " не скачалась — нет прав писать в папку программы");
            throw new IOException("нет прав писать в папку программы");
        }
        catch (Exception e)
        {
            // Отказ проверки подписи — тоже сюда: подмену файла по дороге видно в журнале.
            Diag.Log("обновление: версия " + code + " не скачалась — " + e.Message);
            throw;
        }
        finally { busy = 0; }
        Action<int> a = Ready;
        if (a != null) a(code);
    }

    /// Программа Windows: «MZ» в начале и «PE» там, куда указывает заголовок.
    /// Страница ошибки или обрывок сюда не пройдут.
    static bool IsExe(byte[] b)
    {
        if (b == null || b.Length < 1024 || b[0] != 'M' || b[1] != 'Z') return false;
        int pe = BitConverter.ToInt32(b, 0x3C);
        return pe > 0 && pe + 4 <= b.Length && b[pe] == 'P' && b[pe + 1] == 'E' && b[pe + 2] == 0 && b[pe + 3] == 0;
    }

    // Открытые ключи подписи обновлений — те же, что у ПК-программы: 1 —
    // основной, 2 — запасной (на случай, если основной украдут или потеряют).
    // Закрытые у владельца; ими подписывается манифест ryadom-pc.exe при выкладке.
    const string UpdPub =
        "uajrm8D8cX5SeDAPAr0y5sumfFoK4OI1bXE+G+JFEfJe8iAfMq9Q0KbPJsgLqf1n+KvM52IGejQ4jEwIjv2B8pr7r98vlsV6OhGqzpdqqyhho9B3DGSh5GsqhO1/Vxn/jfEFbQMcV097FpYbQXd9FtUcaaiqlkTltime+FcMHqAabGtG6X5QBbTVEFB/Q/6xt3N6MGi6rs5YImlQ0DQXOWVTOePuRlJQhC+ulPxTzg2BHRWY995gqO5dIRLZU/6/+ZWYl4L0/chCCRXdsw8tqa5n6EMvTNUophd8btHnpN8lK6KzILtGo4gfoJnsAM/5+MT/KkoT0jeSw1kEYIRiFQ==:AQAB";
    const string UpdPub2 =
        "yovTgbnPeyjqPQ3n+JG7jmcgD0Z+5tXK9jyJDMJPH8JFVAp30MzH0CbL+6eXCNDQYZLrn26rXzpfZJeeqS/o9hnDSreBb/cvzx1Xfhk3OzpT45EIXUX1YqB4dt/X3KjjWRlcOTo/VDoCd1JgrLVwtXAY7/slm3jWbP3cdZMpPQ5x5Cb7KAf77Tmg8tT5ni+1TDcr6mCnMaJem54dCfKICChbDwbsEtJh5r8ixiw4E3LddODOdw8I0dWvU8XH7ffFAGFKjGcx33isQXtYuQ515IYRcznSUIzM0B0H9/b+JwFJ7QA26FDb2BlEPzBcKLHKSiYxVPCCNLJTjYbeEICo1Q==:AQAB";

    static bool Verify(byte[] data, byte[] sg, string pub)
    {
        string[] kp = pub.Split(':');
        using (var rsa = new System.Security.Cryptography.RSACryptoServiceProvider())
        {
            var pr = new System.Security.Cryptography.RSAParameters();
            pr.Modulus = Convert.FromBase64String(kp[0]);
            pr.Exponent = Convert.FromBase64String(kp[1]);
            rsa.ImportParameters(pr);
            return rsa.VerifyData(data, "SHA256", sg);
        }
    }

    /// Манифест — строка «программа|номер|размер|sha256|ключ» и под ней её
    /// подпись в base64. Проверяется до скачивания exe (Н-6): подпись, программа
    /// и номер. null — годится (code, size и sha — из него); иначе — почему нет.
    /// Номер должен быть больше своего и наибольшего, что здесь когда-либо стоял.
    static string ManifestHead(byte[] man, out int code, out long size, out string sha)
    {
        code = 0; size = 0; sha = null;
        string[] ln = Encoding.UTF8.GetString(man).Replace("\r", "").Split('\n');
        string[] p = ln[0].Trim().Split('|');
        int key;
        if (ln.Length < 2 || p.Length != 5 || !int.TryParse(p[4], out key) || (key != 1 && key != 2) ||
            !int.TryParse(p[1], out code) || !long.TryParse(p[2], out size))
            return "манифест обновления испорчен — не ставлю";
        bool ok;
        try { ok = Verify(Encoding.UTF8.GetBytes(ln[0].Trim()), Convert.FromBase64String(ln[1].Trim()), key == 1 ? UpdPub : UpdPub2); }
        catch { ok = false; }
        if (!ok) return "обновление без правильной подписи — не ставлю";
        if (key == 2) Diag.Log("обновление: манифест подписан запасным ключом (2)");
        if (p[0] != "laptop") return "манифест не от этой программы (" + p[0] + ") — не ставлю";
        int fl = Floor();
        if (code <= Program.Version || code <= fl)
            return "на компьютере версия " + code + ", у тебя " + Math.Max(Program.Version, fl) + " — старее не ставлю";
        sha = p[3];
        return null;
    }

    /// Скачанный exe — тот ли, что подписан в манифесте: размер и sha256.
    static string ManifestBody(byte[] exe, long size, string want)
    {
        string sha;
        using (var h = System.Security.Cryptography.SHA256.Create())
            sha = BitConverter.ToString(h.ComputeHash(exe)).Replace("-", "").ToLowerInvariant();
        if (exe.Length != size || !string.Equals(sha, want, StringComparison.OrdinalIgnoreCase))
            return "скачанный файл не тот, что подписан — не ставлю";
        return null;
    }

    /// Наибольший номер, что здесь когда-либо работал (update-max.txt рядом с
    /// настройками). Ниже него не ставим: старую подписанную версию с известной
    /// дырой иначе можно было бы подложить поверх новой. Заодно запоминает свой.
    public static int Floor()
    {
        string f = System.IO.Path.Combine(NoteDir, "update-max.txt");
        int st = 0;
        try { if (File.Exists(f)) int.TryParse(File.ReadAllText(f).Trim(), out st); } catch { }
        if (Program.Version > st)
        {
            st = Program.Version;
            try { Directory.CreateDirectory(NoteDir); File.WriteAllText(f, st.ToString()); } catch { }
        }
        return st;
    }

    static string Q(string s) { return "\"" + s + "\""; }

    /// Запустить скачанную копию, чтобы она встала на место этой. null — ушло,
    /// пора выходить; иначе текст ошибки.
    public static string Launch(string extra)
    {
        string exe = Exe, nf = NewFile(exe);
        try
        {
            if (!File.Exists(nf) || !IsExe(File.ReadAllBytes(nf)))
            {
                readyCode = 0;
                Diag.Log("обновление: файл " + System.IO.Path.GetFileName(nf) + " пропал или испорчен — подмену не запускаю");
                return "файл обновления пропал — проверь обновления ещё раз";
            }
            Diag.Log("обновление: запускаю подмену на версию " + readyCode + ", эта копия закрывается");
            // Расширение .new Windows не мешает: запускается сам файл, а не то,
            // что привязано к расширению.
            ProcessStartInfo si = new ProcessStartInfo(nf, "--replace " + Process.GetCurrentProcess().Id + " " + Q(exe) +
                                                           " --note-dir " + Q(NoteDir) + (extra ?? ""));
            si.UseShellExecute = false;
            si.WorkingDirectory = System.IO.Path.GetDirectoryName(exe);
            Process.Start(si).Dispose();
            return null;
        }
        catch (Exception e)
        {
            Diag.Log("обновление: подмена не запустилась — " + e.Message);
            return e.Message;
        }
    }

    /// Режим --replace: работает скачанная копия. Дождаться выхода старой,
    /// убрать её в .old, встать на её место и запустить. Не вышло — вернуть
    /// старую как было и запустить её с запиской.
    public static int Replace(int pid, string target, string testDir)
    {
        string self = Exe, old = OldFile(target), err = null;
        StringBuilder log = new StringBuilder();
        Log(log, "версия " + Program.Version + " подменяет " + target);
        // Временная ошибка (Н-12): файл держит антивирус, старая копия ещё не вышла.
        // Такую версию не пропускаем навсегда — следующее подключение попробует
        // снова; пропускаем только постоянные (нет прав) и после трёх временных подряд.
        bool temp = false, alive = false;
        try
        {
            using (Process p = Process.GetProcessById(pid))
                if (!p.WaitForExit(15000)) { err = "старая копия не закрылась за 15 секунд"; temp = alive = true; }
        }
        catch (ArgumentException) { }   // уже вышла
        catch (Exception e) { Log(log, "ждать не вышло: " + e.Message); }
        bool moved = false;
        if (err == null)
        {
            try
            {
                Writable(target);
                if (File.Exists(old)) { File.SetAttributes(old, FileAttributes.Normal); File.Delete(old); }
                File.Move(target, old);
                moved = true;
                File.Copy(self, target);
            }
            catch (Exception e) { err = Reason(e); temp = e is IOException; }
        }
        if (err != null && moved)
        {
            try
            {
                if (File.Exists(target)) File.Delete(target);
                File.Move(old, target);
                Log(log, "старая возвращена на место");
            }
            catch (Exception e) { Log(log, "вернуть старую не вышло: " + e.Message); }
        }
        Log(log, err == null ? "встала" : "не встала: " + err);
        // Счёт временных неудач этой версии — в update-retry.txt («номер счёт»).
        string rf = System.IO.Path.Combine(NoteDir, RetryName);
        int tries = 0;
        if (err != null && temp)
        {
            try
            {
                string[] rp = File.Exists(rf) ? File.ReadAllText(rf).Trim().Split(' ') : new string[0];
                int rc, rn;
                if (rp.Length == 2 && int.TryParse(rp[0], out rc) && int.TryParse(rp[1], out rn) && rc == Program.Version) tries = rn;
            }
            catch { }
            tries++;
            if (tries >= 3) { temp = false; err += " (третий раз подряд)"; }
            else
            {
                try { Directory.CreateDirectory(NoteDir); File.WriteAllText(rf, Program.Version + " " + tries); } catch { }
                Log(log, "ошибка временная (" + tries + "-я подряд) — версию не пропускаю, попробую при следующем подключении");
            }
        }
        if (!temp) { try { File.Delete(rf); } catch { } }
        // Записка — только об успехе и о постоянной ошибке: по записке с ошибкой
        // версия больше сама не ставится (так поступают и прежние версии, которые
        // её прочтут, если подмена вернула их на место).
        if (!temp)
        {
            Dictionary<string, object> n = new Dictionary<string, object>();
            n["code"] = Program.Version;
            if (err == null) n["done"] = Program.Version; else n["err"] = err;
            try
            {
                Directory.CreateDirectory(NoteDir);
                File.WriteAllText(System.IO.Path.Combine(NoteDir, NoteName), Js.Write(n), new UTF8Encoding(false));
            }
            catch (Exception e) { Log(log, "записку не записал: " + e.Message); }
        }
        // Старая копия так и не вышла — она и работает: вторую не запускаем (Н-12).
        if (alive)
        {
            Log(log, "старая копия ещё работает — вторую не запускаю");
            try { File.WriteAllText(System.IO.Path.Combine(NoteDir, LogName), log.ToString(), new UTF8Encoding(true)); } catch { }
            Diag.Log("подмена: версия " + Program.Version + " не встала — " + err + "; старая копия ещё работает, вторую не запускаю (по шагам — update.log)");
            return 1;
        }
        // Обычный запуск — без аргументов: откроется список компьютеров.
        try
        {
            ProcessStartInfo si = new ProcessStartInfo(target, testDir != null
                ? "--after-update " + Q(testDir) + " --note-dir " + Q(NoteDir) : "");
            si.UseShellExecute = false;
            si.WorkingDirectory = System.IO.Path.GetDirectoryName(target);
            Process.Start(si).Dispose();
            Log(log, "запущена " + target);
        }
        catch (Exception e) { Log(log, "запустить не вышло: " + e.Message); }
        try { File.WriteAllText(System.IO.Path.Combine(NoteDir, LogName), log.ToString(), new UTF8Encoding(true)); } catch { }
        // В общий журнал — итог; по шагам — в update.log рядом.
        Diag.Log("подмена: версия " + Program.Version + (err == null ? " встала на место прежней" : " не встала — " + err) +
                 (temp ? "; ошибка временная, попробую при следующем подключении" : "") + " (по шагам — update.log)");
        return err == null ? 0 : 1;
    }

    static void Log(StringBuilder b, string s) { b.Append(DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff ")).Append(s).Append("\r\n"); }

    /// Можно ли писать на место старой: так ловятся и защищённая папка, и
    /// атрибут «только для чтения» — до того, как что-то сдвинуто. Занят
    /// (антивирус ещё смотрит) — подождать немного.
    static void Writable(string f)
    {
        for (int i = 0; ; i++)
        {
            try
            {
                using (new FileStream(f, FileMode.Open, FileAccess.ReadWrite, FileShare.None)) { }
                return;
            }
            catch (UnauthorizedAccessException) { throw; }
            catch (IOException) { if (i >= 60) throw; Thread.Sleep(250); }
        }
    }

    static string Reason(Exception e)
    {
        if (e is UnauthorizedAccessException)
            return "нет прав менять файл программы — папка защищена или файл только для чтения";
        return e.Message;
    }

    /// При старте: убрать .new и .old. Подменявшая копия может ещё выходить —
    /// тогда пробуем снова, до 15 секунд. wait — дождаться (для проверки).
    public static void Cleanup(bool wait)
    {
        string exe = Exe;
        ThreadStart job = delegate()
        {
            for (int i = 0; i < 60; i++)
            {
                bool left = false;
                foreach (string f in new string[] { NewFile(exe), OldFile(exe) })
                {
                    if (string.Equals(f, exe, StringComparison.OrdinalIgnoreCase)) continue;   // сама так названа
                    try { if (File.Exists(f)) { File.SetAttributes(f, FileAttributes.Normal); File.Delete(f); } }
                    catch { left = true; }
                }
                if (!left) return;
                Thread.Sleep(250);
            }
        };
        if (wait) { job(); return; }
        Thread t = new Thread(job);
        t.IsBackground = true;
        t.Start();
    }

    /// Записка прошлой подмены — прочитать и стереть: показать её надо один раз.
    /// Не встала — запомнить версию, чтобы сама больше не ставилась.
    public static string TakeNote(Store st, out bool isErr)
    {
        isErr = false;
        string f = System.IO.Path.Combine(NoteDir, NoteName);
        if (!File.Exists(f)) return null;
        Dictionary<string, object> m = null;
        try { m = Js.Obj(File.ReadAllText(f, Encoding.UTF8)); } catch { }
        try { File.Delete(f); } catch { }
        if (m == null) return null;
        string err = Js.Str(m, "err", "");
        Diag.Log("обновление: записка прошлой подмены — " + (err.Length > 0 ? "версия " + Js.Str(m, "code", "?") + " не встала: " + err
                                                                              : "встала версия " + Js.Str(m, "done", "?")));
        if (err.Length > 0)
        {
            isErr = true;
            if (st != null) { st.UpdSkip = (int)Js.Num(m, "code", 0); st.Save(); }
            return "Не получилось обновиться: " + err;
        }
        int done = (int)Js.Num(m, "done", 0);
        return done > 0 ? "Обновлено до версии " + done : null;
    }

    /// --selfupdate-test: весь путь без окон — спросить, скачать, запустить
    /// подмену и выйти. Подменённая копия пишет after.txt (см. AfterTest).
    public static int Test(string dir, string addr)
    {
        Directory.CreateDirectory(dir);
        StringBuilder r = new StringBuilder();
        Log(r, "версия " + Program.Version + ", " + Exe);
        int rc = 0;
        try
        {
            Url u = Url.Parse(addr);
            Dictionary<string, object> info = Fetch(u, null);
            if (info == null) { Log(r, "новее нет"); rc = 1; }
            else
            {
                Log(r, "на компьютере версия " + Js.Str(info, "code", "?") + ", " + Js.Str(info, "size", "?") + " байт");
                Download(u, null, info);
                Log(r, "скачано: " + NewFile(Exe) + ", " + new FileInfo(NewFile(Exe)).Length + " байт");
                string e = Launch(" --test " + Q(dir));
                Log(r, e == null ? "подмена запущена, выхожу" : "подмена не запустилась: " + e);
                if (e != null) rc = 2;
            }
        }
        catch (Exception e) { Log(r, "ОШИБКА: " + e.Message); rc = 2; }
        File.WriteAllText(System.IO.Path.Combine(dir, "selfupdate.txt"), r.ToString(), new UTF8Encoding(true));
        return rc;
    }

    /// Запуск после подмены в проверке: то же, что при обычном старте, но
    /// вместо окна — отчёт.
    public static int AfterTest(string dir)
    {
        Cleanup(true);
        bool isErr;
        string note = TakeNote(null, out isErr);
        string exe = Exe;
        StringBuilder r = new StringBuilder();
        Log(r, "запущена версия " + Program.Version + ", " + exe);
        r.Append("записка: ").Append(note ?? "нет").Append(isErr ? " (ошибка)" : "").Append("\r\n");
        r.Append(".new: ").Append(File.Exists(NewFile(exe)) ? "ОСТАЛСЯ" : "нет").Append("\r\n");
        r.Append(".old: ").Append(File.Exists(OldFile(exe)) ? "ОСТАЛСЯ" : "нет").Append("\r\n");
        File.WriteAllText(System.IO.Path.Combine(dir, "after.txt"), r.ToString(), new UTF8Encoding(true));
        return 0;
    }
}

// ======================================================================
// Окна. Главное — список компьютеров и ввод кода, как в приложении для
// Android; окно просмотра — картинка, тонкая панель сверху и ввод.
// Содержимое окон собрано отдельными элементами, а не прямо в Window:
// режим снимков (--shot) рисует их в картинки, не открывая ни одного окна.
// ======================================================================

/// Кого подключаем, пока пропуска ещё нет.
sealed class Target
{
    /// Relay — адрес своего сервера с отпечатком ключа ПК («https://…#k=…»).
    public string Name = "", Lan = "", Home = "", Relay = "";
    /// Пропуск, который был у этого компьютера раньше (истёк или не приняли).
    /// Уходит при входе, чтобы компьютер заменил старую строку устройства.
    public string Old = "";
    // Только тот адрес, с которого получили способ входа. Не хранится на диске.
    public string AuthAddress = "";

    public string[] LoginAddresses(string[] available)
    {
        return AuthAddress.Length > 0 && Array.IndexOf(available, AuthAddress) >= 0
            ? new string[] { AuthAddress } : new string[0];
    }
    /// Компьютер просит код из аутентификатора, а не постоянный из своего окна.
    public bool Totp;
    /// Способ входа из /auth: «code», «password» или «both» (ПК с 24.11.2026).
    public string Login = "code";
    /// Сохранённая запись этого компьютера: вход обновляет её, а не ищет похожую
    /// по адресам. null — компьютер новый.
    public Pc Pc;
    /// Адрес ввели руками («Ввести адрес»): по http идём, даже если поиск его не видит.
    public bool Typed;

    public static Target Of(Pc p)
    {
        Target t = new Target();
        t.Name = p.Name; t.Lan = p.Lan; t.Home = p.Home; t.Relay = p.Relay; t.Old = p.Token; t.Pc = p;
        return t;
    }

    /// Введённый адрес — в своё место: с отпечатком ключа — адрес своего сервера, прочий
    /// https — постоянный адрес, http — адрес в сети.
    public void At(Url u)
    {
        if (u.Key.Length > 0) Relay = u.ToString();
        else if (u.Tls) Home = u.ToString();
        else Lan = u.ToString();
    }

    /// Новая запись о компьютере с этими адресами и пропуском.
    public Pc ToPc(string name, string token)
    {
        Pc p = new Pc(name ?? Name, Lan, Home, token);
        p.Relay = Relay;
        return p;
    }
}

// Файлы не используют канал видео или буфер текста. В локальной сети
// получаем подписанный отпечаток, потом тот же закреплённый TLS, что и на VPS.
sealed class FileRemote
{
    const int Block=512*1024;
    readonly List<Url> addresses;
    readonly string token;
    Url selected,router;
    int nextRoute;
    public volatile bool Cancelled,Paused;
    public Action<long,long> Progress;
    public sealed class Entry
    {
        public string Name;
        public long Size;
    }
    internal sealed class Denied : IOException { public Denied(string msg):base(msg){} }
    public FileRemote(List<Url> order,string auth)
    {
        addresses=new List<Url>(order);token=auth;
    }
    static readonly UTF8Encoding utf=new UTF8Encoding(false,true);
    static string B64(string name) { return Convert.ToBase64String(utf.GetBytes(name)); }
    static string Name(string encoded)
    {
        string name=utf.GetString(Convert.FromBase64String(encoded));
        if(name.Length>180||name.Length==0||name[0]=='.'||name.EndsWith(".")||name!=name.Trim()||
            name.IndexOfAny(Path.GetInvalidFileNameChars())>=0||name!=Path.GetFileName(name)||
            Regex.IsMatch(name,@"(?i)^(?:con|prn|aux|nul|conin\$|conout\$|clock\$|com[0-9¹²³]|lpt[0-9¹²³]) *(?:\.|$)|^(?:desktop\.ini|thumbs\.db)$|\.(?:lnk|url|scf|library-ms|search-ms|searchconnector-ms|local|website|settingcontent-ms|theme|pif|desklink)$"))
            throw new Denied("ПК передал недопустимое имя");
        foreach(char c in name) if(char.IsControl(c)||Char.GetUnicodeCategory(c)==UnicodeCategory.Format) throw new Denied("Недопустимое имя");
        return name;
    }
    Url Pin(Url address)
    {
        router=null;
        if(address.Tls && address.Key.Length==43) return address;
        if(address.Key.Length!=0) throw new IOException("Проверь ключ компьютера");
        string nonce=Guid.NewGuid().ToString("N");
        string path="/auth?fx="+nonce+"&k="+Discovery.TokId(token)+"&mac="+Discovery.Hmac(token,"files-ask\n"+nonce);
        Resp resp=Http.Get(address,path,null,6000,8192);
        var o=Js.Obj(resp.Text());
        string pin=Js.Str(o,"files",""),sig=Js.Str(o,"fileSig","");
        if(resp.Code!=200||pin.Length!=43||Url.NormKey(pin)!=pin||
            sig!=Discovery.Hmac(token,"files-key\n"+nonce+"\n"+pin))
            throw new IOException(address.Tls ? "Обнови программу на ПК до версии 77 или новее и проверь постоянный HTTPS-адрес" : "Нет защищённого обмена. Проверь версию программы на ПК");
        if(address.Tls) router=address;
        return new Url(true,address.Host,address.Port,pin);
    }
    string activeHeader;
    bool checkingPause;
    void Check()
    {
        long at=Clock.Ms;
        while(Paused&&!Cancelled&&!checkingPause)
        {
            Thread.Sleep(80);
            if(activeHeader==null||Cancelled||Clock.Ms-at<60000)continue;
            checkingPause=true;
            try{
                if(!Text(Call(activeHeader)).StartsWith("at\t"))throw new Denied("Передача на ПК завершена. Повтори отправку.");
            }finally{checkingPause=false;}
            at=Clock.Ms;
        }
        if(Cancelled) throw new OperationCanceledException();
    }
    static string Text(byte[] b)
    {
        if(b.Length==0||b[b.Length-1]!=10) throw new Denied("Некорректный ответ ПК");
        return utf.GetString(b,0,b.Length-1);
    }
    byte[] Call(string command,byte[] chunk=null,int size=0)
    {
        byte[] line=utf.GetBytes(command+"\n"), data=line;
        if(size!=0)
        {
            data=new byte[line.Length+size];
            Buffer.BlockCopy(line,0,data,0,line.Length); Buffer.BlockCopy(chunk,0,data,line.Length,size);
        }
        string reason="Компьютер недоступен. Проверь сеть и доступ";
        bool cancel=command.StartsWith("cancel\t",StringComparison.Ordinal);
        if(String.IsNullOrEmpty(token)) throw new Denied("Сначала подключись к компьютеру");
        for(int attempt=0;attempt<(cancel?1:7);attempt++)
        {
            if(!cancel) Check();
            if(attempt>0)
            {
                int delay=Math.Min(3000,250<<(attempt-1));
                for(int i=0;i<delay;i+=50) {Check();Thread.Sleep(50);}
                Check();
            }
            if(selected==null)
            {
                // У VPS ключ уже известен, но соединение может не открыться.
                // После сетевой ошибки начинаем со следующего сохранённого адреса.
                for(int i=0;i<addresses.Count;i++)
                {
                    Url address=addresses[nextRoute];
                    nextRoute=(nextRoute+1)%addresses.Count;
                    try {selected=Pin(address);break;}
                    catch(IOException e){reason=e.Message;}
                    catch(Exception){reason="Не удалось проверить защищённое соединение";}
                }
            }
            if(selected==null) {if(attempt==0||cancel)break;continue;}
            try
            {
                Action<Http.FileLink> keep=null;
                if(!checkingPause&&!cancel&&command!="list"&&!command.StartsWith("done\t",StringComparison.Ordinal))
                    keep=delegate(Http.FileLink link){pipe=link;};
                Resp resp=Http.FilePost(selected,token,data,router,keep,Math.Max(1,remaining));
                if(resp.Code==401||resp.Code==403) throw new Denied("Доступ закрыт. Подключись к ПК заново");
                if(resp.Code!=200) throw new Denied("Обнови программу на другом ПК");
                byte[] b=resp.Body;
                if(b.Length>0&&b[0]==1) return b;
                string value=Text(b);
                if(value=="busy") {reason="Компьютер занят другими передачами";continue;}
                if(value.StartsWith("err\t")) throw new Denied(value.Substring(4));
                if(value.StartsWith("wait\t"))
                {
                    Waiting=value.Substring(5);
                    throw new Denied("Сверь номер "+Waiting+" и нажми «Доверять» на самом ПК. Запрос также есть в настройках обмена. Папка откроется сама.");
                }
                return b;
            }
            catch(Denied){throw;}
            catch(Exception e)
            {
                if(KeyMismatchException.In(e))throw new Denied("Не совпал ключ ПК. Проверь адрес и заново отсканируй QR-код с компьютера.");
                if(!(e is IOException||e is SocketException||e is AuthenticationException)) throw;
                if(attempt>0||addresses.Count>1) selected=null;
                reason="Связь прервалась. Проверь подключение к ПК";
            }
        }
        throw new Denied(reason);
    }
    public string Waiting;
    public List<Entry> List()
    {
        Waiting=null;
        string[] rows=Text(Call("list")).Split('\n');
        if(rows[0]!="list"||rows.Length>1001) throw new Denied("Не удалось получить список файлов");
        var result=new List<Entry>();
        for(int i=1;i<rows.Length;i++)
        {
            if(rows[i].Length==0) continue;
            string[] fields=rows[i].Split('\t');long size;
            if(fields.Length!=2||!long.TryParse(fields[0],out size)||size<0) throw new Denied("Неверный размер файла");
            result.Add(new Entry{Name=Name(fields[1]),Size=size});
        }
        result.Sort(delegate(Entry a,Entry b){return StringComparer.CurrentCultureIgnoreCase.Compare(a.Name,b.Name);});
        return result;
    }
    public string Send(string path)
    {
        using(var input=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read))
            return Copy(true,input,Path.GetFileName(path),input.Length);
    }
    public string Receive(Entry item,Stream output)
    {
        return Copy(false,output,item.Name,item.Size);
    }
// Держим ограниченное число блоков в пути. После обрыва снова передаём
    // только неподтверждённые. Это подходит и потокам без возможности перемотки.
    Http.FileLink pipe;
    int remaining;
    public void BeginBatch(int count){remaining=Math.Min(100,count);}
    public void EndBatch(){remaining=0;Disconnect();}
    void Disconnect()
    {
        var p=pipe;pipe=null;
        if(p!=null)p.Dispose();
    }
    sealed class Chunk
    {
        public string Command;
        public byte[] Data;
        public int Count;
    }
    static bool Interrupted(Exception e)
    {
        return e is IOException||e is SocketException||e is AuthenticationException||e is ObjectDisposedException;
    }
    byte[] CheckedReply(byte[] b)
    {
        if(b.Length>0&&b[0]==1)return b;
        string value=Text(b);
        if(value.StartsWith("err\t")) throw new Denied(value.Substring(4));
        return b;
    }
    void Blocks(bool send,Stream stream,string id,long length,Crypto.SHA256 hash)
    {
        const int window=16;
        Chunk[] ring=new Chunk[window];
        int first=0,pending=0,issued=0;
        long done=0,queued=0;
        while(done<length)
        {
            Check();
            byte[] answer=null;
            bool lost=false;
            long until=Clock.Ms+75;
            while(issued<window&& (issued<pending||queued<length))
            {
                Check();
                int i=(first+issued)%window;
                Chunk part=ring[i];
                if(part==null) ring[i]=part=new Chunk();
                if(issued==pending)
                {
                    part.Count=(int)Math.Min(Block,length-queued);
                    part.Command=(send?"put\t":"read\t")+id+"\t"+queued;
                    if(send)
                    {
                        if(part.Data==null)part.Data=new byte[part.Count];
                        int used=0;
                        while(used<part.Count){
                            int got=stream.Read(part.Data,used,part.Count-used);
                            if(got<=0)throw new EndOfStreamException();
                            used+=got;
                        }
                    }
                    pending++;queued+=part.Count;
                }
                if(pipe==null)break;
                try{pipe.Write(utf.GetBytes(part.Command+"\n"),part.Data,send?part.Count:0);}
                catch(Exception e){if(!Interrupted(e))throw;lost=true;break;}
                issued++;
                if(send&&issued>=2&&Clock.Ms>=until)break;
            }
            var current=ring[first];
            if(!lost&&pipe!=null)
            {
                try{answer=pipe.Read();issued--;}
                catch(Exception e){if(!Interrupted(e))throw;lost=true;}
            }
            if(lost){Disconnect();issued=0;}
            if(answer==null)answer=Call(current.Command,current.Data,send?current.Count:0);
            else CheckedReply(answer);
            Check();
            int n=current.Count;
            if(send)
            {
                if(Text(answer)!="at\t"+(done+n))throw new Denied("Не совпадает размер переданных данных");
                hash.TransformBlock(current.Data,0,n,null,0);
            }
            else
            {
                if(answer.Length!=n+1||answer[0]!=1)throw new Denied("Файл получен не полностью");
                stream.Write(answer,1,n);hash.TransformBlock(answer,1,n,null,0);
            }
            pending--;done+=n;
            if(pipe!=null||pending!=0)first=(first+1)%window;
            if(Progress!=null)Progress(done,length);
        }
    }
    byte[] Control(string command)
    {
        if(pipe!=null)
        {
            try
            {
                pipe.Write(utf.GetBytes(command+"\n"),null,0);
                return CheckedReply(pipe.Read());
            }
            catch(Denied){throw;}
            catch(Exception e){if(!Interrupted(e))throw;Disconnect();}
        }
        return Call(command);
    }
    string Copy(bool send,Stream stream,string name,long length)
    {
        string id=Guid.NewGuid().ToString("N");
        if(length<0||length>(32L<<30)) throw new Denied("Сейчас можно передавать до 32 ГБ за файл");
        bool active=false,completed=false;
        try
        {
            Check();
            string header=(send?"send":"get")+"\t"+id+"\t"+B64(name)+"\t"+length;
            if(Text(Control(header))!="at\t0") throw new Denied("ПК не открыл файл");
            active=true;activeHeader=header;
            using(var hash=new Crypto.SHA256Cng())
            {
                Blocks(send,stream,id,length,hash);
                Check();
                hash.TransformFinalBlock(new byte[0],0,0);
                string digest=BitConverter.ToString(hash.Hash).Replace("-","").ToLowerInvariant();
                string ack=Text(Control("done\t"+id+"\t"+digest));
                if(!ack.StartsWith("done\t")) throw new Denied("ПК не подтвердил получение");
                string received=Name(ack.Substring(5));
                active=false;completed=true;
                return received;
            }
        }
        finally {if(completed&&remaining>0)remaining--;if(!completed||remaining<1||!send)Disconnect();activeHeader=null;if(active) try { Call("cancel\t"+id); } catch {}}
    }
}

sealed class ExchangePanel : StackPanel
{
    readonly FileRemote remote;
    readonly StackPanel rows=new StackPanel();
    readonly TextBlock status,selection;
    readonly Btn send,choose,refresh,pause,stop;
    readonly ProgressBar progress=new ProgressBar{Minimum=0,Maximum=100,Height=5,Margin=new Thickness(0,8,0,8)};
    readonly string recipient;
    readonly List<string> paths=new List<string>();
    bool busy,ready,movingNow;
    volatile bool closed;
    string[] offered;
    public Action<string> Update;
    public void Offer(string[] files)
    {
        if(files==null||files.Length==0||closed)return;
        if(movingNow){status.Text="Дождись окончания передачи и добавь файлы ещё раз.";return;}
        if(busy||!ready){
            var combined=new List<string>(offered??new string[0]);
            foreach(var item in files)if(!combined.Contains(item))combined.Add(item);
            if(combined.Count+paths.Count>100){status.Text="До 100 файлов за раз. Предыдущий выбор сохранён.";return;}
            offered=combined.ToArray();selection.Text="Выбрано файлов · "+(combined.Count+paths.Count)+". После подключения проверь список и нажми «Отправить».";return;}
        Select(files);
    }
    public void Finish(){closed=true;remote.Cancelled=true;}
    void Report(string text){if(Update!=null)Update(text);}
    static string Size(long n)
    {
        return n<1024?n+" Б":n<1048576?(n/1024.0).ToString("0.#")+" КБ":(n/1048576.0).ToString("0.##")+" МБ";
    }
    static Btn Button(Panel parent,string label,bool main,Action run)
    {
        var btn=new Btn(label,main){Margin=new Thickness(0,0,8,8),HorizontalAlignment=HorizontalAlignment.Left};
        btn.Clicked+=delegate {run();};
        parent.Children.Add(btn);return btn;
    }
    TextBlock Note(string text)
    {
        var note=UI.Tx(text,T.Body,T.SubText,false);
        note.TextWrapping=TextWrapping.Wrap;note.TextTrimming=TextTrimming.None;note.MaxHeight=Double.PositiveInfinity;
        note.Margin=new Thickness(0,6,0,12);
        Children.Add(note);return note;
    }
    public ExchangePanel(Pc pc,List<Url> order,Action back,bool stream=false)
    {
        remote=new FileRemote(order,pc.Token);
        recipient=String.IsNullOrWhiteSpace(pc.Name)?"Компьютер":pc.Name;
        Margin=new Thickness(24,18,24,24);MaxWidth=720;Background=T.Bg;
        Children.Add(UI.Link(stream?"К трансляции":"Назад",T.Body,back));
        var title=UI.Tx("Файлы · "+recipient,T.Title,T.Text,true);
        title.TextWrapping=TextWrapping.Wrap;title.TextTrimming=TextTrimming.None;title.Margin=new Thickness(0,14,0,0);Children.Add(title);
        selection=Note("Выбери файлы или перетащи их сюда. Сначала покажем, что уйдёт в папку «Обмен».");
        var actions=new WrapPanel();Children.Add(actions);
        choose=Button(actions,"Выбрать файлы",false,delegate {
            if(busy) return;
            var dialog=new Microsoft.Win32.OpenFileDialog{Title="Что отправить на "+recipient,Multiselect=true,CheckFileExists=true};
            if(dialog.ShowDialog(Window.GetWindow(this))==true) Select(dialog.FileNames);
        });
        send=Button(actions,"Отправить",true,Send);
        refresh=Button(actions,"Обновить",false,delegate {
            if(busy)return;
            if(paths.Count>0){paths.Clear();selection.Text="Выбери файлы или перетащи их сюда.";State(false,false);}
            Refresh("");
        });
        pause=Button(actions,"Пауза",false,delegate {remote.Paused=!remote.Paused;pause.SetText(remote.Paused?"Продолжить":"Пауза");});
        stop=Button(actions,"Отменить",false,delegate {remote.Cancelled=true;status.Text="Останавливаю передачу…";});
        Children.Add(progress);
        status=Note("");status.Foreground=T.Text;
        Children.Add(UI.Tx("Папка «Обмен»",T.Large,T.Text,true));
        rows.Margin=new Thickness(0,10,0,0);
        Children.Add(rows);
        AllowDrop=true;
        DragOver+=delegate(object sender,DragEventArgs e) {e.Effects=!busy&&ready&&e.Data.GetDataPresent(DataFormats.FileDrop)?DragDropEffects.Copy:DragDropEffects.None;e.Handled=true;};
        Drop+=delegate(object sender,DragEventArgs e){e.Handled=true;if(!busy&&e.Data.GetDataPresent(DataFormats.FileDrop)) Select((string[])e.Data.GetData(DataFormats.FileDrop));};
        Loaded+=delegate { if(!closed&&!busy&&!ready) Refresh(""); };
        if(!stream)Unloaded+=delegate {Finish();};
        State(false,false);
    }
    void Select(string[] files)
    {
        if(busy||!ready||files==null||files.Length==0) return;
        var combined=new List<string>(paths);
        long size=0;
        try
        {
            foreach(string path in files)
            {
                if(String.IsNullOrWhiteSpace(path)||path.StartsWith(@"\\")||!Path.IsPathRooted(path))throw new IOException();
                if(!combined.Exists(delegate(string other){return String.Equals(other,path,StringComparison.OrdinalIgnoreCase);}))combined.Add(path);
                if(combined.Count>100) throw new IOException();
            }
            foreach(string path in combined)
            {
                var item=new FileInfo(path);
                if(!item.Exists||(item.Attributes&FileAttributes.ReparsePoint)!=0) throw new IOException();
                size+=item.Length;
            }
            paths.Clear();paths.AddRange(combined);
            selection.Text="В «Обмен» на "+recipient+" · "+Size(size)+"\n"+string.Join("\n",Array.ConvertAll(paths.ToArray(),Path.GetFileName));
        }
        catch {status.Text="Выбери до 100 обычных файлов без папок и ссылок.";selection.Text=paths.Count>0?string.Join("\n",Array.ConvertAll(paths.ToArray(),Path.GetFileName)):"Файлы не выбраны.";}
        State(false,false);
    }
    void State(bool running,bool moving)
    {
        busy=running;movingNow=moving;
        choose.IsEnabled=!running&&ready;
        rows.IsEnabled=!running&&ready&&paths.Count==0;
        refresh.IsEnabled=!running;
        refresh.SetText(paths.Count>0?"Снять выбор":"Обновить");
        send.Visibility=paths.Count>0&&!running&&ready?Visibility.Visible:Visibility.Collapsed;
        pause.Visibility=stop.Visibility=progress.Visibility=moving?Visibility.Visible:Visibility.Collapsed;
        progress.Value=0; pause.SetText("Пауза");
    }
    void Job(string msg,bool move,Func<Action> task)
    {
        if(busy||closed)return;
        remote.Cancelled=remote.Paused=false;State(true,move);status.Text=msg;
        ThreadPool.QueueUserWorkItem(delegate{
            Action done;
            try {done=task();}
            catch(Exception e)
            {
                string why=e is OperationCanceledException?"Передача отменена":e is FileRemote.Denied?e.Message:"Не удалось завершить передачу. Проверь сеть и место на диске.";
                done=delegate {status.Text=why;rows.Children.Clear();Report(why);};
            }
            if(!Dispatcher.HasShutdownStarted) Dispatcher.BeginInvoke(new Action(delegate{
                if(closed)return;
                State(false,false);done();
            }));
        });
    }
    void Meter(string name)
    {
        var clock=Stopwatch.StartNew();long previous=-100;
        remote.Progress=delegate(long count,long total){
            long elapsed=clock.ElapsedMilliseconds;
            if(elapsed-previous<100&&count!=total)return;
            previous=elapsed;
            string s=name+" · "+Size(count)+" из "+Size(total)+" · "+Size((long)(count*1000.0/Math.Max(elapsed,1)))+"/с";
            Dispatcher.BeginInvoke(new Action(delegate {if(!closed){status.Text=s;progress.Value=count*100.0/Math.Max(total,1);}}));
        };
    }
    void Send()
    {
        var files=paths.ToArray();
        Job("Отправляю на "+recipient+"…",true,delegate{
            var result=new List<string>();
            remote.BeginBatch(files.Length);
            try
            {
                foreach(string path in files)
                {
                    Meter(Path.GetFileName(path));
                    result.Add(remote.Send(path));
                    Dispatcher.BeginInvoke(new Action(delegate {paths.Remove(path);selection.Text=string.Join("\n",Array.ConvertAll(paths.ToArray(),Path.GetFileName));}));
                }
            }
            finally{remote.EndBatch();}
            return delegate{selection.Text="Можно выбрать или перетащить другие файлы.";Refresh("Отправлено · "+string.Join(", ",result.ToArray()));};
        });
    }
    void Refresh(string msg)
    {
        if(busy||closed)return;
        ready=false;
        Job("Открываю папку…",false,delegate{
            List<FileRemote.Entry> files;
            var watch=Stopwatch.StartNew();
            string previous=null;
            while(true)
            {
                if(closed)throw new OperationCanceledException();
                try{files=remote.List();break;}
                catch(FileRemote.Denied e)
                {
                    if(remote.Waiting==null)throw;
                    if(watch.ElapsedMilliseconds>=180000)throw new FileRemote.Denied("Подтверждение не получено. Нажми «Обновить», чтобы проверить ещё раз.");
                    if(previous!=remote.Waiting)
                    {
                        previous=remote.Waiting;string hint=e.Message,code=remote.Waiting;
                        Dispatcher.BeginInvoke(new Action(delegate{if(!closed){status.Text=hint;Report("Сверь номер "+code+" на ПК");}}));
                    }
                    for(int w=0;w<20&&!closed;w++)Thread.Sleep(100);
                }
            }
            return delegate {
                ready=true;State(false,false);
                if(offered!=null){Select(offered);offered=null;}
                Report(msg.Length>0?msg:"Папка обмена открыта");
                rows.Children.Clear();status.Text=msg.Length>0?msg:files.Count==0?"Папка пуста":"Выбери файл, чтобы скачать его на этот компьютер.";
                foreach(var item in files)
                {
                    var entry=item;
                    var row=new DockPanel{Margin=new Thickness(0,3,0,3)};
                    var get=Button(row,"Скачать",false,delegate {Receive(entry);});
                    DockPanel.SetDock(get,Dock.Right);
                    var title=UI.Tx(item.Name+"  ·  "+Size(item.Size),T.Body,T.Text,false);
                    title.TextTrimming=TextTrimming.CharacterEllipsis;title.ToolTip=item.Name;
                    title.VerticalAlignment=VerticalAlignment.Center;
                    row.Children.Add(title);rows.Children.Add(row);
                }
            };
        });
    }
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
    static extern Microsoft.Win32.SafeHandles.SafeFileHandle CreateFile(string path,uint access,uint share,IntPtr sa,uint mode,uint flags,IntPtr t);
    void Receive(FileRemote.Entry item)
    {
        if(busy)return;
        var save=new Microsoft.Win32.SaveFileDialog{FileName=item.Name,Title="Сохранить копию под новым именем",OverwritePrompt=false,AddExtension=false};
        if(save.ShowDialog(Window.GetWindow(this))!=true)return;
        string target=save.FileName;
        if(File.Exists(target)||Directory.Exists(target)){status.Text="Такой файл уже есть. Выбери другое имя.";return;}
        Job("Скачиваю…",true,delegate{
            Meter(item.Name);
            string tmp=Path.Combine(Path.GetDirectoryName(target),".ryadom-"+Guid.NewGuid().ToString("N")+".part");
            bool created=false;
            try
            {
                using(var output=new FileStream(tmp,FileMode.CreateNew,FileAccess.Write,FileShare.None))
                {
                    created=true;
                    remote.Receive(item,output);
                    output.Flush(true);
                }
                using(var h=CreateFile(tmp+":Zone.Identifier",0x40000000,0,IntPtr.Zero,2,0x00200000,IntPtr.Zero))
                using(var z=new FileStream(h,FileAccess.Write))
                {
                    byte[] mark=Encoding.ASCII.GetBytes("[ZoneTransfer]\r\nZoneId=3\r\n");
                    z.Write(mark,0,mark.Length);
                }
                if(remote.Cancelled)throw new OperationCanceledException();
                File.Move(tmp,target);
                created=false;
                return delegate {status.Text="Сохранено · "+Path.GetFileName(target);};
            }
            finally {if(created)try{File.Delete(tmp);}catch{}}
        });
    }
}

sealed class MainView : Grid
{
    readonly Store store;
    readonly Dictionary<string, Found> found = new Dictionary<string, Found>();
    readonly StackPanel list = new StackPanel();
    readonly ScrollViewer scroll = new ScrollViewer();
    FrameworkElement page;
    /// Подключиться: компьютер, адреса по порядку, имя для заголовка.
    public Action<Pc, List<Url>, string> ConnectTo;

    TextBox pinBox;
    Border[] boxes;
    TextBlock[] digits;
    TextBlock pinErr;
    bool pinBusy;
    // Номер проверки кода (Н-11): новая страница кода его меняет, и ответ на
    // прежнюю проверку, пришедший после ухода со страницы, ничего не открывает.
    int pinSeq;
    // Зелёный #1E8E3E на белом давал 4,2:1 — «в этой сети» мелким шрифтом не дотягивал до 4,5:1.
    static readonly Brush Danger = T.Rgb(0xD93025), Ok = T.Rgb(0x1B7F3A);

    // Обновление: что сейчас идёт («Проверяю…», null — ничего), итог последней
    // проверки, записка прошлой подмены. Надписи есть и внизу списка, и в
    // «Настройках» — рисуются из одного места (DrawUpd).
    string updState, updTip = "", note;
    bool noteErr;
    TextBlock verAct, verTip, aboutAct, aboutTip;
    /// Уже подменяемся — итог скачивания не должен стереть «Обновляюсь…».
    public bool Applying;
    /// «Повторить» на записке об ошибке: поставить скачанную версию ещё раз.
    public Action RetryApply;
    // Записка об успехе — просто сведение и уходит сама; об ошибке человек закрывает сам.
    readonly DispatcherTimer noteTimer = new DispatcherTimer();
    // Вечное «Ищу компьютеры…» через минуту выглядит зависанием. Ответ на поиск
    // приходит за секунду-другую; не пришёл за 8 — так и пишем, что не видно.
    // Поиск при этом идёт дальше, и найденный компьютер появится как обычно.
    readonly DispatcherTimer searchTimer = new DispatcherTimer();
    bool searchLong;

    public MainView(Store s)
    {
        store = s;
        noteTimer.Interval = TimeSpan.FromSeconds(8);
        noteTimer.Tick += delegate
        {
            noteTimer.Stop();
            note = null;
            if (page == null) Render();
        };
        searchTimer.Interval = TimeSpan.FromSeconds(8);
        searchTimer.Tick += delegate { SearchLong(); };
        searchTimer.Start();
        // Тонкая полоса прокрутки — здесь, а не в ресурсах Application: снимки
        // (--shot) рисуются без него, а вся прокрутка программы — внутри списка.
        Resources[typeof(System.Windows.Controls.Primitives.ScrollBar)] = UI.ThinScroll();
        Background = T.Bg;
        UseLayoutRounding = true;
        SnapsToDevicePixels = true;
        TextOptions.SetTextFormattingMode(this, TextFormattingMode.Display);
        scroll.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
        scroll.Content = list;
        list.Margin = new Thickness(24, 18, 24, 22);
        list.MaxWidth = 720;
        scroll.HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled;
        Children.Add(scroll);
        Render();
    }

    public bool PageOpen { get { return page != null; } }

    /// Поиск идёт дольше 8 секунд. Поверх списка открыта страница — его
    /// перерисует Back(), когда к нему вернутся.
    public void SearchLong()
    {
        searchTimer.Stop();
        searchLong = true;
        if (found.Count == 0) Diag.Log("поиск: за 8 с ни один компьютер в этой сети не ответил — ищу дальше");
        if (page == null) Render();
    }

    public void AddFound(Found f)
    {
        if (Program.InHost && EmbeddedViewer.IsSelf(f.Ip)) return;
        string k = f.Ip + ":" + f.Port;
        Found old;
        bool had = found.TryGetValue(k, out old);
        // На каждый круг поиска новая программа отвечает дважды: на прежний запрос
        // без подписи и на новый с подписью. Без подписи — не повод забыть подпись,
        // сошедшуюся только что.
        if (had)
        {
            if (old.Sig) f.Sig = true;
            if (f.Signed.Count == 0 && Clock.Ms - old.SigAt < 7000) { f.Signed = old.Signed; f.SigAt = old.SigAt; }
        }
        bool changed = !had || old.Name != f.Name || old.Home != f.Home || old.Sig != f.Sig || old.Signed.Count != f.Signed.Count;
        if (!had)
            Diag.Rare("поиск " + k, "поиск: отозвался «" + f.Name + "» " + k + (f.Ver > 0 ? ", версия " + f.Ver : "")
                      + (f.Signed.Count > 0 ? ", подпись сошлась" : f.Sig ? ", с подписью" : ", без подписи"));
        else if (old.Signed.Count == 0 && f.Signed.Count > 0)
            Diag.Rare("поиск подпись " + k, "поиск: «" + f.Name + "» " + k + " — подпись сошлась с сохранённым пропуском");
        found[k] = f;
        // Подпись сошлась — запомнить, что этот компьютер умеет подписывать: ответ
        // без подписи от его адреса больше не засчитается (подставной на месте ПК).
        foreach (Pc x in store.Pcs()) if (x.Token.Length > 0 && f.Signed.Contains(x.Token)) store.MarkSig(x);
        if (changed && page == null) Render();
    }

    /// Компьютер перестал отвечать на поиск — убрать его из «В этой сети».
    public void DropStale(long olderThanMs)
    {
        List<string> gone = new List<string>();
        foreach (KeyValuePair<string, Found> kv in found)
            if (Clock.Ms - kv.Value.At > olderThanMs) gone.Add(kv.Key);
        foreach (string k in gone)
        {
            Diag.Rare("поиск пропал " + k, "поиск: «" + found[k].Name + "» " + k + " перестал отвечать — убран из «В этой сети»");
            found.Remove(k);
        }
        if (gone.Count > 0 && page == null) Render();
    }

    // ---------- список ----------

    const string FullSetup = "https://github.com/mrraketa/kompyuter-ryadom/releases/latest/download/Kompyuter-Ryadom-Setup.exe";

    void GetFullApp()
    {
        try
        {
            using (Process.Start(new ProcessStartInfo(FullSetup) { UseShellExecute = true })) { }
        }
        catch { ShowNote("Не удалось открыть браузер: скачай установщик с github.com/mrraketa/kompyuter-ryadom", true); }
    }

    static Grid Heading(string title, FrameworkElement action)
    {
        Grid g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        TextBlock h = UI.Tx(title, T.Title, T.Text, true);
        h.VerticalAlignment = VerticalAlignment.Center;
        h.Margin = new Thickness(0, 0, 8, 0);
        h.TextWrapping = TextWrapping.Wrap;
        g.Children.Add(h);
        Grid.SetColumn(action, 1); g.Children.Add(action);
        return g;
    }

    static Border Glyph(string path)
    {
        var ic = UI.Ico(path, 21, T.Link);
        ic.HorizontalAlignment = HorizontalAlignment.Center;
        ic.VerticalAlignment = VerticalAlignment.Center;
        return new Border { Child = ic, Width = 42, Height = 42, Background = T.Sel,
            VerticalAlignment = VerticalAlignment.Center, CornerRadius = new CornerRadius(11) };
    }

    static Grid Option(string icon, string title, string subtitle, string label, bool primary, Action action)
    {
        var g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition());
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.Children.Add(Glyph(icon));
        var tx = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(12, 0, 10, 0) };
        var h = UI.Tx(title, T.Value, T.Text, true);
        h.TextWrapping = TextWrapping.Wrap;
        tx.Children.Add(h);
        var sub = UI.Tx(subtitle, T.Cap + 1, T.SubText, false);
        sub.Margin = new Thickness(0, 2, 0, 0);
        sub.TextWrapping = TextWrapping.Wrap; sub.TextTrimming = TextTrimming.None;
        tx.Children.Add(sub);
        Grid.SetColumn(tx, 1); g.Children.Add(tx);
        var btn = new Btn(label, primary) { VerticalAlignment = VerticalAlignment.Center, MinWidth = 100 };
        btn.Clicked += delegate { action(); };
        Grid.SetColumn(btn, 2); g.Children.Add(btn);
        return g;
    }

    public void Render()
    {
        list.Children.Clear();
        if (ReturnHome != null)
        {
            TextBlock home = UI.Link("‹  На главную", T.Body, ReturnHome);
            home.HorizontalAlignment = HorizontalAlignment.Left;
            home.Margin = new Thickness(0, 0, 0, 10);
            list.Children.Add(home);
        }
        var about = new Btn("Настройки", false) { VerticalAlignment = VerticalAlignment.Center };
        about.Clicked += delegate { ShowAbout(); };
        list.Children.Add(Heading(Program.InHost ? "Другой компьютер" : "Компьютер рядом", about));
        TextBlock sub = UI.Tx(Program.InHost ? "Выбери ПК для подключения." : "Подключение к другому компьютеру", T.Body, T.SubText, false);
        sub.Margin = new Thickness(0, 2, 0, 16);
        list.Children.Add(sub);
        if (note != null) list.Children.Add(NoteCard());

        List<Pc> saved = store.Pcs();
        List<Pc> shown = new List<Pc>();
        // Синяя «Подключиться» — одна, у первой карточки: сверху стоит найденный
        // в сети, сохранённые уже по свежести. Три одинаковые синие спорили бы.
        bool first = true;

        Section("В этой сети");
        if (found.Count == 0)
        {
            // Пока ищем — кольцо, чтобы было видно, что работа идёт; через 8 секунд
            // без ответа — итог без кольца и многоточия, а не вечное ожидание.
            // Поиск при этом не останавливается — так и сказано. Над строкой уже
            // заголовок «В этой сети», повторять его в ней — читалось как сбой.
            StackPanel hr = new StackPanel();
            hr.Orientation = Orientation.Horizontal;
            hr.Margin = new Thickness(0);
            if (!searchLong)
            {
                Viewbox spin = UI.Spinner(14, T.SubText);
                spin.Margin = new Thickness(0, 0, 6, 0);
                spin.VerticalAlignment = VerticalAlignment.Center;
                hr.Children.Add(spin);
            }
            TextBlock h = UI.Tx(searchLong ? "Пока никого нет. Поиск продолжается" : "Ищу компьютеры…", T.Body, T.SubText, false);
            h.VerticalAlignment = VerticalAlignment.Center;
            hr.Children.Add(h);
            StackPanel state = new StackPanel();
            state.Children.Add(hr);
            if (saved.Count == 0)
            {
                var tip = UI.Tx("На другом ПК включи «Доступ к этому ПК» и подключи оба устройства к одному роутеру.", T.Cap + 1, T.SubText, false);
                tip.TextWrapping = TextWrapping.Wrap; tip.TextTrimming = TextTrimming.None;
                tip.Margin = new Thickness(0, 6, 0, 0);
                state.Children.Add(tip);
            }
            var intro = UI.Card(state);
            intro.Padding = new Thickness(16, 14, 16, 14);
            intro.Margin = new Thickness(0, 0, 0, 10);
            list.Children.Add(intro);
        }
        foreach (Found f in found.Values)
        {
            Pc sv = null;
            foreach (Pc x in saved) if (!shown.Contains(x) && x.Mine(f)) { sv = x; break; }
            if (sv != null) shown.Add(sv);
            Found ff = f;
            Pc svv = sv;
            string name = sv != null && sv.Name.Length > 0 ? sv.Name : f.Name;
            list.Children.Add(Card(name, f.Ip, "в этой сети", Ok, delegate
            {
                if (svv != null && svv.Token.Length > 0) Connect(svv, ff.Lan);
                else if (svv != null)
                {
                    Target t = Target.Of(svv);
                    t.Lan = ff.Lan;
                    NeedCode(t, svv.Lost ? LostText : null);
                }
                else
                {
                    // Незнакомый компьютер — новая запись. Имя и постоянный адрес из
                    // ответа на поиск к сохранённым не примеряем и в запись не берём:
                    // их назовёт любой, а пропуск потом ушёл бы на чужой https.
                    // Постоянный адрес придёт в /stat уже с пропуском (Store.Readdr).
                    Target t = new Target();
                    t.Name = name; t.Lan = ff.Lan;
                    NeedCode(t, null);
                }
            }, svv, first));
            first = false;
        }

        List<Pc> rest = new List<Pc>();
        foreach (Pc x in saved) if (!shown.Contains(x)) rest.Add(x);
        if (rest.Count > 0)
        {
            Section("Сохранённые");
            foreach (Pc x in rest)
            {
                Pc xx = x;
                // Из интернета — постоянный адрес или свой сервер (труба на VPS).
                bool far = x.Home.Length > 0 || x.Relay.Length > 0;
                string addr = ShortAddr(x.Home.Length > 0 ? x.Home : x.Relay.Length > 0 ? x.Relay : x.Lan);
                string st = far ? "через интернет" : "не найден в этой сети";
                list.Children.Add(Card(x.Name.Length > 0 ? x.Name : addr, addr, st, T.SubText, delegate
                {
                    if (xx.Token.Length == 0) NeedCode(Target.Of(xx), xx.Lost ? LostText : null);
                    else Connect(xx, null);
                }, xx, first));
                first = false;
            }
        }

        // Пустой список: ввести адрес — главное, что тут можно сделать вне дома.
        // Поэтому кнопкой в самой карточке (так у Material 3 и Moonlight), а
        // ссылка под списком в этом случае не нужна.
        var options = new StackPanel();
        options.Children.Add(Option(Tabler.Keyboard, "Ввести адрес вручную", "Адрес ПК в сети или постоянная ссылка", "Ввести", first, ShowAddr));
        if (!Program.InHost)
        {
            options.Children.Add(new Border { Background = T.Line, Height = 1, Margin = new Thickness(54, 12, 0, 12) });
            options.Children.Add(Option(Tabler.Download, "Полная программа для Windows",
                "Можно подключаться в обе стороны", "Скачать", false, GetFullApp));
        }
        Border ways = UI.Card(options);
        ways.Padding = new Thickness(16, 14, 16, 14);
        ways.Margin = new Thickness(0, 6, 0, 0);
        list.Children.Add(ways);
        WrapPanel vr = new WrapPanel { Margin = new Thickness(1, 18, 0, 0) };
        if (!Program.InHost)
        {
            vr.Children.Add(UI.Tx("Просмотр " + Program.Version + "  ·  ", T.Cap + 1, T.SubText, false));
            verAct = UI.Link("", T.Cap + 1, CheckNow);
            vr.Children.Add(verAct);
            vr.Children.Add(UI.Tx("  ·  ", T.Cap + 1, T.SubText, false));
        }
        vr.Children.Add(UI.Link("Журнал", T.Cap + 1, OpenLog));
        list.Children.Add(vr);
        verTip = UpdTipBlock();
        verTip.HorizontalAlignment = HorizontalAlignment.Left;
        verTip.TextAlignment = TextAlignment.Left;
        list.Children.Add(verTip);
        DrawUpd();
    }

    // Записка — как InfoBar в Windows 11: цвет несут фон и значок, текст остаётся
    // основного цвета. Суть — заголовком, причина — строкой ниже, рядом — что с
    // этим сделать. Раньше вся фраза шла красным полужирным, и суть терялась.
    Border NoteCard()
    {
        Grid g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        // Записка приходит строкой «Не получилось обновиться: причина» — режем
        // по первому «: ». «Обновлено до версии N» двоеточия не имеет.
        int cut = note.IndexOf(": ");
        string head = cut > 0 ? note.Substring(0, cut) : note;
        string body = cut > 0 && cut + 2 < note.Length ? note.Substring(cut + 2) : null;

        Viewbox ic = UI.Ico(noteErr ? Tabler.AlertCircle : Tabler.CircleCheck, 20, T.Rgb(noteErr ? 0xC42B1C : 0x0F7B0F));
        ic.Margin = new Thickness(0, 0, 10, 0);
        // С причиной — на уровне заголовка, без неё — по середине строки.
        ic.VerticalAlignment = body != null ? VerticalAlignment.Top : VerticalAlignment.Center;
        g.Children.Add(ic);

        StackPanel tx = new StackPanel();
        tx.VerticalAlignment = VerticalAlignment.Center;
        TextBlock h = UI.Tx(head, T.Body, T.Text, true);
        h.TextWrapping = TextWrapping.Wrap;
        h.TextTrimming = TextTrimming.None;
        tx.Children.Add(h);
        if (body != null)
        {
            TextBlock b = UI.Tx(char.ToUpper(body[0]) + body.Substring(1), T.Body, T.Text, false);
            b.TextWrapping = TextWrapping.Wrap;
            b.TextTrimming = TextTrimming.None;
            b.LineHeight = 20;
            b.Margin = new Thickness(0, 2, 0, 0);
            tx.Children.Add(b);
        }
        Grid.SetColumn(tx, 1);
        g.Children.Add(tx);

        StackPanel act = new StackPanel();
        act.Orientation = Orientation.Horizontal;
        act.VerticalAlignment = VerticalAlignment.Center;
        act.Margin = new Thickness(12, 0, 0, 0);
        if (noteErr)
        {
            // Ошибка без действия — тупик. Скачанный файл ещё лежит — запустить
            // подмену снова; его уже нет (подмена не встала при прошлом запуске,
            // и файл убран при старте) — скачать заново, встанет само.
            Btn retry = new Btn("Повторить", false);
            retry.Margin = new Thickness(0, 0, 6, 0);
            retry.Clicked += delegate
            {
                note = null;
                Render();
                if (Upd.ReadyCode > Program.Version && RetryApply != null) RetryApply();
                else CheckNow();
            };
            act.Children.Add(retry);
        }
        Border x = new Border();
        x.Width = 28; x.Height = 28;
        x.CornerRadius = new CornerRadius(6);
        x.Background = Brushes.Transparent;
        x.Cursor = Cursors.Hand;
        x.ToolTip = "Закрыть";
        x.Child = UI.Ico(Tabler.X, 16, T.SubText);
        Brush xHover = new SolidColorBrush(Color.FromArgb(0x14, 0, 0, 0));
        x.MouseEnter += delegate { x.Background = xHover; };
        x.MouseLeave += delegate { x.Background = Brushes.Transparent; };
        x.MouseLeftButtonUp += delegate { noteTimer.Stop(); note = null; Render(); };
        act.Children.Add(x);
        Grid.SetColumn(act, 2);
        g.Children.Add(act);

        Border c = new Border();
        c.Background = T.Rgb(noteErr ? 0xFDE7E9 : 0xDFF6DD);
        c.BorderBrush = T.Rgb(noteErr ? 0xF4C7C9 : 0xBDE5B9);
        c.BorderThickness = new Thickness(1);
        c.CornerRadius = new CornerRadius(10);
        c.Padding = new Thickness(14, 10, 8, 10);
        c.Margin = new Thickness(0, 0, 0, 16);
        c.Child = g;
        return c;
    }

    /// Записка прошлой подмены: «Обновлено до версии N» или почему не вышло.
    public void ShowNote(string s, bool err)
    {
        note = s; noteErr = err;
        noteTimer.Stop();
        if (!err) noteTimer.Start();
        if (page == null) Render();
    }

    // ---------- обновление ----------

    static TextBlock UpdTipBlock()
    {
        TextBlock t = UI.Tx("", T.Cap, T.SubText, false);
        t.TextWrapping = TextWrapping.Wrap;
        t.TextTrimming = TextTrimming.None;
        t.Margin = new Thickness(0, 6, 0, 0);
        return t;
    }

    public void SetUpd(string state) { updState = state; DrawUpd(); }
    void UpdTip(string s) { updTip = s; DrawUpd(); }

    void DrawUpd()
    {
        foreach (TextBlock a in new TextBlock[] { verAct, aboutAct })
        {
            if (a == null) continue;
            a.Text = updState ?? "Проверить обновления";
            a.Foreground = updState != null ? T.SubText : T.Link;
            a.Cursor = updState != null ? Cursors.Arrow : Cursors.Hand;
        }
        foreach (TextBlock t in new TextBlock[] { verTip, aboutTip })
        {
            if (t == null) continue;
            t.Text = updTip;
            t.Visibility = updTip.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        }
    }

    /// «Проверить обновления»: спрашиваем компьютер, к которому подключались
    /// последним. Нашлось — скачиваем; поставит главное окно (Upd.Ready), мы
    /// же на списке.
    void CheckNow()
    {
        if (updState != null) return;
        Pc p = null;
        foreach (Pc x in store.Pcs()) if (x.Token.Length > 0) { p = x; break; }   // список уже по свежести
        bool github = p == null || store.UpdPublic;
        if (Upd.Busy) { UpdTip("Обновление уже скачивается — подожди немного"); return; }
        string fl = null;
        if (!github) foreach (Found f in found.Values) if (p.Mine(f)) { fl = f.Lan; break; }
        List<Url> order = github ? new List<Url>{ null } : p.Order(fl);
        string token = "";
        updTip = "";
        SetUpd("Проверяю…");
        Thread th = new Thread(delegate()
        {
            Dictionary<string, object> info = null;
            Url hit = null;
            string ferr = "";
            bool keyBad = false, answered = false;
            foreach (Url u in order)
            {
                try { info = Upd.Fetch(u, token, store); hit = u; answered = true; break; }
                catch (Exception e)   // следующий адрес
                {
                    if (KeyMismatchException.In(e)) keyBad = true;
                    ferr += (ferr.Length > 0 ? "; " : "") + e.GetType().Name;
                }
            }
            string tip = null;
            if (!answered) tip = keyBad ? KeyMismatchException.Text : github ? "GitHub не отвечает" : "Не удалось проверить обновления";
            else if (info == null) tip = "У тебя последняя версия " + Program.Version;
            Diag.Log("обновление: проверка по кнопке — " + (!answered ? "нет ответа (" + ferr + ")"
                                                         : info == null ? "новее нет"
                                                         : "версия " + Js.Str(info, "code", "?") + " — скачиваю"));
            if (info != null)
            {
                int code = (int)Js.Num(info, "code", 0);
                Dispatcher.BeginInvoke(new Action(delegate { SetUpd("Скачиваю версию " + code + "…"); }));
                try { Upd.Download(hit, token, info); }
                catch (Exception e) { tip = "Не скачалось: " + e.Message; }
            }
            string tt = tip;
            Dispatcher.BeginInvoke(new Action(delegate
            {
                if (Applying) return;
                updState = null;
                UpdTip(tt ?? "");
            }));
        });
        th.IsBackground = true;
        th.Start();
    }

    // Обычным регистром и ровно по краю карточек — как на ПК, в Параметрах
    // Windows 11 и Телеграме. Прописные 11,5 без разрядки (WPF её не умеет) слипались.
    void Section(string s)
    {
        TextBlock t = UI.Tx(s, T.Large, T.Text, true);
        t.Margin = new Thickness(0, 6, 0, 9);
        list.Children.Add(t);
    }

    static double connectW;

    UIElement Card(string name, string addr, string status, Brush stColor, Action go, Pc saved, bool primary)
    {
        Grid g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        g.Children.Add(Glyph(Tabler.DeviceDesktop));
        StackPanel tx = new StackPanel { Margin = new Thickness(12, 0, 10, 0), VerticalAlignment = VerticalAlignment.Center };
        var title = UI.Tx(name, T.Value, T.Text, true);
        title.ToolTip = name;
        tx.Children.Add(title);
        if (!string.IsNullOrEmpty(addr) && name != addr)
        {
            var endpoint = UI.Tx(addr, T.Cap + 1, T.SubText, false);
            endpoint.ToolTip = addr;
            endpoint.Margin = new Thickness(0, 2, 0, 0);
            tx.Children.Add(endpoint);
        }
        var line = UI.Tx(status == "в этой сети" ? "В сети" : status == "через интернет" ? "Через интернет" : "Не найден в сети", T.Cap, stColor, false);
        line.Margin = new Thickness(0, 2, 0, 0);
        line.ToolTip = status;
        tx.Children.Add(line);
        if(saved!=null&&!String.IsNullOrEmpty(saved.Token))
        {
            var files=UI.Link("Файлы",T.Body,delegate {
                string lan=null;
                foreach(Found hit in found.Values) if(saved.Mine(hit)){lan=hit.Lan;break;}
                var routes=saved.Order(lan??saved.Lan);
                if(Program.InHost) routes.RemoveAll(delegate(Url u){return EmbeddedViewer.IsSelf(u.Host);});
                SetPage(new ExchangePanel(saved,routes,Back));
            });
            files.Margin=new Thickness(0,5,0,0);
            files.HorizontalAlignment=HorizontalAlignment.Left;
            tx.Children.Add(files);
        }
        Grid.SetColumn(tx, 1); g.Children.Add(tx);

        // «Убрать» — значком в своей колонке перед кнопкой: словом в строке адреса
        // его читали как часть адреса. Второй щелчок подтверждает (убранный
        // компьютер снова спросит код); нет второго за 4 секунды — снова значок.
        // У найденных и не сохранённых убирать нечего — колонка пустая.
        if (saved != null)
        {
            Border rm = new Border();
            rm.MinWidth = 32; rm.Height = 32;
            rm.CornerRadius = new CornerRadius(8);
            rm.Background = Brushes.Transparent;
            rm.Cursor = Cursors.Hand;
            rm.Margin = new Thickness(0, 0, 8, 0);
            rm.VerticalAlignment = VerticalAlignment.Center;
            Viewbox bin = UI.Ico(Tabler.Trash, 16, T.SubText);
            bin.HorizontalAlignment = HorizontalAlignment.Center;
            bin.VerticalAlignment = VerticalAlignment.Center;
            TextBlock ask = UI.Tx("Убрать?", T.Cap, Danger, true);
            ask.VerticalAlignment = VerticalAlignment.Center;
            ask.Margin = new Thickness(8, 0, 8, 0);
            rm.Child = bin;
            rm.ToolTip = "Убрать из списка";
            bool armed = false;
            DispatcherTimer back = new DispatcherTimer();
            back.Interval = TimeSpan.FromSeconds(4);
            back.Tick += delegate
            {
                back.Stop();
                armed = false;
                rm.Child = bin;
                rm.ToolTip = "Убрать из списка";
            };
            rm.MouseEnter += delegate { rm.Background = T.CardHover; };
            rm.MouseLeave += delegate { rm.Background = Brushes.Transparent; };
            rm.MouseLeftButtonUp += delegate
            {
                if (!armed)
                {
                    armed = true;
                    rm.Child = ask;
                    rm.ToolTip = "Потом понадобится код";
                    back.Start();
                    return;
                }
                back.Stop();
                bool removed = store.Remove(saved);
                Render();
                if (!removed) ShowNote("Не удалось убрать компьютер. Проверь доступ к файлам настроек и повтори.", true);
            };
            Grid.SetColumn(rm, 2); g.Children.Add(rm);
        }

        Btn b = new Btn("Подключиться", primary);
        b.VerticalAlignment = VerticalAlignment.Center;
        // Синяя подпись полужирная и чуть шире обычной: всем одна ширина, чтобы
        // кнопки и значки «Убрать» стояли ровным столбиком.
        if (connectW == 0)
        {
            FormattedText ft = new FormattedText("Подключиться", CultureInfo.CurrentUICulture, FlowDirection.LeftToRight,
                new Typeface(T.UI, FontStyles.Normal, FontWeights.SemiBold, FontStretches.Normal), T.Body, T.Text,
                null, TextFormattingMode.Display, 1.0);
            connectW = Math.Ceiling(ft.WidthIncludingTrailingWhitespace) + 2 + b.Padding.Left + b.Padding.Right + 2;
        }
        b.MinWidth = connectW;
        b.Clicked += delegate { go(); };
        Grid.SetColumn(b, 3); g.Children.Add(b);

        Border c = UI.Card(g);
        c.Padding = new Thickness(16, 14, 16, 14);
        c.Margin = new Thickness(0, 0, 0, 10);
        return c;
    }

    static string ShortAddr(string a)
    {
        try { return Url.Parse(a).Short(); }
        catch { return a != null && a.Contains("#") ? "неверный адрес" : a; }
    }

    public Action ReturnHome;

    void Connect(Pc p, string lanNow)
    {
        string fl = lanNow;
        if (fl == null)
            foreach (Found f in found.Values) if (p.Mine(f)) { fl = f.Lan; break; }
        List<Url> order = p.Order(fl);
        if (Program.InHost && order.RemoveAll(delegate(Url u) { return EmbeddedViewer.IsSelf(u.Host); }) > 0 && order.Count == 0)
        {
            ShowNote("Адрес ведёт на этот ПК. Выбери другой компьютер.", true);
            return;
        }
        if (order.Count == 0)
        {
            Diag.Log("подключение: «" + p.Name + "» — постоянного адреса и своего сервера нет, а в этой сети поиск его не видит; пропуск вслепую не шлю");
            // Только адрес в сети, а поиск компьютер не подтвердил: вслепую по http
            // пропуск не шлём (КС-2). Пусть введёт адрес, если роутер глушит поиск.
            ShowNote("«" + (p.Name.Length > 0 ? p.Name : ShortAddr(p.Lan)) + "» не найден в этой сети. Если он включён, а поиск его не видит, — «Ввести адрес».", true);
            return;
        }
        p.Last = DateTime.UtcNow.Ticks / 10000;
        store.Put(p);
        if (ConnectTo != null) ConnectTo(p, order, p.Name.Length > 0 ? p.Name : order[0].Short());
    }

    // ---------- страницы поверх списка ----------

    void SetPage(FrameworkElement el)
    {
        if (page != null) Children.Remove(page);
        Border b = new Border();
        b.Background = T.Bg;
        ScrollViewer sv = new ScrollViewer();
        sv.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
        sv.Content = el;
        b.Child = sv;
        page = b;
        Children.Add(b);
    }

    public void Back()
    {
        if (page == null) return;
        Children.Remove(page);
        page = null;
        pinBox = null; boxes = null; digits = null; pinErr = null;
        passUser = null; passPass = null; passCode = null;
        aboutAct = null; aboutTip = null;
        Render();
    }

    StackPanel PageBody(string title, string sub)
    {
        StackPanel v = new StackPanel();
        v.Margin = new Thickness(24, 18, 24, 24);
        v.MaxWidth = 720;
        // «Назад» — шеврон Tabler и слово. Угловая кавычка «‹» сидела ниже середины
        // заглавных и рисовалась шрифтом, а не тем набором, что остальные значки.
        // Подложка при наведении — как у крестика записки: видно, что это кнопка.
        StackPanel bk = new StackPanel();
        bk.Orientation = Orientation.Horizontal;
        Viewbox chev = UI.Ico(Tabler.ChevronLeft, 16, T.Text);
        chev.VerticalAlignment = VerticalAlignment.Center;
        bk.Children.Add(chev);
        TextBlock bt = UI.Tx("Назад", T.Body, T.Text, false);
        bt.VerticalAlignment = VerticalAlignment.Center;
        // Справа у шеврона и так 5 точек пустой сетки — больше отступа не надо.
        bt.Margin = new Thickness(1, 0, 0, 0);
        bk.Children.Add(bt);
        Border back = new Border();
        back.Child = bk;
        back.Background = Brushes.Transparent;
        back.CornerRadius = new CornerRadius(6);
        back.Padding = new Thickness(4, 2, 8, 2);
        // Линия шеврона — по краю заголовка: подложка выступает влево на свой
        // отступ и пустые поля значка (у «chevron-left» штрих начинается с 8 из 24).
        back.Margin = new Thickness(-8, -2, 0, -2);
        back.Cursor = Cursors.Hand;
        back.HorizontalAlignment = HorizontalAlignment.Left;
        Brush backHover = new SolidColorBrush(Color.FromArgb(0x14, 0, 0, 0));
        back.MouseEnter += delegate { back.Background = backHover; };
        back.MouseLeave += delegate { back.Background = Brushes.Transparent; };
        back.MouseLeftButtonUp += delegate { Back(); };
        v.Children.Add(back);
        TextBlock h = UI.Tx(title, T.Title, T.Text, true);
        h.Margin = new Thickness(0, 12, 0, 6);
        v.Children.Add(h);
        if (sub != null)
        {
            TextBlock s = UI.Tx(sub, T.Body, T.SubText, false);
            s.TextWrapping = TextWrapping.Wrap;
            s.TextTrimming = TextTrimming.None;
            s.LineHeight = 20;
            v.Children.Add(s);
        }
        return v;
    }

    // ---------- как входить: спросить компьютер ----------

    // Каждый вызов NeedCode получает номер: ответ от прежнего (человек успел
    // нажать другую карточку) не должен открыть чужую страницу.
    int needSeq;
    // Последний тихий вход из дома. Если пропуск, только что полученный без кода,
    // тут же не приняли — второй раз молча не входим, иначе окно просмотра
    // открывалось бы и закрывалось по кругу. Тогда — обычная страница кода.
    string silentKey;
    long silentAt;

    /// Адреса для входа по порядку: дом → свой сервер (с отпечатком ключа) → прочие
    /// (постоянный адрес). В этой сети нашёлся (или других адресов нет) — сначала адрес
    /// в сети, иначе он последним.
    /// http-адрес в сети — только если этот компьютер найден поиском сейчас и
    /// подтвердился (для сохранённого — Mine), либо адрес введён руками, либо
    /// компьютер новый и прежнего пропуска с собой нет (КС-2): прежний пропуск
    /// уходит при входе, а вслепую по http в чужую сеть его слать нельзя.
    string[] Addrs(Target t)
    {
        bool inLan = t.Typed;
        foreach (Found f in found.Values)
            if (Pc.Norm(f.Lan) == Pc.Norm(t.Lan) && (t.Pc == null || t.Pc.Mine(f))) inLan = true;
        string lan = inLan || (t.Pc == null && t.Old.Length == 0) ? t.Lan : "";
        lan = Pc.OtherAddress(lan, t.Relay);
        string home = Pc.OtherAddress(t.Home, t.Relay);
        if (Program.InHost)
        {
            lan = EmbeddedViewer.Other(lan);
            home = EmbeddedViewer.Other(home);
        }
        bool lanFirst = inLan || (home.Length == 0 && t.Relay.Length == 0);
        string relay = Program.InHost ? EmbeddedViewer.Other(t.Relay) : t.Relay;
        return lanFirst ? new string[] { lan, relay, home } : new string[] { relay, home, lan };
    }

    const string LostText = "Сохранённый вход не прочитался на этом ноутбуке — введи код ещё раз.";

    /// Пропуска нет или его больше не принимают. Сначала спрашиваем компьютер
    /// (GET /auth), как тут входят. Из домашней сети с кодом из аутентификатора
    /// код не нужен — входим молча и сразу подключаемся, страницы кода человек
    /// не видит. Иначе — страница кода, с текстом под тот код, что просят.
    public void NeedCode(Target t, string err)
    {
        int seq = ++needSeq;
        FrameworkElement before = page, wait = null;
        bool done = false;
        string key = Pc.Norm(t.Lan) + "|" + Pc.Norm(t.Home) + "|" + Pc.Norm(t.Relay);
        bool quiet = !(key == silentKey && Clock.Ms - silentAt < 60000);
        string[] addrs = Addrs(t);
        string old = t.Old;
        // Дома компьютер отвечает за доли секунды — страница ожидания только
        // мелькнула бы. Показываем её, лишь если ответ задержался.
        DispatcherTimer slow = new DispatcherTimer();
        slow.Interval = TimeSpan.FromMilliseconds(400);
        slow.Tick += delegate
        {
            slow.Stop();
            if (done || seq != needSeq || page != before) return;
            ShowWait(t);
            wait = page;
        };
        slow.Start();
        Thread th = new Thread(delegate()
        {
            bool totp = false, home = false, keyBad = false;
            string login = "code";
            string hit = null, token = null, name = null, lerr = null, perr = "";
            foreach (string a in addrs)
            {
                if (string.IsNullOrEmpty(a)) continue;
                try
                {
                    Api.AuthInfo ai = Api.Probe(Url.Parse(a));
                    totp = ai.Totp; home = ai.Home; login = ai.Login; hit = a;
                    break;
                }
                catch (Exception e)   // не ответил — пробуем следующий адрес
                {
                    if (KeyMismatchException.In(e)) keyBad = true;
                    perr += (perr.Length > 0 ? "; " : "") + ShortAddr(a) + ": " + e.Message;
                }
            }
            // В журнал — только хост и порт: ни кода, ни пропуска тут нет.
            Diag.Log("вход: «" + t.Name + "» — " + (hit == null
                ? (perr.Length > 0 ? "компьютер не ответил (" + perr + ")" : "адреса нет: поиск его сейчас не видит, постоянного нет")
                : ShortAddr(hit) + " просит " + (login == "both" ? "логин, пароль и код" : login == "password" ? "логин и пароль"
                  : totp ? "код из аутентификатора" : "постоянный код") + (home ? ", ноутбук в домашней сети" : "")));
            // Пустой код компьютер принимает дома при коде из аутентификатора и при входе паролем.
            bool free = totp || login != "code";
            if (hit != null && home && free && quiet)
            {
                try
                {
                    Url u = Url.Parse(hit);
                    token = Api.Login(u, "", Api.DeviceName, old);
                    name = Api.Name(u, token);
                    Diag.Log("вход: из дома без кода — пустил");
                }
                // Не пустил — пусть вводит код; «слишком много попыток» стоит сказать сразу.
                catch (AuthException e) { if (e.Locked) lerr = e.Message; Diag.Log("вход: из дома без кода не пустил — " + e.Message); }
                catch (Exception e) { Diag.Log("вход: из дома без кода не вышло — " + e.Message); }
            }
            else if (hit != null && home && free) Diag.Log("вход: тихий вход только что не помог — прошу код");
            Dispatcher.BeginInvoke(new Action(delegate
            {
                done = true;
                slow.Stop();
                if (seq != needSeq) return;
                // Ушёл на другую страницу или нажал «Назад» на странице ожидания.
                if (wait != null ? page != wait : page != before) return;
                t.Totp = totp;
                t.Login = login;
                if (token != null)
                {
                    silentKey = key;
                    silentAt = Clock.Ms;
                    LoggedIn(t, token, name, hit == t.Lan ? t.Lan : null);
                    return;
                }
                t.AuthAddress = hit ?? "";
                if (hit == null)
                {
                    ShowLoginRetry(t, keyBad ? KeyMismatchException.Text :
                        "Не удалось узнать способ входа. Проверь сеть и адрес компьютера. Код пока не нужен.");
                    return;
                }
                if (t.Login != "code") ShowPass(t, lerr ?? err);
                else ShowPin(t, lerr ?? err);
            }));
        });
        th.IsBackground = true;
        th.Start();
    }

    void ShowLoginRetry(Target t, string message)
    {
        StackPanel v = PageBody("Нет связи с компьютером", message);
        Btn retry = new Btn("Повторить", true);
        retry.HorizontalAlignment = HorizontalAlignment.Left;
        retry.Margin = new Thickness(0, 16, 0, 0);
        retry.Clicked += delegate { retry.IsEnabled = false; NeedCode(t, null); };
        v.Children.Add(retry);
        SetPage(v);
    }

    /// Пока компьютер не ответил, как входить. «Назад» отменяет: ответ потом
    /// придёт, но страницу уже не откроет.
    public void ShowWait(Target t)
    {
        StackPanel v = PageBody(t.Name.Length > 0 ? t.Name : "Компьютер", null);
        StackPanel hr = new StackPanel();
        hr.Orientation = Orientation.Horizontal;
        hr.Margin = new Thickness(0, 4, 0, 0);
        Viewbox spin = UI.Spinner(14, T.SubText);
        spin.Margin = new Thickness(0, 0, 8, 0);
        spin.VerticalAlignment = VerticalAlignment.Center;
        hr.Children.Add(spin);
        TextBlock h = UI.Tx("Связываюсь с компьютером…", T.Body, T.SubText, false);
        h.VerticalAlignment = VerticalAlignment.Center;
        hr.Children.Add(h);
        v.Children.Add(hr);
        SetPage(v);
    }

    /// Пропуск получен — запомнить компьютер и сразу подключиться.
    void LoggedIn(Target t, string token, string name, string lanNow)
    {
        Pc p = t.ToPc(name, token);
        p.Last = DateTime.UtcNow.Ticks / 10000;
        // Входили в сохранённый — обновляется он, а не запись, похожая по адресу.
        Pc sv = store.Put(p, t.Pc);
        Back();
        Connect(sv, lanNow);
    }

    // ---------- код доступа ----------

    public void ShowPin(Target t, string err)
    {
        pinSeq++;
        pinBusy = false;
        // Код из аутентификатора живёт 30 секунд и вводится заново раз в месяц,
        // постоянный — написан в окне программы и вводится один раз.
        StackPanel v = t.Totp
            ? PageBody("Код из аутентификатора",
                "Открой на телефоне приложение-аутентификатор (Google\u00A0Authenticator или другое) — " +
                "шесть цифр у «Telefon\u00A0na\u00A0ekrane». Код меняется каждые 30\u00A0секунд.")
            : PageBody("Код доступа",
            "Введи шесть цифр из окна «Компьютер рядом» на ПК" +
            (t.Name.Length > 0 ? " «" + t.Name + "»" : "") + ". Код рядом с адресом.");
        Grid row = new Grid();
        row.Margin = new Thickness(0, 26, 0, 0);
        row.HorizontalAlignment = HorizontalAlignment.Left;
        row.Cursor = Cursors.IBeam;
        row.Background = Brushes.Transparent;
        boxes = new Border[6];
        digits = new TextBlock[6];
        // Клетки тройками, как код напечатан на компьютере: «401 583». Зазор между
        // тройками втрое больше обычного, чтобы группы читались сразу: код
        // переписывают с экрана по три цифры. Цифры — кеглем кода на компьютере,
        // чтобы одно и то же число там и тут выглядело одинаково.
        for (int k = 0; k < 6; k++)
        {
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            Border b = new Border();
            b.Width = 56; b.Height = 68;
            b.CornerRadius = new CornerRadius(12);
            b.Background = T.Card;
            b.Margin = new Thickness(0, 0, k == 2 ? 24 : 8, 0);
            TextBlock d = UI.Tx("", T.Title, T.Text, true);
            d.HorizontalAlignment = HorizontalAlignment.Center;
            d.VerticalAlignment = VerticalAlignment.Center;
            b.Child = d;
            Grid.SetColumn(b, k);
            row.Children.Add(b);
            boxes[k] = b; digits[k] = d;
        }
        v.Children.Add(row);

        TextBox pb = new TextBox();
        pb.Width = 1; pb.Height = 1; pb.Opacity = 0; pb.MaxLength = 6;
        pb.BorderThickness = new Thickness(0);
        pb.HorizontalAlignment = HorizontalAlignment.Left;
        InputMethod.SetIsInputMethodEnabled(pb, false);
        pinBox = pb;
        Target tt = t;
        pb.TextChanged += delegate
        {
            // Цифры и только цифры: вставка «123 456» из буфера тоже сработает.
            StringBuilder d = new StringBuilder();
            foreach (char c in pb.Text) if (c >= '0' && c <= '9' && d.Length < 6) d.Append(c);
            if (d.ToString() != pb.Text) { pb.Text = d.ToString(); pb.CaretIndex = pb.Text.Length; return; }
            DrawBoxes(pb.Text, pb.IsKeyboardFocused);
            if (pb.Text.Length == 6 && !pinBusy) SubmitPin(tt, pb.Text);
        };
        pb.GotKeyboardFocus += delegate { DrawBoxes(pb.Text, true); };
        pb.LostKeyboardFocus += delegate { DrawBoxes(pb.Text, false); };
        row.MouseLeftButtonUp += delegate { pb.Focus(); };
        v.Children.Add(pb);

        pinErr = UI.Tx(err ?? "", T.Body, err != null ? Danger : T.SubText, false);
        pinErr.TextWrapping = TextWrapping.Wrap;
        pinErr.Margin = new Thickness(0, 16, 0, 0);
        v.Children.Add(pinErr);

        SetPage(v);
        DrawBoxes("", true);
        Dispatcher.BeginInvoke(new Action(delegate { if (pinBox != null) pinBox.Focus(); }), DispatcherPriority.Input);
    }

    /// Для снимков: показать набранные цифры, не нажимая клавиш.
    public void TypePin(string s)
    {
        if (pinBox == null) return;
        pinBusy = true;
        pinBox.Text = s;
        DrawBoxes(s, true);
        pinBusy = false;
    }

    void DrawBoxes(string s, bool focused)
    {
        if (boxes == null) return;
        for (int k = 0; k < 6; k++)
        {
            bool cur = focused && k == Math.Min(s.Length, 5) && s.Length < 6;
            digits[k].Text = k < s.Length ? s.Substring(k, 1) : "";
            boxes[k].BorderBrush = cur ? T.Accent : T.Line;
            boxes[k].BorderThickness = new Thickness(cur ? 2 : 1);
        }
    }

    void SubmitPin(Target t, string pin)
    {
        pinBusy = true;
        int seq = ++pinSeq;
        long started = store.LoginEpoch;
        FrameworkElement at = page;
        if (pinErr != null) { pinErr.Foreground = T.SubText; pinErr.Text = "Проверяю…"; }
        string[] addrs = t.LoginAddresses(Addrs(t));
        string dev = Api.DeviceName, old = t.Old;
        Thread th = new Thread(delegate()
        {
            string token = null, err = null, name = null, hit = null;
            bool answered = false;
            bool keyBad = false;
            foreach (string a in addrs)
            {
                if (string.IsNullOrEmpty(a)) continue;
                try
                {
                    Url u = Url.Parse(a);
                    token = Api.Login(u, pin, dev, old);
                    name = Api.Name(u, token);
                    hit = a;
                    err = null;
                    break;
                }
                catch (AuthException e)   // компьютер ответил — второй адрес не поможет
                {
                    answered = true;
                    err = e.Message;
                    // Текст ответа через свой сервер может содержать введённые данные.
                    Diag.Log("вход по коду: " + ShortAddr(a) + " не принял" + (a == t.Relay ? "" : " — " + e.Message));
                    break;
                }
                catch (Exception e)
                {
                    // Ключ не совпал (свой сервер) — код туда не ушёл; это и скажем, даже если
                    // следующий адрес просто не ответит.
                    if (KeyMismatchException.In(e)) keyBad = true;
                    err = keyBad ? KeyMismatchException.Text : "Компьютер не отвечает. Проверь, что программа на нём открыта и доступ включён.";
                    Diag.Log("вход по коду: " + ShortAddr(a) + " не ответил — " + e.Message);
                }
            }
            // Адресов нет: компьютер знает только адрес в сети, а поиск его сейчас не видит (КС-2).
            if (token == null && err == null)
            {
                err = "Адрес компьютера изменился. Проверь связь ещё раз.";
                Diag.Log("вход по коду: прежний адрес больше не доступен");
            }
            if (token != null) Diag.Log("вход по коду: " + ShortAddr(hit) + " пустил, компьютер «" + (name ?? t.Name) + "»");
            Dispatcher.BeginInvoke(new Action(delegate
            {
                if (seq != pinSeq || page != at)
                {
                    // Со страницы кода уже ушли: подключаться само по себе нельзя —
                    // окно просмотра открылось бы через несколько секунд неожиданно.
                    // Пропуск же компьютер уже выдал — его запоминаем, чтобы не
                    // заводить на компьютере лишнее устройство при следующем входе.
                    if (token != null)
                    {
                        Pc np = t.ToPc(name, token);
                        np.Last = DateTime.UtcNow.Ticks / 10000;
                        if (seq != pinSeq || !store.PutDelayed(np, t.Pc, started)) return;
                        Diag.Log("вход по коду: пустил, но страницу кода уже закрыли — вход запомнил, не подключаюсь");
                        if (page == null) Render();
                    }
                    return;
                }
                pinBusy = false;
                if (token == null)
                {
                    if (!answered)
                    {
                        ShowLoginRetry(t, err);
                        return;
                    }
                    if (pinErr != null) { pinErr.Foreground = Danger; pinErr.Text = err ?? "Не получилось"; }
                    if (pinBox != null) pinBox.Text = "";
                    return;
                }
                // Пропуск выдал компьютер по этому адресу — туда же и подключаемся,
                // даже если подписанный ответ на поиск с новым пропуском ещё не пришёл.
                LoggedIn(t, token, name, hit != null && hit == t.Lan ? t.Lan : null);
            }));
        });
        th.IsBackground = true;
        th.Start();
    }

    // ---------- логин и пароль (способ входа «Логин и пароль» или «Оба сразу», ПК с 24.11.2026) ----------

    TextBox passUser, passCode;
    PasswordBox passPass;

    /// Страница логина и пароля; у «Оба сразу» — ещё и код. Пароль живёт только в поле и в
    /// одном запросе: в store уходит лишь пропуск, как после кода. Сама не отправляется:
    /// «Войти» загорается, когда всё заполнено.
    public void ShowPass(Target t, string err)
    {
        pinSeq++;
        pinBusy = false;
        bool both = t.Login == "both";
        string pc = t.Name.Length > 0 ? " «" + t.Name + "»" : "";
        StackPanel v = PageBody("Вход", both
            ? "Логин, пароль и " + (t.Totp ? "шесть цифр у «Telefon\u00A0na\u00A0ekrane» в приложении-аутентификаторе" : "код доступа из окна программы") +
              ". Логин и пароль задают в окне «Вход и устройства» на компьютере" + pc + "."
            : "Логин и пароль, которые задали в окне «Вход и устройства» на компьютере" + pc + ".");
        TextBox ub = new TextBox();
        ub.MaxLength = 40;
        v.Children.Add(PassField("Логин", ub, 22));
        PasswordBox pb = new PasswordBox();
        pb.MaxLength = 200;
        v.Children.Add(PassField("Пароль", pb, 12));
        TextBox cb = null;
        if (both)
        {
            cb = new TextBox();
            cb.MaxLength = 6;
            InputMethod.SetIsInputMethodEnabled(cb, false);
            v.Children.Add(PassField(t.Totp ? "Код из аутентификатора" : "Код доступа", cb, 12));
        }
        passUser = ub; passPass = pb; passCode = cb;
        Btn go = new Btn("Войти", true);
        go.HorizontalAlignment = HorizontalAlignment.Left;
        go.Margin = new Thickness(0, 16, 0, 0);
        go.SetEnabled(false);
        Action check = delegate
        {
            go.SetEnabled(!pinBusy && ub.Text.Trim().Length > 0 && pb.Password.Length > 0 && (cb == null || cb.Text.Length == 6));
        };
        Target tt = t;
        Action submit = delegate
        {
            if (pinBusy || ub.Text.Trim().Length == 0 || pb.Password.Length == 0 || (cb != null && cb.Text.Length != 6)) return;
            SubmitPass(tt, ub.Text.Trim(), pb.Password, cb == null ? null : cb.Text, check);
        };
        ub.TextChanged += delegate { check(); };
        pb.PasswordChanged += delegate { check(); };
        if (cb != null)
            cb.TextChanged += delegate
            {
                // Цифры и только цифры: вставка «123 456» из буфера тоже сработает.
                StringBuilder d = new StringBuilder();
                foreach (char c in cb.Text) if (c >= '0' && c <= '9' && d.Length < 6) d.Append(c);
                if (d.ToString() != cb.Text) { cb.Text = d.ToString(); cb.CaretIndex = cb.Text.Length; return; }
                check();
            };
        KeyEventHandler enter = delegate(object s, KeyEventArgs e) { if (e.Key == Key.Enter) submit(); };
        ub.KeyDown += enter; pb.KeyDown += enter;
        if (cb != null) cb.KeyDown += enter;
        go.Clicked += delegate { submit(); };
        v.Children.Add(go);
        pinErr = UI.Tx(err ?? "", T.Body, err != null ? Danger : T.SubText, false);
        pinErr.TextWrapping = TextWrapping.Wrap;
        pinErr.Margin = new Thickness(0, 12, 0, 0);
        v.Children.Add(pinErr);
        SetPage(v);
        Dispatcher.BeginInvoke(new Action(delegate { ub.Focus(); }), DispatcherPriority.Input);
    }

    /// Поле страницы входа: подпись сверху, рамка как у поля адреса (в фокусе синяя 2 точки).
    static UIElement PassField(string label, Control c, double top)
    {
        StackPanel f = new StackPanel();
        f.Margin = new Thickness(0, top, 0, 0);
        f.Children.Add(UI.Tx(label, T.Cap, T.SubText, false));
        Border box = new Border();
        box.Background = T.Card; box.BorderBrush = T.Line; box.BorderThickness = new Thickness(1);
        box.CornerRadius = new CornerRadius(10);
        box.Padding = new Thickness(12, 9, 12, 9);
        box.Margin = new Thickness(0, 6, 0, 0);
        c.BorderThickness = new Thickness(0);
        c.Background = Brushes.Transparent;
        c.FontSize = T.Value; c.FontFamily = T.UI;
        box.Child = c;
        c.GotKeyboardFocus += delegate { box.BorderBrush = T.Accent; box.BorderThickness = new Thickness(2); box.Padding = new Thickness(11, 8, 11, 8); };
        c.LostKeyboardFocus += delegate { box.BorderBrush = T.Line; box.BorderThickness = new Thickness(1); box.Padding = new Thickness(12, 9, 12, 9); };
        // Не шире 420 и не шире окна: столбец «на всё место», но не больше 420, прижат влево.
        Grid g = new Grid();
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star), MaxWidth = 420 });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        g.Children.Add(box);
        f.Children.Add(g);
        return f;
    }

    /// Для снимков: логин и точки пароля, не нажимая клавиш.
    public void TypePass(string user, string pass)
    {
        if (passUser != null) passUser.Text = user;
        if (passPass != null) passPass.Password = pass;
    }

    void SubmitPass(Target t, string user, string pass, string code, Action redraw)
    {
        pinBusy = true;
        redraw();
        int seq = ++pinSeq;
        long started = store.LoginEpoch;
        FrameworkElement at = page;
        if (pinErr != null) { pinErr.Foreground = T.SubText; pinErr.Text = "Проверяю…"; }
        string[] addrs = t.LoginAddresses(Addrs(t));
        string dev = Api.DeviceName, old = t.Old;
        Thread th = new Thread(delegate()
        {
            string token = null, err = null, name = null, hit = null;
            bool answered = false;
            bool keyBad = false;
            foreach (string a in addrs)
            {
                if (string.IsNullOrEmpty(a)) continue;
                try
                {
                    Url u = Url.Parse(a);
                    token = Api.LoginPass(u, user, pass, code, dev, old);
                    name = Api.Name(u, token);
                    hit = a;
                    err = null;
                    break;
                }
                catch (AuthException e)   // компьютер ответил — второй адрес не поможет
                {
                    answered = true;
                    err = e.Message;
                    Diag.Log("вход паролем: " + ShortAddr(a) + " не пустил" + (a == t.Relay ? "" : " — " + e.Message));
                    break;
                }
                catch (Exception e)
                {
                    // Ключ не совпал (свой сервер) — пароль туда не ушёл; это и скажем.
                    if (KeyMismatchException.In(e)) keyBad = true;
                    err = keyBad ? KeyMismatchException.Text : "Компьютер не отвечает. Проверь, что программа на нём открыта и доступ включён.";
                    Diag.Log("вход паролем: " + ShortAddr(a) + " не ответил — " + e.Message);
                }
            }
            if (token == null && err == null)
            {
                err = "Компьютер не найден в этой сети. Если он включён — «Ввести адрес» на главной.";
                Diag.Log("вход паролем: адреса нет — поиск компьютер сейчас не видит, постоянного нет");
            }
            if (token != null) Diag.Log("вход паролем: " + ShortAddr(hit) + " пустил, компьютер «" + (name ?? t.Name) + "»");
            Dispatcher.BeginInvoke(new Action(delegate
            {
                if (seq != pinSeq || page != at)
                {
                    // Со страницы уже ушли: подключаться само по себе нельзя, но выданный
                    // пропуск запоминаем — как после кода (SubmitPin).
                    if (token != null)
                    {
                        Pc np = t.ToPc(name, token);
                        np.Last = DateTime.UtcNow.Ticks / 10000;
                        if (seq != pinSeq || !store.PutDelayed(np, t.Pc, started)) return;
                        Diag.Log("вход паролем: пустил, но страницу уже закрыли — вход запомнил, не подключаюсь");
                        if (page == null) Render();
                    }
                    return;
                }
                pinBusy = false;
                if (token == null)
                {
                    if (!answered)
                    {
                        if (passPass != null) passPass.Clear();
                        if (passCode != null) passCode.Text = "";
                        ShowLoginRetry(t, err);
                        return;
                    }
                    // Пароль и код — заново, логин остаётся.
                    if (passPass != null) passPass.Clear();
                    if (passCode != null) passCode.Text = "";
                    if (pinErr != null) { pinErr.Foreground = Danger; pinErr.Text = err ?? "Не получилось"; }
                    redraw();
                    if (passPass != null) passPass.Focus();
                    return;
                }
                LoggedIn(t, token, name, hit != null && hit == t.Lan ? t.Lan : null);
            }));
        });
        th.IsBackground = true;
        th.Start();
    }

    // ---------- адрес вручную ----------

    public void ShowAddr()
    {
        StackPanel v = PageBody("Адрес компьютера",
            "Дома скопируй адрес с портом из «Доступ к этому ПК». Через интернет вставь полную ссылку с https://");
        Border box = new Border();
        box.Background = T.Card; box.BorderBrush = T.Line; box.BorderThickness = new Thickness(1);
        box.CornerRadius = new CornerRadius(10);
        box.Padding = new Thickness(12, 9, 12, 9);
        box.Margin = new Thickness(0, 22, 0, 0);
        TextBox tb = new TextBox();
        tb.BorderThickness = new Thickness(0);
        tb.Background = Brushes.Transparent;
        tb.FontSize = T.Value; tb.FontFamily = T.UI;
        // Пример внутри пустого поля показывает формат — как на Android, тем же
        // текстом. Мышь проходит сквозь него в само поле.
        TextBlock ph = UI.Tx("192.168.1.5:8787 или https://…", T.Value, T.SubText, false);
        ph.Margin = new Thickness(2, 0, 0, 0);
        ph.IsHitTestVisible = false;
        ph.VerticalAlignment = VerticalAlignment.Center;
        Grid fg = new Grid();
        fg.Children.Add(tb);
        fg.Children.Add(ph);
        box.Child = fg;
        // Фокус — синей рамкой в 2 точки, как у клетки кода: одна программа —
        // один способ. Отступ на точку меньше, чтобы текст не прыгал.
        Action<bool> ring = delegate(bool on)
        {
            box.BorderBrush = on ? T.Accent : T.Line;
            box.BorderThickness = new Thickness(on ? 2 : 1);
            box.Padding = on ? new Thickness(11, 8, 11, 8) : new Thickness(12, 9, 12, 9);
        };
        tb.GotKeyboardFocus += delegate { ring(true); };
        tb.LostKeyboardFocus += delegate { ring(false); };
        v.Children.Add(box);
        TextBlock err = UI.Tx("", T.Body, Danger, false);
        err.TextWrapping = TextWrapping.Wrap;
        err.Margin = new Thickness(0, 10, 0, 0);
        Btn go = new Btn("Дальше", true);
        go.HorizontalAlignment = HorizontalAlignment.Left;
        go.Margin = new Thickness(0, 14, 0, 0);
        // Пустое поле — «Дальше» неактивна, как «Далее» в Windows 11 и Телеграме:
        // раньше она отвечала на пустоту «Не похоже на адрес».
        go.SetEnabled(false);
        tb.TextChanged += delegate
        {
            bool has = tb.Text.Trim().Length > 0;
            ph.Visibility = tb.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
            go.SetEnabled(has);
        };
        bool busy = false;
        Action check = delegate
        {
            if (busy || tb.Text.Trim().Length == 0) return;
            Url u;
            try { u = Url.Parse(tb.Text); }
            catch { err.Foreground = Danger; err.Text = "Не похоже на адрес"; return; }
            if (Program.InHost && EmbeddedViewer.IsSelf(u.Host))
            {
                err.Foreground = Danger;
                err.Text = "Это адрес этого ПК. Введи адрес из окна программы на другом компьютере.";
                return;
            }
            busy = true;
            err.Foreground = T.SubText; err.Text = "Проверяю " + u.Short() + "…";
            Thread th = new Thread(delegate()
            {
                string fe = null;
                try
                {
                    // Через свой сервер заголовок на / доступен только после входа.
                    Resp r = Http.Get(u, u.Key.Length == 0 ? "/" : "/auth", null, Api.Timeout);
                    if (r.Code != 401 && r.Code != 200) fe = "По этому адресу не программа «Компьютер рядом» (ответ " + r.Code + ")";
                }
                catch (Exception ex)
                {
                    // Ответил не тот ключ — пропуска и кода он не увидел.
                    fe = KeyMismatchException.In(ex) ? KeyMismatchException.Text : "Компьютер не отвечает: " + ex.Message;
                }
                Diag.Log("адрес вручную: " + u.Short() + (u.Key.Length > 0 ? " (свой сервер)" : "") + " — " + (fe ?? "отвечает"));
                Dispatcher.BeginInvoke(new Action(delegate
                {
                    busy = false;
                    if (fe != null) { err.Foreground = Danger; err.Text = fe; return; }
                    Target t = new Target();
                    t.At(u);
                    // Адрес введён руками — человек сам выбрал, куда идти, и по http тоже.
                    t.Typed = true;
                    Pc known = null;
                    foreach (Pc p in store.Pcs()) if (p.Same(t.Lan, t.Home, t.Relay)) { known = p; break; }
                    if (known != null && known.Token.Length > 0) { Back(); Connect(known, u.Tls ? null : u.ToString()); }
                    else
                    {
                        if (known != null) { t.Name = known.Name; t.Old = known.Token; t.Pc = known; }
                        NeedCode(t, known != null && known.Lost ? LostText : null);
                    }
                }));
            });
            th.IsBackground = true;
            th.Start();
        };
        go.Clicked += delegate { check(); };
        tb.KeyDown += delegate(object s, KeyEventArgs e) { if (e.Key == Key.Enter) check(); };
        v.Children.Add(go);
        v.Children.Add(err);
        SetPage(v);
        // Фокус приходит следующим тактом — рамку рисуем сразу, как у клеток кода,
        // чтобы поле не мигало серым.
        ring(true);
        Dispatcher.BeginInvoke(new Action(delegate { tb.Focus(); }), DispatcherPriority.Input);
    }

    // ---------- настройки ----------

    public void ShowAbout()
    {
        StackPanel v = PageBody("Настройки", null);
        var ver = UI.Tx(Program.InHost ? "Управление другим компьютером" :
                       "Просмотр с этого ПК · версия " + Program.Version, T.Body, T.SubText, false);
        v.Children.Add(ver);
        StackPanel up = new StackPanel();
        Grid ar = new Grid();
        ar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        ar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        StackPanel at = new StackPanel();
        at.Children.Add(UI.Tx("Обновлять автоматически", T.Body, T.Text, true));
        TextBlock ad = UI.Tx("Новая версия скачивается при подключении и устанавливается, " +
                             "когда вернёшься к списку компьютеров.", T.Cap, T.SubText, false);
        ad.TextWrapping = TextWrapping.Wrap; ad.TextTrimming = TextTrimming.None; ad.LineHeight = 18;
        ad.Margin = new Thickness(0, 3, 16, 0);
        at.Children.Add(ad);
        ar.Children.Add(at);
        Toggle tg = new Toggle();
        tg.On = store.UpdAuto;
        tg.VerticalAlignment = VerticalAlignment.Center;
        tg.Changed += delegate
        {
            store.UpdAuto = tg.On;
            store.Save();
            UpdTip(tg.On ? "Новые версии будут ставиться сами, когда вернёшься к списку компьютеров"
                         : "Новые версии — только по «Проверить обновления»");
        };
        Grid.SetColumn(tg, 1);
        ar.Children.Add(tg);
        up.Children.Add(ar);
        Border sep = new Border();
        sep.Height = 1; sep.Background = T.Line;
        sep.Margin = new Thickness(0, 14, 0, 12);
        up.Children.Add(sep);
        aboutAct = UI.Link("", T.Body, CheckNow);
        aboutAct.HorizontalAlignment = HorizontalAlignment.Left;
        up.Children.Add(aboutAct);
        aboutTip = UpdTipBlock();
        up.Children.Add(aboutTip);
        Border uc = UI.Card(up);
        uc.Margin = new Thickness(0, 18, 0, 0);
        if (!Program.InHost) v.Children.Add(uc);
        DrawUpd();

        StackPanel keys = new StackPanel();
        // Строки — отдельные сетки; общая группа ширины выравнивает их левый
        // столбец по самому длинному сочетанию, а не по заданным наугад 250:
        // при них пояснениям не хватало места и они обрезались на «…».
        Grid.SetIsSharedSizeScope(keys, true);
        keys.Children.Add(UI.Tx("Сочетания в окне просмотра", T.Body, T.Text, true));
        // Без «…» в конце: многоточие в этом списке читалось как обрезанный текст.
        string[,] k = {
            { "F11", "весь экран (или двойной щелчок по заголовку окна)" },
            { "Ctrl+Alt+Shift+Q", "выйти из полного экрана" },
            { "Ctrl+Alt+Shift+Z", "отпустить мышь из захвата" },
            { "Ctrl+Alt+Shift+S", "статистика" },
            { KeyName.Of(store.MicVk), "микрофон на удалённом ПК" },
            { EdgeHint(store.BarSide), "панель: качество, звук, захват мыши, Ctrl+Alt+Del и другое" } };
        // Клавиша микрофона и край панели меняются прямо на этой странице —
        // колпачок и строка про край пересобираются.
        Border micKeys = null;
        TextBlock edgeTx = null;
        for (int i = 0; i < k.GetLength(0); i++)
        {
            Grid r = new Grid();
            r.Margin = new Thickness(0, 8, 0, 0);
            r.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto, SharedSizeGroup = "Key" });
            r.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            FrameworkElement a;
            if (i < 5)
            {
                Border holder = new Border();
                holder.Child = Keys(k[i, 0]);
                holder.VerticalAlignment = VerticalAlignment.Top;
                if (i == 4) micKeys = holder;
                a = holder;
            }
            else { edgeTx = UI.Tx(k[i, 0], T.Cap, T.Text, false); a = edgeTx; }   // «Мышь к верхнему краю» — не клавиши
            a.Margin = new Thickness(0, 0, 24, 0);
            TextBlock b = UI.Tx(k[i, 1], T.Cap, T.SubText, false);
            // В узком окне пояснение переносится на вторую строку, а не режется.
            b.TextWrapping = TextWrapping.Wrap; b.TextTrimming = TextTrimming.None;
            // Первая строка пояснения — на одной линии с подписью колпачка, а не по
            // его верху (при 2 строка садилась ниже на полторы точки — замерено).
            if (i < 5) b.Margin = new Thickness(0, 1, 0, 0);
            Grid.SetColumn(b, 1);
            r.Children.Add(a); r.Children.Add(b);
            keys.Children.Add(r);
        }
        TextBlock note = UI.Tx("Ctrl+Alt+Del Windows не отдаёт ни одной программе — для него кнопка на панели.", T.Cap, T.SubText, false);
        note.TextWrapping = TextWrapping.Wrap;
        note.Margin = new Thickness(0, 12, 0, 0);
        keys.Children.Add(note);
        Border c = UI.Card(keys);
        c.Margin = new Thickness(0, 18, 0, 0);
        // Справка по сочетаниям клавиш идёт после параметров.

        // Микрофон на компьютер. Кнопки на экране у ноутбука нет (так решил
        // хозяин: здесь есть клавиатура) — только клавиша, поэтому все три
        // настройки тут. Окно просмотра читает их из store при каждом нажатии.
        // Край панели — выбор, а не решение за него: сверху она закрывает вкладки
        // браузера на компьютере (его слово 03.10.2026), снизу — панель задач,
        // кому что важнее.
        StackPanel bc = new StackPanel();
        bc.Children.Add(UI.Tx("Расположение панели", T.Body, T.Text, true));
        TextBlock bi = UI.Tx("Подведи указатель к выбранному краю окна. Слева и справа панель показывается значками.", T.Cap, T.SubText, false);
        bi.TextWrapping = TextWrapping.Wrap; bi.TextTrimming = TextTrimming.None; bi.LineHeight = 18;
        bi.Margin = new Thickness(0, 3, 0, 0);
        bc.Children.Add(bi);
        Seg sideSeg = new Seg(new string[] { "top", "bottom", "left", "right" }, new string[] { "Сверху", "Снизу", "Слева", "Справа" });
        sideSeg.Set(store.BarSide);
        sideSeg.Margin = new Thickness(0, 10, 0, 0);
        sideSeg.Picked += delegate(string sd)
        {
            store.BarSide = sd;
            store.Save();
            sideSeg.Set(sd);
            if (edgeTx != null) edgeTx.Text = EdgeHint(sd);
        };
        bc.Children.Add(sideSeg);
        Border bcc = UI.Card(bc);
        bcc.Margin = new Thickness(0, 18, 0, 0);
        v.Children.Add(bcc);

        StackPanel mc = new StackPanel();
        mc.Children.Add(UI.Tx("Микрофон на компьютер", T.Body, T.Text, true));
        TextBlock mi = UI.Tx("Голос с этого устройства услышат приложения на удалённом ПК. Клавиша останется на этом устройстве.", T.Cap, T.SubText, false);
        mi.TextWrapping = TextWrapping.Wrap; mi.TextTrimming = TextTrimming.None; mi.LineHeight = 18;
        mi.Margin = new Thickness(0, 3, 0, 0);
        mc.Children.Add(mi);

        Btn kb = new Btn(KeyName.Of(store.MicVk), false);
        // Кнопка ловит следующую клавишу сама: для этого ей нужен фокус,
        // а рамка фокуса WPF на скруглённой кнопке выглядела бы чужой.
        kb.Focusable = true;
        kb.FocusVisualStyle = null;
        kb.MinWidth = 130;
        bool waiting = false;
        Action keyShown = delegate
        {
            waiting = false;
            kb.SetText(KeyName.Of(store.MicVk));
            if (micKeys != null) micKeys.Child = Keys(KeyName.Of(store.MicVk));
        };
        kb.Clicked += delegate
        {
            waiting = true;
            kb.SetText("Нажми клавишу…");
            Keyboard.Focus(kb);
        };
        kb.PreviewKeyDown += delegate(object s, KeyEventArgs e)
        {
            if (!waiting) return;
            e.Handled = true;
            Key key = e.Key == Key.System ? e.SystemKey : e.Key;
            int vk = KeyInterop.VirtualKeyFromKey(key);
            // Esc — отмена; F11 занят полным экраном, и окно просмотра проверяет
            // клавишу микрофона раньше него — F11 перестал бы работать.
            if (key != Key.Escape && key != Key.F11 && vk > 0 && vk <= 254)
            {
                store.MicVk = vk;
                store.Save();
            }
            keyShown();
        };
        kb.LostKeyboardFocus += delegate { if (waiting) keyShown(); };
        mc.Children.Add(SetRow("Клавиша микрофона", "Нажми кнопку справа, потом нужную клавишу. Esc — отмена.", kb, 14));

        Seg mode = new Seg(new string[] { "toggle", "hold" }, new string[] { "По нажатию", "При удержании" });
        mode.Set(store.MicHold ? "hold" : "toggle");
        mode.Margin = new Thickness(0, 8, 0, 0);
        mode.Picked += delegate(string m)
        {
            store.MicHold = m == "hold";
            store.Save();
            mode.Set(m);
        };
        TextBlock ml = UI.Tx("Режим микрофона", T.Body, T.Text, true);
        ml.Margin = new Thickness(0, 14, 0, 0);
        mc.Children.Add(ml);
        mc.Children.Add(mode);

        Toggle echo = new Toggle();
        echo.On = store.MicEcho;
        echo.Changed += delegate { store.MicEcho = echo.On; store.Save(); };
        mc.Children.Add(SetRow("Подавлять эхо",
                               "Приглушать звук удалённого ПК, пока говоришь. В наушниках можно отключить.", echo, 14));
        Border mcc = UI.Card(mc);
        mcc.Margin = new Thickness(0, 18, 0, 0);
        v.Children.Add(mcc);

        StackPanel gc = new StackPanel();
        Toggle ac = new Toggle();
        ac.On = store.AutoCapture;
        ac.Changed += delegate { store.AutoCapture = ac.On; store.Save(); };
        gc.Children.Add(SetRow("Захватывать мышь в играх",
                               "Включать захват, когда игра скрывает указатель. Чтобы отпустить его, нажми Ctrl+Alt+Shift+Z.", ac, 0));
        Toggle sm = new Toggle();
        sm.On = store.SmoothMouse;
        // Действует со следующего захвата мыши.
        sm.Changed += delegate { store.SmoothMouse = sm.On; store.Save(); };
        gc.Children.Add(SetRow("Плавная мышь в захвате",
                               "Сеть приносит движения пачками, и камера в игре дёргается. Так компьютер раздаёт их ровно — " +
                               "но примерно на кадр позже. Для стрельбы на реакцию можно выключить.", sm, 14));
        Border gcc = UI.Card(gc);
        gcc.Margin = new Thickness(0, 18, 0, 0);
        v.Children.Add(gcc);

        // Запись проверки — как «Записывать для проверки» в приложении для Android.
        StackPanel dgc = new StackPanel();
        Toggle dg = new Toggle();
        dg.On = store.DiagOn;
        dg.Changed += delegate { store.DiagOn = dg.On; store.Save(); };
        dgc.Children.Add(SetRow("Записывать для проверки",
                                "Раз в 10 секунд цифры о звуке, картинке и сети уходят на компьютер и пишутся там в файл — " +
                                "по ним разбираются заминки и щелчки. Кроме этих цифр, ничего не уходит.", dg, 0));
        Border dgcc = UI.Card(dgc);
        dgcc.Margin = new Thickness(0, 18, 0, 0);
        v.Children.Add(dgcc);

        v.Children.Add(c);
        TextBlock log = UI.Link("Открыть журнал", T.Cap, OpenLog);
        log.HorizontalAlignment = HorizontalAlignment.Left;
        log.ToolTip = "Поиск, вход и связь. Проверь личные данные перед отправкой журнала.";
        log.Margin = new Thickness(0, 16, 0, 0);
        v.Children.Add(log);
        SetPage(v);
    }

    /// «Журнал»: открыть его (и crash.log, если программа падала) в программе по
    /// умолчанию — человек перешлёт файл тому, кто разбирается. Не открылся —
    /// показать в Проводнике.
    static void OpenLog()
    {
        Diag.Flush();   // недосчитанное «и ещё N» — в файл до открытия
        Diag.Log("журнал: открыт по кнопке");
        List<string> files = new List<string>();
        // Сразу после смены файла view.log почти пустой — история в view.old.log.
        try { if (new FileInfo(Diag.File()).Length < 64 * 1024 && File.Exists(Diag.OldFile())) files.Add(Diag.OldFile()); } catch { }
        files.Add(Diag.File());
        files.Add(Program.CrashFile());
        foreach (string f in files)
        {
            if (!File.Exists(f)) continue;
            try
            {
                ProcessStartInfo si = new ProcessStartInfo(f);
                si.UseShellExecute = true;
                Process p = Process.Start(si);
                if (p != null) p.Dispose();
            }
            catch (Exception e)
            {
                Diag.Log("журнал: " + System.IO.Path.GetFileName(f) + " не открылся (" + e.Message + ") — показываю в Проводнике");
                try { Process p = Process.Start("explorer.exe", "/select,\"" + f + "\""); if (p != null) p.Dispose(); } catch { }
            }
        }
    }

    /// Строка таблицы сочетаний про панель: к какому краю вести мышь.
    static string EdgeHint(string side)
    {
        return "Мышь к " + (side == "bottom" ? "нижнему" : side == "left" ? "левому" : side == "right" ? "правому" : "верхнему") + " краю";
    }

    /// Сочетание колпачками, как в PowerToys и Параметрах Windows 11: каждая
    /// клавиша в своей рамке шрифтом интерфейса, между ними серый «+».
    /// Моноширинный шрифт делал «Правый Ctrl» похожим на кусок кода и сидел
    /// выше пояснений справа.
    static FrameworkElement Keys(string combo)
    {
        StackPanel p = new StackPanel();
        p.Orientation = Orientation.Horizontal;
        foreach (string part in combo.Split('+'))
        {
            if (part.Length == 0) continue;
            if (p.Children.Count > 0)
            {
                TextBlock plus = UI.Tx("+", T.Cap, T.SubText, false);
                plus.Margin = new Thickness(3, 0, 3, 0);
                plus.VerticalAlignment = VerticalAlignment.Center;
                p.Children.Add(plus);
            }
            Border cap = new Border();
            cap.Background = T.Rgb(0xF0F2F5);
            cap.BorderBrush = T.Rgb(0xDADDE2);
            cap.BorderThickness = new Thickness(1, 1, 1, 2);
            cap.CornerRadius = new CornerRadius(5);
            cap.Padding = new Thickness(6, 1, 6, 2);
            cap.Child = UI.Tx(part, T.Cap, T.Text, true);
            p.Children.Add(cap);
        }
        return p;
    }

    /// Строка настройки: название и пояснение слева, управление справа — как
    /// «Обновлять автоматически» выше.
    static Grid SetRow(string title, string note, FrameworkElement ctl, double top)
    {
        Grid g = new Grid();
        g.Margin = new Thickness(0, top, 0, 0);
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        StackPanel t = new StackPanel();
        TextBlock h = UI.Tx(title, T.Body, T.Text, true);
        h.TextWrapping = TextWrapping.Wrap; h.TextTrimming = TextTrimming.None;
        t.Children.Add(h);
        TextBlock d = UI.Tx(note, T.Cap, T.SubText, false);
        d.TextWrapping = TextWrapping.Wrap; d.TextTrimming = TextTrimming.None; d.LineHeight = 18;
        d.Margin = new Thickness(0, 3, 16, 0);
        t.Children.Add(d);
        g.Children.Add(t);
        ctl.VerticalAlignment = VerticalAlignment.Center;
        Grid.SetColumn(ctl, 1);
        g.Children.Add(ctl);
        return g;
    }
}

// Встроенная панель использует тот же профиль, что и отдельный клиент.
// Загружается только из ресурса выпуска ПК и только в обычном процессе.
public static class EmbeddedViewer
{
    internal static string Other(string address)
    {
        if (string.IsNullOrEmpty(address)) return "";
        try { return IsSelf(Url.Parse(address).Host) ? "" : address; }
        catch (IOException) { return ""; }
    }

    internal static bool IsSelf(string host)
    {
        if (string.Equals(host, "localhost", StringComparison.OrdinalIgnoreCase) ||
            string.Equals(host, Environment.MachineName, StringComparison.OrdinalIgnoreCase)) return true;
        IPAddress ip;
        if (!IPAddress.TryParse(host, out ip)) return false;
        if (IPAddress.IsLoopback(ip)) return true;
        try
        {
            foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
                if (ni.OperationalStatus == OperationalStatus.Up)
                    foreach (UnicastIPAddressInformation a in ni.GetIPProperties().UnicastAddresses)
                        if (a.Address.Equals(ip)) return true;
        }
        catch (NetworkInformationException) { }
        return false;
    }

    static Mutex one;
    public static FrameworkElement Create(Window owner, Action back, Action show, Action<bool> watching)
    {
        using (var id = System.Security.Principal.WindowsIdentity.GetCurrent())
            if (id.IsSystem) throw new InvalidOperationException("Требуется профиль пользователя Windows");
        if (one != null) throw new InvalidOperationException("Панель уже открыта");
        bool first;
        one = new Mutex(true, Program.OneName, out first);
        if (!first)
        {
            one.Dispose(); one = null;
            using (var ev = EventWaitHandle.OpenExisting(Program.OneName + "-show")) ev.Set();
            return null;
        }
        try
        {
            Program.InHost = true;
#if RYADOM_STEND
            Program.NoteDir = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "test-profile");
#endif
            T.Init();
            var panel = new ViewerContent(owner, new Store(Store.DefaultDir()), back, watching);
            Program.ListenShow(Application.Current, delegate
            {
                if (!panel.FocusViewer()) show();
            });
            owner.Closed += delegate { Diag.Flush(); one.Dispose(); };
            return panel;
        }
        catch { one.Dispose(); one = null; throw; }
    }
}

sealed class MainWin : Window
{
    readonly ViewerContent panel;
    public MainWin(Store s)
    {
        UI.Setup(this, Program.InHost ? "Компьютер рядом · Другой компьютер" : "Компьютер рядом", 640, 720);
        MinWidth = 480; MinHeight = 480;
        panel = new ViewerContent(this, s, null, null);
        Content = panel;
    }
    public void Note(string s, bool err) { panel.Note(s, err); }
}

sealed class ViewerContent : Grid
{
    readonly Window owner;
    readonly Action<bool> watching;
    readonly Store store;
    readonly MainView view;
    readonly Discovery disc = new Discovery();
    readonly DispatcherTimer stale = new DispatcherTimer();

    public ViewerContent(Window window, Store s, Action back, Action<bool> onWatching)
    {
        owner = window;
        Focusable = true;
        watching = onWatching;
        store = s;
        view = new MainView(s);
        if (back != null) { view.ReturnHome = back; view.Render(); }
        view.ConnectTo = OpenView;
        if (!Program.InHost) view.RetryApply = TryApply;
        Children.Add(view);
        disc.FoundOne += delegate(Found f) { Dispatcher.BeginInvoke(new Action(delegate { if (IsVisible) view.AddFound(f); })); };
        disc.Tokens = s.Tokens;
        IsVisibleChanged += delegate
        {
            if (!IsVisible) { disc.Stop(); stale.Stop(); return; }
            view.DropStale(7000);
            stale.Start();
            try { disc.Start(); }
            catch (Exception e) { Diag.Log("поиск: не запустился — " + e.Message + " (компьютер найдётся только по адресу)"); }
        };
        owner.Closed += delegate { disc.Stop(); stale.Stop(); };
        stale.Interval = TimeSpan.FromSeconds(3);
        stale.Tick += delegate { view.DropStale(7000); };
        owner.KeyDown += delegate(object o, KeyEventArgs e)
        {
            if (!IsVisible || e.Key != Key.Escape) return;
            if (view.PageOpen) view.Back();
            else if (back != null) back();
            e.Handled = true;
        };
        if (Program.InHost) return;
        Action<int> ready = delegate(int c) { Dispatcher.BeginInvoke(new Action(TryApply)); };
        Upd.Ready += ready;
        owner.Closed += delegate { Upd.Ready -= ready; };
    }

    public void Note(string s, bool err) { view.ShowNote(s, err); }

    public bool FocusViewer()
    {
        if (curView == null) return false;
        if (curView.WindowState == WindowState.Minimized) curView.WindowState = WindowState.Normal;
        curView.Activate();
        return true;
    }

    void OpenView(Pc p, List<Url> order, string name)
    {
        // Одно окно просмотра (Н-11): второе подключение, пришедшее с опозданием,
        // только выводит вперёд открытое. Иначе после закрытия первого viewOpen
        // сбрасывался, и обновление обрывало ещё открытое второе.
        if (viewOpen && curView != null)
        {
            Diag.Log("просмотр: окно уже открыто — второе не открываю");
            if (curView.WindowState == WindowState.Minimized) curView.WindowState = WindowState.Normal;
            curView.Activate();
            return;
        }
        ViewWin w = new ViewWin(store, p, order, name);
        viewOpen = true;
        curView = w;
        w.Closed += delegate
        {
            viewOpen = false;
            curView = null;
            if (watching != null) watching(false);
            else { owner.Show(); owner.Activate(); }
            if (w.AuthFailed)
            {
                // Пропуск истёк (из интернета код вводится заново раз в 30 дней) или
                // хозяин отключил это устройство. Забываем его, но прежний берём с
                // собой — при входе он уйдёт компьютеру, чтобы тот заменил строку
                // устройства, а не завёл вторую. Из дома NeedCode войдёт и без кода.
                Target t = Target.Of(p);
                Diag.Log("вход: «" + p.Name + "» больше не принимает сохранённый вход — спрашиваю код заново");
                bool cleared = store.DropToken(p);
                view.NeedCode(t, cleared ? "Сохранённый вход больше не действует — введи код ещё раз." :
                    "Пропуск отклонён. Не удалось обновить файлы настроек. Введи код ещё раз.");
            }
            else if (!view.PageOpen) view.Render();
            // Вернулись к списку — самое время для скачанной в просмотре версии.
            TryApply();
        };
        w.Show();
        if (watching != null) watching(true);
        else owner.Hide();
    }

    bool viewOpen, applying;
    ViewWin curView;

    /// Скачанная версия встаёт, только пока на экране список: посреди просмотра
    /// перезапуск оборвал бы картинку. Сначала надпись, через секунду — подмена.
    void TryApply()
    {
        if (Program.InHost) return;
        int code = Upd.ReadyCode;
        if (viewOpen || applying || code <= Program.Version) return;
        applying = true;
        view.Applying = true;
        view.SetUpd("Обновляюсь до версии " + code + "…");
        DispatcherTimer t = new DispatcherTimer();
        t.Interval = TimeSpan.FromMilliseconds(1200);
        t.Tick += delegate
        {
            t.Stop();
            if (viewOpen) { applying = false; view.Applying = false; view.SetUpd(null); return; }
            string e = Upd.Launch(null);
            if (e == null) { Application.Current.Shutdown(); return; }
            applying = false;
            view.Applying = false;
            view.SetUpd(null);
            view.ShowNote("Не получилось обновиться: " + e, true);
        };
        t.Start();
    }
}

/// Кнопка тёмной панели окна просмотра. «Включено» — залита синим, как у страницы.
sealed class DBtn : Border
{
    public event Action Clicked;
    readonly TextBlock tb;
    readonly bool danger;
    bool on, hover;
    // Узкое окно: вместо подписи значок Tabler, подпись уходит в подсказку.
    // У переключателя значок свой на каждое состояние (звук есть / нет).
    readonly Viewbox ico;
    readonly System.Windows.Shapes.Path icoPath;
    Geometry icoOff, icoOn;
    // Подпись с необязательным шевроном справа — у кнопок с выпадающим списком.
    readonly StackPanel lab = new StackPanel();
    System.Windows.Shapes.Path dropPath;
    bool compact;
    double wideMin;
    string tip;

    public DBtn(string text, bool danger)
    {
        this.danger = danger;
        CornerRadius = new CornerRadius(8);
        BorderThickness = new Thickness(1);
        Padding = Wide();
        Margin = new Thickness(3, 0, 3, 0);
        Cursor = Cursors.Hand;
        tb = UI.Tx(text, T.Cap + 1, D.Text, false);
        tb.VerticalAlignment = VerticalAlignment.Center;
        // По центру: у кнопок с запасом ширины («Качество», «Весь экран») подпись
        // не липнет к левому краю.
        tb.HorizontalAlignment = HorizontalAlignment.Center;
        tb.TextAlignment = TextAlignment.Center;
        ico = UI.Ico(null, 16, D.Text, out icoPath);
        ico.HorizontalAlignment = HorizontalAlignment.Center;
        ico.VerticalAlignment = VerticalAlignment.Center;
        ico.Visibility = Visibility.Collapsed;
        lab.Orientation = Orientation.Horizontal;
        lab.HorizontalAlignment = HorizontalAlignment.Center;
        lab.VerticalAlignment = VerticalAlignment.Center;
        lab.Children.Add(ico);
        lab.Children.Add(tb);
        Grid box = new Grid();
        // Не ниже значка: строка кегля Cap — 15,96 точки, и кнопка с подписью
        // выходила на точку ниже язычков со значком рядом с панелью.
        box.MinHeight = 16;
        box.Children.Add(lab);
        Child = box;
        Paint();
        MouseEnter += delegate { hover = true; Paint(); };
        MouseLeave += delegate { hover = false; Paint(); };
        MouseLeftButtonDown += delegate(object s, MouseButtonEventArgs e) { e.Handled = true; };
        MouseLeftButtonUp += delegate(object s, MouseButtonEventArgs e)
        {
            e.Handled = true;
            if (Clicked != null) Clicked();
        };
    }

    public bool On { get { return on; } set { on = value; Paint(); } }
    public string Text { set { tb.Text = value; ShowTip(); } }
    /// Пояснение в подсказке. В узком окне над ним встаёт сама подпись.
    public string Tip { set { tip = value; ShowTip(); } }

    /// Значок для узкого окна: off — выключено (или единственный), on — включено.
    public void SetIcon(string off, string onIcon)
    {
        icoOff = UI.Geo(off);
        ico.Visibility = Visibility.Visible;
        ico.Margin = new Thickness(0, 0, 6, 0);
        icoOn = onIcon != null ? UI.Geo(onIcon) : icoOff;
        Paint();
    }

    /// Шеврон «chevron-down» из Tabler справа от подписи — у кнопки со списком,
    /// как у выпадающих кнопок Windows 11. Символ шрифта «▾» был в 6 точек и
    /// рисовался не тем набором, что остальные значки. Звать до FitWidest.
    public void SetDrop()
    {
        if (dropPath != null) return;
        Viewbox d = UI.Ico(Tabler.ChevronDown, 14, D.Text, out dropPath);
        d.VerticalAlignment = VerticalAlignment.Center;
        d.Margin = new Thickness(6, 1, 0, 0);
        lab.Children.Add(d);
        Padding = Wide();
        Paint();
    }

    // У шеврона по краям сетки пусто (штрих от 5 до 19 из 24) — справа отступ
    // на 3 точки меньше, чтобы видимый край стоял от рамки так же, как подпись слева.
    // Сверху и снизу по 6, как у значка: содержимое не ниже 16 (box.MinHeight),
    // и кнопка с подписью той же высоты, что со значком.
    Thickness Wide() { return new Thickness(9, 7, dropPath != null ? 7 : 9, 7); }

    /// Ширина под самую длинную из подписей: смена «Обычно» на «Максимум» или
    /// «Весь экран» на «Окно» не должна сдвигать соседние кнопки.
    public void FitWidest(params string[] labels)
    {
        Typeface tf = new Typeface(tb.FontFamily, tb.FontStyle, tb.FontWeight, tb.FontStretch);
        double w = 0;
        foreach (string s in labels)
        {
            FormattedText ft = new FormattedText(s, CultureInfo.CurrentUICulture, FlowDirection.LeftToRight, tf, tb.FontSize,
                                                 D.Text, null, TextFormattingMode.Display, 1.0);
            w = Math.Max(w, ft.WidthIncludingTrailingWhitespace);
        }
        if (icoOff != null) w += 22;
        if (dropPath != null) w += 6 + 14;   // шеврон с отступом
        // +2 — запас на округление глифов в Display при другом масштабе экрана.
        wideMin = Math.Ceiling(w) + 2 + Padding.Left + Padding.Right + BorderThickness.Left + BorderThickness.Right;
        if (!compact) MinWidth = wideMin;
    }

    public bool Compact
    {
        set
        {
            if (icoOff == null || compact == value) return;
            compact = value;
            tb.Visibility = value ? Visibility.Collapsed : Visibility.Visible;
            if (dropPath != null) lab.Children[lab.Children.Count - 1].Visibility = tb.Visibility;
            ico.Margin = value ? new Thickness(0) : new Thickness(0, 0, 6, 0);
            Padding = value ? new Thickness(7) : Wide();
            MinWidth = value ? 0 : wideMin;
            ShowTip();
        }
    }

    void ShowTip()
    {
        string name = tb.Text;
        ToolTip = compact ? (tip == null ? name : name + "\n" + tip) : tip;
    }

    // Голубой текст — отметка вроде «Обновление готово»: заметна, но не выглядит
    // включённым режимом, как залитые синим кнопки.
    static readonly Brush NoteTx = T.Rgb(0x8CC2F7);
    static readonly Brush ActiveBg = T.Rgb(0x184675), ActiveLine = T.Rgb(0x498CD0);
    bool note;
    public bool Note { set { note = value; Paint(); } }

    void Paint()
    {
        if (icoOff != null) icoPath.Data = on ? icoOn : icoOff;
        if (on) { Background = ActiveBg; BorderBrush = ActiveLine; Ink(Brushes.White); return; }
        if (danger)
        {
            Background = hover ? T.Rgb(0x5C3A3D) : T.Rgb(0x42292B);
            BorderBrush = T.Rgb(0x5C3A3D);
            Ink(T.Rgb(0xF0C9CB));
            return;
        }
        Background = hover ? D.BtnHover : D.Btn;
        BorderBrush = D.BtnLine;
        Ink(note ? NoteTx : D.Text);
    }

    void Ink(Brush b)
    {
        tb.Foreground = b; icoPath.Stroke = b;
        if (dropPath != null) dropPath.Stroke = b;
    }
}

/// Содержимое окна просмотра: картинка, курсор компьютера (в захвате), плашки,
/// статистика и панель сверху. Сюда же пишет поток показа (IFrameTarget).
sealed class ViewUi : Grid, IFrameTarget
{
    public readonly Image Img = new Image();
    public readonly Border Surface = new Border();
    readonly Canvas curLayer = new Canvas();
    readonly System.Windows.Shapes.Path cur = new System.Windows.Shapes.Path();
    readonly Border plaque = new Border(), hint = new Border(), statsBox = new Border(), bar = new Border();
    // Панель по центру, справа к ней пристроены язычки отметок; выезжает всё вместе.
    readonly Grid barHost = new Grid();
    readonly StackPanel extras = new StackPanel();
    // Ряд кнопок панели, черты между группами (в Tag — отступ для строки),
    // язычки отметок и сами кнопки: при смене края всё перекладывается.
    readonly StackPanel row = new StackPanel();
    readonly List<Border> seps = new List<Border>(), pills = new List<Border>();
    readonly List<DBtn> barBtns = new List<DBtn>();
    string side = "top";
    // Ряд «кольцо + надпись» на плашке: с кольцом он прижат влево, как строки под ним.
    readonly StackPanel plaqueRow;
    readonly TextBlock plaqueTx, plaqueSub, plaqueWhy, hintTx, statsTx;
    readonly Viewbox plaqueSpin;
    readonly TranslateTransform barT = new TranslateTransform();
    public readonly DBtn BSound, BMic, BCapture, BKeys, BPad, BCad, BFiles, BClip, BStats, BFull, BOff, BUpd, BRestart, BQuality;
    /// «Отключиться» на самой плашке: пока картинки нет, панель спрятана.
    public readonly DBtn BPlaqueOff;
    readonly Border updMenu = new Border(), qMenu = new Border();
    readonly Border[] qItems = new Border[Q.Names.Length];
    readonly TextBlock[] qNames = new TextBlock[Q.Names.Length], qNotes = new TextBlock[Q.Names.Length], qChecks = new TextBlock[Q.Names.Length];
    int qSel = 1;
    /// Выбран уровень качества в выпадающем списке (номер в Q).
    public event Action<int> QualityPicked;
    /// «Расширенные…» в меню качества.
    public event Action AdvancedPicked;
    readonly TextBlock updMenuTx;
    WriteableBitmap bmp;
    public volatile bool Closed;
    public VideoPipe Pipe;
    int[] stillGeom;
    readonly DispatcherTimer hintTimer = new DispatcherTimer();
    public bool BarShown = true;
    public long FramesShown;
    readonly object clk = new object();
    double convSum, convMax;
    int convN;
    // Острие стрелки в её собственных координатах (значок 24×24 из набора Tabler).
    const double HotX = 3.2, HotY = 3.4;
    // Вывод мимо WPF (класс Gpu). Подложку даёт окно просмотра, устройство
    // создаётся и живёт в потоке показа. gpuOff — не вышло или сломалось: до
    // конца этого окна картинка идёт по-старому, через WriteableBitmap.
    public volatile IntPtr LayerHwnd, ViewHwnd;
    public volatile bool GpuAllowed;
    Gpu gpu;
    volatile bool gpuOff, gpuShown, dimmed;
    volatile int vidW, vidH;
    /// Каким путём идёт картинка — для статистики.
    public volatile string OutInfo = "WPF";
    /// Вывод через Direct3D заработал (true) или прекратился (false): окну пора
    /// показать подложку и стать прозрачным — или вернуть всё как было. Поток окна.
    public event Action<bool> GpuState;
    /// Поток показа закончился и отпустил Direct3D — подложку можно уничтожать.
    public event Action GpuDone;
    public bool GpuOn { get { return gpuShown; } }

    public ViewUi()
    {
        Background = D.Bg;
        ClipToBounds = true;
        UseLayoutRounding = true;
        SnapsToDevicePixels = true;
        TextOptions.SetTextFormattingMode(this, TextFormattingMode.Display);

        Img.Stretch = Stretch.Uniform;
        Img.HorizontalAlignment = HorizontalAlignment.Center;
        Img.VerticalAlignment = VerticalAlignment.Center;
        // Линейное сглаживание: «высокое качество» у WPF считается процессором
        // и на каждом кадре 1440p съедало бы больше, чем сам декодер.
        RenderOptions.SetBitmapScalingMode(Img, BitmapScalingMode.Linear);
        Children.Add(Img);

        // Курсор рисуем сами только в захвате мыши: в обычном режиме над картинкой
        // стоит настоящий курсор ноутбука, и он уже там, куда уйдёт щелчок.
        // Значок — «pointer» из Tabler Icons (MIT), тот же, что в приложении для Android.
        cur.Data = Geometry.Parse("M3.039 4.277l3.904 13.563c.185 .837 .92 1.516 1.831 1.642l.17 .016a2.2 2.2 0 0 0 1.982 -1.006l.045 -.078l1.4 -2.072l4.05 4.05a2.067 2.067 0 0 0 2.924 0l1.047 -1.047c.388 -.388 .606 -.913 .606 -1.461l-.008 -.182a2.067 2.067 0 0 0 -.598 -1.28l-4.047 -4.048l2.103 -1.412c.726 -.385 1.18 -1.278 1.053 -2.189a2.2 2.2 0 0 0 -1.701 -1.845l-13.524 -3.89a1 1 0 0 0 -1.236 1.24z");
        cur.Fill = Brushes.White;
        cur.Stroke = new SolidColorBrush(Color.FromArgb(0xE6, 0, 0, 0));
        cur.StrokeThickness = 1.2;
        cur.StrokeLineJoin = PenLineJoin.Round;
        cur.Effect = T.Shadow(3, 1, 0.5);
        cur.Visibility = Visibility.Collapsed;
        curLayer.IsHitTestVisible = false;
        curLayer.Children.Add(cur);
        Children.Add(curLayer);

        Surface.Background = Brushes.Transparent;
        Children.Add(Surface);

        statsTx = UI.Tx("", T.Cap, D.Text, false);
        statsTx.FontFamily = T.Mono;
        statsTx.TextTrimming = TextTrimming.None;
        statsTx.LineHeight = 17;
        statsBox.Child = statsTx;
        statsBox.Background = new SolidColorBrush(Color.FromArgb(0xCC, 0, 0, 0));
        statsBox.CornerRadius = new CornerRadius(10);
        statsBox.Padding = new Thickness(12, 9, 12, 10);
        // Левый нижний угол: сверху по центру стоят подсказка и выезжающая панель,
        // и тёмные слои слипались с ней в одно пятно. Внизу больше ничего нет.
        statsBox.Margin = new Thickness(12, 0, 0, 12);
        statsBox.HorizontalAlignment = HorizontalAlignment.Left;
        statsBox.VerticalAlignment = VerticalAlignment.Bottom;
        statsBox.IsHitTestVisible = false;
        statsBox.Visibility = Visibility.Collapsed;
        Children.Add(statsBox);

        hintTx = UI.Tx("", T.Body, D.Text, false);
        hint.Child = hintTx;
        hint.Background = D.Veil;
        hint.CornerRadius = new CornerRadius(10);
        hint.Padding = new Thickness(14, 7, 14, 8);
        hint.Margin = new Thickness(0, 58, 0, 0);
        hint.HorizontalAlignment = HorizontalAlignment.Center;
        hint.VerticalAlignment = VerticalAlignment.Top;
        hint.IsHitTestVisible = false;
        hint.Opacity = 0;
        Children.Add(hint);
        hintTimer.Tick += delegate
        {
            hintTimer.Stop();
            hint.BeginAnimation(OpacityProperty, new DoubleAnimation(0, TimeSpan.FromMilliseconds(250)));
        };

        // Плашка ожидания: кольцо и суть, строкой ниже — сколько уже нет ответа,
        // под ними выход. Статичная надпись через минуту выглядела зависанием, а
        // выйти без картинки можно было только через спрятанную панель. Так же у
        // RDP («Reconnecting…» с Cancel), Parsec и Moonlight.
        plaqueSpin = UI.Spinner(16, D.Text);
        // По первой строке: у длинной надписи кольцо не съезжает к её середине.
        plaqueSpin.VerticalAlignment = VerticalAlignment.Top;
        plaqueSpin.Margin = new Thickness(0, 2, 8, 0);
        plaqueTx = UI.Tx("", T.Body, D.Text, false);
        plaqueTx.TextWrapping = TextWrapping.Wrap;
        plaqueTx.TextTrimming = TextTrimming.None;
        plaqueTx.TextAlignment = TextAlignment.Center;
        plaqueTx.MaxWidth = 520;
        plaqueRow = new StackPanel();
        StackPanel pr = plaqueRow;
        pr.Orientation = Orientation.Horizontal;
        pr.HorizontalAlignment = HorizontalAlignment.Center;
        pr.Children.Add(plaqueSpin);
        pr.Children.Add(plaqueTx);
        plaqueSub = UI.Tx("", T.Cap, D.Sub, false);
        plaqueSub.HorizontalAlignment = HorizontalAlignment.Center;
        plaqueSub.Margin = new Thickness(0, 3, 0, 0);
        // Причина обрыва — тем же мелким серым, что «Нет ответа», строкой ниже.
        plaqueWhy = UI.Tx("", T.Cap, D.Sub, false);
        plaqueWhy.TextWrapping = TextWrapping.Wrap;
        plaqueWhy.TextTrimming = TextTrimming.None;
        plaqueWhy.MaxWidth = 496;
        plaqueWhy.Visibility = Visibility.Collapsed;
        BPlaqueOff = new DBtn("Отключиться", true);
        BPlaqueOff.HorizontalAlignment = HorizontalAlignment.Center;
        BPlaqueOff.Margin = new Thickness(0, 10, 0, 0);
        StackPanel pv = new StackPanel();
        pv.Children.Add(pr);
        pv.Children.Add(plaqueSub);
        pv.Children.Add(plaqueWhy);
        pv.Children.Add(BPlaqueOff);
        plaque.Child = pv;
        plaque.Background = D.Veil;
        plaque.CornerRadius = new CornerRadius(12);
        plaque.Padding = new Thickness(18, 11, 18, 12);
        plaque.HorizontalAlignment = HorizontalAlignment.Center;
        plaque.VerticalAlignment = VerticalAlignment.Center;
        // Плашку ловит мышь: на ней кнопка, а щелчок мимо кнопки не должен
        // уйти компьютеру сквозь неё.
        plaque.Visibility = Visibility.Collapsed;
        Children.Add(plaque);

        // Панель как у «Подключения к удалённому рабочему столу»: узкая, по центру
        // сверху, выезжает, когда мышь подходит к верхнему краю. Постоянно видимая
        // полоса отъедала бы высоту у экрана компьютера.
        // Кнопки — группами, между группами черта: выбор качества | режимы, которые
        // включаются и выключаются | разовая команда | выход. Ширина панели от
        // подписей не зависит, и «Отключиться» не уезжает из-под руки.
        row.Orientation = Orientation.Horizontal;
        BQuality = Add(row, new DBtn("Качество: Обычно", false), "Качество видео, частота кадров и битрейт", Tabler.Adjustments, null);
        BQuality.SetDrop();
        string[] ql = new string[Q.Names.Length + 1];
        for (int i = 0; i < Q.Names.Length; i++) ql[i] = "Качество: " + Q.Names[i];
        ql[Q.Names.Length] = "Качество: Свой";
        BQuality.FitWidest(ql);
        Sep(row, new Thickness(4, 0, 4, 0));
        BSound = Add(row, new DBtn("Звук", false), "Звук компьютера на этом ноутбуке", Tabler.VolumeOff, Tabler.Volume);
        BCapture = Add(row, new DBtn("Захват мыши", false), "Мышь ведётся по сдвигам — для игр и трёхмерных программ. Отпустить: Ctrl+Alt+Shift+Z",
                       Tabler.Pointer, null);
        BKeys = Add(row, new DBtn("Все клавиши", false), "Во весь экран Alt+Tab, Win, Alt+F4 и Ctrl+Esc уходят компьютеру. Выйти: Ctrl+Alt+Shift+Q",
                    Tabler.Keyboard, null);
        // Геймпад — только когда он подключён к ноутбуку. Подпись — режим, в
        // котором он сейчас на компьютере; щелчок — переключить. Синяя — режим
        // игры: в столбике значков иначе не было бы видно, какой из двух.
        BPad = Add(row, new DBtn("Геймпад", false), "Режим игры — геймпад уходит в игры как геймпад; режим мыши — им водят указатель. Щелчок — переключить",
                   Tabler.DeviceGamepad2, null);
        BPad.FitWidest("Геймпад", "Геймпад: игра", "Геймпад: мышь");
        BPad.Visibility = Visibility.Collapsed;
        BStats = Add(row, new DBtn("Статистика", false), "Кадры, задержка, поток. Ctrl+Alt+Shift+S", Tabler.ChartBar, null);
        BFull = Add(row, new DBtn("Весь экран", false), "F11 или двойной щелчок по заголовку окна", Tabler.Maximize, Tabler.Minimize);
        BFull.FitWidest("Весь экран", "Окно");
        Sep(row, new Thickness(4, 0, 4, 0));
        BCad = Add(row, new DBtn("Ctrl+Alt+Del", false), "Послать Ctrl+Alt+Del компьютеру", Tabler.ShieldLock, null);
        // Общий буфер текста (идея из TwinDesk, код свой): щелчок — меню из двух пунктов.
        BFiles = Add(row, new DBtn("Файлы", false), "Открыть обмен или перетащить файлы на трансляцию", Tabler.FolderIcon, null);
        BClip = Add(row, new DBtn("Буфер", false), "Буфер текста", Tabler.Clipboard, null);
        Sep(row, new Thickness(4, 0, 4, 0));
        BOff = Add(row, new DBtn("Отключиться", true), null, Tabler.PlugX, null);
        bar.Child = row;
        bar.Background = D.Bar;
        bar.BorderBrush = D.BtnLine;
        bar.BorderThickness = new Thickness(1, 0, 1, 1);
        bar.CornerRadius = new CornerRadius(0, 0, 12, 12);
        bar.Padding = new Thickness(8, 6, 8, 7);
        bar.HorizontalAlignment = HorizontalAlignment.Center;
        bar.VerticalAlignment = VerticalAlignment.Top;
        // Тень — у панели и у каждого язычка, а не у всей полосы во всю ширину окна:
        // видео перерисовывает окно каждый кадр, и тень пересчитывалась бы по всей ширине.
        bar.Effect = T.Shadow(12, 2, 0.35);

        // Отметки — справа от панели, каждая в своём язычке того же вида. Внутри
        // панели они меняли её ширину, и вся панель сдвигалась.
        extras.Orientation = Orientation.Horizontal;
        extras.HorizontalAlignment = HorizontalAlignment.Left;
        extras.VerticalAlignment = VerticalAlignment.Top;
        extras.Margin = new Thickness(8, 0, 0, 0);
        // Кнопки микрофона на ноутбуке нет — он на клавише. Но включённый должно
        // быть видно: синяя отметка есть, только пока микрофон включён; щелчок — выключить.
        BMic = Extra(new DBtn("Микрофон", false), Tabler.Microphone);
        BMic.On = true;
        BMic.Visibility = Visibility.Collapsed;
        // Появляется, когда новая версия скачана; по щелчку — меню ниже.
        BUpd = Extra(new DBtn("Обновление готово", false), Tabler.Download);
        BUpd.Note = true;
        BUpd.Visibility = Visibility.Collapsed;

        // Три колонки: пустая | панель | отметки. Крайние равны, и панель стоит
        // ровно по центру окна, сколько бы отметок ни было справа.
        barHost.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        barHost.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        barHost.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        Grid.SetColumn(bar, 1);
        barHost.Children.Add(bar);
        Grid.SetColumn(extras, 2);
        barHost.Children.Add(extras);
        barHost.VerticalAlignment = VerticalAlignment.Top;
        barHost.RenderTransform = barT;
        Children.Add(barHost);
        SizeChanged += delegate { FitBar(); };
        extras.SizeChanged += delegate { FitBar(); };

        // Меню отметки «Обновление готово» — не всплывающее окно, а часть окна
        // просмотра: так его видно и в снимках (--shot).
        StackPanel um = new StackPanel();
        // «Скачана версия…» — суть меню, а не пояснение: основным цветом, иначе
        // она бледнее кнопки под ней.
        updMenuTx = UI.Tx("", T.Body, D.Text, false);
        updMenuTx.TextWrapping = TextWrapping.Wrap;
        updMenuTx.TextTrimming = TextTrimming.None;
        updMenuTx.LineHeight = 20;
        updMenuTx.MaxWidth = 270;
        um.Children.Add(updMenuTx);
        // Кнопка закрывает просмотр (подмена встаёт на списке) — так и названа:
        // «Перезапустить» обещало, что картинка мигнёт и вернётся.
        BRestart = new DBtn("Закрыть и обновить", false);
        BRestart.Margin = new Thickness(0, 10, 0, 0);
        BRestart.HorizontalAlignment = HorizontalAlignment.Left;
        um.Children.Add(BRestart);
        updMenu.Child = um;
        updMenu.Background = D.Bar;
        updMenu.BorderBrush = D.BtnLine;
        updMenu.BorderThickness = new Thickness(1);
        updMenu.CornerRadius = new CornerRadius(10);
        updMenu.Padding = new Thickness(14, 11, 14, 12);
        updMenu.HorizontalAlignment = HorizontalAlignment.Left;
        updMenu.VerticalAlignment = VerticalAlignment.Top;
        updMenu.Effect = T.Shadow(12, 2, 0.35);
        updMenu.Visibility = Visibility.Collapsed;
        updMenu.MouseLeftButtonDown += delegate(object s, MouseButtonEventArgs e) { e.Handled = true; };
        Children.Add(updMenu);

        // Выпадающий выбор качества — так же частью окна, как меню обновления.
        StackPanel qm = new StackPanel();
        var qTitle = UI.Tx("Качество видео", T.Value, D.Text, true);
        qTitle.Margin = new Thickness(11, 6, 0, 9);
        qm.Children.Add(qTitle);
        for (int i = 0; i < Q.Names.Length; i++)
        {
            int k = i;
            StackPanel it = new StackPanel();
            qNames[i] = UI.Tx(Q.Names[i], T.Body, D.Text, true);
            qNotes[i] = UI.Tx(Q.Notes[i], T.Cap, D.Sub, false);
            qNotes[i].Margin = new Thickness(0, 1, 0, 0);
            qNotes[i].TextWrapping = TextWrapping.Wrap; qNotes[i].TextTrimming = TextTrimming.None;
            it.Children.Add(qNames[i]);
            it.Children.Add(qNotes[i]);
            Border b = new Border();
            var item = new Grid();
            item.ColumnDefinitions.Add(new ColumnDefinition());
            item.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(25) });
            qChecks[i] = UI.Tx("✓", T.Large, Brushes.White, true);
            qChecks[i].HorizontalAlignment = HorizontalAlignment.Right;
            qChecks[i].VerticalAlignment = VerticalAlignment.Center;
            Grid.SetColumn(qChecks[i], 1);
            item.Children.Add(it); item.Children.Add(qChecks[i]);
            b.Child = item;
            b.CornerRadius = new CornerRadius(8);
            b.Padding = new Thickness(11, 6, 11, 7);
            b.Margin = new Thickness(0, i == 0 ? 0 : 3, 0, 0);
            b.Cursor = Cursors.Hand;
            b.MouseEnter += delegate { PaintQ(k, true); };
            b.MouseLeave += delegate { PaintQ(k, false); };
            b.MouseLeftButtonDown += delegate(object s, MouseButtonEventArgs e) { e.Handled = true; };
            b.MouseLeftButtonUp += delegate(object s, MouseButtonEventArgs e)
            {
                e.Handled = true;
                if (QualityPicked != null) QualityPicked(k);
            };
            qItems[i] = b;
            qm.Children.Add(b);
        }
        // Под уровнями — «Расширенные…»: отдельное окошко со всеми настройками.
        Border adv = new Border();
        adv.CornerRadius = new CornerRadius(8);
        adv.Padding = new Thickness(11, 7, 11, 8);
        adv.Margin = new Thickness(0, 4, 0, 0);
        adv.Cursor = Cursors.Hand;
        adv.Background = Brushes.Transparent;
        adv.Child = UI.Tx("Настроить вручную…", T.Body, T.Rgb(0xA0D0FF), true);
        adv.MouseEnter += delegate { adv.Background = D.BtnHover; };
        adv.MouseLeave += delegate { adv.Background = Brushes.Transparent; };
        adv.MouseLeftButtonDown += delegate(object s, MouseButtonEventArgs e) { e.Handled = true; };
        adv.MouseLeftButtonUp += delegate(object s, MouseButtonEventArgs e)
        {
            e.Handled = true;
            if (AdvancedPicked != null) AdvancedPicked();
        };
        Border sepA = new Border();
        sepA.Height = 1; sepA.Background = D.BtnLine; sepA.Margin = new Thickness(6, 4, 6, 0);
        qm.Children.Add(sepA);
        qm.Children.Add(adv);
        qMenu.Child = new ScrollViewer { Content = qm, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Focusable = false };
        qMenu.Background = D.Bar;
        qMenu.BorderBrush = D.BtnLine;
        qMenu.BorderThickness = new Thickness(1);
        qMenu.CornerRadius = new CornerRadius(10);
        qMenu.Padding = new Thickness(5);
        qMenu.Width = 304;
        qMenu.HorizontalAlignment = HorizontalAlignment.Left;
        qMenu.VerticalAlignment = VerticalAlignment.Top;
        qMenu.Effect = T.Shadow(12, 2, 0.35);
        qMenu.Visibility = Visibility.Collapsed;
        qMenu.MouseLeftButtonDown += delegate(object s, MouseButtonEventArgs e) { e.Handled = true; };
        Children.Add(qMenu);
        SetQuality(1);
        SetSide("top");
    }

    void PaintQ(int i, bool hover)
    {
        bool on = i == qSel;
        qChecks[i].Visibility = on ? Visibility.Visible : Visibility.Hidden;
        qItems[i].Background = on ? T.Rgb(0x184675) : hover ? D.BtnHover : Brushes.Transparent;
        qNames[i].Foreground = on ? Brushes.White : D.Text;
        // Голубоватый #DCEBFB на синем давал 2,7:1 — пояснение выбранного таяло.
        qNotes[i].Foreground = on ? Brushes.White : D.Sub;
    }

    /// Какой уровень выбран: подпись кнопки и подсветка в списке.
    public void SetQuality(int i)
    {
        qSel = i >= 0 && i < Q.Names.Length ? i : -1;
        BQuality.Text = "Качество: " + (qSel >= 0 ? Q.Names[qSel] : "Свой");
        for (int k = 0; k < Q.Names.Length; k++) PaintQ(k, false);
    }

    public bool QMenuShown { get { return qMenu.Visibility == Visibility.Visible; } }

    /// Список у кнопки «Качество»: под панелью сверху, над ней снизу, сбоку от столбика.
    public void QMenu(bool show)
    {
        if (!show || !BarShown) { qMenu.Visibility = Visibility.Collapsed; return; }
        UpdMenu(false);
        PlaceMenu(qMenu, BQuality, false);
    }

    /// Новая версия скачана: отметка на панели.
    public void ShowUpd(int code)
    {
        updMenuTx.Text = "Версия " + code + " скачана. Установится, когда закроешь просмотр.";
        BUpd.Visibility = Visibility.Visible;
    }

    public bool UpdMenuShown { get { return updMenu.Visibility == Visibility.Visible; } }

    /// Меню отметки: правым краем по правому краю её язычка (а не кнопки внутри
    /// него). Место считаем по самому язычку: панель по центру, и где он,
    /// зависит от ширины окна.
    public void UpdMenu(bool show)
    {
        if (!show || !BarShown) { updMenu.Visibility = Visibility.Collapsed; return; }
        qMenu.Visibility = Visibility.Collapsed;
        FrameworkElement pill = BUpd.Parent as FrameworkElement;
        PlaceMenu(updMenu, pill ?? BUpd, true);
    }

    /// Меню у кнопки или язычка — со стороны картинки: под панелью сверху, над
    /// панелью снизу, сбоку от столбика слева и справа. rightEdge — правым краем
    /// по правому краю якоря, иначе левым по левому. Свёрнутое меню меряется
    /// нулём, а прежний Margin входит в DesiredSize: сначала показываем и
    /// снимаем сдвиг, потом меряем.
    void PlaceMenu(Border menu, FrameworkElement anchor, bool rightEdge)
    {
        menu.Margin = new Thickness(0);
        if (menu == qMenu)
        {
            menu.Width = Math.Min(304, Math.Max(80, ActualWidth - (Vertical ? 76 : 16)));
            menu.MaxHeight = Math.Max(60, ActualHeight - (Vertical ? 16 : 76));
        }
        menu.Visibility = Visibility.Visible;
        menu.Measure(new Size(double.PositiveInfinity, double.PositiveInfinity));
        double w = menu.DesiredSize.Width, h = menu.DesiredSize.Height;
        double x = 8, y = 48;
        try
        {
            Rect a = RectOf(anchor), b = RectOf(bar);
            if (Vertical)
            {
                x = side == "left" ? b.Right + 12 : b.Left - w - 12;
                y = a.Top;
            }
            else
            {
                x = rightEdge ? a.Right - w : a.Left;
                y = side == "top" ? a.Bottom + 12 : a.Top - h - 12;
            }
        }
        catch { }
        x = Math.Max(8, Math.Min(x, ActualWidth - w - 8));
        y = Math.Max(8, Math.Min(y, ActualHeight - h - 8));
        menu.Margin = new Thickness(x, y, 0, 0);
    }

    DBtn Add(StackPanel row, DBtn b, string tip, string icon, string iconOn)
    {
        b.Tip = tip;
        b.SetIcon(icon, iconOn);
        row.Children.Add(b);
        barBtns.Add(b);
        return b;
    }

    /// Черта между группами. Отступ строки — в Tag: в столбике он ложится сверху и снизу.
    Border Sep(StackPanel row, Thickness m)
    {
        Border sep = new Border();
        sep.Width = 1; sep.Height = 18; sep.Background = D.BtnLine;
        sep.Margin = m;
        sep.Tag = m;
        row.Children.Add(sep);
        seps.Add(sep);
        return sep;
    }

    /// Отметка в своём язычке справа от панели: тот же фон, рамка и скругление.
    DBtn Extra(DBtn b, string icon)
    {
        b.SetIcon(icon, null);
        Border pill = new Border();
        pill.Child = b;
        pill.Background = D.Bar;
        pill.BorderBrush = D.BtnLine;
        pill.BorderThickness = new Thickness(1, 0, 1, 1);
        pill.CornerRadius = new CornerRadius(0, 0, 12, 12);
        pill.Padding = new Thickness(6, 6, 6, 7);
        pill.Margin = new Thickness(0, 0, 6, 0);
        pill.VerticalAlignment = VerticalAlignment.Top;
        pill.Effect = T.Shadow(12, 2, 0.35);
        // Отметку прячет и показывает окно просмотра — язычок следует за ней,
        // иначе на месте выключенного микрофона висел бы пустой язычок.
        System.Windows.Data.Binding vis = new System.Windows.Data.Binding("Visibility");
        vis.Source = b;
        pill.SetBinding(VisibilityProperty, vis);
        extras.Children.Add(pill);
        pills.Add(pill);
        return b;
    }

    // Узкое окно (прилипло к половине экрана ноутбука): подписи меняются на значки
    // Tabler, подпись — в подсказку. Сначала сжимаются только отметки справа —
    // сама панель при этом не двигается; не хватает и так — вся панель.
    // Панель стоит по центру, поэтому отметкам нужно место с обеих сторон.
    void FitBar()
    {
        // Столбик слева или справа — всегда значками: подписи в столбик заняли бы
        // четверть окна, а имена кнопок остаются в подсказках.
        double room = (Vertical ? ActualHeight : ActualWidth) - 20;
        if (room <= 0) return;
        bool marks = BMic.Visibility == Visibility.Visible || BUpd.Visibility == Visibility.Visible;
        Size free = new Size(double.PositiveInfinity, double.PositiveInfinity);
        double need = 0;
        for (int lvl = Vertical ? 4 : 0; lvl <= 4; lvl++)
        {
            BarLevel(lvl);
            Dirty(bar); Dirty(extras);
            bar.Measure(free);
            extras.Measure(free);
            need = Vertical ? bar.DesiredSize.Height + (marks ? 2 * extras.DesiredSize.Height : 0)
                            : bar.DesiredSize.Width + (marks ? 2 * extras.DesiredSize.Width : 0);
            if (need <= room) break;
        }
        // В совсем маленьком окне сохраняем доступ к краям панели.
        double scale = need > room ? room / need : 1;
        if (Math.Abs(barHost.LayoutTransform.Value.M11 - scale) > 0.0001)
            barHost.LayoutTransform = scale == 1 ? Transform.Identity : new ScaleTransform(scale, scale);
    }

    static void Dirty(DependencyObject o)
    {
        UIElement u = o as UIElement;
        if (u != null) u.InvalidateMeasure();
        int n = VisualTreeHelper.GetChildrenCount(o);
        for (int i = 0; i < n; i++) Dirty(VisualTreeHelper.GetChild(o, i));
    }

    /// 0 — всё подписями; 1 — «Обновление» короткой подписью; 2 — ещё и микрофон
    /// значком; 3 — обе отметки значками; 4 — вся панель значками.
    // Голубая стрелка вниз без слов читалась как «скачать что-то», а не как
    // «обновление ждёт», поэтому перед значком — короткая подпись, полная фраза
    // в подсказке. Синий микрофон узнаётся и без слов — он сжимается раньше.
    // Одна отметка проходит те же ступени: подпись, пока помещается.
    void BarLevel(int lvl)
    {
        BCad.Compact = BFiles.Compact = BClip.Compact = BStats.Compact = BFull.Compact = lvl >= 1;
        BKeys.Compact = BCapture.Compact = BPad.Compact = lvl >= 2;
        BSound.Compact = BOff.Compact = lvl >= 3;
        BQuality.Compact = lvl >= 4;
        bool shortUpd = lvl >= 1 && lvl < 3;
        BUpd.Text = shortUpd ? "Обновление" : "Обновление готово";
        BUpd.Tip = shortUpd ? "Обновление готово" : null;
        BUpd.Compact = lvl >= 3;
        BMic.Compact = lvl >= 2;
    }

    /// Кнопка геймпада: есть, пока он подключён. Ширина панели от неё меняется —
    /// пересчитываем, помещаются ли подписи.
    public void ShowPad(bool on)
    {
        BPad.Visibility = on ? Visibility.Visible : Visibility.Collapsed;
        FitBar();
    }

    /// Режим геймпада на компьютере: 1 — игра, 0 — мышь, -1 — ещё не сказал.
    public void SetPadMode(int m)
    {
        BPad.Text = m == 1 ? "Геймпад: игра" : m == 0 ? "Геймпад: мышь" : "Геймпад";
        BPad.On = m == 1;
    }

    public bool OverBar(Point p)
    {
        if (!BarShown) return false;
        if (UpdMenuShown && Near(updMenu, p, 20)) return true;
        if (QMenuShown && Near(qMenu, p, 20)) return true;
        // Язычки отметок — часть панели: мышь на них не должна её прятать.
        // Запас 20 вокруг и ещё 10 в сторону картинки.
        Rect r = RectOf(bar);
        if (BMic.Visibility == Visibility.Visible || BUpd.Visibility == Visibility.Visible) r.Union(RectOf(extras));
        r.Inflate(20, 20);
        if (side == "top") r.Height += 10;
        else if (side == "bottom") { r.Y -= 10; r.Height += 10; }
        else if (side == "left") r.Width += 10;
        else { r.X -= 10; r.Width += 10; }
        return r.Contains(p);
    }

    Rect RectOf(FrameworkElement e)
    {
        Point o = e.TranslatePoint(new Point(0, 0), this);
        return new Rect(o.X, o.Y, e.ActualWidth, e.ActualHeight);
    }

    bool Near(FrameworkElement e, Point p, double pad)
    {
        Rect r = RectOf(e);
        r.Inflate(pad, pad);
        return r.Contains(p);
    }

    /// Панель уезжает за свой край: сверху и слева — в минус, снизу и справа — в плюс.
    public void ShowBar(bool show, bool animate)
    {
        BarShown = show;
        if (!show) { UpdMenu(false); QMenu(false); }
        bool vert = Vertical;
        double size = vert ? (barHost.ActualWidth > 0 ? barHost.ActualWidth : 48)
                           : (barHost.ActualHeight > 0 ? barHost.ActualHeight : 40);
        double away = size + 12;
        double to = show ? 0 : (side == "top" || side == "left" ? -away : away);
        DependencyProperty axis = vert ? TranslateTransform.XProperty : TranslateTransform.YProperty;
        DependencyProperty other = vert ? TranslateTransform.YProperty : TranslateTransform.XProperty;
        barT.BeginAnimation(other, null);
        barT.SetValue(other, 0.0);
        if (!animate) { barT.BeginAnimation(axis, null); barT.SetValue(axis, to); return; }
        DoubleAnimation a = new DoubleAnimation(to, TimeSpan.FromMilliseconds(160));
        a.EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut };
        barT.BeginAnimation(axis, a);
    }

    /// Мышь у того края окна, из-за которого выезжает панель.
    public bool AtEdge(Point p)
    {
        switch (side)
        {
            case "bottom": return p.Y >= ActualHeight - 6;
            case "left": return p.X <= 6;
            case "right": return p.X >= ActualWidth - 6;
            default: return p.Y <= 6;
        }
    }

    public string Side { get { return side; } }
    bool Vertical { get { return side == "left" || side == "right"; } }

    /// Край окна, у которого живёт панель: top (как у «Подключения к удалённому
    /// рабочему столу»), bottom, left, right. Сверху она закрывала вкладки браузера
    /// на компьютере — выбор в настройках. Слева и справа панель стоит столбиком
    /// значков.
    public void SetSide(string s)
    {
        side = Store.SideOk(s);
        bool vert = Vertical, top = side == "top", left = side == "left";
        row.Orientation = vert ? Orientation.Vertical : Orientation.Horizontal;
        foreach (Border sp in seps)
        {
            Thickness m = (Thickness)sp.Tag;
            if (vert)
            {
                sp.Width = 18; sp.Height = 1;
                sp.Margin = new Thickness(0, m.Left, 0, m.Right);
                sp.HorizontalAlignment = HorizontalAlignment.Center;
            }
            else
            {
                sp.Width = 1; sp.Height = 18;
                sp.Margin = m;
                sp.HorizontalAlignment = HorizontalAlignment.Stretch;
            }
        }
        foreach (DBtn b in barBtns) b.Margin = vert ? new Thickness(0, 3, 0, 3) : new Thickness(3, 0, 3, 0);
        // Рамка и скругление с трёх сторон: четвёртая прижата к краю окна.
        bar.BorderThickness = Edge(1);
        bar.CornerRadius = Round(12);
        bar.Padding = top ? new Thickness(8, 6, 8, 7) : side == "bottom" ? new Thickness(8, 7, 8, 6)
                    : left ? new Thickness(6, 8, 7, 8) : new Thickness(7, 8, 6, 8);
        bar.HorizontalAlignment = vert ? (left ? HorizontalAlignment.Left : HorizontalAlignment.Right) : HorizontalAlignment.Center;
        bar.VerticalAlignment = vert ? VerticalAlignment.Center : (top ? VerticalAlignment.Top : VerticalAlignment.Bottom);
        // Отметки — за панелью по ходу: справа от строки, ниже столбика.
        extras.Orientation = vert ? Orientation.Vertical : Orientation.Horizontal;
        extras.Margin = vert ? new Thickness(0, 8, 0, 0) : new Thickness(8, 0, 0, 0);
        extras.HorizontalAlignment = vert ? bar.HorizontalAlignment : HorizontalAlignment.Left;
        extras.VerticalAlignment = vert ? VerticalAlignment.Top : bar.VerticalAlignment;
        foreach (Border pill in pills)
        {
            pill.BorderThickness = Edge(1);
            pill.CornerRadius = Round(12);
            pill.Padding = top ? new Thickness(6, 6, 6, 7) : side == "bottom" ? new Thickness(6, 7, 6, 6)
                         : left ? new Thickness(6, 6, 7, 6) : new Thickness(7, 6, 6, 6);
            pill.Margin = vert ? new Thickness(0, 0, 0, 6) : new Thickness(0, 0, 6, 0);
            pill.HorizontalAlignment = vert ? bar.HorizontalAlignment : HorizontalAlignment.Left;
            pill.VerticalAlignment = vert ? VerticalAlignment.Top : bar.VerticalAlignment;
        }
        // Три полосы: пустая | панель | отметки. Крайние равны, и панель стоит
        // ровно по середине своей стороны, сколько бы отметок ни было.
        barHost.ColumnDefinitions.Clear();
        barHost.RowDefinitions.Clear();
        if (vert)
        {
            barHost.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
            barHost.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            barHost.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
            Grid.SetColumn(bar, 0); Grid.SetRow(bar, 1);
            Grid.SetColumn(extras, 0); Grid.SetRow(extras, 2);
            barHost.HorizontalAlignment = bar.HorizontalAlignment;
            barHost.VerticalAlignment = VerticalAlignment.Stretch;
        }
        else
        {
            barHost.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            barHost.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            barHost.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            Grid.SetRow(bar, 0); Grid.SetColumn(bar, 1);
            Grid.SetRow(extras, 0); Grid.SetColumn(extras, 2);
            barHost.HorizontalAlignment = HorizontalAlignment.Stretch;
            barHost.VerticalAlignment = bar.VerticalAlignment;
        }
        // Подсказка — под панелью, когда та сверху, иначе у верхнего края.
        // Статистика — в нижнем углу, где панели нет; при панели снизу — в верхнем.
        hint.Margin = top ? new Thickness(0, 58, 0, 0) : new Thickness(0, 16, 0, 0);
        statsBox.HorizontalAlignment = left ? HorizontalAlignment.Right : HorizontalAlignment.Left;
        statsBox.VerticalAlignment = side == "bottom" ? VerticalAlignment.Top : VerticalAlignment.Bottom;
        statsBox.Margin = new Thickness(12);
        FitBar();
        ShowBar(BarShown, false);
    }

    /// Толщина с трёх сторон: у края окна — ноль.
    Thickness Edge(double t)
    {
        return side == "top" ? new Thickness(t, 0, t, t) : side == "bottom" ? new Thickness(t, t, t, 0)
             : side == "left" ? new Thickness(0, t, t, t) : new Thickness(t, t, 0, t);
    }

    /// Скругление двух углов, что смотрят в картинку.
    CornerRadius Round(double r)
    {
        return side == "top" ? new CornerRadius(0, 0, r, r) : side == "bottom" ? new CornerRadius(r, r, 0, 0)
             : side == "left" ? new CornerRadius(0, r, r, 0) : new CornerRadius(r, 0, 0, r);
    }

    /// Плашка посреди окна: s — суть, sub — строка ниже (null — без неё), spin —
    /// кольцо, пока идут попытки, why — причина обрыва мелкой строкой (null — без
    /// неё). «Отключиться» на ней всегда.
    public void ShowPlaque(string s, bool dim, string sub, bool spin) { ShowPlaque(s, dim, sub, spin, null); }

    public void ShowPlaque(string s, bool dim, string sub, bool spin, string why)
    {
        plaqueWhy.Text = why ?? "";
        plaqueWhy.Visibility = why != null ? Visibility.Visible : Visibility.Collapsed;
        plaqueWhy.HorizontalAlignment = spin ? HorizontalAlignment.Left : HorizontalAlignment.Center;
        plaqueWhy.TextAlignment = spin ? TextAlignment.Left : TextAlignment.Center;
        plaqueWhy.Margin = new Thickness(spin ? 24 : 0, 2, 0, 0);
        plaqueTx.Text = s;
        // Рядом с кольцом длинная надпись — абзацем при значке, а не по центру.
        plaqueTx.TextAlignment = spin ? TextAlignment.Left : TextAlignment.Center;
        // И всё под ней — от левого края надписи (кольцо 16 + отступ 8), как у
        // сообщения Windows со значком. По центру «Нет ответа» и «Отключиться»
        // вставали под серединой плашки, а надпись начиналась от кольца — в одной
        // плашке два выравнивания. Без кольца всё по центру, как было.
        HorizontalAlignment ha = spin ? HorizontalAlignment.Left : HorizontalAlignment.Center;
        double indent = spin ? 24 : 0;
        plaqueRow.HorizontalAlignment = ha;
        plaqueSub.HorizontalAlignment = ha;
        plaqueSub.Margin = new Thickness(indent, 3, 0, 0);
        BPlaqueOff.HorizontalAlignment = ha;
        BPlaqueOff.Margin = new Thickness(indent, 10, 0, 0);
        plaqueSub.Text = sub ?? "";
        plaqueSub.Visibility = sub != null ? Visibility.Visible : Visibility.Collapsed;
        plaqueSpin.Visibility = spin ? Visibility.Visible : Visibility.Collapsed;
        plaque.Visibility = Visibility.Visible;
        SetDim(dim);
    }

    public void HidePlaque()
    {
        plaque.Visibility = Visibility.Collapsed;
        SetDim(false);
    }

    /// Картинка притушена под плашкой: у WPF — прозрачностью, у Direct3D — тем
    /// же смешением с фоном в шейдере (поток показа перерисует прежний кадр).
    void SetDim(bool dim)
    {
        Img.Opacity = dim ? 0.45 : 1;
        if (dimmed == dim) return;
        dimmed = dim;
        VideoPipe p = Pipe;
        if (p != null) p.Pres.Poke();
    }

    public bool PlaqueShown { get { return plaque.Visibility == Visibility.Visible; } }

    public void Hint(string s, int ms)
    {
        hintTx.Text = s;
        hint.BeginAnimation(OpacityProperty, null);
        hint.Opacity = 1;
        hintTimer.Stop();
        hintTimer.Interval = TimeSpan.FromMilliseconds(ms);
        hintTimer.Start();
    }

    public void ShowStats(bool on) { statsBox.Visibility = on ? Visibility.Visible : Visibility.Collapsed; }
    public void SetStats(string s) { statsTx.Text = s; }

    public void ShowCursor(bool on) { cur.Visibility = on ? Visibility.Visible : Visibility.Collapsed; }

    /// Для снимков: неподвижная картинка вместо видео.
    public void SetStill(BitmapSource b, int[] geom)
    {
        Img.Source = b;
        stillGeom = geom;
    }

    int[] Geom()
    {
        VideoPipe p = Pipe;
        return p != null ? p.Geom : stillGeom;
    }

    /// Где картинка лежит в окне: сдвиг, масштаб и размер кадра в пикселях.
    bool Fit(out double ox, out double oy, out double sc, out int fw, out int fh)
    {
        ox = oy = sc = 0; fw = fh = 0;
        if (ActualWidth <= 0 || ActualHeight <= 0) return false;
        if (gpuShown) { fw = vidW; fh = vidH; }
        else
        {
            BitmapSource src = Img.Source as BitmapSource;
            if (src == null) return false;
            fw = src.PixelWidth; fh = src.PixelHeight;
        }
        if (fw <= 0 || fh <= 0) return false;
        sc = Math.Min(ActualWidth / fw, ActualHeight / fh);
        ox = (ActualWidth - fw * sc) / 2;
        oy = (ActualHeight - fh * sc) / 2;
        return true;
    }

    static void Area(int[] g, int fw, int fh, out int vx, out int vy, out int vw, out int vh, out int sw, out int sh)
    {
        if (g == null || g[2] <= 0 || g[3] <= 0 || g[4] <= 0 || g[5] <= 0)
        {
            vx = 0; vy = 0; vw = fw; vh = fh; sw = fw; sh = fh;
            return;
        }
        vx = g[0]; vy = g[1]; vw = g[2]; vh = g[3]; sw = g[4]; sh = g[5];
    }

    /// Точка в окне → место на экране компьютера (0…1 от всего экрана). Картинка
    /// вписана с полями, а в кадре может быть только кусок экрана — учитываем оба.
    public bool ToScreen(Point p, out double nx, out double ny)
    {
        nx = ny = 0;
        double ox, oy, sc;
        int fw, fh;
        if (!Fit(out ox, out oy, out sc, out fw, out fh)) return false;
        double fx = (p.X - ox) / sc, fy = (p.Y - oy) / sc;
        if (fx < 0 || fy < 0 || fx >= fw || fy >= fh) return false;
        int vx, vy, vw, vh, sw, sh;
        Area(Geom(), fw, fh, out vx, out vy, out vw, out vh, out sw, out sh);
        nx = Math.Max(0, Math.Min(1, (vx + fx * vw / fw) / sw));
        ny = Math.Max(0, Math.Min(1, (vy + fy * vh / fh) / sh));
        return true;
    }

    /// Курсор компьютера (в его точках) → место стрелки в окне.
    public void PlaceCursor(double cx, double cy)
    {
        double ox, oy, sc;
        int fw, fh;
        if (!Fit(out ox, out oy, out sc, out fw, out fh)) return;
        int vx, vy, vw, vh, sw, sh;
        Area(Geom(), fw, fh, out vx, out vy, out vw, out vh, out sw, out sh);
        double px = ox + (cx - vx) * fw / vw * sc, py = oy + (cy - vy) * fh / vh * sc;
        Canvas.SetLeft(cur, Math.Round(px - HotX));
        Canvas.SetTop(cur, Math.Round(py - HotY));
    }

    /// Прямоугольник картинки в точках экрана ноутбука — для ClipCursor.
    public bool PictureOnScreen(out Point tl, out Point br)
    {
        tl = br = new Point();
        double ox, oy, sc;
        int fw, fh;
        if (!Fit(out ox, out oy, out sc, out fw, out fh)) return false;
        try
        {
            tl = PointToScreen(new Point(ox, oy));
            br = PointToScreen(new Point(ox + fw * sc, oy + fh * sc));
            return true;
        }
        catch { return false; }
    }

    public event Action FrameShown;

    public void TakeConv(out double avg, out double max)
    {
        lock (clk) { avg = convN > 0 ? convSum / convN : 0; max = convMax; convSum = 0; convMax = 0; convN = 0; }
    }

    /// Поток показа: запираем задний буфер картинки на диспетчере, пишем в него
    /// прямо отсюда и отпираем снова на диспетчере — без лишней копии кадра.
    public void Show(Presenter.Frm f)
    {
        if (Closed || !f.Current) return;
        if (GpuShow(f)) return;
        // Сам Frm к моменту вызова на UI уже мог вернуться в пул.
        Presenter source = f.Owner;
        int epoch = f.Epoch;
        WriteableBitmap wb = null;
        IntPtr back = IntPtr.Zero;
        int stride = 0, w = f.W, h = f.H;
        try
        {
            Dispatcher.Invoke(new Action(delegate
            {
                if (Closed || (source != null && !source.Current(epoch))) return;
                if (bmp == null || bmp.PixelWidth != w || bmp.PixelHeight != h)
                {
                    bmp = new WriteableBitmap(w, h, 96, 96, PixelFormats.Bgr32, null);
                    Img.Source = bmp;
                }
                wb = bmp;
                wb.Lock();
                back = wb.BackBuffer;
                stride = wb.BackBufferStride;
            }), DispatcherPriority.Render);
        }
        catch { return; }
        if (wb == null) return;
        try
        {
            double t0 = Clock.MsF;
            if (f.Nv12) Yuv.Convert(f.Data, w, h, back, stride, f.Tab);
            else Yuv.CopyRows(back, stride, f.Data, w, h);
            double dt = Clock.MsF - t0;
            lock (clk) { convSum += dt; convN++; if (dt > convMax) convMax = dt; }
        }
        finally
        {
            Dispatcher.BeginInvoke(new Action(delegate
            {
                if (source != null && !source.Current(epoch)) { wb.Unlock(); return; }
                try { wb.AddDirtyRect(new Int32Rect(0, 0, w, h)); } catch { }
                wb.Unlock();
                FramesShown++;
                Action a = FrameShown;
                if (a != null) a();
            }), DispatcherPriority.Render);
        }
    }

    // ---------- вывод через Direct3D (поток показа) ----------

    // Запуск и отрисовка всегда выполняются на одном потоке Presenter.
    // Если ранняя попытка не удалась, оставляем обычную попытку при первом кадре.
    bool gpuPrepared;
    bool PrepareGpu(bool early)
    {
        if (Closed || gpuOff || !GpuAllowed) return false;
        if (gpu == null)
        {
            IntPtr l = LayerHwnd, v = ViewHwnd;
            if (l == IntPtr.Zero || v == IntPtr.Zero) return false;
            string err;
            if (early && gpuPrepared) return false;
            gpuPrepared = true;
            gpu = Gpu.Create(l, v, out err);
            if (gpu == null)
            {
                if (!early) GpuFail("не запустился: " + err);
                return false;
            }
            if (Closed) { gpu.Dispose(); gpu = null; return false; }
            OutInfo = gpu.Info;
            Diag.Log("вывод: " + gpu.Info);
        }
        return true;
    }

    /// Подложка становится видимой только после первого настоящего кадра.
    bool GpuShow(Presenter.Frm f)
    {
        if (!PrepareGpu(false)) return false;
        double t0 = Clock.MsF;
        string e;
        if (!gpu.Draw(f, dimmed ? 0.55f : 0, out e)) { GpuFail(e); return false; }
        if (!gpu.Presented) return true;
        double dt = Clock.MsF - t0;
        lock (clk) { convSum += dt; convN++; if (dt > convMax) convMax = dt; }
        vidW = f.W; vidH = f.H;
        if (!gpuShown)
        {
            gpuShown = true;
            Dispatcher.BeginInvoke(new Action(delegate { GoGpu(true); }));
        }
        Dispatcher.BeginInvoke(new Action(delegate
        {
            FramesShown++;
            Action a = FrameShown;
            if (a != null) a();
        }));
        return true;
    }

    public void Idle()
    {
        if (Closed || gpuOff) return;
        Gpu g = gpu;
        if (g == null) { PrepareGpu(true); return; }
        if (!gpuShown) return;
        string err;
        if (!g.Draw(null, dimmed ? 0.55f : 0, out err)) GpuFail("перерисовка: " + err);
    }

    public void Done()
    {
        Gpu g = gpu;
        gpu = null;
        if (g != null) g.Dispose();
        try
        {
            Dispatcher.BeginInvoke(new Action(delegate
            {
                Action a = GpuDone;
                if (a != null) a();
            }));
        }
        catch { }
    }

    /// Direct3D не поднялся или сломался посреди показа: записать почему и
    /// молча вернуться к WriteableBitmap — следующий кадр пойдёт уже им.
    void GpuFail(string why)
    {
        gpuOff = true;
        Gpu g = gpu;
        gpu = null;
        if (g != null) { try { g.Dispose(); } catch { } }
        OutInfo = "WPF (Direct3D не вышел: " + why + ")";
        Diag.Log("вывод через Direct3D не вышел, дальше через WPF: " + why);
        if (gpuShown)
        {
            gpuShown = false;
            Dispatcher.BeginInvoke(new Action(delegate { GoGpu(false); }));
        }
    }

    /// Поток окна: картинку рисует подложка — фон и картинка WPF ей больше не
    /// нужны (иначе закрыли бы её), либо наоборот — всё как было.
    void GoGpu(bool on)
    {
        if (on && (Closed || gpuOff)) return;
        Background = on ? (Brush)Brushes.Transparent : D.Bg;
        Img.Visibility = on ? Visibility.Collapsed : Visibility.Visible;
        if (on) { Img.Source = null; bmp = null; }
        Action<bool> a = GpuState;
        if (a != null) a(on);
    }
}

/// Окно просмотра: сеанс с компьютером, ввод, полный экран, захват мыши и клавиш.
sealed class ViewWin : Window, ISessionListener
{
    [StructLayout(LayoutKind.Sequential)] struct RAWINPUTDEVICE { public ushort UsagePage, Usage; public int Flags; public IntPtr Target; }
    [StructLayout(LayoutKind.Sequential)] struct RECT { public int L, T, R, B; }
    [StructLayout(LayoutKind.Sequential)] struct KBD { public int Vk, Scan, Flags, Time; public IntPtr Extra; }
    delegate IntPtr LLProc(int code, IntPtr w, IntPtr l);

    [DllImport("user32.dll")] static extern bool RegisterRawInputDevices(RAWINPUTDEVICE[] d, int n, int size);
    [DllImport("user32.dll")] static extern int GetRawInputData(IntPtr h, int cmd, IntPtr data, ref int size, int headerSize);
    [DllImport("user32.dll")] static extern bool ClipCursor(ref RECT r);
    [DllImport("user32.dll", EntryPoint = "ClipCursor")] static extern bool ClipCursorOff(IntPtr r);
    [DllImport("user32.dll", SetLastError = true)] static extern IntPtr SetWindowsHookEx(int id, LLProc proc, IntPtr mod, int thread);
    [DllImport("user32.dll")] static extern bool UnhookWindowsHookEx(IntPtr h);
    [DllImport("user32.dll")] static extern IntPtr CallNextHookEx(IntPtr h, int code, IntPtr w, IntPtr l);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("kernel32.dll")] static extern IntPtr GetModuleHandle(string name);
    [DllImport("user32.dll")] static extern IntPtr WindowFromPoint(GPoint p);
    [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr h, int flags);

    readonly Store store;
    readonly Pc pc;
    readonly List<Url> urls;
    readonly string pcName;
    readonly ViewUi ui = new ViewUi();
    Session ses;
    InputLink inp;
    VideoLink vid;
    AudioLink aud;
    VideoPipe pipe;
    SoundPipe snd;
    MicLink mic;
    MicCap cap;
    bool micOn, micLlDown;
    // Клавиша микрофона держится, и было ли за это время что-то ещё нажато (Н-8).
    bool micDown, micCombo;
    // Почему микрофон не работает — для статистики, пока не включили снова.
    string micNote = "";
    readonly DispatcherTimer micWait = new DispatcherTimer();
    long lastMicPk;
    // Геймпад ноутбука и его режим на компьютере: 1 — игра, 0 — мышь, -1 —
    // компьютер ещё не сказал (или программа на нём старая и не знает).
    Pad pad;
    int padMode = -1;
    readonly DispatcherTimer padWait = new DispatcherTimer();
    public bool AuthFailed;
    bool full, captured, statsOn, everUp, viewAsked, closing;
    // Захват включила игра (спрятала курсор), а не человек; отпустил сам
    // сочетанием — не захватываем снова, пока курсор не появится.
    bool autoCap, autoBlocked;
    long connectAt, downSince = -1, barAway;
    WindowState prevState = WindowState.Normal;
    IntPtr hwnd;
    IntPtr hook;
    LLProc hookProc;
    readonly HashSet<int> held = new HashSet<int>();
    readonly HashSet<int> llDown = new HashSet<int>();
    readonly HashSet<string> btns = new HashSet<string>();
    readonly DispatcherTimer tick = new DispatcherTimer(), barTimer = new DispatcherTimer();
    long lastT, lastDec, lastFrames, lastBytes, lastPk, lastShown;
    // Сторож картинки: сколько его переоткрытий уже видели и до каких пор молчать о связи.
    int seenStalls;
    long quietUntil;
    volatile Dictionary<string, object> lastStat;
    volatile bool statBusy;
    bool soundHinted;
    double lastRender;
    // Подложка с видео (вывод через Direct3D). Уничтожается, когда закрылось
    // окно и поток показа отпустил Direct3D, — что бы ни случилось раньше.
    VideoLayer layer;
    bool layerFree, winGone;
    /// Открыть статистику сразу (проверка --view).
    public bool StatsAtStart;
    /// Открыть «Расширенные» сразу (проверка --view-adv): посмотреть окошко без щелчков.
    public bool AdvAtStart;

    public ViewWin(Store store, Pc pc, List<Url> urls, string name)
    {
        this.store = store; this.pc = pc; this.urls = urls; pcName = name;
        Title = name + " — Компьютер рядом";
        Background = D.Bg;
        FontFamily = T.UI;
        UseLayoutRounding = true;
        Rect wa = SystemParameters.WorkArea;
        Width = Math.Min(1440, wa.Width * 0.86);
        Height = Math.Min(900, wa.Height * 0.86);
        MinWidth = 480; MinHeight = 320;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Native.Chrome(this, true);
        SourceInitialized += delegate { Native.NoBorder(this); };
        Content = ui;
        // Подложка для вывода через Direct3D. Создаётся до показа окна: окно
        // просмотра встаёт «во владение» к ней и поэтому всегда над ней.
        if (store.Render == "wpf")
        {
            ui.OutInfo = "WPF (так задано в настройках: render=wpf)";
            Diag.Log("вывод через WPF — так задано в настройках (render=wpf)");
        }
        else
        {
            string le;
            layer = VideoLayer.Create(out le);
            if (layer != null) new WindowInteropHelper(this).Owner = layer.Hwnd;
            else
            {
                ui.OutInfo = "WPF (подложка не создалась: " + le + ")";
                Diag.Log("подложка не создалась, вывод через WPF: " + le);
            }
        }
        ui.GpuState += OnGpuState;
        ui.GpuDone += delegate { layerFree = true; DropLayer(); };
        Closed += delegate
        {
            winGone = true;
            if (pipe == null) layerFree = true;
            DropLayer();
        };
        ui.SetSide(store.BarSide);
        InputMethod.SetIsInputMethodEnabled(this, false);

        ui.BSound.Clicked += ToggleSound;
        ui.BMic.Clicked += delegate { MicSet(false); };
        // Старая программа на компьютере канал /wsm может и открыть (или не
        // ответить на «on»), а голос никуда не пойдёт. Молчать об этом нельзя.
        micWait.Interval = TimeSpan.FromSeconds(4);
        micWait.Tick += delegate
        {
            micWait.Stop();
            if (!micOn || mic == null || mic.Ok) return;
            // Канала нет вовсе — это обрыв связи (о нём и так говорит плашка), а не старая программа.
            MicFail(mic.IsUp ? "Компьютер не отвечает на микрофон — возможно, программа на нём старая"
                             : "Нет связи с компьютером — микрофон выключен");
        };
        ui.BCapture.Clicked += delegate
        {
            if (captured) { if (autoCap) autoBlocked = true; autoCap = false; CaptureOff(); }
            else { autoCap = false; CaptureOn(); }
        };
        ui.BKeys.Clicked += delegate
        {
            store.AllKeys = !store.AllKeys;
            store.Save();
            UpdateHook();
            SyncBar();
            ui.Hint(store.AllKeys ? (full ? "Все клавиши уходят компьютеру. Выйти — Ctrl+Alt+Shift+Q"
                                          : "Включено: заработает во весь экран")
                                  : "Alt+Tab и Win снова работают на этом ноутбуке", 3000);
        };
        ui.BCad.Clicked += delegate { Cmd("c=v&k=46&m=ca"); ui.Hint("Ctrl+Alt+Del отправлено", 1800); };
        ui.BClip.Clicked += delegate { ClipMenu(); };
        ui.BFiles.Clicked += delegate { OpenSessionFiles(null); };
        AllowDrop=true;
        PreviewDragOver+=delegate(object from,DragEventArgs e){
            if(!e.Data.GetDataPresent(DataFormats.FileDrop))return;
            e.Handled=true;e.Effects=ses==null?DragDropEffects.None:DragDropEffects.Copy;
        };
        PreviewDrop+=delegate(object from,DragEventArgs e){
            if(!e.Data.GetDataPresent(DataFormats.FileDrop))return;
            e.Handled=true;
            try{OpenSessionFiles((string[])e.Data.GetData(DataFormats.FileDrop));}
            catch{ui.Hint("Не удалось добавить файлы. Открой «Файлы» и выбери их вручную.",3000);}
        };
        Closed+=delegate{if(filePanel!=null)filePanel.Finish();};
        ui.BPad.Clicked += PadToggle;
        // Режим меняет компьютер и отвечает 0xB2. Не ответил — программа там
        // старая и геймпада не знает: сказать, а не молча ничего не делать.
        padWait.Interval = TimeSpan.FromSeconds(3);
        padWait.Tick += delegate
        {
            padWait.Stop();
            if (!closing) ui.Hint("Компьютер не переключил геймпад — возможно, программа на нём старая", 5000);
        };
        ui.BStats.Clicked += ToggleStats;
        // Наборы качества: прежний выбор уровня (store.Quality) становится набором «В дороге».
        qHome = QSet.Load(store.QHome, QSet.HomeDefault);
        qRoad = QSet.Load(store.QRoad, Math.Min(2, store.Quality));
        qDebounce.Interval = TimeSpan.FromMilliseconds(400);
        qDebounce.Tick += delegate { qDebounce.Stop(); PushQuality(); };
        ApplyLocal();
        ui.BQuality.Clicked += delegate { ui.QMenu(!ui.QMenuShown); };
        ui.QualityPicked += delegate(int i)
        {
            ui.QMenu(false);
            SaveSet(QSet.Of(i));
            PushQuality();
            ui.Hint("Качество: " + Q.Names[i] + " — " + Q.Notes[i], 3000);
        };
        ui.AdvancedPicked += delegate { ui.QMenu(false); ShowAdvanced(); };
        ui.BFull.Clicked += delegate { if (full) ExitFull(); else EnterFull(); };
        ui.BOff.Clicked += delegate { Close(); };
        ui.BPlaqueOff.Clicked += delegate { Close(); };
        // Новая версия: отметка на панели. Ставит её главное окно, когда это закроется.
        ui.BUpd.Clicked += delegate { ui.UpdMenu(!ui.UpdMenuShown); };
        ui.BRestart.Clicked += delegate { Close(); };
        Action<int> ready = delegate(int c) { Dispatcher.BeginInvoke(new Action(delegate { if (!closing) ui.ShowUpd(c); })); };
        Upd.Ready += ready;
        Closed += delegate { Upd.Ready -= ready; };
        if (Upd.ReadyCode > Program.Version) ui.ShowUpd(Upd.ReadyCode);

        ui.Surface.MouseMove += OnMove;
        ui.Surface.MouseDown += OnDown;
        ui.Surface.MouseUp += OnUp;
        ui.Surface.MouseWheel += OnWheel;
        PreviewKeyDown += OnKeyDown;
        PreviewKeyUp += OnKeyUp;
        Deactivated += delegate
        {
            ReleaseAll();
            if (captured) CaptureOff();
            // «Держи, чтобы говорить»: отпускание клавиши уйдёт уже другому окну,
            // и микрофон остался бы включённым. Включённый нажатием — не трогаем.
            if (store.MicHold) MicSet(false);
            // Геймпад сам пошлёт «всё отпущено» и заглушит вибрацию.
            if (pad != null) pad.Active = false;
        };
        Activated += delegate { Keyboard.Focus(this); if (pad != null) pad.Active = true; };
        SizeChanged += delegate { if (captured) ClipToPicture(); };
        // Масштаб по мониторам включён только на Windows 10 1703+, а там .NET не
        // ниже 4.7 — DpiChanged у окна есть. Отдельным методом и под try: на
        // старом .NET без него окно открывается как прежде.
        if (Program.PerMonitor) { try { WatchDpi(); } catch { } }
        LocationChanged += delegate { if (captured) ClipToPicture(); };
        SourceInitialized += OnSource;
        Loaded += delegate
        {
            Connect();
            Keyboard.Focus(this);
            if (StatsAtStart && !statsOn) ToggleStats();
            if (AdvAtStart) ShowAdvanced();
        };
        Closing += delegate { Shutdown(); };
        ui.FrameShown += OnFrameShown;
        CompositionTarget.Rendering += OnRender;

        tick.Interval = TimeSpan.FromSeconds(1);
        tick.Tick += delegate { Tick(); };
        barTimer.Interval = TimeSpan.FromMilliseconds(250);
        barTimer.Tick += delegate { BarTick(); };
        SyncBar();
    }

    // ---------- сеанс ----------

    void Connect()
    {
        List<string> al = new List<string>();
        foreach (Url u in urls) al.Add(u.Short());
        Diag.Log("просмотр: подключаюсь к «" + pcName + "», адреса по порядку: " + string.Join(", ", al.ToArray()));
        ses = new Session(urls, pc.Token);
        ses.Listener = this;
        pipe = new VideoPipe();
        pipe.Pres.Target = ui;
        ui.Pipe = pipe;
        pipe.Pres.Start();
        // Создание D3D и компиляция шейдеров идут параллельно подключению.
        // Сигнал потоку показа не блокирует окно или приём видео.
        pipe.Pres.Poke();
        inp = new InputLink(ses);
        pacer = new Pacer(pipe);
        vid = new VideoLink(ses, pacer);
        vid.Timing.Enable(statsOn);
        VideoLink v = vid;
        pipe.PreferH264 = v.PreferH264;
        pipe.NeedKey = delegate { v.Reconnect("декодеру нужен опорный кадр"); };
        ses.Add(inp);
        ses.Add(vid);
        if (store.Sound) StartSound();
        // Канал микрофона открыт с самого начала, а захват — только когда включили:
        // так первое «on» уходит сразу, без рукопожатия.
        mic = new MicLink(ses);
        mic.Reply += delegate(string r) { Dispatcher.BeginInvoke(new Action(delegate { MicReply(r); })); };
        ses.Add(mic);
        // Геймпад — по каналу ввода, двоичными сообщениями рядом с текстовыми.
        InputLink il = inp;
        Pad pd = new Pad(il.PadState);
        pd.Hwnd = hwnd;
        pd.Active = IsActive;
        pd.Connected += delegate(bool on) { Dispatcher.BeginInvoke(new Action(delegate { if (!closing) ui.ShowPad(on); })); };
        il.Rumble += delegate(int l, int sm) { pd.Rumble(l, sm); };
        il.PadMode += delegate(int m, int why) { Dispatcher.BeginInvoke(new Action(delegate { OnPadMode(m, why); })); };
        pad = pd;
        pd.Start();
        ses.Start();
        // Выбор качества — сразу, пока открывается картинка: так компьютер чаще
        // успевает взять его до запуска кодера и не перезапускает его ради нас.
        PushQuality();
        connectAt = Clock.Ms;
        ui.ShowPlaque("Подключаюсь к «" + pcName + "»…", false, null, true);
        tick.Start();
        barTimer.Start();
        // Панель показываем на старте, чтобы было видно, что она есть и где.
        ui.ShowBar(true, false);
        barAway = Clock.Ms + 2500;
    }

    void Shutdown()
    {
        if (closing) return;
        MicSet(false);
        closing = true;
        Diag.Log("просмотр: закрыт" + (AuthFailed ? " — компьютер не принял вход" : ""));
        Diag.Flush();
        if (pacer != null) pacer.Stop();
        if (advWin != null) { try { advWin.Close(); } catch { } }
        ReleaseAll();
        if (pad != null) pad.Stop();
        padWait.Stop();
        CaptureOff();
        HookOff();
        tick.Stop(); barTimer.Stop();
        CompositionTarget.Rendering -= OnRender;
        ui.Closed = true;
        // Подложку прячем сразу: окно вот-вот исчезнет, и без него она висела
        // бы на экране последним кадром.
        if (layer != null) layer.Hide();
        if (pipe != null) pipe.Pres.Stop();
        Session s = ses;
        // Даём отпусканию клавиш уйти по сети и только потом рвём сеанс.
        if (s != null)
        {
            Thread t = new Thread(delegate() { Thread.Sleep(120); s.Stop(); });
            t.IsBackground = true;
            t.Start();
        }
    }

    public void OnLinkState(bool up)
    {
        Dispatcher.BeginInvoke(new Action(delegate
        {
            if (closing) return;
            if (up) Diag.Rare("связь есть", "связь: есть (ввод и картинка открыты" + (downSince >= 0 ? ", не было " + Fmt.Mmss(Clock.Ms - downSince) : "") + ")");
            else Diag.Rare("связь потеряна", "связь: потеряна — ввод: " + LinkWhy(inp) + "; картинка: " + LinkWhy(vid));
            if (up)
            {
                // При каждом подключении — не новее ли программа на компьютере.
                // Фоном и один раз: картинке это не мешает.
                if (!Program.InHost && !everUp && store.UpdAuto && ses != null) Upd.Auto(ses.Url, pc.Token, store.UpdSkip, store);
                everUp = true;
                downSince = -1;
                // И после каждого подключения: компьютер мог перезапуститься и забыть
                // выбор, а если ничего не поменялось, кодер он не трогает. Сеть могла
                // смениться (уехал из дома) — какой набор, спрашиваем заново.
                lock (qLock) { homeKnown = false; qualityEpoch++; }
                PushQuality();
                if (ui.FramesShown > 0) ui.HidePlaque();
            }
            else
            {
                // Захват здесь не снимаем: сюда же приходит падение одной картинки,
                // а её ноутбук переподключает сам за доли секунды (сбой декодера,
                // смена кодека) при живом вводе. Автозахват снимает Tick — вместе
                // с плашкой «Связь потеряна», когда обрыв затянулся (Н-14).
                if (downSince < 0) downSince = Clock.Ms;
            }
        }));
    }

    /// Состояние канала одной строкой для журнала.
    static string LinkWhy(Link l)
    {
        if (l == null) return "нет";
        if (l.IsUp) return "открыт";
        return l.LastError.Length > 0 ? l.LastError : "закрыт";
    }

    /// Причина обрыва простыми словами для плашки: сперва ввод (без него нет
    /// связи вовсе), иначе картинка. null — причины пока нет.
    string LostWhy()
    {
        foreach (Link l in new Link[] { inp, vid })
            if (l != null && !l.IsUp && l.LastPlain.Length > 0) return "Причина: " + l.LastPlain;
        return null;
    }

    public void OnAuthFailed()
    {
        Dispatcher.BeginInvoke(new Action(delegate
        {
            if (closing) return;
            AuthFailed = true;
            Close();
        }));
    }

    void OnFrameShown()
    {
        if (ui.PlaqueShown && ses != null && ses.IsUp) ui.HidePlaque();
    }

    void StartSound()
    {
        if (ses == null || aud != null) return;
        snd = new SoundPipe(true);
        snd.Mute = micOn && store.MicEcho || Program.ViewMute;
        aud = new AudioLink(ses, snd);
        ses.Add(aud);
        soundHinted = false;
    }

    void StopSound()
    {
        AudioLink a = aud;
        aud = null;
        snd = null;
        if (a != null && ses != null) ses.Remove(a);
    }

    void ToggleSound()
    {
        store.Sound = !store.Sound;
        store.Save();
        if (store.Sound) StartSound(); else StopSound();
        SyncBar();
    }

    // ---------- микрофон ----------

    /// Клавиша микрофона нажата или отпущена (автоповтор сюда не доходит).
    /// «Нажал — вкл/выкл» срабатывает при отпускании и только если между
    /// нажатием и отпусканием не было других клавиш (Н-8): правый Ctrl в
    /// Ctrl+Alt+Shift+Q или Ctrl+C — это сочетание, а не щелчок по микрофону.
    /// «Держи, чтобы говорить» включает сразу: держа клавишу, в игре бегают и
    /// жмут другие, — выключают его только служебные сочетания (Hotkey).
    void MicKey(bool down)
    {
        if (closing) return;
        if (down)
        {
            micDown = true;
            micCombo = false;
            if (store.MicHold) MicSet(true);
            return;
        }
        if (!micDown) return;
        micDown = false;
        if (store.MicHold) MicSet(false);
        else if (!micCombo) MicSet(!micOn);
    }

    /// Нажата другая клавиша: если держат клавишу микрофона — это сочетание.
    void MicOther() { if (micDown) micCombo = true; }

    /// Включить или выключить. Захват живёт, только пока включено: иначе Windows
    /// всё время показывала бы значок «программа слушает микрофон».
    void MicSet(bool on)
    {
        if (on == micOn || (on && closing)) return;
        MicLink m = mic;
        if (on)
        {
            if (m == null) return;
            if (m.Old)
            {
                ui.Hint("Компьютер не отвечает на микрофон — возможно, программа на нём старая", 5000);
                return;
            }
            micOn = true;
            micNote = "";
            MicCap c = new MicCap(m.Push);
            c.Failed = delegate(string e)
            {
                Dispatcher.BeginInvoke(new Action(delegate { if (cap == c) MicFail("Микрофон ноутбука недоступен: " + e); }));
            };
            cap = c;
            m.On();
            c.Start();
            micWait.Stop();
            micWait.Start();
            ui.Hint("Микрофон включён", 1500);
        }
        else
        {
            micOn = false;
            micWait.Stop();
            if (m != null) m.Off();
            if (cap != null) { cap.Dispose(); cap = null; }
            ui.Hint("Микрофон выключен", 1500);
        }
        MicSync();
    }

    /// Выключить с объяснением вместо простого «Микрофон выключен».
    void MicFail(string why)
    {
        Diag.Rare("микрофон", "микрофон: выключен — " + why);
        MicSet(false);
        ui.Hint(why, 5000);
    }

    void MicReply(string r)
    {
        if (closing) return;
        if (r == "ok") { if (micOn) micWait.Stop(); return; }
        if (r == "nocable")
        {
            micNote = "нет VB-Cable на компьютере";
            if (micOn) MicFail("На компьютере нет виртуального микрофона — нажми «Установить» в окне программы там");
        }
        else if (r == "taken") { if (micOn) MicFail("Микрофон перешёл на другое устройство"); }
        else if (r == "lost") { if (micOn) MicFail("Связь с компьютером прервалась — микрофон выключен"); }
    }

    /// Отметка на панели и эхо: пока микрофон включён, звук компьютера молчит —
    /// иначе колонки ноутбука уходили бы обратно в микрофон и компьютер слышал
    /// бы сам себя. Настоящего подавления эха WASAPI не даёт; это честная замена.
    void MicSync()
    {
        ui.BMic.Visibility = micOn ? Visibility.Visible : Visibility.Collapsed;
        ui.BMic.Tip = "Микрофон включён (" + KeyName.Of(store.MicVk) + "). Щелчок — выключить";
        SoundPipe s = snd;
        if (s != null) s.Mute = micOn && store.MicEcho || Program.ViewMute;
    }

    // ---------- качество: наборы и «Расширенные» (docs\kachestvo.md) ----------

    QSet qHome, qRoad;
    volatile bool atHome, homeKnown;
    volatile int maxFps = 60;
    Pacer pacer;
    Window advWin;
    Action advRefresh;
    volatile Dictionary<string, object> advStat;
    readonly DispatcherTimer qDebounce = new DispatcherTimer();

    int qualityEpoch;
    QSet pendingQuality;
    QSet Active { get { lock (qLock) return pendingQuality ?? (atHome ? qHome : qRoad); } }
    void PutQuality(QSet q)
    {
        if (atHome) { qHome = q; store.QHome = q.Save(); }
        else { qRoad = q; store.QRoad = q.Save(); }
    }

    // Выбор человека: компьютер отдаёт качество этому ноутбуку сразу (pick).
    bool qPick;

    void SaveSet(QSet q)
    {
        bool save;
        lock (qLock)
        {
            qPick = true;
            save = homeKnown;
            if (save) PutQuality(q);
            else pendingQuality = q;
        }
        if (save) store.Save();
        ApplyLocal();
    }

    /// Что ноутбук делает сам: звук, плавность, кодек (AV1 просим или нет —
    /// сменился выбор, переоткрываем канал картинки) и подпись кнопки.
    void ApplyLocal()
    {
        QSet q = Active;
        AudioOut.Mode = q.Sound;
        VideoLink v = vid;
        VideoLink.ApplyCodec(v, q.Codec, q.GameAt(maxFps));
        Pacer.Mode = q.Smooth;
        if (v != null && v.IsUp && v.AskedAv1 != v.AskAv1)
        {
            Diag.Log("кодек: выбор «" + (q.Codec == 1 ? "AV1" : q.Codec == 2 ? "H.264" : "авто") + "» — переоткрываю картинку, прошу "
                     + (v.AskAv1 ? "H.264 или AV1" : "только H.264"));
            v.Reconnect("смена кодека");
        }
        ui.SetQuality(q.Preset);
        if (advRefresh != null) advRefresh();
    }

    /// Правка в расширенных: набор становится «Своим» (если не совпал с уровнем целиком).
    /// Ползунки — компьютеру через 0,4 с тишины: каждый шаг перезапускал бы кодер.
    void EditSet(Action<QSet> fn, bool sliding)
    {
        QSet q = Active.Copy();
        fn(q);
        // Звук, кодек, плавность и высоту можно менять, сохраняя игровой профиль.
        // Изменив ограничение потока, CQ или кадров, пользователь берёт их на себя.
        if (q.Kbps != Active.Kbps || q.Cq != Active.Cq || q.Fps != Active.Fps || !q.Adapt) q.Game = false;
        q.Preset = q.Match();
        SaveSet(q);
        qDebounce.Stop();
        if (sliding) qDebounce.Start(); else PushQuality();
    }

    void ShowAdvanced()
    {
        if (advWin != null) { advWin.Activate(); return; }
        Window w = new Window();
        w.Owner = this;
        w.Title = "Качество видео";
        // На небольшом экране при крупном масштабе все параметры должны оставаться доступны.
        Rect work = SystemParameters.WorkArea;
        w.Width = Math.Min(500, Math.Max(240, work.Width - 16));
        w.MaxHeight = Math.Max(200, work.Height - 16);
        w.SizeToContent = SizeToContent.Height;
        w.ResizeMode = ResizeMode.NoResize;
        w.WindowStartupLocation = WindowStartupLocation.CenterOwner;
        w.Background = T.Bg;
        w.FontFamily = T.UI;
        w.ShowInTaskbar = false;
        StackPanel v = new StackPanel();
        v.Margin = new Thickness(22, 16, 22, 20);

        TextBlock where = UI.Tx("", T.Cap, T.SubText, false);
        where.TextWrapping = TextWrapping.Wrap; where.TextTrimming = TextTrimming.None;
        StackPanel summary = new StackPanel();
        summary.Children.Add(where);
        TextBlock now = UI.Tx("Сейчас: …", T.Body, T.Text, true);
        now.TextWrapping = TextWrapping.Wrap; now.TextTrimming = TextTrimming.None;
        now.Margin = new Thickness(0, 4, 0, 4);
        summary.Children.Add(now);
        var card = UI.Card(summary);
        card.Padding = new Thickness(14, 10, 14, 8);
        v.Children.Add(card);

        bool sync = false;
        Func<string, TextBlock> head = delegate(string t)
        {
            TextBlock h = UI.Tx(t, T.Body, T.Text, true);
            h.TextWrapping = TextWrapping.Wrap; h.TextTrimming = TextTrimming.None;
            h.Margin = new Thickness(0, 14, 0, 6);
            v.Children.Add(h);
            return h;
        };
        head("Разрешение");
        Seg res = new Seg(new string[] { "0", "1", "1440", "1080", "720" }, new string[] { "Авто", "Родное", "1440", "1080", "720" }, 7);
        res.Picked += delegate(string k) { EditSet(delegate(QSet q) { q.Res = int.Parse(k); }, false); };
        v.Children.Add(res);

        TextBlock fpsT = head("");
        Slider fps = new Slider();
        fps.Minimum = 10; fps.IsSnapToTickEnabled = true; fps.TickFrequency = 1;
        fps.ValueChanged += delegate { if (!sync) EditSet(delegate(QSet q) { q.Fps = (int)fps.Value; }, true); };
        v.Children.Add(fps);

        TextBlock kbT = head("");
        Slider kb = new Slider();
        kb.Minimum = 0; kb.Maximum = 1000;
        kb.ValueChanged += delegate { if (!sync) EditSet(delegate(QSet q) { q.Kbps = QSet.KbpsAt(kb.Value); }, true); };
        v.Children.Add(kb);

        TextBlock cqT = head("");
        Slider cq = new Slider();
        cq.Minimum = 0; cq.Maximum = 20; cq.IsSnapToTickEnabled = true; cq.TickFrequency = 1;
        cq.ValueChanged += delegate { if (!sync) EditSet(delegate(QSet q) { q.Cq = 35 - (int)cq.Value; }, true); };
        v.Children.Add(cq);

        head("Кодек");
        Seg codec = new Seg(new string[] { "0", "1", "2" }, new string[] { "Авто", "AV1", "H.264" });
        codec.Picked += delegate(string k) { EditSet(delegate(QSet q) { q.Codec = int.Parse(k); }, false); };
        v.Children.Add(codec);

        Toggle adapt = new Toggle();
        adapt.Changed += delegate { EditSet(delegate(QSet q) { q.Adapt = adapt.On; }, false); };
        Grid ar = new Grid();
        ar.Margin = new Thickness(0, 16, 0, 0);
        ar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        ar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        TextBlock at = UI.Tx("Подстройка под сеть", T.Body, T.Text, true);
        at.VerticalAlignment = VerticalAlignment.Center;
        ar.Children.Add(at);
        adapt.VerticalAlignment = VerticalAlignment.Center;
        Grid.SetColumn(adapt, 1);
        ar.Children.Add(adapt);
        v.Children.Add(ar);

        head("Звук");
        Seg snd = new Seg(new string[] { "0", "1", "2" }, new string[] { "Авто", "Без заминок", "Вплотную" });
        snd.Picked += delegate(string k) { EditSet(delegate(QSet q) { q.Sound = int.Parse(k); }, false); };
        v.Children.Add(snd);

        head("Плавность картинки");
        Seg smo = new Seg(new string[] { "0", "1", "2" }, new string[] { "Авто", "Плавно", "Сразу" });
        smo.Picked += delegate(string k) { EditSet(delegate(QSet q) { q.Smooth = int.Parse(k); }, false); };
        v.Children.Add(smo);

        TextBlock hint = UI.Tx("", T.Cap, T.SubText, false);
        hint.TextWrapping = TextWrapping.Wrap; hint.TextTrimming = TextTrimming.None; hint.LineHeight = 18;
        hint.Margin = new Thickness(0, 14, 0, 0);
        v.Children.Add(hint);
        ScrollViewer scroll = new ScrollViewer();
        scroll.Resources[typeof(System.Windows.Controls.Primitives.ScrollBar)] = UI.ThinScroll();
        scroll.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
        scroll.HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled;
        scroll.Content = v;
        w.Content = scroll;

        Action drawNow = delegate
        {
            Dictionary<string, object> st = advStat;
            if (st == null) { now.Text = "Сейчас: …"; return; }
            double ew = Js.Num(st, "ew", 0), eh = Js.Num(st, "eh", 0);
            string t = "Сейчас: " + (ew > 0 ? ew + "×" + eh + " · " : "") + Js.Str(st, "fps", "?") + " к/с · "
                       + QSet.Mbit((int)Math.Max(100, Js.Num(st, "out", 0))) + " · " + (Js.Str(st, "codec", "") == "av1" ? "AV1" : "H.264");
            double k = Js.Num(st, "kbps", 0), kw = Js.Num(st, "kbpsw", 0);
            if (kw > 0 && k < kw) t += "\nПодстройка опустила потолок до " + QSet.Mbit((int)k);
            if (Js.Num(st, "mine", 1) == 0)
            {
                string ow = Js.Str(st, "ow", "");
                t += "\nКачество задаёт: " + (ow.Length > 0 ? ow : "другое устройство") + " — щёлкни по картинке, и оно перейдёт сюда";
            }
            Pacer pc = pacer;
            if (pc != null && pc.SmoothMs > 0) t += "\nПлавность: запас " + pc.SmoothMs + " мс";
            now.Text = t;
        };
        advRefresh = delegate
        {
            QSet q = Active;
            sync = true;
            where.Text = (homeKnown ? (atHome ? "Набор «Дома»" : "Набор «В дороге»") : "Набор…") + " · уровень «" + q.Name + "»";
            res.Set(q.Res.ToString());
            int mf = maxFps, f = Math.Min(q.Fps, mf);
            fps.Maximum = mf; fps.Value = f;
            fpsT.Text = "Кадров в секунду: " + f + (f >= mf ? " (столько даёт монитор)" : "");
            kb.Value = QSet.PosOf(q.Kbps);
            kbT.Text = "Максимальный битрейт: " + QSet.Mbit(q.Kbps);
            cq.Value = 35 - q.Cq;
            cqT.Text = "Чёткость сжатия: " + (35 - q.Cq) + " из 20 (больше — чище и толще поток)";
            codec.Set(q.Codec.ToString());
            adapt.On = q.Adapt;
            snd.Set(q.Sound.ToString());
            smo.Set(q.Smooth.ToString());
            hint.Text = (q.Adapt ? "Подстройка опускает поток, когда сеть не тянет, и поднимает обратно."
                                 : "Подстройка выключена: поток держится как задан, даже если сеть не тянет — картинка начнёт отставать.")
                        + "\nЗвук «без заминок» — позже картинки, «вплотную» — чаще прерывается."
                        + "\nПлавность выравнивает кадры маленькой задержкой; «сразу» — как пришёл, так и показан.";
            sync = false;
            drawNow();
        };
        // Свежие цифры раз в полторы секунды, пока окошко открыто.
        DispatcherTimer live = new DispatcherTimer();
        live.Interval = TimeSpan.FromMilliseconds(1500);
        bool busy = false;
        live.Tick += delegate
        {
            Session s = ses;
            if (busy || s == null) return;
            busy = true;
            Url u = s.Url;
            string tok = pc.Token;
            ThreadPool.QueueUserWorkItem(delegate
            {
                try { advStat = Api.Stat(u, tok); } catch { }
                busy = false;
                try { Dispatcher.BeginInvoke(drawNow); } catch { }
            });
        };
        w.Closed += delegate { live.Stop(); advWin = null; advRefresh = null; };
        advWin = w;
        advRefresh();
        live.Start();
        w.Show();
    }

    readonly object qLock = new object();
    bool qBusy, qDirty;
    string qLogged;

    /// Отправить выбор качества (GET /q с пропуском, как страница). Один поток на
    /// все выборы подряд: запросы не обгоняют друг друга, последним уходит последний.
    void PushQuality()
    {
        lock (qLock)
        {
            qDirty = true;
            if (qBusy) return;
            qBusy = true;
        }
        string tok = pc.Token;
        Thread t = new Thread(delegate()
        {
            for (;;)
            {
                lock (qLock)
                {
                    if (!qDirty || closing) { qBusy = false; return; }
                    qDirty = false;
                }
                Session s = ses;
                if (s == null) continue;
                // Первым делом в сеансе — /stat: дома ли ноутбук (какой набор) и
                // сколько кадров даёт монитор компьютера.
                int epoch;
                lock (qLock) epoch = qualityEpoch;
                if (!homeKnown)
                {
                    bool isHome = false;
                    try
                    {
                        Dictionary<string, object> st = Api.Stat(s.Url, tok);
                        // Ответ с пропуском — отсюда, а не из поиска, берутся свежие
                        // адреса компьютера (docs\poisk.md). Прежний их не даёт.
                        store.Readdr(pc, Js.Str(st, "lanurl", ""), Js.Str(st, "homeurl", ""));
                        isHome = Js.Num(st, "athome", 0) == 1;
                        maxFps = (int)Math.Max(30, Js.Num(st, "maxfps", 60));
                        advStat = st;
                    }
                    catch (Exception e) { Diag.Rare("stat", "качество: /stat не ответил — " + e.Message + " (набор «В дороге»)"); }
                    bool persist;
                    lock (qLock)
                    {
                        if (epoch != qualityEpoch || s != ses) continue;
                        atHome = isHome;
                        homeKnown = true;
                        persist = pendingQuality != null;
                        if (persist) { PutQuality(pendingQuality); pendingQuality = null; }
                    }
                    try { Dispatcher.BeginInvoke(new Action(delegate { if (persist) store.Save(); ApplyLocal(); })); } catch { }
                }
                QSet q;
                bool pick;
                lock (qLock)
                {
                    if (epoch != qualityEpoch || s != ses || !homeKnown) continue;
                    q = atHome ? qHome : qRoad;
                    pick = qPick;
                    qPick = false;
                }
                // В журнал — только когда выбор сменился: после каждого
                // переподключения он уходит заново, и строки были бы одинаковые.
                string qs = (atHome ? "набор «Дома»" : "набор «В дороге»") + ", уровень «" + q.Name + "»: " + q.Kbps + " кбит/с, "
                            + Math.Min(q.Fps, maxFps) + " к/с, cq " + q.Cq + ", разрешение " + (q.Res == 0 ? "авто" : q.Res == 1 ? "родное" : q.Res.ToString())
                            + ", подстройка " + (q.Adapt ? "вкл" : "выкл") + ", кодек " + (q.Codec == 1 ? "AV1" : q.Codec == 2 ? "H.264" : "авто");
                if (qs != qLogged) { qLogged = qs; Diag.Log("качество: " + qs + (pick ? " — выбрал человек" : "")); }
                try { Api.Quality(s.Url, tok, q, maxFps, pick); }
                catch (Exception e) { Diag.Rare("q", "качество: компьютер не принял выбор — " + e.Message); }
            }
        });
        t.IsBackground = true;
        t.Start();
    }

    void ToggleStats()
    {
        statsOn = !statsOn;
        ui.ShowStats(statsOn);
        if (vid != null) vid.Timing.Enable(statsOn);
        if (statsOn) ui.SetStats("Собираю…");
        SyncBar();
    }

    // ---------- вывод через Direct3D: подложка ----------

    /// Поток окна: поток показа сказал, что картинку теперь рисует подложка (on),
    /// или что Direct3D отказал и всё вернулось к WPF.
    void OnGpuState(bool on)
    {
        if (layer == null) return;
        if (on && !closing)
        {
            // Сначала подложку с уже нарисованным кадром, потом прозрачность —
            // иначе мелькнуло бы то, что лежит под окном.
            layer.Follow(hwnd, true);
            Native.SeeThrough(this, true);
            Background = Brushes.Transparent;
        }
        else
        {
            Native.SeeThrough(this, false);
            Background = D.Bg;
            layer.Hide();
        }
        VideoPipe p = pipe;
        if (p != null) p.Pres.Poke();
    }

    void DropLayer()
    {
        if (layer == null || !layerFree || !winGone) return;
        layer.Destroy();
        layer = null;
    }

    // ---------- замер задержки ----------
    void SyncBar()
    {
        ui.BSound.On = store.Sound;
        ui.BCapture.On = captured;
        ui.BKeys.On = store.AllKeys;
        ui.BStats.On = statsOn;
        ui.BFull.On = full;
        ui.BFull.Text = full ? "Окно" : "Весь экран";
    }

    // Меню буфера: текст ноутбука → в буфер компьютера, и обратно (/clip).
    Window fileWindow;
    ExchangePanel filePanel;
    void OpenSessionFiles(string[] paths)
    {
        if(ses==null){ui.Hint("Дождись подключения к ПК",2200);return;}
        if(fileWindow==null)
        {
            var window=new Window {Owner=this,WindowStartupLocation=WindowStartupLocation.CenterOwner,MinWidth=380,MinHeight=350};
            UI.Setup(window,"Компьютер рядом · Файлы",570,570);
            var addresses=new List<Url>(urls);
            addresses.Remove(ses.Url);addresses.Insert(0,ses.Url);
            var body=new ExchangePanel(pc,addresses,delegate{window.Hide();Activate();},true);
            body.Update=delegate(string info) {
                if(!window.IsVisible && IsVisible)ui.Hint(info,4000);
                ui.BFiles.Tip=info;
            };
            window.Content=new ScrollViewer{Content=body,VerticalScrollBarVisibility=ScrollBarVisibility.Auto};
            window.Closed+=delegate {body.Finish();fileWindow=null;filePanel=null;};
            fileWindow=window;filePanel=body;
        }
        filePanel.Offer(paths);
        fileWindow.Show();fileWindow.WindowState=WindowState.Normal;fileWindow.Activate();
    }

    void ClipMenu()
    {
        ContextMenu m = new ContextMenu();
        MenuItem to = new MenuItem();
        to.Header = "Текст отсюда — на компьютер";
        to.Click += delegate
        {
            string t = "";
            try { if (System.Windows.Clipboard.ContainsText()) t = System.Windows.Clipboard.GetText(); } catch { }
            if (t.Length == 0) { ui.Hint("В буфере ноутбука нет текста", 2000); return; }
            Session s = ses;
            if (s == null) return;
            Url u = s.Url; string tok = pc.Token;
            ThreadPool.QueueUserWorkItem(delegate
            {
                string msg;
                try
                {
                    Resp r = Http.Post(u, "/clip", tok, Encoding.UTF8.GetBytes(t), 8000);
                    msg = r.Code == 204 || r.Code == 200 ? "Текст на компьютере — вставь там Ctrl+V"
                        : r.Code == 404 ? "На компьютере старая программа — обнови её" : "Компьютер не принял текст";
                }
                catch (Exception e) { msg = "Не отправилось: " + e.Message; }
                Dispatcher.BeginInvoke(new Action(delegate { ui.Hint(msg, 2500); }));
            });
        };
        MenuItem from = new MenuItem();
        from.Header = "Текст с компьютера — сюда";
        from.Click += delegate
        {
            Session s = ses;
            if (s == null) return;
            Url u = s.Url; string tok = pc.Token;
            ThreadPool.QueueUserWorkItem(delegate
            {
                string t = null, err = null;
                try
                {
                    Resp r = Http.Get(u, "/clip", tok, 8000);
                    if (r.Code == 200) t = Encoding.UTF8.GetString(r.Body);
                    else err = r.Code == 404 ? "на компьютере старая программа — обнови её" : "компьютер ответил " + r.Code;
                }
                catch (Exception e) { err = e.Message; }
                Dispatcher.BeginInvoke(new Action(delegate
                {
                    if (err != null) { ui.Hint("Не получилось: " + err, 2500); return; }
                    if (string.IsNullOrEmpty(t)) { ui.Hint("В буфере компьютера нет текста", 2000); return; }
                    try { System.Windows.Clipboard.SetText(t); ui.Hint("Текст с компьютера скопирован", 2000); }
                    catch { ui.Hint("Буфер ноутбука занят — попробуй ещё раз", 2000); }
                }));
            });
        };
        m.Items.Add(to);
        m.Items.Add(from);
        m.PlacementTarget = ui.BClip;
        m.Placement = System.Windows.Controls.Primitives.PlacementMode.Bottom;
        m.IsOpen = true;
    }

    void Cmd(string c)
    {
        InputLink i = inp;
        if (i != null) i.Cmd(c);
    }

    // ---------- геймпад ----------

    void PadToggle()
    {
        InputLink i = inp;
        if (i == null || !i.IsUp) { ui.Hint("Нет связи с компьютером", 2000); return; }
        i.PadToggle();
        padWait.Stop();
        padWait.Start();
    }

    /// Компьютер сказал режим. Подсказка — только когда он сменился, в том числе
    /// сам (игра запустилась или закрылась): иначе непонятно, почему стик вдруг
    /// водит мышью.
    void OnPadMode(int m, int why)
    {
        if (closing) return;
        padWait.Stop();
        if (m != 0 && m != 1) return;
        bool changed = m != padMode;
        padMode = m;
        ui.SetPadMode(m);
        if (changed) ui.Hint((m == 1 ? "Геймпад: режим игры" : "Геймпад: режим мыши") + (why == 0 ? " — автоматически" : ""), 2500);
    }

    /// Раз в секунду: плашки, просьба о целом экране и статистика.
    void Tick()
    {
        long now = Clock.Ms;
        VideoPipe p = pipe;
        if (p == null) return;
        // Сторож картинки (П-9) переоткрыл видеоканал: это не обрыв связи, ввод
        // живёт. Пока он поднимается заново, плашку не показываем и захват не
        // снимаем; не поднялся за 8 с — дальше как при обычном обрыве.
        VideoLink vl = vid;
        if (vl != null && vl.Stalls != seenStalls) { seenStalls = vl.Stalls; quietUntil = now + 8000; }
        bool quiet = now < quietUntil && inp != null && inp.IsUp;
        // Попыток сеанс не считает, поэтому ход ожидания — временем без ответа:
        // идущие секунды показывают, что программа не зависла.
        // Обрыв затянулся — мышь, захваченную нами из-за игры, отпускаем: на плашке
        // человеку нужен курсор, дотянуться до «Отключиться» (Н-14). Короткое
        // переподключение картинки захват не трогает — камера в игре не дёргается.
        if (downSince >= 0 && now - downSince > 900 && !quiet && captured && autoCap)
        {
            autoCap = false;
            CaptureOff();
            Diag.Log("ввод: связь потеряна дольше 0,9 с, автозахват мыши снят");
        }
        // Обрыв дольше нескольких секунд — мелкой строкой ещё и причина простыми
        // словами: «нет сети», «отказал в соединении» — сразу видно, где искать.
        if (!string.IsNullOrEmpty(p.DecError)) ui.ShowPlaque("Не получается показать картинку: " + p.DecError, false, null, false);
        else if (downSince >= 0 && now - downSince > 900 && everUp && !quiet)
            ui.ShowPlaque("Связь потеряна — подключаюсь заново", true,
                          now - downSince > 10000 ? "Нет ответа " + Fmt.Mmss(now - downSince) : null, true,
                          now - downSince > 3000 ? LostWhy() : null);
        else if (!everUp && now - connectAt > 10000)
            ui.ShowPlaque("Компьютер «" + pcName + "» не отвечает. Проверь, что программа на нём открыта и доступ включён. Пробую снова…", false,
                          "Нет ответа " + Fmt.Mmss(now - connectAt), true, LostWhy());

        int[] g = p.Geom;
        // Кадр — только кусок экрана (его просил телефон, который смотрел до нас).
        // Ноутбук показывает экран целиком — просим целый один раз.
        if (!viewAsked && inp != null && inp.IsUp && g[4] > 0 && (g[2] < g[4] || g[3] < g[5]) && !p.TilesMode)
        {
            viewAsked = true;
            Cmd("c=view&x=0&y=0&w=" + g[4] + "&h=" + g[5]);
        }
        if (inp != null && p.TilesMode && g[4] > 0) inp.Cursor.SetScreen(g[4], g[5], true);

        SoundPipe s = snd;
        if (s != null && !soundHinted)
        {
            if (s.Error.Length > 0)
            {
                soundHinted = true;
                Diag.Log("звук: недоступен — " + s.Error);
                ui.BSound.Tip = "Звук недоступен: " + s.Error;
                ui.Hint("Звук недоступен: " + s.Error + ". Картинка и управление работают.", 5000);
            }
            else if (s.Off)
            {
                soundHinted = true;
                // Окно на ПК теперь называется «Звук и микрофон»: «настроек
                // трансляции» там больше нет, искать их было бы негде.
                ui.Hint("Звук на компьютере выключен — включается там, в окне «Звук и микрофон»", 4000);
            }
        }
        StatsTick(now);
        if (store.DiagOn) DiagSecond(now);
    }

    // ---------- запись проверки ----------
    // Как на Android (ViewActivity.diagSecond): раз в секунду строка в DiagSend,
    // раз в 10 с пачка уходит на компьютер. Свои «прошлые» значения — статистика
    // на экране считает свои.
    readonly DiagSend diag = new DiagSend();
    long dT, dDec, dFrames, dBytes, dPk, dShown, dUnder, dTrims, dFlush, dReset, dSkip, dReplace;
    int dStalls;

    void DiagSecond(long now)
    {
        VideoLink v = vid;
        AudioLink a = aud;
        VideoPipe p = pipe;
        SoundPipe s = snd;
        AudioOut o = s != null ? s.Out : null;
        long fr = v != null ? v.Frames : 0, by = v != null ? v.Bytes : 0, pk = a != null ? a.Packets : 0;
        long dec = p.Decoded, shown = ui.FramesShown, rs = p.Resets;
        long skipped = Interlocked.Read(ref p.Skipped), replaced = Interlocked.Read(ref p.Pres.Dropped);
        long un = o != null ? o.Underruns : 0, tr = o != null ? o.Trims : 0, fl = o != null ? o.Flushes : 0;
        if (dT > 0)
        {
            double sec = Math.Max(0.001, (now - dT) / 1000.0);
            StringBuilder b = new StringBuilder();
            b.Append("видео ").Append(Math.Round((fr - dFrames) / sec)).Append('/').Append(Math.Round((dec - dDec) / sec))
             .Append('/').Append(Math.Round((shown - dShown) / sec)).Append("к/с ")
             .Append(Math.Round((by - dBytes) * 8 / sec / 1000)).Append("кбит/с");
            if (v != null) { b.Append(" пауза≤").Append(v.GapMax); v.GapMax = 0; }
            if (rs > dReset) b.Append(" СБРОС декодера");
            if (v != null && v.Stalls != dStalls) b.Append(" СТОРОЖ: видеоканал переоткрыт, кадров не было");
            b.Append(p.TilesMode ? " jpeg" : string.Equals(p.Codec, "AV1", StringComparison.OrdinalIgnoreCase) ? " av1" : " h264");
            if (skipped > dSkip) b.Append(" пропущено ").Append(skipped - dSkip);
            if (replaced > dReplace) b.Append(" заменено ").Append(replaced - dReplace);
            if (pacer != null && pacer.SmoothMs > 0) b.Append(" плавн ").Append(pacer.SmoothMs).Append("мс");
            if (a != null)
            {
                b.Append(" | звук ").Append(Math.Round((pk - dPk) / sec)).Append("п/с");
                if (o != null)
                {
                    b.Append(' ').Append(o.Diag());
                    if (un > dUnder) b.Append(" ПРОВАЛ×").Append(un - dUnder);
                    if (tr > dTrims) b.Append(" подрезано ").Append(tr - dTrims);
                    if (fl > dFlush) b.Append(" СБРОС очереди");
                }
                else if (s != null && s.Error.Length > 0) b.Append(" ошибка звука");
                if (s != null && s.Mute) b.Append(" заглушён");
            }
            else b.Append(" | звук выкл");
            int fresh = v == null ? -1 : v.Timing.Read(Clock.Ms, true);
            if (fresh >= 0) b.Append(" | запрос→кадр ").Append(fresh).Append("мс");
            diag.Add(b.ToString());
            if (ses != null)
            {
                diag.MaybeSend(ses.Url, ses.Token, "Windows " + Program.Version
                               + ", профиль " + Active.Preset + ", " + (atHome ? "дома" : "в дороге")
                               + ", " + Active.Save() + ", вывод " + (ui.GpuOn ? "Direct3D" : "WPF"));
            }
        }
        dSkip = skipped; dReplace = replaced;
        dT = now; dFrames = fr; dBytes = by; dPk = pk; dDec = dec; dShown = shown; dReset = rs;
        if (v != null) dStalls = v.Stalls;
        dUnder = un; dTrims = tr; dFlush = fl;
    }

    void StatsTick(long now)
    {
        VideoLink v = vid;
        AudioLink a = aud;
        VideoPipe p = pipe;
        long dec = p.Decoded, frames = v != null ? v.Frames : 0, bytes = v != null ? v.Bytes : 0, pk = a != null ? a.Packets : 0;
        long shown = ui.FramesShown;
        if (lastT > 0 && statsOn)
        {
            double sec = Math.Max(0.001, (now - lastT) / 1000.0);
            double da, dm, ca, cm, aa, am;
            int an;
            p.TakeDec(out da, out dm);
            ui.TakeConv(out ca, out cm);
            if (v != null) v.TakeAck(out aa, out am, out an); else { aa = am = 0; }
            Dictionary<string, object> st = lastStat;
            StringBuilder b = new StringBuilder();
            b.Append(p.TilesMode ? "Запасной jpeg" : "Быстрое видео").Append(" · принято ").Append(Math.Round((frames - lastFrames) / sec))
             .Append(", раскодировано ").Append(Math.Round((dec - lastDec) / sec)).Append(", показано ").Append(Math.Round((shown - lastShown) / sec)).Append(" кадров/с");
            if (st != null) b.Append(" (шлёт ").Append(Js.Str(st, "sfps", "?")).Append(")");
            b.Append("\nДекодер ").Append(p.Codec.Length > 0 ? p.Codec + " · " : "").Append(p.DecName.Length > 0 ? p.DecName : "—")
             .Append(p.LowLatency ? ", низкая задержка" : "").Append(p.Resets > 0 ? ", сбросов " + p.Resets : "")
             .Append(p.Av1Error.Length > 0 ? ", AV1 отключён: " + p.Av1Error : "");
            b.Append("\nДекодирование ").Append(Fmt.N1(da)).Append(" мс (макс ").Append(Fmt.N1(dm)).Append(ui.GpuOn ? "), вывод " : "), цвет ")
             .Append(Fmt.N1(ca)).Append(" мс (макс ").Append(Fmt.N1(cm)).Append(")");
            b.Append("\nВывод: ").Append(ui.OutInfo);
            int fresh = v == null ? -1 : v.Timing.Read(Clock.Ms, false);
            if (!p.TilesMode && fresh >= 0) b.Append("\nЗапрос → новый кадр ").Append(fresh).Append(" мс");
            if (p.OutW > 0) b.Append("\nКадр ").Append(p.OutW).Append("×").Append(p.OutH).Append(", ").Append(p.ColorInfo);
            b.Append("\nПоток ").Append(Math.Round((bytes - lastBytes) * 8 / sec / 1000)).Append(" кбит/с");
            if (st != null) b.Append(", потолок ").Append(Js.Str(st, "kbps", "?"));
            QSet qa = Active;
            b.Append("\nКачество «").Append(qa.Name).Append("» (").Append(atHome ? "дома" : "в дороге").Append("): ")
             .Append(Math.Min(qa.Fps, maxFps)).Append(" кадров/с, до ").Append(qa.Kbps).Append(" кбит/с");
            if (st != null && Js.Num(st, "ew", 0) > 0) b.Append(", кадр ").Append(Js.Str(st, "ew", "?")).Append("×").Append(Js.Str(st, "eh", "?"));
            if (pacer != null && pacer.SmoothMs > 0) b.Append("\nПлавность: запас ").Append(pacer.SmoothMs).Append(" мс");
            b.Append("\nПодтверждение кадра ").Append(Fmt.N1(aa)).Append(" мс (макс ").Append(Fmt.N1(am)).Append(")");
            Ws w = v != null ? v.W : null;
            if (w != null && w.RttMs >= 0) b.Append(", круг до компьютера ").Append(w.RttMs).Append(" мс");
            if (st != null) b.Append("\nЗадержка ").Append(Js.Str(st, "lag", "?")).Append(" мс, дорога ").Append(Js.Str(st, "net", "?")).Append(" мс");
            SoundPipe s = snd;
            if (a != null)
            {
                b.Append("\nЗвук ").Append(Math.Round((pk - lastPk) / sec)).Append(" пакетов/с");
                AudioOut o = s != null ? s.Out : null;
                if (o != null) b.Append(", запас ").Append(o.AheadMs).Append(" мс (цель ").Append(o.TargetMs).Append(")")
                                .Append(o.Underruns > 0 ? ", провалов " + o.Underruns : "").Append(o.Flushes > 0 ? ", сбросов " + o.Flushes : "");
                if (s != null && s.Error.Length > 0) b.Append(" — ").Append(s.Error);
            }
            else b.Append("\nЗвук выключен");
            if (s != null && s.Mute) b.Append(" (заглушён, пока говоришь)");
            MicLink ml = mic;
            MicCap mc = cap;
            b.Append("\nМикрофон: ");
            if (micOn && ml != null && ml.Ok)
            {
                b.Append("включён, 16 кГц, ").Append(Math.Round((ml.Packets - lastMicPk) / sec)).Append(" пакетов/с");
                if (ml.Drops > 0) b.Append(", выброшено ").Append(ml.Drops);
            }
            else if (micOn) b.Append("включён, ждёт ответа компьютера");
            else if (micNote.Length > 0) b.Append(micNote);
            else if (ml != null && ml.Old) b.Append("программа на компьютере его не знает (старая)");
            else b.Append("выключен");
            if (micOn && mc != null && mc.Device.Length > 0) b.Append("\n  с «").Append(mc.Device).Append("», ").Append(mc.Format);
            Pad pd = pad;
            if (pd != null && pd.IsConnected)
                b.Append("\nГеймпад: ").Append(padMode == 1 ? "режим игры" : padMode == 0 ? "режим мыши" : "компьютер не сказал режим")
                 .Append(", вибрация ").Append(pd.Rumbled ? "есть" : "нет");
            if (st != null) b.Append("\nСжимает ").Append(Js.Str(st, "enc", "?")).Append(" · экран ").Append(Js.Str(st, "sw", "?")).Append("×").Append(Js.Str(st, "sh", "?"));
            if (ses != null) b.Append("\nАдрес ").Append(ses.Url.Short());
            ui.SetStats(b.ToString());
            if (Program.ViewTest && a != null)
            {
                AudioOut ao = s != null ? s.Out : null;
                Diag.Log("звук: " + Math.Round((pk - lastPk) / sec) + " пакетов/с, всего " + pk + ", ошибок декодера " + (s != null ? s.DecErrors : 0)
                         + (ao != null ? ", запас " + ao.AheadMs + " мс, цель " + ao.TargetMs + ", провалов " + ao.Underruns + ", сбросов " + ao.Flushes + ", подрезано " + ao.Trims : ", вывода нет")
                         + (s != null && s.Error.Length > 0 ? ", ошибка: " + s.Error : "") + (s != null && s.Off ? ", на компьютере выключен" : ""));
            }
            PollStat();
        }
        lastT = now; lastDec = dec; lastFrames = frames; lastBytes = bytes; lastPk = pk; lastShown = shown;
        MicLink mn = mic;
        lastMicPk = mn != null ? mn.Packets : 0;
    }

    void PollStat()
    {
        if (statBusy || ses == null) return;
        statBusy = true;
        Url u = ses.Url;
        string tok = pc.Token;
        Thread t = new Thread(delegate()
        {
            try { lastStat = Api.Stat(u, tok); } catch { }
            statBusy = false;
        });
        t.IsBackground = true;
        t.Start();
    }

    // ---------- панель ----------

    void BarTick()
    {
        AutoCaptureTick();
        if (captured) { if (ui.BarShown) ui.ShowBar(false, true); return; }
        if (!ui.BarShown) return;
        Point p = Mouse.GetPosition(ui);
        bool inside = IsActive && p.X >= 0 && p.Y >= 0 && p.X <= ui.ActualWidth && p.Y <= ui.ActualHeight;
        if (inside && ui.OverBar(p)) { barAway = Clock.Ms + 900; return; }
        if (Clock.Ms > barAway) ui.ShowBar(false, true);
    }

    // ---------- мышь ----------

    void OnMove(object s, MouseEventArgs e)
    {
        Point p = e.GetPosition(ui);
        if (!captured && ui.AtEdge(p) && !ui.BarShown && btns.Count == 0)
        {
            ui.ShowBar(true, true);
            barAway = Clock.Ms + 1200;
        }
        if (captured || inp == null) return;
        double nx, ny;
        if (ui.ToScreen(p, out nx, out ny)) inp.Abs(nx, ny);
    }

    static string BtnOf(MouseButton b)
    {
        if (b == MouseButton.Left) return "l";
        if (b == MouseButton.Right) return "r";
        if (b == MouseButton.Middle) return "m";
        return null;   // боковые кнопки компьютер не понимает — не шлём, чтобы не щёлкнуть не тем
    }

    void OnDown(object s, MouseButtonEventArgs e)
    {
        string b = BtnOf(e.ChangedButton);
        if (b == null || inp == null) return;
        if (!captured)
        {
            double nx, ny;
            if (!ui.ToScreen(e.GetPosition(ui), out nx, out ny)) return;
            inp.Abs(nx, ny);
        }
        if (ui.BarShown && !captured) { ui.ShowBar(false, true); }
        btns.Add(b);
        ui.Surface.CaptureMouse();
        Cmd("c=d&b=" + b);
        e.Handled = true;
    }

    void OnUp(object s, MouseButtonEventArgs e)
    {
        string b = BtnOf(e.ChangedButton);
        if (b == null) return;
        if (btns.Remove(b)) Cmd("c=u&b=" + b);
        if (btns.Count == 0 && ui.Surface.IsMouseCaptured) ui.Surface.ReleaseMouseCapture();
        e.Handled = true;
    }

    void OnWheel(object s, MouseWheelEventArgs e)
    {
        if (!captured)
        {
            double nx, ny;
            if (!ui.ToScreen(e.GetPosition(ui), out nx, out ny)) return;
        }
        // Как есть, со знаком Windows: плюс — от себя. Тачпады присылают доли
        // щелчка — компьютер их понимает, прокрутка выходит плавной.
        Cmd("c=w&d=" + e.Delta);
        e.Handled = true;
    }

    // Его жалоба 10.10.2026: в Deadlock на весь экран курсор ноутбука висел поверх
    // игры. Игра прячет свой курсор — значит, ей нужны сдвиги мыши: включаем захват
    // сами, как Parsec и Moonlight; курсор снова виден (меню) — отпускаем.
    void AutoCaptureTick()
    {
        InputLink i = inp;
        // Без ввода не захватываем; при затянувшемся обрыве — тоже: на плашке нужен
        // курсор (Н-14). Короткое переподключение одной картинки захвату не мешает.
        if (i == null || !i.HasVis || !i.IsUp) return;
        if (downSince >= 0 && Clock.Ms - downSince > 900) return;
        long since = Clock.Ms - i.HiddenSince;
        if (!i.RemoteHidden) autoBlocked = false;
        if (!store.AutoCapture || !IsActive || since < 250) return;
        if (i.RemoteHidden && !captured && !autoBlocked)
        {
            CaptureOn();
            autoCap = true;
            ui.ShowCursor(false);   // прицел рисует сама игра
            ui.Hint("Игра спрятала курсор — мышь захвачена. Ctrl+Alt+Shift+Z — отпустить", 3000);
        }
        else if (!i.RemoteHidden && captured && autoCap)
        {
            CaptureOff();
            autoCap = false;
        }
    }

    void CaptureOn()
    {
        if (captured || inp == null) return;
        captured = true;
        if (inp != null) inp.Smooth = store.SmoothMouse;
        Cursor = Cursors.None;
        ui.Surface.Cursor = Cursors.None;
        ui.ShowCursor(true);
        ui.ShowBar(false, true);
        ClipToPicture();
        SyncBar();
        ui.Hint("Мышь захвачена. Ctrl+Alt+Shift+Z — отпустить", 3000);
    }

    void CaptureOff()
    {
        if (!captured) return;
        captured = false;
        if (inp != null) inp.Smooth = false;
        try { ClipCursorOff(IntPtr.Zero); } catch { }
        Cursor = null;
        ui.Surface.Cursor = null;
        ui.ShowCursor(false);
        if (inp != null) inp.Cursor.NotForeign();
        SyncBar();
    }

    void ClipToPicture()
    {
        Point tl, br;
        if (!ui.PictureOnScreen(out tl, out br)) return;
        RECT r = new RECT();
        r.L = (int)Math.Ceiling(tl.X); r.T = (int)Math.Ceiling(tl.Y);
        r.R = (int)Math.Floor(br.X); r.B = (int)Math.Floor(br.Y);
        if (r.R - r.L < 8 || r.B - r.T < 8) return;
        ClipCursor(ref r);
    }

    bool foreignShown;
    void OnRender(object s, EventArgs e)
    {
        double now = Clock.MsF;
        double dt = lastRender > 0 ? now - lastRender : 16;
        lastRender = now;
        if (inp == null) return;
        RCursor c = inp.Cursor;
        if (!captured)
        {
            // Стрелку двигает не ноутбук (мышь самого компьютера) — показываем её там,
            // где она на компьютере. Игра стрелку спрятала — не рисуем и мы.
            bool f = c.Foreign && !inp.RemoteHidden;
            if (f != foreignShown)
            {
                foreignShown = f;
                ui.ShowCursor(f);
                // Стрелку ноутбука над картинкой прячем, пока рисуем стрелку компьютера: иначе их две
                // (его жалоба 11.11.2026). Сдвинул мышь ноутбука — вернётся она, а нарисованная уйдёт.
                ui.Surface.Cursor = f ? Cursors.None : null;
                Diag.Rare("чужая стрелка", f ? "мышь: стрелку двигает сам компьютер — рисую её на картинке" : "мышь: стрелка снова за ноутбуком");
            }
            if (f) ui.PlaceCursor(c.SrvX, c.SrvY);
            return;
        }
        foreignShown = false;
        c.Step(dt);
        if (c.Known) ui.PlaceCursor(c.X, c.Y);
    }

    // ---------- клавиатура ----------

    static Key RealKey(KeyEventArgs e)
    {
        Key k = e.Key;
        if (k == Key.System) k = e.SystemKey;
        if (k == Key.ImeProcessed) k = e.ImeProcessedKey;
        if (k == Key.DeadCharProcessed) k = e.DeadCharProcessedKey;
        return k;
    }

    static bool TriMods()
    {
        ModifierKeys m = Keyboard.Modifiers;
        return (m & ModifierKeys.Control) != 0 && (m & ModifierKeys.Alt) != 0 && (m & ModifierKeys.Shift) != 0;
    }

    void OnKeyDown(object s, KeyEventArgs e)
    {
        Key k = RealKey(e);
        HookAlive(KeyInterop.VirtualKeyFromKey(k));
        // Клавиша микрофона — наша: компьютеру не уходит ни нажатием, ни
        // отпусканием, иначе правый Ctrl залипал бы там посреди игры.
        if (KeyInterop.VirtualKeyFromKey(k) == store.MicVk)
        {
            if (!e.IsRepeat) MicKey(true);
            e.Handled = true;
            return;
        }
        if (!e.IsRepeat) MicOther();
        // Служебные сочетания — как у Moonlight: Ctrl+Alt+Shift+буква. Их не
        // набрать случайно, и компьютеру они не нужны.
        if (TriMods() && (k == Key.Q || k == Key.Z || k == Key.S))
        {
            Hotkey(k == Key.Q ? 0x51 : k == Key.Z ? 0x5A : 0x53);
            e.Handled = true;
            return;
        }
        if (k == Key.F11)
        {
            if (full) ExitFull(); else EnterFull();
            e.Handled = true;
            return;
        }
        // Alt+F4 без захвата клавиш закрывает это окно, как в любой программе.
        if (k == Key.F4 && (Keyboard.Modifiers & ModifierKeys.Alt) != 0) { ReleaseAll(); return; }
        int vk = KeyInterop.VirtualKeyFromKey(k);
        e.Handled = true;
        if (vk <= 0 || vk > 254) return;
        // Win без перехвата всех клавиш забирает сам ноутбук («Пуск» открылся
        // здесь) — компьютеру его не шлём, иначе «Пуск» открывался бы на обоих (Н-2).
        if ((vk == 91 || vk == 92) && hook == IntPtr.Zero) return;
        held.Add(vk);
        Cmd("c=kd&k=" + vk);
    }

    void OnKeyUp(object s, KeyEventArgs e)
    {
        Key k = RealKey(e);
        int vk = KeyInterop.VirtualKeyFromKey(k);
        e.Handled = true;
        if (vk <= 0 || vk > 254) return;
        if (vk == store.MicVk) { MicKey(false); return; }
        if ((vk == 91 || vk == 92) && hook == IntPtr.Zero) return;
        // PrintScreen Windows присылает только отпусканием — дошлём и нажатие.
        if (vk == 44 && !held.Contains(44)) Cmd("c=kd&k=44");
        held.Remove(vk);
        Cmd("c=ku&k=" + vk);
    }

    void Hotkey(int vk)
    {
        // Служебное сочетание набрано клавишей микрофона вместо Ctrl — микрофон не трогаем.
        if (micDown) { micCombo = true; if (store.MicHold) MicSet(false); }
        ReleaseAll();
        if (vk == 0x51) { CaptureOff(); if (full) ExitFull(); }
        else if (vk == 0x5A) { if (captured) { if (autoCap) autoBlocked = true; autoCap = false; CaptureOff(); ui.Hint("Мышь отпущена", 1500); } }
        else if (vk == 0x53) ToggleStats();
    }

    /// Отпустить на компьютере всё, что мы там зажали. Окно потеряло фокус посреди
    /// Alt+Tab — без этого Alt так и остался бы нажатым на том конце. Что именно
    /// зажато, знает канал ввода: он отпускает только ушедшее нажатым, а Alt и Win —
    /// после клавиши-маски, чтобы на компьютере не открылись меню и «Пуск» (Н-2).
    void ReleaseAll()
    {
        held.Clear();
        llDown.Clear();
        btns.Clear();
        if (ui.Surface.IsMouseCaptured) ui.Surface.ReleaseMouseCapture();
        InputLink i = inp;
        if (i != null) i.ReleaseAll();
    }

    /// Сбой в потоке окна (Program.CatchCrashes): отпустить клавиши и мышь, чтобы
    /// после него на компьютере ничего не осталось зажатым.
    public void Calm()
    {
        try { ReleaseAll(); } catch { }
        try { CaptureOff(); } catch { }
    }

    // ---------- весь экран ----------

    void EnterFull()
    {
        if (full) return;
        full = true;
        prevState = WindowState == WindowState.Maximized ? WindowState.Maximized : WindowState.Normal;
        WindowStyle = WindowStyle.None;
        ResizeMode = ResizeMode.NoResize;
        // Сначала «обычное», потом «развёрнуто»: иначе развёрнутое окно без рамки
        // не перекрывает панель задач.
        WindowState = WindowState.Normal;
        WindowState = WindowState.Maximized;
        Native.Corners(this, false);
        Native.NoBorder(this);
        UpdateHook();
        SyncBar();
        ui.Hint("Ctrl+Alt+Shift+Q — выйти из полного экрана", 3000);
    }

    void ExitFull()
    {
        if (!full) return;
        full = false;
        // Перехват снимается: отпускание того, что держали через него, могло бы
        // уйти уже мимо окна.
        ReleaseAll();
        HookOff();
        WindowStyle = WindowStyle.SingleBorderWindow;
        ResizeMode = ResizeMode.CanResize;
        WindowState = prevState;
        Native.Corners(this, true);
        Native.NoBorder(this);
        SyncBar();
    }

    // Все клавиши — компьютеру: низкоуровневый перехват клавиатуры. Только во
    // весь экран и только пока это окно впереди — иначе ноутбук остался бы без
    // Alt+Tab. Ctrl+Alt+Del перехватить нельзя вовсе: его держит сама Windows.
    void UpdateHook()
    {
        if (full && store.AllKeys) HookOn(); else HookOff();
    }

    void HookOn()
    {
        if (hook != IntPtr.Zero) return;
        hookProc = HookProc;
        hook = SetWindowsHookEx(13, hookProc, GetModuleHandle(null), 0);
    }

    /// Перехват всех клавиш включён, а клавиша дошла до окна обычным путём — значит,
    /// Windows его молча сняла: поток окна задержался дольше LowLevelHooksTimeout
    /// (Н-15). Ставим заново, иначе Alt+Tab и Win дальше срабатывали бы на ноутбуке.
    /// Эта клавиша сама уйдёт компьютеру обычным путём. Кнопки геймпада перехват
    /// пропускает намеренно — по ним не судим.
    int injVk = -1, injAt;

    void HookAlive(int vk)
    {
        if (hook == IntPtr.Zero || inp == null || hwnd == IntPtr.Zero || GetForegroundWindow() != hwnd) return;
        if (vk >= 0xC3 && vk <= 0xDA) return;
        if (vk == injVk && unchecked(Environment.TickCount - injAt) < 1000) return;   // подставное, перехват жив
        UnhookWindowsHookEx(hook);
        hook = SetWindowsHookEx(13, hookProc, GetModuleHandle(null), 0);
        llDown.Clear();
        micLlDown = false;
        Diag.Rare("перехват снят", "клавиши: Windows сняла перехват всех клавиш (окно задержалось) — " +
                  (hook != IntPtr.Zero ? "поставил заново" : "заново не встал"));
    }

    void HookOff()
    {
        if (hook == IntPtr.Zero) return;
        UnhookWindowsHookEx(hook);
        hook = IntPtr.Zero;
        llDown.Clear();
        micLlDown = false;
    }

    IntPtr HookProc(int code, IntPtr w, IntPtr l)
    {
        if (code >= 0 && hook != IntPtr.Zero && hwnd != IntPtr.Zero && inp != null && GetForegroundWindow() == hwnd)
        {
            KBD k = (KBD)Marshal.PtrToStructure(l, typeof(KBD));
            // Подставное (экранная клавиатура, AutoHotkey, макросы мыши) идёт в окно
            // обычным путём — запоминаем, чтобы HookAlive не принял его за снятый перехват.
            if ((k.Flags & 0x10) != 0) { injVk = (int)k.Vk; injAt = Environment.TickCount; }
            if ((k.Flags & 0x10) == 0)   // не подставное нажатие
            {
                int msg = w.ToInt32();
                bool down = msg == 0x100 || msg == 0x104;
                int vk = k.Vk;
                // Кнопки геймпада как клавиши (VK_GAMEPAD_*, 0xC3…0xDA) — не наши:
                // геймпад идёт своим путём, двоичными кадрами. Пропускаем мимо.
                if (vk >= 0xC3 && vk <= 0xDA) return CallNextHookEx(hook, code, w, l);
                // Клавиша микрофона и здесь не уходит компьютеру. Перехват даёт
                // левый и правый Ctrl раздельно (0xA2/0xA3), как и WPF. Зажатая
                // клавиша повторяет «нажато» — нужен только первый раз.
                // Нажата она — тоже в llDown (Н-8): правый Ctrl как микрофон должен
                // считаться Ctrl в Ctrl+Alt+Shift+буква. Всё — через очередь окна по
                // порядку: нажатие, другие клавиши, отпускание.
                if (vk == store.MicVk)
                {
                    bool first = !down || !micLlDown;
                    micLlDown = down;
                    if (down) llDown.Add(vk); else llDown.Remove(vk);
                    if (first) Dispatcher.BeginInvoke(new Action(delegate { MicKey(down); }));
                    return (IntPtr)1;
                }
                if (down && micLlDown && !llDown.Contains(vk)) Dispatcher.BeginInvoke(new Action(MicOther));
                if (down) llDown.Add(vk); else llDown.Remove(vk);
                bool ctrl = llDown.Contains(162) || llDown.Contains(163);
                bool alt = llDown.Contains(164) || llDown.Contains(165);
                bool shift = llDown.Contains(160) || llDown.Contains(161);
                if (down && ctrl && alt && shift && (vk == 0x51 || vk == 0x5A || vk == 0x53))
                {
                    int v = vk;
                    Dispatcher.BeginInvoke(new Action(delegate { Hotkey(v); }));
                    return (IntPtr)1;
                }
                if (down) { held.Add(vk); inp.Cmd("c=kd&k=" + vk); }
                else { held.Remove(vk); inp.Cmd("c=ku&k=" + vk); }
                return (IntPtr)1;
            }
        }
        return CallNextHookEx(hook, code, w, l);
    }

    // ---------- сообщения окна ----------

    void OnSource(object s, EventArgs e)
    {
        hwnd = new WindowInteropHelper(this).Handle;
        ui.ViewHwnd = hwnd;
        if (Program.PerMonitor) { try { LogDpi(); } catch { } }
        else Diag.Log("масштаб окна — как у основного монитора (Windows старше 10 1703 или масштаб задан в свойствах exe)");
        if (layer != null) { ui.LayerHwnd = layer.Hwnd; ui.GpuAllowed = true; }
        HwndSource src = HwndSource.FromHwnd(hwnd);
        if (src != null) src.AddHook(WndProc);
        // Сдвиги мыши в захвате — Raw Input: там приходят сырые «мики» мыши,
        // без ускорения указателя и без упора в край экрана.
        RAWINPUTDEVICE[] d = new RAWINPUTDEVICE[1];
        d[0].UsagePage = 1; d[0].Usage = 2; d[0].Flags = 0; d[0].Target = hwnd;
        try { RegisterRawInputDevices(d, 1, Marshal.SizeOf(typeof(RAWINPUTDEVICE))); } catch { }
    }

    // ---------- масштаб мониторов (Н-3) ----------
    // Оба метода трогают то, чего нет в .NET до 4.6.2, поэтому живут отдельно и
    // зовутся только при Program.PerMonitor (Windows 10 1703+, .NET 4.7+).

    [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
    void LogDpi()
    {
        Diag.Log("масштаб окна: " + Math.Round(VisualTreeHelper.GetDpi(this).DpiScaleX * 100) + " %, свой у каждого монитора");
    }

    /// Окно переехало на монитор с другим масштабом. WPF пересчитывает себя и
    /// ставит окну новый размер; подложку со swapchain и рамку захвата мыши —
    /// следом, уже после этого, в настоящих точках нового монитора.
    [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
    void WatchDpi()
    {
        DpiChanged += delegate(object s, DpiChangedEventArgs e)
        {
            Diag.Log("масштаб окна: " + Math.Round(e.OldDpi.DpiScaleX * 100) + " % → " + Math.Round(e.NewDpi.DpiScaleX * 100) + " %");
            Dispatcher.BeginInvoke(new Action(delegate
            {
                if (closing) return;
                if (layer != null && ui.GpuOn) layer.Follow(hwnd, true);
                VideoPipe p = pipe;
                if (p != null) p.Pres.Poke();
                if (captured) ClipToPicture();
            }));
        };
    }

    IntPtr WndProc(IntPtr h, int msg, IntPtr w, IntPtr l, ref bool handled)
    {
        switch (msg)
        {
            case 0x00A3:   // WM_NCLBUTTONDBLCLK: двойной щелчок по заголовку — весь экран
                if (w.ToInt64() == 2) { EnterFull(); handled = true; }
                break;
            case 0x0106:   // WM_SYSCHAR: Alt+буква ушла компьютеру — не пищать
                handled = true;
                break;
            case 0x0112:   // WM_SYSCOMMAND/SC_KEYMENU: Alt и F10 не открывают меню окна
                if ((w.ToInt64() & 0xFFF0) == 0xF100) handled = true;
                break;
            case 0x020E:   // WM_MOUSEHWHEEL: прокрутка вбок (тачпад, наклон колеса)
                {
                    int delta = (short)((w.ToInt64() >> 16) & 0xFFFF);
                    Point p = ui.PointFromScreen(new Point((short)(l.ToInt64() & 0xFFFF), (short)((l.ToInt64() >> 16) & 0xFFFF)));
                    double nx, ny;
                    if (captured || ui.ToScreen(p, out nx, out ny)) { Cmd("c=h&d=" + delta); handled = true; }
                }
                break;
            case 0x00FF:   // WM_INPUT
                if (captured) RawMouse(l);
                break;
            case 0x0047:   // WM_WINDOWPOSCHANGED: окно сдвинули, растянули, свернули — подложка следом
                if (layer != null && ui.GpuOn && !closing)
                {
                    layer.Follow(hwnd, true);
                    VideoPipe p = pipe;
                    if (p != null) p.Pres.Poke();
                }
                break;
        }
        return IntPtr.Zero;
    }

    void RawMouse(IntPtr l)
    {
        int hs = 8 + 2 * IntPtr.Size;   // RAWINPUTHEADER
        int size = 0;
        GetRawInputData(l, 0x10000003, IntPtr.Zero, ref size, hs);
        if (size <= 0 || size > 1024) return;
        IntPtr buf = Marshal.AllocHGlobal(size);
        try
        {
            if (GetRawInputData(l, 0x10000003, buf, ref size, hs) != size) return;
            if (Marshal.ReadInt32(buf, 0) != 0) return;   // не мышь
            int flags = Marshal.ReadInt16(buf, hs);
            if ((flags & 1) != 0) return;                 // абсолютные (планшет, удалённый стол) — не сдвиги
            int dx = Marshal.ReadInt32(buf, hs + 12), dy = Marshal.ReadInt32(buf, hs + 16);
            if ((dx != 0 || dy != 0) && inp != null) inp.Cursor.Move(dx, dy);
        }
        finally { Marshal.FreeHGlobal(buf); }
    }
}

// ======================================================================
// Запуск, самопроверка (--selftest) и снимки окон (--shot).
// ======================================================================

static class Program
{
    // Номер версии живёт только здесь: СОБРАТЬ.bat берёт его отсюда для
    // ryadom-pc.json, а по json программа на ноутбуке узнаёт, что пора обновиться.
    public const int Version = 50;
    internal static bool InHost;

    /// Куда класть записку о подмене (Upd) и журнал окна просмотра. null — к настройкам.
    public static string NoteDir;
    /// Идёт проверка окна просмотра (--view): замеры пишутся в журнал.
    public static bool ViewTest;
    /// Проверка звука (--view-sound): звук принимается и раскодируется, а в
    /// колонки идёт тишина — компьютер не слышит сам себя с задержкой.
    public static bool ViewMute;
    /// Проверка окошка «Расширенные» (--view-adv): открыть его сразу.
    public static bool ViewAdv;

    [DllImport("user32.dll")] static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr ctx);

    /// Окна видят масштаб своего монитора (PerMonitorV2), а не только основного.
    public static bool PerMonitor;

    /// Разный масштаб на разных мониторах (Н-3). Без этого программа знала масштаб
    /// только основного монитора, и на другом Windows растягивала окно и подложку
    /// Direct3D картинкой — экран компьютера размывался даже в «Родном»
    /// разрешении, а подложка (DWM отдаёт рамку окна в настоящих точках) и захват
    /// мыши могли встать со сдвигом. Теперь всё в настоящих точках монитора, на
    /// котором окно. На одном мониторе (100 % или 150 %) ничего не меняется:
    /// там масштаб основного и есть масштаб окна. Зовётся первым делом в Main.
    internal static void DpiAware()
    {
        try
        {
            // DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = -4: Windows 10 1703 и новее.
            // Не вышло (старая Windows, масштаб задан в свойствах exe) — остаётся,
            // как было: WPF сам возьмёт масштаб основного монитора.
            if (!SetProcessDpiAwarenessContext((IntPtr)(-4))) return;
            PerMonitor = true;
            WpfScales();
        }
        catch { }
    }

    // Отдельно: AppContext есть только с .NET 4.6, и на старом .NET сбой должен
    // случиться здесь, внутри try у DpiAware, а не при входе в Main.
    [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
    static void WpfScales()
    {
        // WPF пересчитывает себя при переезде окна на другой монитор, только
        // если этот ключ выключен. Программа собрана без указания версии .NET,
        // и по умолчанию он для неё включён — как у программ до 4.6.2.
        AppContext.SetSwitch("Switch.System.Windows.DoNotScaleForDpiChanges", false);
    }

    static int windowFaults;

    /// Необработанная ошибка — в crash.log рядом с настройками (Н-1): раньше окно
    /// исчезало посреди игры, и разобрать было не из чего. Ошибку в потоке окна
    /// гасим, сперва отпустив клавиши и мышь на компьютере; повторяется больше
    /// 20 раз — даём программе закрыться, а не крутиться в сбоях.
    static void CatchCrashes(Application app)
    {
        AppDomain.CurrentDomain.UnhandledException += delegate(object s, UnhandledExceptionEventArgs e)
        {
            Crash("поток" + (e.IsTerminating ? ", программа закрывается" : ""), e.ExceptionObject as Exception);
            if (!e.IsTerminating) return;
            // Программа сейчас закроется: успеть отпустить зажатое на компьютере.
            try
            {
                app.Dispatcher.Invoke(new Action(delegate { CalmAll(app); }), TimeSpan.FromMilliseconds(500));
                Thread.Sleep(150);
            }
            catch { }
        };
        TaskScheduler.UnobservedTaskException += delegate(object s, UnobservedTaskExceptionEventArgs e)
        {
            Crash("задача", e.Exception);
            e.SetObserved();
        };
        app.DispatcherUnhandledException += delegate(object s, DispatcherUnhandledExceptionEventArgs e)
        {
            Crash("окно", e.Exception);
            CalmAll(app);
            if (++windowFaults <= 20) e.Handled = true;
        };
    }

    static void CalmAll(Application app)
    {
        try
        {
            foreach (Window w in app.Windows)
            {
                ViewWin v = w as ViewWin;
                if (v != null) v.Calm();
            }
        }
        catch { }
    }

    public static string CrashFile() { return System.IO.Path.Combine(NoteDir ?? Store.DefaultDir(), "crash.log"); }

    static void Crash(string where, Exception e)
    {
        string text = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff ") + "v" + Version + " сбой (" + where + "): "
            + (e != null ? e.ToString() : "неизвестно") + "\r\n\r\n";
        try
        {
            string f = CrashFile();
            Directory.CreateDirectory(System.IO.Path.GetDirectoryName(f));
            FileInfo fi = new FileInfo(f);
            if (fi.Exists && fi.Length > 256 * 1024)
            {
                // Как журнал: прежнее — в crash.old.log, а не в никуда.
                string o = System.IO.Path.Combine(System.IO.Path.GetDirectoryName(f), "crash.old.log");
                if (File.Exists(o)) File.Delete(o);
                File.Move(f, o);
            }
            File.AppendAllText(f, text, Encoding.UTF8);
        }
        catch { }
        Diag.Log("сбой (" + where + "): " + (e != null ? e.GetType().Name + ": " + e.Message : "неизвестно") + " — подробно в crash.log");
    }

    [STAThread]
    static int Main(string[] args)
    {
        // Масштаб мониторов — раньше всего, до первого типа WPF: PresentationCore
        // при загрузке сам ставит процессу масштаб основного монитора, и потом
        // его уже не сменить. Поэтому здесь WPF не упоминается, всё — в Start.
        DpiAware();
        return Start(args);
    }

    [System.Runtime.CompilerServices.MethodImpl(System.Runtime.CompilerServices.MethodImplOptions.NoInlining)]
    static int Start(string[] args)
    {
        InHost = args.Length == 1 && args[0] == "--from-pc";
        if (InHost)
            using (var id = System.Security.Principal.WindowsIdentity.GetCurrent())
                if (id.IsSystem) return 1;
        string selftest = null, addr = null, pinFile = null, shot = null, updTest = null, afterUpd = null, repExe = null, test = null;
        string view = null, tokFile = null, render = null, rect = null;
        bool viewStats = false;
        foreach (string a in args)
        {
            if (a == "--view-stats") viewStats = true;
            if (a == "--view-sound") ViewMute = true;
            if (a == "--view-adv") ViewAdv = true;
        }
        int repPid = 0;
        for (int i = 0; i < args.Length - 1; i++)
        {
            if (args[i] == "--selftest") selftest = args[i + 1];
            else if (args[i] == "--addr") addr = args[i + 1];
            else if (args[i] == "--pin-file") pinFile = args[i + 1];
            else if (args[i] == "--shot") shot = args[i + 1];
            else if (args[i] == "--selfupdate-test") updTest = args[i + 1];
            else if (args[i] == "--after-update") afterUpd = args[i + 1];
            else if (args[i] == "--note-dir") NoteDir = args[i + 1];
            else if (args[i] == "--test") test = args[i + 1];
            else if (args[i] == "--view") view = args[i + 1];
            else if (args[i] == "--token-file") tokFile = args[i + 1];
            else if (args[i] == "--render") render = args[i + 1];
            else if (args[i] == "--view-rect") rect = args[i + 1];
            else if (args[i] == "--replace" && i + 2 < args.Length)
            {
                int.TryParse(args[i + 1], out repPid);
                repExe = args[i + 2];
            }
        }
        // Обновление: подмена старой копии — без окон и без Media Foundation.
        if (repExe != null) return Upd.Replace(repPid, repExe, test);
        if (afterUpd != null) return Upd.AfterTest(afterUpd);
        if (updTest != null)
        {
            if (NoteDir == null) NoteDir = updTest;
            return Upd.Test(updTest, addr ?? "http://127.0.0.1:8795/");
        }
        T.Init();
        if (selftest != null)
        {
            // Журнал самопроверки — в её папку, а не к настройкам на этом ноутбуке.
            if (NoteDir == null) NoteDir = selftest;
            Diag.Start("самопроверка");
            // Снимок экрана для сверки цветов должен быть в честных точках.
            try { SetProcessDPIAware(); } catch { }
            return SelfTest.Run(selftest, addr ?? "http://127.0.0.1:8795/", pinFile);
        }
        if (shot != null) { Diag.Off = true; return Shots.Run(shot); }
        if (view != null) { Diag.Start("проверка окна просмотра"); return ViewRun(view, tokFile, render, rect, viewStats); }
        // Одна копия на учётку Windows (Н-10): каждая писала бы settings.json своим
        // снимком — пропуск, полученный в одной, пропадал бы, — а подмена при
        // обновлении не может заменить exe, пока его держит вторая. Вторая копия
        // показывает окно первой и выходит. Подмена (--replace) и проверки (--view,
        // --selftest, --shot) сюда не доходят; подменённая копия запускается, когда
        // прежняя уже вышла, и место свободно. Убитая копия оставляет замок
        // брошенным — тогда он наш (AbandonedMutexException).
        bool first;
        Mutex one;
        try { one = new Mutex(true, OneName, out first); }
        catch (Exception e)
        {
            // Первая копия запущена от администратора — её замок обычной не открыть.
            // Не падаем молча: пишем и работаем без замка, как версии до 27.
            Diag.Log("вторая копия: замок одной копии не открылся (" + e.GetType().Name + ") — работаю без него");
            if (InHost) return 1;
            one = null; first = true;
        }
        if (!first)
        {
            try { first = one.WaitOne(1500); } catch (AbandonedMutexException) { first = true; }
        }
        if (!first)
        {
            Diag.Log("вторая копия: программа уже открыта — показываю её окно и выхожу");
            try { using (EventWaitHandle ev = EventWaitHandle.OpenExisting(OneName + "-show")) ev.Set(); } catch { }
            return 0;
        }
        Diag.Start("");
        if (!Mf.Start()) Diag.Log("Media Foundation не запустилась: " + Mf.StartError + " — картинки и звука не будет");
        Application app = new Application();
        CatchCrashes(app);
        app.Exit += delegate(object s, ExitEventArgs e) { Diag.Flush(); Diag.Log("выход"); };
        app.ShutdownMode = ShutdownMode.OnMainWindowClose;
        Store st = new Store(Store.DefaultDir());
        // После подмены (или просто после прошлой неудачи) — убрать .new и .old
        // и один раз показать, чем кончилось.
        if (!InHost) { Upd.Cleanup(false); Upd.Floor(); }
        bool noteErr = false;
        string note = InHost ? null : Upd.TakeNote(st, out noteErr);
        MainWin w = new MainWin(st);
        if (note != null) w.Note(note, noteErr);
        ListenShow(app);
        app.Run(w);
        GC.KeepAlive(one);
        return 0;
    }

#if RYADOM_STEND
    internal static readonly string OneName = @"Local\RyadomLaptop-Test-" + Process.GetCurrentProcess().Id;
#else
    internal const string OneName = @"Local\RyadomLaptop";
#endif

    /// Вторая копия просит показаться: вывести вперёд то окно, что сейчас на
    /// экране, — просмотр, если он открыт, иначе список.
    internal static void ListenShow(Application app, Action showPanel = null)
    {
        EventWaitHandle ev;
        try { ev = new EventWaitHandle(false, EventResetMode.AutoReset, OneName + "-show"); }
        catch (Exception e) { Diag.Log("вторая копия: ждать её просьб не вышло — " + e.Message); return; }
        Thread th = new Thread(delegate()
        {
            while (ev.WaitOne())
                app.Dispatcher.BeginInvoke(new Action(delegate
                {
                    if (showPanel != null) { showPanel(); return; }
                    Window top = null;
                    foreach (Window x in app.Windows)
                        if (x.IsVisible && (x is ViewWin || top == null)) top = x;
                    if (top == null) top = app.MainWindow;
                    if (top == null) return;
                    if (!top.IsVisible) top.Show();
                    if (top.WindowState == WindowState.Minimized) top.WindowState = WindowState.Normal;
                    top.Activate();
                }));
        });
        th.Name = "ryadom-one";
        th.IsBackground = true;
        th.Start();
    }

    /// Проверка окна просмотра без списка и без настроек: --view адрес
    /// --token-file файл_с_пропуском [--render wpf] [--view-rect x,y,w,h]
    /// [--view-stats]. Для замеров на проверочной копии компьютера: звук,
    /// перехват клавиш, автозахват мыши и обновления выключены, окно не
    /// забирает фокус, настройки на диск не пишутся.
    static int ViewRun(string addr, string tokFile, string render, string rect, bool stats)
    {
        ViewTest = true;
        Mf.Start();
        Application app = new Application();
        CatchCrashes(app);
        Store st = new Store(null);
        st.Sound = ViewMute; st.AllKeys = false; st.AutoCapture = false; st.UpdAuto = false;
        st.Render = render ?? "";
        string tok = tokFile != null ? File.ReadAllText(tokFile).Trim() : "";
        Pc pc = new Pc("Проверка", addr, "", tok);
        ViewWin w = new ViewWin(st, pc, pc.Order(null), "Проверка");
        w.ShowActivated = false;
        w.StatsAtStart = stats;
        w.AdvAtStart = ViewAdv;
        if (rect != null)
        {
            string[] p = rect.Split(',');
            if (p.Length == 4)
            {
                w.WindowStartupLocation = WindowStartupLocation.Manual;
                w.Left = double.Parse(p[0], CultureInfo.InvariantCulture); w.Top = double.Parse(p[1], CultureInfo.InvariantCulture);
                w.Width = double.Parse(p[2], CultureInfo.InvariantCulture); w.Height = double.Parse(p[3], CultureInfo.InvariantCulture);
            }
        }
        app.Run(w);
        return 0;
    }
}

/// Самопроверка без окон: подключиться, 5 секунд принимать картинку и звук,
/// раскодировать (звук — только посчитать, в колонки ничего не идёт), сохранить
/// последний кадр и записать цифры. Код доступа в отчёт не попадает.
static class SelfTest
{
    [DllImport("user32.dll")] static extern IntPtr GetDC(IntPtr h);
    [DllImport("user32.dll")] static extern int ReleaseDC(IntPtr h, IntPtr dc);
    [DllImport("gdi32.dll")] static extern int GetDeviceCaps(IntPtr dc, int i);

    sealed class Keep : IFrameTarget
    {
        public byte[] Nv12, Bgra;
        public int W, H;
        public Yuv.Tab Tab;
        public bool IsNv12;
        public long N;
        public double ConvSum, ConvMax;

        public void Idle() { }
        public void Done() { }

        public void Show(Presenter.Frm f)
        {
            int size = f.W * f.H * 4;
            byte[] b = new byte[size];
            GCHandle hb = GCHandle.Alloc(b, GCHandleType.Pinned);
            double t0 = Clock.MsF;
            try
            {
                if (f.Nv12) Yuv.Convert(f.Data, f.W, f.H, hb.AddrOfPinnedObject(), f.W * 4, f.Tab);
                else Buffer.BlockCopy(f.Data, 0, b, 0, size);
            }
            finally { hb.Free(); }
            double dt = Clock.MsF - t0;
            byte[] nv = null;
            if (f.Nv12) { nv = new byte[Yuv.Size(f.W, f.H)]; Buffer.BlockCopy(f.Data, 0, nv, 0, nv.Length); }
            lock (this)
            {
                Bgra = b; Nv12 = nv; W = f.W; H = f.H; Tab = f.Tab; IsNv12 = f.Nv12; N++;
                ConvSum += dt; if (dt > ConvMax) ConvMax = dt;
            }
        }
    }

    public static int Run(string dir, string addr, string pinFile)
    {
        Directory.CreateDirectory(dir);
        StringBuilder r = new StringBuilder();
        r.Append("Самопроверка «Компьютер рядом» для Windows, версия ").Append(Program.Version).Append("\n");
        r.Append("Время: ").Append(DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss")).Append(", процесс ").Append(IntPtr.Size * 8).Append(" бит\n\n");
        int code = 0;
        try { code = Body(dir, addr, pinFile, r); }
        catch (Exception e) { r.Append("\nОШИБКА: ").Append(e).Append("\n"); code = 2; }
        File.WriteAllText(System.IO.Path.Combine(dir, "selftest.txt"), r.ToString(), new UTF8Encoding(true));
        return code;
    }

    static bool qFail;

    /// Есть ли декодер AV1 и настраивается ли он. Раскодировать нечего: образца
    /// AV1 в программе нет, а живой поток идёт AV1, только если компьютер его жмёт.
    public static void Av1Report(StringBuilder r)
    {
        List<string> av1 = VideoDec.Av1Found();
        r.Append("декодер AV1: ");
        if (av1.Count == 0) { r.Append("НЕТ — картинка пойдёт в H.264 (нужно расширение «AV1 Video Extension» из Microsoft Store)\n"); return; }
        string e;
        VideoDec d = VideoDec.CreateAv1(1920, 1080, out e);
        if (d != null)
        {
            r.Append("есть — «").Append(d.Name).Append("»")
             .Append(d.LowLatency ? ", низкая задержка включена (ICodecAPI)" : ", низкая задержка НЕ подтверждена ICodecAPI")
             .Append(", выход NV12 ").Append(d.W).Append("×").Append(d.H);
            d.Dispose();
        }
        else r.Append("найден, но НЕ настроился (").Append(e).Append(") — в работе AV1 отключится после первой же попытки");
        r.Append("; найдено: ").Append(string.Join(", ", av1.ToArray())).Append("\n");
        r.Append("канал картинки просит: ").Append(VideoDec.Av1Usable() ? "/wsv?v=h264,av1" : "/wsv?v=h264").Append("\n");
    }

    /// Микрофон ноутбука без сети: секунду захвата с устройства связи по
    /// умолчанию — сколько кадров микшера прочитано и сколько вышло пакетов
    /// 16 кГц (должно быть около 50 за секунду без первых мс на запуск).
    public static void MicReport(StringBuilder r)
    {
        r.Append("микрофон: ");
        long pk = 0;
        MicCap c = new MicCap(delegate(byte[] b) { if (b.Length == 645 && b[0] == 0xA8) Interlocked.Increment(ref pk); });
        string fail = null;
        c.Failed = delegate(string e) { fail = e; };
        c.Start();
        long t0 = Clock.Ms;
        while (!c.Ready && fail == null && Clock.Ms - t0 < 3000) Thread.Sleep(10);
        long t1 = Clock.Ms;
        bool ready = c.Ready;
        if (ready) Thread.Sleep(1000);
        long p1 = Interlocked.Read(ref pk);
        long fr = c.Frames;
        long t2 = Clock.Ms;
        c.Dispose();
        if (fail != null || !ready)
        {
            r.Append("НЕ открылся (").Append(fail ?? c.Error).Append(")")
             .Append(c.Device.Length > 0 ? ", устройство «" + c.Device + "»" : "").Append("\n");
            return;
        }
        r.Append("«").Append(c.Device).Append("», микшер ").Append(c.Format).Append("; открылся за ").Append(t1 - t0)
         .Append(" мс, за ").Append(t2 - t1).Append(" мс прочитано ").Append(fr).Append(" кадров → ").Append(p1)
         .Append(" пакетов 16 кГц по 20 мс\n");
    }

    static int Body(string dir, string addr, string pinFile, StringBuilder r)
    {
        r.Append("== Media Foundation\n");
        r.Append(Mf.Start() ? "запущена\n" : "НЕ запущена: " + Mf.StartError + "\n");
        string perr;
        OpusDec probe = OpusDec.Create(48000, 2, out perr);
        List<string> seen;
        lock (OpusDec.Seen) seen = new List<string>(OpusDec.Seen);
        r.Append("Opus MFT: ").Append(probe != null ? "есть — «" + probe.Name + "», выход " + (probe.IsFloat ? "float32" : "PCM16") + ", " + probe.Rate + " Гц, " + probe.Ch + " кан." : "НЕТ (" + perr + ")");
        r.Append(seen.Count > 0 ? "; найдено декодеров Opus: " + string.Join(", ", seen.ToArray()) : "").Append("\n");
        if (probe != null) probe.Dispose();
        Av1Report(r);
        MicReport(r);

        // Поиск в сети — параллельно со входом. Копия для проверки слушает только
        // 127.0.0.1, поэтому спрашиваем и туда.
        List<Found> answers = new List<Found>();
        Discovery disc = new Discovery();
        disc.Extra.Add(IPAddress.Loopback);
        disc.FoundOne += delegate(Found f) { lock (answers) { if (!answers.Exists(delegate(Found x) { return x.Ip == f.Ip && x.Port == f.Port; })) answers.Add(f); } };
        try { disc.Start(); } catch (Exception e) { r.Append("поиск не запустился: ").Append(e.Message).Append("\n"); }

        r.Append("\n== Вход\n");
        if (pinFile == null || !File.Exists(pinFile)) { r.Append("нет файла с кодом (--pin-file)\n"); return 1; }
        string pin = File.ReadAllLines(pinFile)[0].Trim().Trim('﻿');
        Url u = Url.Parse(addr);
        r.Append("адрес ").Append(u.Address()).Append("\n");
        string token = Api.Login(u, pin);
        r.Append("вход по коду: пропуск получен (").Append(token.Length).Append(" знаков, в отчёт не пишется)\n");
        string name = Api.Name(u, token);
        r.Append("имя компьютера: ").Append(name ?? "—").Append("\n");
        if (u.Tls) r.Append("путь: ").Append(Net.Via).Append("\n");

        Session ses = new Session(new List<Url> { u }, token);
        VideoPipe pipe = new VideoPipe();
        Keep keep = new Keep();
        pipe.Pres.Target = keep;
        pipe.Pres.Start();
        SoundPipe snd = new SoundPipe(false);
        InputLink inp = new InputLink(ses);
        VideoLink vid = new VideoLink(ses, pipe);
        VideoLink vv = vid;
        pipe.NeedKey = delegate { vv.Reconnect("декодеру нужен опорный кадр"); };
        AudioLink aud = new AudioLink(ses, snd);
        ses.Add(inp); ses.Add(vid); ses.Add(aud);
        long t0 = Clock.Ms;
        ses.Start();

        while (pipe.Decoded == 0 && Clock.Ms - t0 < 12000 && string.IsNullOrEmpty(pipe.DecError)) Thread.Sleep(20);
        long firstAt = Clock.Ms - t0;
        r.Append("\n== Картинка\n");
        if (pipe.Decoded == 0)
        {
            r.Append("за 12 с ни одного раскодированного кадра. Принято ").Append(vid.Frames).Append(", ошибка декодера: ")
             .Append(pipe.DecError).Append(", канал: ").Append(vid.LastError).Append("\n").Append(vid.LastTrace).Append("\n");
        }
        else r.Append("первый кадр раскодирован через ").Append(firstAt).Append(" мс после старта\n");

        // Окно замера — 5 секунд.
        long f0 = vid.Frames, d0 = pipe.Decoded, a0 = aud.Packets, s0 = snd.Samples, b0 = vid.Bytes, k0 = vid.Keys;
        double da, dm, aa, am;
        int an;
        pipe.TakeDec(out da, out dm);
        vid.TakeAck(out aa, out am, out an);
        long w0 = Clock.Ms;

        // Проверка ввода: сдвиг на 1 точку и обратно, номер сдвига должен вернуться.
        string mouse = "";
        Thread.Sleep(800);
        long wait = Clock.Ms;
        while (!inp.Cursor.Known && Clock.Ms - wait < 2000) Thread.Sleep(20);
        if (inp.Cursor.Known && inp.IsUp)
        {
            double x0 = inp.Cursor.X, y0 = inp.Cursor.Y;
            inp.Cursor.Move(1, 0);
            int want = inp.Cursor.Seq + 1;
            wait = Clock.Ms;
            while (inp.LastSeqEcho < want && Clock.Ms - wait < 1500) Thread.Sleep(5);
            long e1 = Clock.Ms - wait;
            bool ok1 = inp.LastSeqEcho >= want;
            double x1 = inp.Cursor.X;
            inp.Cursor.Move(-1, 0);
            want = inp.Cursor.Seq + 1;
            wait = Clock.Ms;
            while (inp.LastSeqEcho < want && Clock.Ms - wait < 1500) Thread.Sleep(5);
            long e2 = Clock.Ms - wait;
            bool ok2 = inp.LastSeqEcho >= want;
            double x2 = inp.Cursor.X;
            mouse = "курсор компьютера " + (int)x0 + "," + (int)y0 + " (экран " + inp.Cursor.ScrW + "×" + inp.Cursor.ScrH + "); " +
                    "сдвиг +1 → x=" + (int)x1 + (ok1 ? ", номер вернулся за " + e1 + " мс" : ", номер НЕ вернулся") + "; " +
                    "сдвиг −1 → x=" + (int)x2 + (ok2 ? ", номер вернулся за " + e2 + " мс" : ", номер НЕ вернулся");
        }
        else mouse = "положение курсора с компьютера не пришло (канал ввода: " + (inp.IsUp ? "есть" : "нет") + ", " + inp.LastError + ")";

        long left = 5000 - (Clock.Ms - w0);
        if (left > 0) Thread.Sleep((int)left);
        double sec = (Clock.Ms - w0) / 1000.0;
        long f1 = vid.Frames, d1 = pipe.Decoded, a1 = aud.Packets, s1 = snd.Samples, b1 = vid.Bytes, k1 = vid.Keys;
        pipe.TakeDec(out da, out dm);
        vid.TakeAck(out aa, out am, out an);
        int rtt = vid.W != null ? vid.W.RttMs : -1;
        int rttIn = inp.W != null ? inp.W.RttMs : -1;
        Dictionary<string, object> st = null;
        try { st = Api.Stat(u, token); } catch { }

        // Качество: тот же /q, что шлёт окно просмотра. После каждого уровня /stat
        // должен показать его потолок и кадры, а повтор того же — не трогать кодер.
        StringBuilder qr = new StringBuilder("\n== Качество (GET /q, как из окна)\n");
        int[] qo = { 0, 2, 1, 1 };
        for (int k = 0; k < qo.Length; k++)
        {
            int qi = qo[k];
            try
            {
                long g0 = (long)Js.Num(Api.Stat(u, token), "gen", 0);
                Api.Quality(u, token, qi);
                Thread.Sleep(2500);
                long qf0 = vid.Frames, qb0 = vid.Bytes, qt0 = Clock.Ms;
                Thread.Sleep(3000);
                double qs = (Clock.Ms - qt0) / 1000.0;
                Dictionary<string, object> qst = Api.Stat(u, token);
                long g1 = (long)Js.Num(qst, "gen", 0), kb = (long)Js.Num(qst, "kbps", 0), fp = (long)Js.Num(qst, "fps", 0);
                bool okK = kb == Q.Vals[qi][0], okF = fp >= Q.Vals[qi][1] * 0.6 && fp <= Q.Vals[qi][1] + 2;
                bool okG = k == 3 ? g1 == g0 : g1 > g0;
                qr.Append("«").Append(Q.Names[qi]).Append("»").Append(k == 3 ? " (повтор)" : "").Append(": /stat kbps=").Append(kb)
                  .Append(" fps=").Append(fp).Append(", кодер ").Append(g0).Append("→").Append(g1)
                  .Append("; принято ").Append(((vid.Frames - qf0) / qs).ToString("0", Fmt.Inv)).Append(" кадров/с, ")
                  .Append(((vid.Bytes - qb0) * 8 / qs / 1000).ToString("0", Fmt.Inv)).Append(" кбит/с — ")
                  .Append(okK && okF && okG ? "ДА" : "НЕТ").Append("\n");
                if (!(okK && okF && okG)) qFail = true;
            }
            catch (Exception e) { qr.Append("«").Append(Q.Names[qi]).Append("»: ошибка ").Append(e.Message).Append("\n"); qFail = true; }
        }
        ses.Stop();
        pipe.Pres.Stop();
        disc.Stop();
        Thread.Sleep(400);

        r.Append("окно замера ").Append(sec.ToString("0.00", Fmt.Inv)).Append(" с\n");
        r.Append("кадров/с: принято ").Append(((f1 - f0) / sec).ToString("0.0", Fmt.Inv)).Append(", раскодировано ")
         .Append(((d1 - d0) / sec).ToString("0.0", Fmt.Inv)).Append(" (ключевых за окно ").Append(k1 - k0).Append(")\n");
        r.Append("поток ").Append(((b1 - b0) * 8 / sec / 1000).ToString("0", Fmt.Inv)).Append(" кбит/с\n");
        r.Append("декодирование кадра (вход→NV12 в памяти): среднее ").Append(da.ToString("0.00", Fmt.Inv)).Append(" мс, максимум ")
         .Append(dm.ToString("0.00", Fmt.Inv)).Append(" мс\n");
        double allA, allM;
        long allN;
        pipe.AllDec(out allA, out allM, out allN);
        r.Append("за весь прогон: ").Append(allN).Append(" кадров, среднее ").Append(allA.ToString("0.00", Fmt.Inv)).Append(" мс, максимум ")
         .Append(allM.ToString("0.00", Fmt.Inv)).Append(" мс (первый кадр с настройкой декодера входит сюда)\n");
        lock (keep)
            r.Append("перевод NV12→BGRA: ").Append(keep.N).Append(" кадров, среднее ").Append((keep.N > 0 ? keep.ConvSum / keep.N : 0).ToString("0.00", Fmt.Inv))
             .Append(" мс, максимум ").Append(keep.ConvMax.ToString("0.00", Fmt.Inv)).Append(" мс; показано ").Append(pipe.Pres.Shown)
             .Append(", выкинуто непоказанных ").Append(pipe.Pres.Dropped)
             .Append(", новых буферов кадра ").Append(pipe.Pres.Allocs).Append("\n");
        r.Append("подтверждение «a» (приход кадра → «a» ушло, включая декодирование): среднее ").Append(aa.ToString("0.00", Fmt.Inv))
         .Append(" мс, максимум ").Append(am.ToString("0.00", Fmt.Inv)).Append(" мс, подтверждений за окно ").Append(an).Append("\n");
        r.Append("круг ping→pong: канал картинки ").Append(rtt).Append(" мс, канал ввода ").Append(rttIn).Append(" мс\n");
        r.Append("декодер: ").Append(pipe.Codec.Length > 0 ? pipe.Codec + " — " : "").Append(pipe.DecName)
         .Append(pipe.LowLatency ? ", низкая задержка включена (ICodecAPI)" : ", низкая задержка НЕ подтверждена ICodecAPI")
         .Append(", сбросов ").Append(pipe.Resets).Append(", пропущено до ключевого ").Append(pipe.Skipped)
         .Append(", смен кодека ").Append(pipe.Switches).Append("\n");
        if (pipe.Av1Error.Length > 0) r.Append("AV1 отключён до конца запуска: ").Append(pipe.Av1Error).Append("\n");
        r.Append("кадр ").Append(pipe.OutW).Append("×").Append(pipe.OutH).Append(": строка ").Append(pipe.OutStride).Append(" байт, высота плоскости яркости ")
         .Append(pipe.OutPlaneH).Append(" (в типе декодера ").Append(pipe.OutCodedH).Append(")\n");
        r.Append("цвет: ").Append(pipe.ColorInfo).Append("\n");
        int[] g = pipe.Geom;
        r.Append("кусок экрана в кадре: ").Append(g[0]).Append(",").Append(g[1]).Append(" ").Append(g[2]).Append("×").Append(g[3])
         .Append(" из ").Append(g[4]).Append("×").Append(g[5]).Append("\n");
        if (st != null)
            r.Append("/stat компьютера: жмёт ").Append(Js.Str(st, "enc", "?")).Append(", шлёт ").Append(Js.Str(st, "sfps", "?"))
             .Append(" кадров/с, потолок ").Append(Js.Str(st, "kbps", "?")).Append(" кбит/с, задержка ").Append(Js.Str(st, "lag", "?"))
             .Append(" мс, дорога ").Append(Js.Str(st, "net", "?")).Append(" мс\n");

        r.Append(qr);
        r.Append("\n== Звук (в колонки не выводится)\n");
        r.Append("канал /wsa: ").Append(aud.Off ? "компьютер ответил «off» — звук там выключен" : (aud.Rate > 0 ? "настройка " + aud.Rate + " Гц, " + aud.Channels + " кан." : "настройки не пришло"))
         .Append("\n");
        r.Append("пакетов/с: ").Append(((a1 - a0) / sec).ToString("0.0", Fmt.Inv)).Append(", отсчётов/с после декодера (на канал): ")
         .Append(((s1 - s0) / sec).ToString("0", Fmt.Inv)).Append("\n");
        r.Append("декодер звука: ").Append(snd.DecName.Length > 0 ? snd.DecName : "—").Append(snd.Error.Length > 0 ? ", ошибка: " + snd.Error : "")
         .Append(", ошибок пакетов ").Append(snd.DecErrors).Append("\n");
        if (aud.LastTrace.Length > 0 && s1 - s0 == 0) r.Append("последняя ошибка канала звука: ").Append(aud.LastTrace).Append("\n");

        r.Append("\n== Ввод\n").Append(mouse).Append("\n");

        r.Append("\n== Поиск в сети (UDP ").Append(Discovery.PortNo).Append(")\n");
        lock (answers)
        {
            if (answers.Count == 0) r.Append("ответов нет\n");
            foreach (Found f in answers)
                r.Append("ответил ").Append(f.Ip).Append(": имя «").Append(f.Name).Append("», порт ").Append(f.Port)
                 .Append(f.Home.Length > 0 ? ", постоянный адрес есть" : ", постоянного адреса нет").Append(", ver ").Append(f.Ver)
                 .Append(f.Port == u.Port ? "  ← проверочная копия" : "").Append("\n");
        }

        r.Append("\n== Последний кадр\n");
        byte[] bgra, nv;
        int fw, fh;
        Yuv.Tab tab;
        lock (keep) { bgra = keep.Bgra; nv = keep.Nv12; fw = keep.W; fh = keep.H; tab = keep.Tab; }
        if (bgra == null) { r.Append("кадра нет\n"); return 1; }
        string png = System.IO.Path.Combine(dir, "frame.png");
        BitmapSource bs = BitmapSource.Create(fw, fh, 96, 96, PixelFormats.Bgr32, null, bgra, fw * 4);
        PngBitmapEncoder enc = new PngBitmapEncoder();
        enc.Frames.Add(BitmapFrame.Create(bs));
        using (FileStream fs = File.Create(png)) enc.Save(fs);
        r.Append("сохранён ").Append(png).Append(" (").Append(fw).Append("×").Append(fh).Append(")\n");
        if (nv != null) r.Append(ColorCheck(nv, fw, fh, g));
        return pipe.Decoded > 0 && !qFail ? 0 : 1;
    }

    /// Сверка цветов с настоящим экраном: раскодированный кадр обеими матрицами
    /// против снимка экрана. Какая ближе — ту кодер и использовал. Экран между
    /// кадром и снимком мог чуть измениться, поэтому смотрим на среднее.
    static string ColorCheck(byte[] nv, int fw, int fh, int[] g)
    {
        try
        {
            IntPtr dc = GetDC(IntPtr.Zero);
            int sw = GetDeviceCaps(dc, 118), sh = GetDeviceCaps(dc, 117);
            ReleaseDC(IntPtr.Zero, dc);
            int vx = g[0], vy = g[1];
            if (g[2] != fw || g[3] != fh || vx + fw > sw || vy + fh > sh)
                return "сверка цветов пропущена: кадр " + fw + "×" + fh + " не совпадает с экраном " + sw + "×" + sh + "\n";
            byte[] scr;
            int sstride;
            using (System.Drawing.Bitmap bm = new System.Drawing.Bitmap(sw, sh, System.Drawing.Imaging.PixelFormat.Format32bppRgb))
            {
                using (System.Drawing.Graphics gr = System.Drawing.Graphics.FromImage(bm))
                    gr.CopyFromScreen(0, 0, 0, 0, new System.Drawing.Size(sw, sh));
                System.Drawing.Imaging.BitmapData bd = bm.LockBits(new System.Drawing.Rectangle(0, 0, sw, sh),
                    System.Drawing.Imaging.ImageLockMode.ReadOnly, System.Drawing.Imaging.PixelFormat.Format32bppRgb);
                sstride = bd.Stride;
                scr = new byte[sstride * sh];
                Marshal.Copy(bd.Scan0, scr, 0, scr.Length);
                bm.UnlockBits(bd);
            }
            StringBuilder o = new StringBuilder();
            o.Append("сверка цветов с экраном (").Append(sw).Append("×").Append(sh).Append(", 4800 точек):\n");
            Yuv.Tab[] tabs = { Yuv.Get(false, false), Yuv.Get(true, false), Yuv.Get(false, true), Yuv.Get(true, true) };
            double best = double.MaxValue;
            string bestName = "";
            foreach (Yuv.Tab t in tabs)
            {
                double sum = 0, colorful = 0;
                int n = 0, nc = 0, close = 0;
                for (int iy = 0; iy < 60; iy++)
                    for (int ix = 0; ix < 80; ix++)
                    {
                        int x = (int)((ix + 0.5) * fw / 80), y = (int)((iy + 0.5) * fh / 60);
                        int rr, gg, bb;
                        Yuv.One(nv, fw, fh, x, y, t, out rr, out gg, out bb);
                        int so = (vy + y) * sstride + (vx + x) * 4;
                        int sb = scr[so], sg = scr[so + 1], sr = scr[so + 2];
                        double d = (Math.Abs(rr - sr) + Math.Abs(gg - sg) + Math.Abs(bb - sb)) / 3.0;
                        sum += d; n++;
                        if (d <= 6) close++;
                        // Цветные точки различают матрицы лучше серых: у серого обе дают одно и то же.
                        if (Math.Max(sr, Math.Max(sg, sb)) - Math.Min(sr, Math.Min(sg, sb)) > 40) { colorful += d; nc++; }
                    }
                double avg = sum / n;
                o.Append("  ").Append(t.Name).Append(": средняя разница ").Append(avg.ToString("0.00", Fmt.Inv))
                 .Append(", на цветных точках ").Append(nc > 0 ? (colorful / nc).ToString("0.00", Fmt.Inv) + " (" + nc + " точек)" : "—")
                 .Append(", совпало ±6: ").Append((100.0 * close / n).ToString("0", Fmt.Inv)).Append("%\n");
                double score = nc > 20 ? colorful / nc : avg;
                if (score < best) { best = score; bestName = t.Name; }
            }
            o.Append("  ближе всего: ").Append(bestName).Append("\n");
            return o.ToString();
        }
        catch (Exception e) { return "сверка цветов не удалась: " + e.Message + "\n"; }
    }
}

/// Снимки окон в картинки без показа на экране: содержимое окон собирается,
/// раскладывается и рисуется в RenderTargetBitmap, ни одного окна не создаётся.
static class Shots
{
    public static int Run(string dir)
    {
        Directory.CreateDirectory(dir);
        StringBuilder log = new StringBuilder();
        // Выдуманные компьютеры — только для снимка, в настройки не пишутся.
        Store st = new Store(null);
        Pc a = new Pc("Домашний", "http://192.168.1.5:8787", "https://pc.example.net", "x");
        a.Last = 3;
        st.Put(a);
        Pc b = new Pc("Дача", "", "https://dacha.example.net", "");
        b.Last = 2;
        st.Put(b);

        Try(log, "main-list", delegate
        {
            MainView v = new MainView(st);
            Found f = new Found();
            f.Ip = "192.168.1.5"; f.Port = 8787; f.Name = "DESKTOP-7Q2"; f.Home = "https://pc.example.net"; f.At = Clock.Ms;
            v.AddFound(f);
            Found f2 = new Found();
            f2.Ip = "192.168.1.9"; f2.Port = 8787; f2.Name = "Ноутбук-мамы"; f2.Home = ""; f2.At = Clock.Ms;
            v.AddFound(f2);
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-list.png"));
        });
        Try(log, "main-empty", delegate
        {
            MainView v = new MainView(new Store(null));
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-empty.png"));
        });
        // Поиск шёл дольше 8 секунд и ничего не нашёл.
        Try(log, "main-none", delegate
        {
            MainView v = new MainView(new Store(null));
            v.SearchLong();
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-none.png"));
        });
        // Сохранённые есть, в этой сети никого — подвал с обычной ссылкой.
        Try(log, "main-saved", delegate
        {
            MainView v = new MainView(st);
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-saved.png"));
        });
        Try(log, "main-pin", delegate
        {
            MainView v = new MainView(st);
            Target t = new Target();
            t.Name = "DESKTOP-7Q2"; t.Lan = "http://192.168.1.5:8787";
            v.ShowPin(t, "Неверный код");
            v.TypePin("402");
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-pin.png"));
        });
        // Код из аутентификатора: набрана половина, ошибки нет.
        Try(log, "main-pin-totp", delegate
        {
            MainView v = new MainView(st);
            Target t = new Target();
            t.Name = "DESKTOP-7Q2"; t.Home = "https://pc.example.net"; t.Totp = true;
            v.ShowPin(t, null);
            v.TypePin("402");
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-pin-totp.png"));
        });
        // Пропуск истёк или устройство отключили — так страница открывается после
        // просмотра. Самое узкое окно: длинная строка про аутентификатор переносится.
        Try(log, "main-pin-totp-expired", delegate
        {
            MainView v = new MainView(st);
            Target t = new Target();
            t.Name = "DESKTOP-7Q2"; t.Home = "https://pc.example.net"; t.Totp = true;
            v.ShowPin(t, "Сохранённый вход больше не действует — введи код ещё раз.");
            Render(v, 480, 560, 2, System.IO.Path.Combine(dir, "main-pin-totp-expired.png"));
        });
        // Способ «Логин и пароль»: логин набран, пароль — точками.
        Try(log, "main-pass", delegate
        {
            MainView v = new MainView(st);
            Target t = new Target();
            t.Name = "DESKTOP-7Q2"; t.Home = "https://pc.example.net"; t.Login = "password";
            v.ShowPass(t, null);
            v.TypePass("Хозяин", "секретик");
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-pass.png"));
        });
        // «Оба сразу» с аутентификатором и ошибкой — самое узкое окно.
        Try(log, "main-both", delegate
        {
            MainView v = new MainView(st);
            Target t = new Target();
            t.Name = "DESKTOP-7Q2"; t.Home = "https://pc.example.net"; t.Login = "both"; t.Totp = true;
            v.ShowPass(t, "Неверный логин, пароль или код");
            v.TypePass("Хозяин", "");
            Render(v, 480, 640, 2, System.IO.Path.Combine(dir, "main-both.png"));
        });
        // Компьютер не ответил на /auth быстрее 400 мс.
        Try(log, "main-wait", delegate
        {
            MainView v = new MainView(st);
            Target t = new Target();
            t.Name = "DESKTOP-7Q2"; t.Home = "https://pc.example.net";
            v.ShowWait(t);
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-wait.png"));
        });
        Try(log, "main-addr", delegate
        {
            MainView v = new MainView(st);
            v.ShowAddr();
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-addr.png"));
        });
        Try(log, "main-about", delegate
        {
            MainView v = new MainView(st);
            v.ShowAbout();
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-about.png"));
        });
        // Настройки целиком и с выключенным переключателем: ряд вариантов микрофона
        // и переключатели в обоих состояниях лежат ниже первого экрана.
        Try(log, "main-about-full", delegate
        {
            Store so = new Store(null);
            so.UpdAuto = false;
            MainView v = new MainView(so);
            v.ShowAbout();
            Render(v, 640, 1640, 2, System.IO.Path.Combine(dir, "main-about-full.png"));
        });
        Try(log, "main-updated", delegate
        {
            MainView v = new MainView(st);
            v.ShowNote("Обновлено до версии " + Program.Version, false);
            v.SetUpd("Скачиваю версию " + (Program.Version + 1) + "…");
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-updated.png"));
        });
        Try(log, "main-upderr", delegate
        {
            MainView v = new MainView(st);
            v.ShowNote("Не получилось обновиться: нет прав менять файл программы — папка защищена или файл только для чтения", true);
            Render(v, 640, 720, 2, System.IO.Path.Combine(dir, "main-upderr.png"));
        });

        string framePng = System.IO.Path.Combine(dir, "frame.png");
        BitmapSource still = null;
        if (File.Exists(framePng))
        {
            BitmapImage bi = new BitmapImage();
            bi.BeginInit();
            bi.UriSource = new Uri(framePng);
            bi.CacheOption = BitmapCacheOption.OnLoad;
            bi.EndInit();
            still = bi;
        }
        else log.Append("frame.png нет — окно просмотра нарисовано без картинки\n");
        int[] geom = still != null ? new int[] { 0, 0, still.PixelWidth, still.PixelHeight, still.PixelWidth, still.PixelHeight } : null;

        Try(log, "view", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view.png"));
        });
        Try(log, "view-stats", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.BCapture.On = true; v.BStats.On = true; v.BFull.On = true; v.BFull.Text = "Окно";
            v.ShowBar(false, false);
            v.ShowStats(true);
            v.SetStats("Быстрое видео · принято 30, раскодировано 30, показано 30 кадров/с (шлёт 30)\n" +
                       "Декодер Microsoft H264 Video Decoder MFT, низкая задержка\n" +
                       "Декодирование 3,1 мс (макс 6,4), цвет 2,2 мс (макс 4,0)\n" +
                       "Кадр 2560×1440, BT.601, ограниченный диапазон\nПоток 812 кбит/с, потолок 6000\n" +
                       "Подтверждение кадра 3,4 мс (макс 7,0), круг до компьютера 2 мс\nЗвук 50 пакетов/с, запас 82 мс\nАдрес 192.168.1.5:8787");
            v.ShowCursor(true);
            v.Hint("Ctrl+Alt+Shift+Q — выйти из полного экрана", 3000);
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-stats.png"));
            v.PlaceCursor(still != null ? still.PixelWidth * 0.6 : 600, still != null ? still.PixelHeight * 0.55 : 400);
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-stats.png"));
        });
        Try(log, "view-update", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            v.ShowUpd(Program.Version + 1);
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-update.png"));
            v.UpdMenu(true);   // место меню считается по уже разложенной панели
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-update.png"));
        });
        Try(log, "view-quality", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            v.SetQuality(2);
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-quality.png"));
            v.QMenu(true);   // место списка считается по уже разложенной панели
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-quality.png"));
        });
        // Отметки справа от панели: микрофон и обновление сразу.
        Try(log, "view-marks", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            v.BMic.Visibility = Visibility.Visible;
            v.ShowUpd(Program.Version + 1);
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-marks.png"));
        });
        // Панель у других краёв (настройка): снизу строкой, слева и справа столбиком
        // значков; с отметками, статистикой и открытым списком качества — видно,
        // куда он раскрывается и что ни с чем не слипается.
        foreach (string sd in new string[] { "bottom", "left", "right" })
        {
            string s2 = sd;
            Try(log, "view-bar-" + sd, delegate
            {
                ViewUi v = ViewFor(still, geom);
                v.SetSide(s2);
                v.ShowBar(true, false);
                v.BMic.Visibility = Visibility.Visible;
                v.ShowUpd(Program.Version + 1);
                v.ShowStats(true);
                v.SetStats("Быстрое видео · принято 60, раскодировано 60, показано 60 кадров/с (шлёт 60)\nПоток 812 кбит/с, потолок 6000");
                Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-bar-" + s2 + ".png"));
                v.QMenu(true);   // место списка считается по уже разложенной панели
                Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-bar-" + s2 + ".png"));
            });
        }
        // Окно у края экрана 1366×768 — около 680 точек: панель значками.
        Try(log, "view-narrow", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            v.BMic.Visibility = Visibility.Visible;
            Render(v, 683, 560, 1, System.IO.Path.Combine(dir, "view-narrow.png"));
        });
        // Геймпад подключён: кнопка с режимом в группе переключателей — сверху
        // подписью (с подсказкой о смене режима и строкой в статистике), слева
        // значком в столбике, в узком окне — значком вместе со всей панелью.
        Try(log, "view-pad-top", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            v.ShowPad(true);
            v.SetPadMode(1);
            v.Hint("Геймпад: режим игры — автоматически", 3000);
            v.ShowStats(true);
            v.SetStats("Быстрое видео · принято 60, раскодировано 60, показано 60 кадров/с (шлёт 60)\nПоток 812 кбит/с, потолок 6000\n" +
                       "Микрофон: выключен\nГеймпад: режим игры, вибрация есть");
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-pad-top.png"));
        });
        Try(log, "view-pad-left", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.SetSide("left");
            v.ShowBar(true, false);
            v.ShowPad(true);
            v.SetPadMode(0);
            v.BMic.Visibility = Visibility.Visible;
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-pad-left.png"));
        });
        Try(log, "view-pad-mouse", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            v.ShowPad(true);
            v.SetPadMode(0);
            v.BMic.Visibility = Visibility.Visible;
            v.ShowUpd(Program.Version + 1);
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-pad-mouse.png"));
        });
        Try(log, "view-pad-narrow", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(true, false);
            v.ShowPad(true);
            v.SetPadMode(1);
            v.BMic.Visibility = Visibility.Visible;
            Render(v, 683, 560, 1, System.IO.Path.Combine(dir, "view-pad-narrow.png"));
        });
        Try(log, "view-lost", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(false, false);
            v.ShowPlaque("Связь потеряна — подключаюсь заново", true, "Нет ответа 00:24", true,
                         "Причина: компьютер перестал отвечать — сеть пропала или он уснул");
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-lost.png"));
        });
        // Длинная надпись в две строки — кольцо по первой строке.
        Try(log, "view-noanswer", delegate
        {
            ViewUi v = ViewFor(still, geom);
            v.ShowBar(false, false);
            v.ShowPlaque("Компьютер «DESKTOP-7Q2» не отвечает. Проверь, что программа на нём открыта и доступ включён. Пробую снова…",
                         false, "Нет ответа 00:12", true, "Причина: компьютер отказал в соединении — программа на нём закрыта или доступ выключен");
            Render(v, 1280, 760, 1, System.IO.Path.Combine(dir, "view-noanswer.png"));
        });
        File.WriteAllText(System.IO.Path.Combine(dir, "shots.txt"), log.Length > 0 ? log.ToString() : "всё нарисовано\n", new UTF8Encoding(true));
        return 0;
    }

    static ViewUi ViewFor(BitmapSource still, int[] geom)
    {
        ViewUi v = new ViewUi();
        v.BSound.On = true; v.BKeys.On = true;
        if (still != null) v.SetStill(still, geom);
        return v;
    }

    static void Try(StringBuilder log, string name, Action a)
    {
        try { a(); }
        catch (Exception e) { log.Append(name).Append(": ").Append(e).Append("\n"); }
    }

    static void Render(FrameworkElement el, double w, double h, double scale, string file)
    {
        el.Measure(new Size(w, h));
        el.Arrange(new Rect(0, 0, w, h));
        el.UpdateLayout();
        // Отложенные действия (фокус, раскладка текста) — дать им выполниться.
        Dispatcher.CurrentDispatcher.Invoke(new Action(delegate { }), DispatcherPriority.ContextIdle);
        el.UpdateLayout();
        // Сам элемент, а не кисть с ним: у кисти рамка — границы всего содержимого,
        // и спрятанная выше края панель сдвигала бы и сжимала снимок.
        RenderTargetBitmap bmp = new RenderTargetBitmap((int)(w * scale), (int)(h * scale), 96 * scale, 96 * scale, PixelFormats.Pbgra32);
        bmp.Render(el);
        PngBitmapEncoder enc = new PngBitmapEncoder();
        enc.Frames.Add(BitmapFrame.Create(bmp));
        using (FileStream fs = File.Create(file)) enc.Save(fs);
    }
}
