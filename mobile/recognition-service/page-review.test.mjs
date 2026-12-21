import test from 'node:test';
import assert from 'node:assert/strict';
import sharp from 'sharp';
import {recognize,validateResult,createServer} from './server.mjs';
import {enlarge} from './page-review.mjs';

const buffer=await sharp({create:{width:800,height:1000,channels:3,background:'white'}}).jpeg().toBuffer();
const input='data:image/jpeg;base64,'+buffer.toString('base64');
const config={base:'https://example.test/v1',key:'test',model:'print',handwritingModel:'hand',asyncPage:true};
const first={title:'Пример',date:null,category:'Другое',summary:'Повторный визит',writing:'printed',regions:[],
  pages:[{page:1,text:'Визит 10',status:'ok'}],tasks:[{title:'Записаться',date:null,evidence:'Визит 10',sourcePage:1}]};
const region={quote:'Визит 12',left:100,top:200,right:900,bottom:400};
const mixed={...first,writing:'mixed'};
const hand={...mixed,pages:[{page:1,text:'Визит 12',status:'ok'}],regions:[region]};
function provider(...results){
  const calls=[];
  const request=async(url,options)=>{
    const body=JSON.parse(options.body);
    calls.push(body);
    const value=results.shift();
    if(value instanceof Error)throw value;
    if(!value)return {ok:false};
    return {ok:true,json:async()=>({choices:[{finish_reason:'stop',message:{content:JSON.stringify(value)}}]})};
  };
  return {calls,request};
}
test('timings report only stages, configured models and durations, including a failed fragment',async t=>{
  const token='synthetic-access-token-longer-than-32', logs=[];
  const mock=provider(mixed,hand,{text:'sensitive'},hand,new Error('sensitive'));
  const server=createServer({accessToken:token,timingLog:line=>logs.push(line),
    recognizer:(images,opts)=>recognize(images,{...config,...opts},mock.request)});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  t.after(()=>server.close());
  for(const handwritten of [false,true]){
    const pageId=crypto.randomUUID();
    const post=body=>fetch('http://127.0.0.1:'+server.address().port+'/v1/recognize',
      {method:'POST',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
        body:JSON.stringify({pageId,...body})});
    assert.equal((await post({images:[input],handwritten})).status,202);
    let response;
    for(let i=0;i<100;i++){
      response=await post({action:'status'});
      if(response.status!==202)break;
      await new Promise(r=>setTimeout(r,10));
    }
    assert.equal(response.status,200);
    assert.deepEqual((await response.json()).tasks,[]);
  }
  const entries=logs.map(line=>{
    const m=/^ocr_timing run=(\d+) mode=(auto|hand) step=(\w+) model=(print|hand|-) ms=\d+ state=(ok|failed|200)$/.exec(line);
    assert.ok(m);return m.slice(1).join(' ');
  });
  assert.deepEqual(entries,[
    '1 auto receive - ok','1 auto auto_page print ok','1 auto hand_page hand ok','1 auto crop_1 - ok',
    '1 auto read_1 hand ok','1 auto total - 200',
    '2 hand receive - ok','2 hand hand_page hand ok','2 hand crop_1 - ok','2 hand read_1 hand failed','2 hand total - 200'
  ]);
});
test('clear print is one ordinary request, quoted proposals remain available',async()=>{
  const mock=provider(first);
  const stages=[];
  const r=await recognize([input],{...config,onStage:(...args)=>stages.push(args)},mock.request);
  assert.deepEqual(stages,[['reading']]);
  assert.equal(mock.calls.length,1);
  assert.equal(mock.calls[0].model,'print');
  assert.equal(r.pages[0].checkedPrint,true);
  assert.deepEqual(r.tasks,first.tasks);
  assert.deepEqual(validateResult(r,1),r);
});
test('mixed page uses no-thinking reread and independent crop, never accepts proposed tasks',async()=>{
  const mock=provider(mixed,hand,{text:'Визит 13'});
  let extra=0;
  const stages=[];
  const r=await recognize([input],{...config,onStage:(...args)=>stages.push(args),chargeExtra:()=>{extra++;return true}},mock.request);
  assert.deepEqual(stages,[['reading'],['handwriting'],['fragment',1,1]]);
  assert.deepEqual(mock.calls.map(c=>[c.model,c.reasoning_effort,c.store]),[['print',undefined,false],['hand','none',false],['hand','none',false]]);
  assert.equal(extra,2);
  assert.ok(mock.calls.every(c=>c.response_format.json_schema.strict));
  assert.equal(mock.calls[2].messages[0].content.includes('Визит'),false);
  const image=mock.calls[2].messages[1].content[1].image_url.url;
  assert.notEqual(image,input);
  const {width,height}=await sharp(Buffer.from(image.split(',')[1],'base64')).metadata();
  assert.deepEqual([width,height],[1280,400]);
  assert.equal(r.pages[0].status,'partial');
  assert.equal(r.pages[0].text,'Визит 12');
  assert.equal(r.pages[0].review.firstText,'Визит 10');
  assert.deepEqual(r.pages[0].review.fragments,[{box:[100,200,900,400],quote:'Визит 12',alternative:'Визит 13'}]);
  assert.equal(r.summary,'');
  assert.deepEqual(r.tasks,[]);
  assert.deepEqual(validateResult({...r,tasks:[{...first.tasks[0],evidence:'Визит 12'}]},1),r);
});
test('explicit handwriting overrides printed classification, checks at most two bounded regions',async()=>{
  const mock=provider({...first,regions:[region,{...region,right:1001},region,{...region,top:100},{...region,top:120}]},{text:'Визит 1'},null);
  const stages=[];
  const r=await recognize([input],{...config,handwritten:true,onStage:(...args)=>stages.push(args)},mock.request);
  assert.deepEqual(stages,[['handwriting'],['fragment',1,2],['fragment',2,2]]);
  assert.deepEqual(mock.calls.map(c=>c.model),['hand','hand','hand']);
  assert.ok(mock.calls.every(c=>c.reasoning_effort==='none'));
  assert.equal(r.pages[0].review.fragments.length,2);
  assert.equal(r.pages[0].review.fragments[0].quote,'');
  assert.equal(r.pages[0].review.fragments[1].alternative,'');
  assert.deepEqual(r.tasks,[]);
  for(const box of [[-1,0,500,700],[0,0,1000,1000],[1,1,1,200],[10,100,50,45],[100,100,1001,500]])
    await assert.rejects(enlarge(input,box));
});
test('partial print is read in fragments and uncertain writing fails closed if follow-up fails',async()=>{
  const mock=provider({...first,pages:[{page:1,status:'ok',text:'[неразборчиво]'}]},{text:'Версия 1'},{text:'Версия 2'});
  const r=await recognize([input],config,mock.request);
  assert.equal(r.pages[0].review.reason,'partial');
  assert.equal(r.pages[0].review.fragments.length,2);
  assert.equal(r.pages[0].text,'[неразборчиво]');
  assert.deepEqual(r.tasks,[]);
  for(const second of [null,new DOMException('timeout','TimeoutError'),{...hand,pages:[]}]){
    const failure=provider({...first,writing:undefined},second);
    const fallback=await recognize([input],config,failure.request);
    assert.equal(fallback.pages[0].review.reason,'unavailable');
    assert.equal(fallback.pages[0].text,'Визит 10');
    assert.deepEqual(fallback.tasks,[]);
  }
});
test('same id with a changed mode conflicts and every extra request uses hourly budget',async t=>{
  const token='synthetic-access-token-longer-than-32';
  const mock=provider(...Array(58).fill(first),mixed,hand);
  const server=createServer({accessToken:token,recognizer:(images,opts)=>recognize(images,{...config,...opts},mock.request)});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  t.after(()=>server.close());
  const post=async body=>{
    const response=await fetch('http://127.0.0.1:'+server.address().port+'/v1/recognize',
      {method:'POST',headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},body:JSON.stringify(body)});
    return [response.status,await response.json()];
  };
  const submit=()=>({pageId:crypto.randomUUID(),images:[input]});
  assert.equal((await post({...submit(),handwritten:'yes'}))[0],400);
  const one=submit();
  assert.equal((await post(one))[0],202);
  assert.equal((await post({...one,handwritten:true}))[0],409);
  for(let i=1;i<58;++i)assert.equal((await post(submit()))[0],202);
  const last=submit();
  assert.equal((await post(last))[0],202);
  let result;
  for(let i=0;i<60;++i){
    result=await post({pageId:last.pageId,action:'status'});
    if(result[0]!==202)break;
    await new Promise(resolve=>setTimeout(resolve,10));
  }
  assert.equal(result[0],200);
  assert.equal(result[1].pages[0].review.fragments[0].alternative,'');
  assert.deepEqual(result[1].tasks,[]);
  assert.deepEqual(await post(submit()),[429,{error:'hourly_limit'}]);
  assert.equal(mock.calls.length,60);
});
