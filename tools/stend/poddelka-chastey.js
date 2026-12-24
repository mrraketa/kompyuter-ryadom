// Подставной сервер частей (scrcpy, ffmpeg) для проверки загрузки — только петля.
//   node poddelka-chastey.js <порт> <папка с настоящими архивами>
// Копию запускать с --port N --chasti-url http://127.0.0.1:<порт>/<режим>.
// Режимы:
//   /ok/<файл>  — отдаёт файл как есть, понимает Range;
//   /bad/<файл> — тот же размер, но один байт в середине изменён (подмена);
//   /cut/<файл> — первая отдача без Range обрывается на середине, дальше — как /ok.
// Каждый запрос — строкой в вывод: режим, файл, Range, сколько отдал.
const http = require('http');
const fs = require('fs');
const path = require('path');

const port = +process.argv[2];
const dir = process.argv[3];
const cutDone = new Set();

http.createServer((req, res) => {
  const m = /^\/(ok|bad|cut)\/([A-Za-z0-9._-]+)$/.exec(req.url);
  const file = m ? path.join(dir, m[2]) : '';
  if (!m || !fs.existsSync(file)) { res.writeHead(404); res.end(); console.log('404 ' + req.url); return; }
  const mode = m[1], name = m[2];
  const size = fs.statSync(file).size;
  const range = req.headers['range'] || '';
  const r = /^bytes=(\d+)-$/.exec(range);
  const from = r ? +r[1] : 0;
  if (from >= size) { res.writeHead(416); res.end(); console.log(`${mode} ${name} range=${range} -> 416`); return; }
  const headers = { 'Content-Type': 'application/zip', 'Accept-Ranges': 'bytes', 'Content-Length': size - from };
  if (r) headers['Content-Range'] = `bytes ${from}-${size - 1}/${size}`;
  res.writeHead(r ? 206 : 200, headers);
  let sent = 0;
  const cut = mode === 'cut' && !r && !cutDone.has(name) ? Math.floor(size / 2) : -1;
  if (cut > 0) cutDone.add(name);
  const flip = mode === 'bad' ? Math.floor(size / 2) : -1;
  const st = fs.createReadStream(file, { start: from, highWaterMark: 1 << 16 });
  st.on('data', (chunk) => {
    if (flip >= 0 && from + sent <= flip && flip < from + sent + chunk.length) {
      chunk = Buffer.from(chunk);
      chunk[flip - from - sent] ^= 0xFF;
    }
    if (cut > 0 && sent + chunk.length >= cut) {
      res.write(chunk.subarray(0, cut - sent));
      sent = cut;
      st.destroy();
      console.log(`${mode} ${name} range=${range || '-'} -> оборвал на ${sent} из ${size}`);
      setTimeout(() => req.socket.destroy(), 50);
      return;
    }
    sent += chunk.length;
    if (!res.write(chunk)) { st.pause(); res.once('drain', () => st.resume()); }
  });
  st.on('end', () => { res.end(); console.log(`${mode} ${name} range=${range || '-'} -> отдал ${sent}`); });
  req.on('close', () => st.destroy());
}).listen(port, '127.0.0.1', () => console.log('слушаю 127.0.0.1:' + port));
