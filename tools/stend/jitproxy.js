// Посредник 8797 → 8796 «как мобильная сеть»: поток сервер→клиент то и дело
// придерживается на 50–250 мс (пачки), раз в ~10 с — на 500 мс.
const net = require('net');
const socks = new Set();
net.createServer(c => {
  const s = net.connect(8796, '127.0.0.1');
  c.pipe(s); s.pipe(c); socks.add(s);
  const end = () => { socks.delete(s); c.destroy(); s.destroy(); };
  c.on('error', end); s.on('error', end); c.on('close', end); s.on('close', end);
}).listen(8797, '127.0.0.1');
let n = 0;
(function tick() {
  const big = ++n % 12 === 0;
  const hold = big ? 500 : 50 + Math.floor(Math.random() * 200);
  for (const s of socks) s.pause();
  setTimeout(() => {
    for (const s of socks) s.resume();
    setTimeout(tick, 300 + Math.floor(Math.random() * 600));
  }, hold);
})();
