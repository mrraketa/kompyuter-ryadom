"""Регрессии смены канала, перезапуска и сворачивания. Запуск: python lifecycle.py НОВАЯ_ПАПКА [КОПИИ_ДО].
В тесты подставляются фрагменты исходников. Окна, ввод, процессы scrcpy и сеть имитируются.
"""
import os
from pathlib import Path
import subprocess
import sys

here = Path(__file__).resolve().parent
root = here.parents[2]
java = root / 'ryadom-android/src/ru/raketo4ka/ryadom'
out = Path(sys.argv[1]).resolve()
out.mkdir(parents=True, exist_ok=False)

def read(path):
    return path.read_text(encoding='utf-8-sig')

def part(text, start, end):
    i = text.index(start)
    return text[i:text.index(end, i + len(start))]

def render(name, **sections):
    text = read(here / (name + '.in'))
    for marker, code in sections.items():
        tag = '/*' + marker + '*/'
        assert text.count(tag) == 1, tag
        text = text.replace(tag, code)
    (out / name).write_text(text, encoding='utf-8' if name.endswith('.java') else 'utf-8-sig')

# Если передан снимок, берём из него три изменяемых файла. Формула пауз VideoDec общая.
snapshot = Path(sys.argv[2]) if len(sys.argv) > 2 else None
app = read((snapshot or root) / 'app.cs')
pc = part(app, 'class PhoneFrame : Window', '\nstatic class UI')
state = part(pc, 'StateChanged += delegate', '        Focusable = true;')
typing = part(pc, 'StateChanged += delegate { ActiveTyping();', '        Closing +=')
adopt = part(pc, 'watch = new DispatcherTimer();', '        if (glow) StartGlow();')
# При вынесении опроса в отдельные методы включаем их в тест вместе с подпиской.
helpers = part(pc, '    bool pollingPaused;', '    double Dpi()') if '    bool pollingPaused;' in pc else ''
render('WindowCheck.cs',
       STATE=state + typing,
       IDLE=part(pc, 'idle = new DispatcherTimer();', '        applyTmr = new DispatcherTimer();'),
       WATCH=adopt, HELPERS=helpers,
       LAYOUT=part(pc, 'void Layout()', '        double k = 96.0 / Dpi();'),
       HOTKEY=part(pc, 'void SyncBarShortcut()', '    IntPtr PhoneClick('),
       HOOK=part(pc, 'void Hook(Process p)', '    void StartFind()'),
       FINISH=part(pc, 'void FinishMirror()', '    bool fired;'),
       RELEASE=part(pc, 'void Release()', '        Process p = proc;'),
       RESTART=part(pc, 'void RestartStream()', '    /// Снимок окна').replace('System.Threading.Thread', 'InlineThread'),
       LAUNCH=part(app, 'public static Process LaunchScrcpy(', '    public static bool StartMirror('))

view = read((snapshot or java) / 'ViewActivity.java')
link = read((snapshot or java) / 'net/Link.java')
dec = read(java / 'VideoDec.java')
render('RetryCheck.java',
       NEED=part(view, 'public void onNeedKey(int wait)', '            @Override public void onTrouble('),
       KEY=part(view, '// Новый ключевой кадр', '    // Плашка «декодер'),
       DISCONNECT=part(view, 'private void disconnect()', '        stopSound();'),
       DELAY=part(dec, 'static int retryWait(', '    /** Декодер показал'),
       RECONNECT=part(link, 'public void reconnect()', '    public void stop()'))
src = out / 'RetryCheck.java'

def run(*command, check=True):
    return subprocess.run(command, cwd=out, check=check).returncode

fw = Path(os.environ['WINDIR']) / 'Microsoft.NET/Framework64/v4.0.30319'
jdk = Path(os.environ.get('ANDROID_SDK_ROOT') or Path.home() / 'Downloads/android-sdk') / 'jdk/bin'
run(fw / 'csc.exe', '/nologo', '/utf8output', '/r:' + str(fw / 'WPF/WindowsBase.dll'), 'WindowCheck.cs')
pc_result = run(out / 'WindowCheck.exe', check=False)
opts = ['-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-XX:TieredStopAtLevel=1', '-Xmx96m']
run(jdk / 'javac.exe', *['-J' + opt for opt in opts], '--release', '11', '-encoding', 'UTF-8', src)
java_result = run(jdk / 'java.exe', *opts, '-cp', '.', 'RetryCheck', check=False)
sys.exit(int(bool(pc_result or java_result)))
