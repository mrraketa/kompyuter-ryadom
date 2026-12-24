// Посредник 8797 → 8796: раз в 8 с задерживает поток сервер→клиент на 300/500 мс,
// как мобильная сеть. Только для проверки подстройки запаса звука.
const net = require('net');
const socks = new Set();
net.createServer(c => {
  const s = net.connect(8796, '127.0.0.1');
  c.pipe(s);
  s.pipe(c);
  socks.add(s);
  const end = () => { socks.delete(s); c.destroy(); s.destroy(); };
  c.on('error', end); s.on('error', end); c.on('close', end); s.on('close', end);
}).listen(8797, '127.0.0.1');
let k = 0;
setInterval(() => {
  const ms = k++ % 2 ? 500 : 300;
  for (const s of socks) s.pause();
  console.log(new Date().toTimeString().slice(0, 8), 'стоп', ms);
  setTimeout(() => { for (const s of socks) s.resume(); }, ms);
}, 8000);
