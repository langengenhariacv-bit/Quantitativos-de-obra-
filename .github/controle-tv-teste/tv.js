// TV LG simulada na porta 3000. modo: nova (webOS 26), nega (nunca libera), antiga
const {WebSocketServer}=require('ws');
module.exports=function(modo){
  const log={teclas:[],pedidos:0,regs:[]};let ptrs=[];
  const w=new WebSocketServer({port:3000});
  w.on('connection',(s,req)=>{
    if(req.url.startsWith('/ptr')){ptrs.push(s);s.on('message',m=>{const n=/name:(\w+)/.exec(m);log.teclas.push(n?n[1]:String(m).trim());console.log('LG',n?n[1]:String(m).trim().replace(/\n/g,' '))});return;}
    let signed=null;
    s.on('message',m=>{const d=JSON.parse(m),r=o=>s.send(JSON.stringify({id:d.id,...o}));
      if(d.type==='hello')return s.send(JSON.stringify({type:'hello',id:d.id,payload:{deviceOS:'webOS',deviceOSReleaseVersion:modo==='antiga'?'4.1.0':'11.2.0'}}));if(/getSystemInfo/.test(d.uri||''))return r({type:'response',payload:{modelName:'SIMULADA'}});
      if(d.type==='register'){signed=!!d.payload.manifest.signed;if(!signed&&(d.payload.manifest.signatures||!d.payload.manifest.permissions.includes('CONTROL_MOUSE_AND_KEYBOARD')||!d.payload.manifest.permissions.includes('TEST_SECURE')))console.log('MANIFESTO ERRADO');const k=d.payload['client-key'];log.regs.push([signed,k||null]);
        const want=signed?'antiga':'nova';
        if(k!==want){log.pedidos++;console.log('PEDIDO NA TV');r({type:'response',payload:{pairingType:'PROMPT'}});}
        setTimeout(()=>r({type:'registered',payload:{'client-key':want}}),k===want?0:300);return;}
      if(/getPointer/.test(d.uri)){
        if(modo==='nega'||(modo==='nova'&&signed))return r({type:'error',error:'401 insufficient permissions',payload:{}});
        return r({type:'response',payload:{socketPath:'ws://10.0.2.2:3000/ptr'}});}
      if(/getVolume/.test(d.uri))return r({type:'response',payload:{volume:12,muted:false}});
      r({type:'response',payload:{returnValue:true}});});
  });
  return {log,surda:()=>{w.clients.forEach(c=>{c.removeAllListeners('message');c._socket.pause()})},fechaPtr:()=>{ptrs.forEach(p=>p.close());ptrs=[]},fim:()=>{w.clients.forEach(c=>c.terminate());return new Promise(r=>w.close(r))}};
};
if(require.main===module){const t=module.exports(process.argv[2]);process.stdin.on('data',d=>{if(/fecha/.test(d))t.fechaPtr();if(/log/.test(d))console.log(JSON.stringify(t.log))});}
