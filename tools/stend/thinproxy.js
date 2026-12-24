// Посредник 8797 → 8796 с узким каналом: сервер→клиент не больше KBPS кбит/с.
const net = require('net');
const KBPS = +(process.argv[2] || 300);
net.createServer(c => {
  const s = net.connect(8796, '127.0.0.1');
  c.pipe(s);
  const q = []; let qb = 0;
  s.on('data', d => { q.push(d); qb += d.length; if (qb > 200000) s.pause(); });
  const per = KBPS * 1000 / 8 / 50;        // байт за 20 мс
  const t = setInterval(() => {
    let left = per;
    while (left > 0 && q.length) {
      let d = q[0];
      if (d.length > left) { c.write(d.subarray(0, left)); q[0] = d.subarray(left); qb -= left; left = 0; }
      else { c.write(d); q.shift(); qb -= d.length; left -= d.length; }
    }
    if (qb < 100000) s.resume();
  }, 20);
  const end = () => { clearInterval(t); c.destroy(); s.destroy(); };
  c.on('error', end); s.on('error', end); c.on('close', end); s.on('close', end);
}).listen(8797, '127.0.0.1');
