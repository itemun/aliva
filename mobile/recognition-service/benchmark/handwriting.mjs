// Opt-in benchmark. Only the generated images below are accepted. No response text is logged.
import sharp from 'sharp';
import {recognize} from '../server.mjs';

const base='https://api.deepinfra.com/v1/openai';
const model='Qwen/Qwen3-VL-30B-A3B-Instruct';
const key=process.env.LLM_API_KEY;
const penDate='M0 22 C17 21 24 -19 20 -1 L18 51 M38 8 C49 -28 102 11 31 51 L73 51 M82 46 l1 1 M100 33 C98 -22 139 -10 136 24 S100 62 100 33 M150 8 C164 -21 201 10 151 49 L191 49 M205 48 l1 0 M223 7 C237 -33 271 9 221 50 L268 50 M276 24 C279 -21 312 -9 310 28 S272 65 276 24 M321 7 C346 -18 363 8 324 53 L360 51 M371 1 L407 1 L383 53';
const penNote='M5 38 Q60 -32 54 10 Q51 22 17 42 C-4 60 24 61 48 48 C93 16 70 13 61 33 C40 78 124 -3 90 18 Q59 65 110 30 Q140 8 121 34 C107 63 177 20 154 16 C141 12 141 69 113 86 Q94 95 181 29 Q193 20 186 37 Q179 66 221 24 L214 44 Q255 37 258 13 Q263 -5 241 27 Q225 58 302 22 M324 12 Q351 -7 349 19 L339 51 M365 13 L402 7 L373 55';
const seal='<circle cx="711" cy="1110" r="95" fill="none" stroke="#283989" stroke-width="4"/><text x="657" y="1120" fill="#283989">ТЕСТ</text>';
const sign='<text x="70" y="1180">Подпись</text><path d="M225 1170 Q380 1060 310 1165 C260 1250 330 1090 322 1168 S395 1109 381 1158 L481 1164" fill="none" stroke-width="4" stroke="#235486"/>';
function pen(path,ink,scale=1,y=600,x=128){
  return `<path d="${path}" transform="translate(${x} ${y}) scale(${scale}) skewX(-17)" stroke="${ink}" stroke-width="4" fill="none" stroke-linecap="round"/>`;
}
const rows=Array.from({length:10},(_,i)=>`<text x="110" y="${293+i*59}">Показатель ${i+1}</text><text x="540" y="${293+i*59}">${i+2},3</text><path d="M80 ${310+i*59}H885" stroke="#444"/>`).join('');
const cases=[
  ['print',false,''],['italic',false,'<text x="90" y="490" font-style="italic" fill="#233290">Контроль 12.02.2027</text>'],
  ['table',false,rows],['signature',false,sign],['stamp',false,seal],['table-sign',false,rows+sign],
  ['blue-date',true,pen(penDate,'#2435a0')],['dark-note',true,pen(penNote,'#111')],
  ['tiny-date',true,rows+pen(penDate,'#202020',0.32,632,655)],
  ['faint-note',true,pen(penNote,'#999',0.62,1040)+sign],
  ['two-lines',true,pen(penDate,'#23478a',1.2,505)+pen(penNote,'#263f84',1.45,648)],
  ['table-note',true,rows+pen(penNote,'#2652a0',0.55,890)+seal]
];
async function generate(overlay){
  const svg=`<svg xmlns="http://www.w3.org/2000/svg" width="1000" height="1400">
    <rect width="100%" height="100%" fill="white"/><g fill="#222" font-family="Arial" font-size="30">
    <text x="70" y="115" font-weight="bold">Тестовый бланк обследования</text>
    <text x="70" y="195">Дата 12.12.2026</text>${overlay}
    <text x="70" y="1000">Следующее посещение</text><text x="70" y="1310">Синтетический пример</text></g></svg>`;
  return sharp(Buffer.from(svg),{density:92}).jpeg({quality:90}).toBuffer();
}
const detector='Есть ли на странице значимые записи от руки? Ищи также небольшие записи и цифры поверх печатного бланка. Подпись, штамп и печатный курсив сами по себе не считаются. Ответь только одним символом: 1 если да, 0 если нет, ? если не уверен.';
async function measure([id,positive,overlay],variant){
  const src=await generate(overlay),start=performance.now();
  let label='error',code=0,tokens=0;
  try{
    const img=variant==='short640'?await sharp(src).resize({height:640}).jpeg({quality:90}).toBuffer():src;
    const url='data:image/jpeg;base64,'+img.toString('base64');
    const transport=async(u,o)=>{
      const response=await fetch(u,o);
      code=response.status;
      if(!response.ok)throw Error('response');
      const data=await response.json();
      tokens=data.usage?.completion_tokens??0;
      return {ok:true,json:async()=>data};
    };
    if(variant==='baseline'){
      // Stop after the real first pass. Do not spend tokens on the specialist or crops.
      const result=await recognize([url],{base,key,model,asyncPage:true,handwritingModel:'benchmark-disabled',chargeExtra:()=>false},transport);
      label=result.pages[0].checkedPrint?'0':result.pages[0].review?.reason==='partial'?'partial':'1';
    }else{
      const data=await (await transport(base+'/chat/completions',{method:'POST',redirect:'error',headers:{
        Authorization:'Bearer '+key,'Content-Type':'application/json'},signal:AbortSignal.timeout(60000),
        body:JSON.stringify({model,temperature:0,store:false,max_completion_tokens:5,messages:[{role:'user',content:[
          {type:'text',text:detector},{type:'image_url',image_url:{url,detail:'high'}}]}]})})).json();
      const value=data.choices[0].message.content.trim();
      label=['0','1','?'].includes(value)?value:'invalid';
    }
  }catch{label='error'}
  const record={id,positive,variant,label,ms:Math.round(performance.now()-start),tokens,code};
  if(!process.argv.includes('--overlap'))console.log(JSON.stringify(record));
  return record;
}
// Experiment only. Keep the primary reader's decision, its evidence and all validation.
// The optional speculative request can supply only an identical full-page provider call.
async function experiment(c,overlap){
  const url='data:image/jpeg;base64,'+(await generate(c[2])).toString('base64');
  const handwritingModel='Qwen/Qwen3.5-397B-A17B';
  const settings={base,key,model,asyncPage:true,handwritingModel};
  const started=performance.now();
  let early,detected,consumed=false,calls=0,primaryDone=false;
  const steps=[];
  const trigger=overlap?measure(c,'shortFull').then(r=>{
    detected=r.label;
    if(primaryDone||detected!=='1')return;
    // Capture one normal request. A mock failure prevents this branch running its own crops.
    return recognize([url],{...settings,handwritten:true},async(u,o)=>{
      calls++;
      early={body:o.body,response:fetch(u,o).then(res=>res.ok?res.json():null).catch(()=>null)};
      return {ok:false};
    }).catch(()=>{});
  }):null;
  const result=await recognize([url],{...settings,onStage:s=>steps.push(s)},async(u,o)=>{
    if(early&&!consumed && early.body===o.body){
      const data=await early.response;
      if(data){consumed=true;return {ok:true,json:async()=>data}}
    }
    calls++;
    const res=await fetch(u,o);
    if(JSON.parse(o.body).model===model)primaryDone=true;
    return res;
  });
  const ms=Math.round(performance.now()-started);
  await trigger;
  if(early)await early.response;
  const page=result.pages[0];
  console.log(JSON.stringify({id:c[0],overlap,ms,detected,consumed,calls:calls+Number(overlap),steps,
    reason:page.review?.reason??'print',hasFirst:!!page.review?.firstText,
    fragments:page.review?.fragments.filter(f=>f.alternative).length??0,tasks:result.tasks.length}));
}
if(!process.argv.includes('--live') || !key)throw Error('Explicit --live and configured LLM_API_KEY required');
if(process.argv.includes('--overlap')){
  for(const [index,name] of ['blue-date','two-lines','faint-note','print'].entries()){
    const c=cases.find(v=>v[0]===name);
    for(const overlap of [index%2===1,index%2!==1]){
      try{await experiment(c,overlap)}catch{console.log(JSON.stringify({id:name,overlap,error:true}))}
    }
  }
}else{
const queue=cases.flatMap((c,i)=>['baseline','shortFull','short640'].map((_,j)=>[c,['baseline','shortFull','short640'][(i+j)%3]]));
await Promise.all([0,1].map(async()=>{while(queue.length)await measure(...queue.shift())}));
}
