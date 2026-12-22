// TV LG simulada na porta 3000. modo: nova (webOS 26), nega (nunca libera), antiga
const {WebSocketServer}=require('ws');
module.exports=function(modo){
  const log={teclas:[],pedidos:0,regs:[]};let ptrs=[];
  const w=new WebSocketServer({port:3000});
  w.on('connection',(s,req)=>{
    if(req.url.startsWith('/ptr')){ptrs.push(s);s.on('message',m=>{const n=/name:(\w+)/.exec(m);log.teclas.push(n?n[1]:String(m).trim());console.log('LG',n?n[1]:String(m).trim().replace(/\n/g,' '))});return;}
    let signed=null;
    s.on('message',m=>{const d=JSON.parse(m),r=o=>s.send(JSON.stringify({id:d.id,...o}));
      if(d.type==='register'){signed=!!d.payload.manifest.signed;const k=d.payload['client-key'];log.regs.push([signed,k||null]);
        const want=signed?'antiga':'nova';
        if(k!==want){log.pedidos++;r({type:'response',payload:{pairingType:'PROMPT'}});}
        setTimeout(()=>r({type:'registered',payload:{'client-key':want}}),k===want?0:300);return;}
      if(/getPointer/.test(d.uri)){
        if(modo==='nega'||(modo==='nova'&&signed))return r({type:'error',error:'401 insufficient permissions',payload:{}});
        return r({type:'response',payload:{socketPath:'ws://10.0.2.2:3000/ptr'}});}
      if(/getVolume/.test(d.uri))return r({type:'response',payload:{volume:12,muted:false}});
      r({type:'response',payload:{returnValue:true}});});
  });
  return {log,fechaPtr:()=>{ptrs.forEach(p=>p.close());ptrs=[]},fim:()=>{w.clients.forEach(c=>c.terminate());return new Promise(r=>w.close(r))}};
};
if(require.main===module){const t=module.exports(process.argv[2]);process.stdin.on('data',d=>{if(/fecha/.test(d))t.fechaPtr();if(/log/.test(d))console.log(JSON.stringify(t.log))});}
