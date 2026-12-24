// Изолированный DOM без открытия браузера и обращения к системному буферу.
const {JSDOM}=require("jsdom"), assert=require("node:assert/strict"), fs=require("node:fs")
async function test(){
  const html=fs.readFileSync(__dirname+"/hosting.html","utf8")
  let data={ready:false,ordered:false}, clipboard="", unavailable=false, disconnect=false, requests=0
  const dom=new JSDOM(html,{runScripts:"dangerously",url:"http://127.0.0.1:42121/#fixture",beforeParse(w){
    w.scrollTo=()=>{}
    w.navigator.clipboard={writeText:async x=>{clipboard=x}}
    w.fetch=async(path,opts)=>{
      assert.equal(opts.headers["X-Session"],"fixture")
      if(disconnect)throw new TypeError("offline")
      if(path==="/order")data.ordered=true
      if(path==="/wizard"){assert.equal(opts.body,undefined);requests++}
      return {ok:!unavailable,status:unavailable?403:200,json:async()=>({...data})}
    }
  }})
  const {window:w}=dom,doc=w.document
  const turn=()=>new Promise(resolve=>setTimeout(resolve,10))
  const click=a=>{const el=doc.querySelector('[data-act="'+a+'"]');assert.ok(el,a);el.click()}
  try{
    await turn()
    click("person");click("sms");click("confirm")
    assert.ok(doc.querySelector("#digits"))
    doc.querySelector("#digits").value="4826"
    click("confirm");click("home");click("plans");click("plan-0")
    const term=doc.querySelector("#period");term.value="3";term.dispatchEvent(new w.Event("change",{bubbles:true}))
    assert.ok(doc.body.textContent.includes("747"))
    click("pay");click("order");await turn();click("access")
    assert.ok(!doc.querySelector('[data-act="copy-password"]'))
    assert.ok(!doc.querySelector('[data-act="wizard"]'))
    Object.assign(data,{ready:true,ip:"127.0.0.1",login:"ubuntu",port:22,password:"fake-password",fps:{"ssh-ed25519":"SHA256:test"}})
    await w.refresh()
    assert.ok(!doc.body.textContent.includes(data.password))
    for(const name of ["ssh","ip","port","login","password"]){
      click("copy-"+name)
      assert.equal(clipboard,name==="ssh"?"ssh ubuntu@127.0.0.1 -p 22":String(data[name]))
    }
    click("eye");assert.ok(doc.body.textContent.includes(data.password))
    click("wizard");await turn()
    assert.equal(requests,1)
    assert.ok(!doc.body.textContent.includes(data.password))
    assert.ok(!JSON.stringify(w.sessionStorage).includes(data.password))
    disconnect=true;await w.refresh()
    assert.ok(!doc.body.textContent.includes(data.password))
    assert.equal(w.sessionStorage.getItem("lab"),"fixture")
    disconnect=false;await w.refresh()
    assert.ok(doc.querySelector('[data-act="copy-password"]'))
    assert.ok(!doc.body.textContent.includes(data.password))
    disconnect=true
    for(let i=0;i<4;i++) await w.refresh()
    assert.ok(doc.querySelector('[data-act="retry"]'))
    disconnect=false;click("retry");await turn()
    assert.ok(doc.querySelector('[data-act="copy-password"]'))
    unavailable=true;await w.refresh()
    assert.ok(doc.body.textContent.includes("Сеанс завершён"))
    assert.ok(!doc.body.textContent.includes(data.password))
    console.log("Регистрация, тариф, заказ, выдача, копирование, восстановление и закрытие OK")
  }finally{w.close()}
}
test().catch(e=>{console.error(e);process.exitCode=1})
