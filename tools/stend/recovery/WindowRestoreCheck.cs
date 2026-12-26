using System;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Reflection;

// Compile with app.cs and /main:WindowRestoreCheck. Own invisible test window only.
class WindowRestoreCheck
{
    [System.Runtime.InteropServices.DllImport("user32.dll")]
    static extern bool SetWindowPos(IntPtr hwnd, IntPtr after, int x, int y, int width, int height, uint flags);
    [System.Runtime.InteropServices.DllImport("user32.dll")]
    static extern bool GetWindowRect(IntPtr hwnd, out Bounds bounds);
    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    struct Bounds { public int Left, Top, Right, Bottom; }
    static int failures;
    static void Drain()
    {
        for (int i = 0; i < 3; ++i)
            Dispatcher.CurrentDispatcher.Invoke(DispatcherPriority.ApplicationIdle, new Action(delegate {}));
    }
    static void Check(MainWindow w, string name, bool home)
    {
        Drain();
        FrameworkElement panel = (FrameworkElement)w.Content;
        Bounds bounds;
        if (!GetWindowRect(new System.Windows.Interop.WindowInteropHelper(w).Handle, out bounds)) throw new Exception("bounds");
        double scale = PresentationSource.FromVisual(w).CompositionTarget.TransformToDevice.M11;
        double outer = (bounds.Right - bounds.Left) / scale;
        bool ok = Math.Abs(outer - 660) <= 2 && w.WindowState == WindowState.Normal && Math.Abs(w.ActualWidth - 660) <= 2 &&
            panel.ActualWidth > 600 && w.ActualHeight <= w.MaxHeight + 1 && w.ActualHeight > 220 &&
            w.SizeToContent == (home ? SizeToContent.Height : SizeToContent.Manual);
        Console.WriteLine("{0} {1} width={2} height={3} panel={4} mode={5}",
            ok ? "OK" : "FAIL", name, w.ActualWidth, w.ActualHeight, panel.ActualWidth, w.SizeToContent);
        if (!ok) failures++;
        if (name != "restore160") return;
        int width = (int)Math.Ceiling(panel.ActualWidth), height = (int)Math.Ceiling(panel.ActualHeight);
        var bmp = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
        var bg = new DrawingVisual();
        using (var dc = bg.RenderOpen()) dc.DrawRectangle(T.Bg, null, new Rect(0,0,width,height));
        bmp.Render(bg);
        bmp.Render(panel);
        var enc = new PngBitmapEncoder();
        enc.Frames.Add(BitmapFrame.Create(bmp));
        using (var file = File.Create(Path.Combine(Core.Root, "restore.png"))) enc.Save(file);
    }
    [STAThread] static int Main()
    {
        T.Init();
        Core.Test = true;
        PhoneCast.Inp.Dry = true;
        Core.Init();
        PhoneCast.Jr.Dir = Core.TxtDir;
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        var w = new MainWindow { ShowActivated=false, ShowInTaskbar=false, Opacity=0 };
        w.WindowStartupLocation = WindowStartupLocation.Manual;
        w.Left = -12000; w.Top = -12000;
        w.WindowState = WindowState.Minimized;
        w.Show(); Drain();
        w.WindowState = WindowState.Normal;
        Check(w, "initial", true);
        w.Width = 160; Drain();
        // Reproduce a narrow saved Windows restore rectangle, bypassing Reveal().
        w.WindowState = WindowState.Minimized; Drain();
        w.WindowState = WindowState.Normal;
        Check(w, "restore160", true);
        w.Width = 660; Drain();
        w.Hide(); w.Width = 154; w.Show();
        Check(w, "show154", true);
        w.Width = 660; Drain();
        var flags = BindingFlags.Instance | BindingFlags.NonPublic;
        typeof(MainWindow).GetField("viewer", flags).SetValue(w, new Border());
        typeof(MainWindow).GetMethod("ShowComputers", flags).Invoke(w,null);
        w.Width = 160; Drain();
        w.WindowState = WindowState.Minimized; Drain();
        w.WindowState = WindowState.Normal;
        Check(w, "viewer", false);
        typeof(MainWindow).GetMethod("GoHome", flags).Invoke(w,null);
        Check(w, "home", true);
        for (int i=0;i<3;i++)
        {
            w.WindowState = WindowState.Minimized; Drain();
            w.WindowState = WindowState.Normal; Check(w, "repeat", true);
        }
        // A late native resize can arrive after WPF raises StateChanged.
        IntPtr hwnd = new System.Windows.Interop.WindowInteropHelper(w).Handle;
        if (!SetWindowPos(hwnd, IntPtr.Zero, 0, 0, 154, 900, 0x16)) return 2;
        Drain();
        Check(w, "nativeLateResize", true);
        w.WindowState = WindowState.Minimized; Drain();
        w.WindowState = WindowState.Normal;
        Check(w, "native", true);
        w.Close(); app.Shutdown();
        return failures == 0 ? 0 : 1;
    }
}
