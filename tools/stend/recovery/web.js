// Извлекаем JS видеоканала, имитируем сбой VideoDecoder и детерминированные таймеры.
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const assert = require('node:assert/strict');
const src = fs.readFileSync(path.join(__dirname, '../../../app.cs'), 'utf8');
// Обработчики страницы без браузера и без реального ввода или сетевых запросов.
const main = src.slice(src.indexOf('<script>',src.indexOf('const string Html ='))+8);
const script = main.slice(0,main.indexOf('</script>')).replaceAll('""','"');
new vm.Script(script);
function block(from, to) {
    const i = script.indexOf(from), j = script.indexOf(to,i+1);
    assert(i>=0 && j>i, 'Не найден фрагмент скрипта страницы');
    return script.slice(i,j);
}
const origin = 'http://127.0.0.1:8796';
const elements = {bopenrow:{style:{}}, bopen:{}, warn:{getAttribute(){return '';}}};
const requests = [];
const browser = vm.createContext({
    location:{origin}, navigator:{userAgent:'Android'},
    document:{getElementById:id=>elements[id]}, wsRdy:false,
    XMLHttpRequest:class {
        open(method,url){ this.method=method; this.url=url; }
        setRequestHeader(name,value){ this.header=[name,value]; }
        send(){ requests.push([this.method,this.url,this.header]); }
    },
});
vm.runInContext(block('var HOME=', 'if(!window.isSecureContext'),browser);
assert.equal(elements.bopen.href, 'ryadom://open?u='+encodeURIComponent(origin));
assert.equal(elements.bopenrow.style.display, 'flex');
vm.runInContext(block('var send=function(qs)', '/* Картинка идёт по своему каналу'),browser);
browser.send('');
assert.deepEqual(requests,[['POST','/i?',['X-Ryadom-Input','1']]]);
console.log('Android-ссылка без пропуска и резервный запрос страницы OK');
const start = src.indexOf('var canH264=');
const end = src.indexOf('\nvideoStart();', start);
assert(start > 0 && end > start);
let now = 0;
const tasks = [], attempts = [];
class Decoder {
    static async isConfigSupported() { return {supported:true}; }
    constructor(options) { this.options=options; }
    configure() {}
    close() {}
}
class Socket {
    constructor(url) {
        attempts.push({url, ready:context.decReady});
    }
    close() { this.onclose(); }
}
const context = vm.createContext({
    VideoDecoder: Decoder, window:{ VideoDecoder: Decoder }, WebSocket: Socket,
    Date: {now:()=>now}, performance:{now:()=>now}, screen:{width:800,height:600}, qAct:()=>({codec:0}),
    wrap:{classList:{add(){},remove(){}}}, fallbackLater(){}, base:'ws://localhost',
    wvTry:0, mjpeg:false, setTimeout(fn,ms){const t={fn,at:now+ms};tasks.push(t);return t;},
    clearTimeout(t){const i=tasks.indexOf(t);if(i>=0)tasks.splice(i,1);},
});
vm.runInContext(block('var frameId=', '/* Разбираем пакет плиток'),context);
assert(!script.includes('c=probe') && !script.includes('prCheck('));
context.statOn=false;
assert.equal(context.frameAck(0,0),'a');
context.statOn=true;
assert.equal(context.frameAck(0,10),'a:1');
assert.equal(context.frameAck(2,18),'a');
assert.equal(context.frameMs,-1);
assert.equal(context.frameAck(1,52),'a');
assert.equal(context.frameMs,42);
assert.equal(context.frameAck(0,1510),'a:2');
context.frameReset();
assert.equal(context.frameAck(2,1700),'a:3');
assert.equal(context.frameMs,-1);
assert.equal(context.frameAck(-1,1800),'a');
assert.equal(context.frameMs,-1);
context.statOn=false;
console.log('Статистика страницы без чтения пикселей OK');
vm.runInContext(src.slice(start,end).replaceAll('""','"'),context);
async function tick(ms) {
    const target=now+ms;
    await new Promise(resolve=>setImmediate(resolve));
    while(tasks.length && tasks.sort((a,b)=>a.at-b.at)[0].at<=target) {
        const t=tasks.shift();
        now=t.at;
        t.fn();
        await new Promise(resolve=>setImmediate(resolve));
    }
    now=target;
}
(async()=>{
    await tick(0);
    context.wv=null;context.parked=true;
    context.videoStart();
    assert.equal(attempts.length,0,'запуск видео в фоне');
    context.parked=false;
    context.videoStart();
    assert(attempts[0].ready && attempts[0].url.includes('av1'));
    context.wv.onopen();
    context.decAv1=true;
    let dropped=0;
    context.vq.push({close(){dropped++;}});
    context.vRaf=context.setTimeout(()=>assert.fail('Остался таймер старого видеоканала'),40);
    context.dec.options.error();
    assert.equal(dropped,1,'Не освобождён кадр старого канала');
    await tick(350);
    assert.equal(attempts.length,1,'повторное открытие раньше готовности декодера');
    await tick(400);
    assert(attempts[1].ready && attempts[1].url.includes('h264') && !attempts[1].url.includes('av1'));
    for (let n=0;n<2;n++) {
        context.wv.onopen();
        context.dec.options.error();
        await tick(800);
    }
    assert(attempts[2].ready && attempts[2].url.includes('h264'));
    assert(attempts[3].url.endsWith('/wsv'));
    console.log('Web: AV1 -> H.264 -> H.264 -> JPEG OK');
})().catch(e=>{ console.error(e);process.exitCode=1; });

// Касания без часов системы и нажатий в Windows.
for (const direct of [false,true]) {
    const ev={}, timers=new Map(), log=[];
    let clock=1000, id=0;
    const env={direct, pad:{addEventListener:(k,f)=>ev[k]=f}, send:m=>log.push(m),
        Date:{now:()=>clock}, setTimeout:(f,ms)=>{timers.set(++id,[clock+ms,f]);return id},
        clearTimeout:i=>timers.delete(i), scrW:100,scrH:100,ox:0,oy:0,zoom:1,dx:0,dy:0,
        tip(){},follow(){},drawCur(){},nudgeCur(){}};
    vm.runInNewContext(block('var t0=0,moved=0','function buzz()'),env);
    function step(ms){clock+=ms;for(const [k,[at,f]] of timers)if(at<=clock){timers.delete(k);f()}}
    function fire(k,x=10){ev['touch'+k]({preventDefault(){},touches:x==null?[]:[{clientX:x,clientY:20}]})}
    function tap(ms){fire('start');step(ms);fire('end',null);step(50)}
    tap(50);tap(50);
    const keys=()=>log.filter(m=>/^c=[kdu]&/.test(m)).map(m=>m.slice(2,3)).join('');
    assert.equal(keys(),'kk','двойное касание');
    if(direct) assert(log.every(m=>m.includes('x=0.10000')&&m.includes('y=0.20000')));
    if(direct){
        log.length=0;fire('start');env.oy=40;step(60);fire('end',null);
        assert.equal(log.length,1);assert(log[0].includes('y=0.20000'));
        env.oy=0;
    }
    log.length=0;tap(285);tap(429);assert.equal(keys(),'kk');
    log.length=0;tap(500);assert.equal(keys(),'du');
    log.length=0;fire('start');fire('move',55);fire('move',10);fire('end',null);step(500);assert.equal(keys(),'');
    fire('start');fire('cancel',null);step(500);assert.equal(keys(),'');
    fire('start');step(500);fire('cancel',null);assert.equal(keys(),'du');
}
console.log('OK touch: taps, coordinates, drag, cancel');
