import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer,recognize,validateResult,validateInput} from './server.mjs';
const image='data:image/jpeg;base64,/9j/2Q==';
const legacyResult={title:'Заключение',date:'2026-12-04',category:'Заключение',summary:'Повторный приём.',text:'Рекомендован повторный приём через 2 недели.',tasks:[{title:'Повторный приём',date:null,evidence:'повторный приём через 2 недели'}]};
const raw={...legacyResult,pages:[{page:1,text:legacyResult.text,status:'ok'}],tasks:legacyResult.tasks.map(t=>({...t,sourcePage:1}))};
const result=validateResult(raw,1);
test('rejects invented evidence, malformed dates and invalid images',()=>{
 assert.throws(()=>validateResult({...result,date:'2026-02-30'}));
 assert.throws(()=>validateResult({...result,tasks:[{...result.tasks[0],evidence:'Сдать другой анализ'}]}));
 assert.throws(()=>validateInput({images:['https://example.com/image.jpg']}));
 assert.throws(()=>validateInput({images:['data:image/jpeg;base64,YWJj']}));
 assert.throws(()=>validateInput({images:Array(11).fill(image)}));
 assert.deepEqual(validateResult(result),result);
});
test('only sends images to configured provider, no storage request, validates structured response',async()=>{
 const actual=await recognize([image],{base:'https://example.test/v1',key:'test-provider-key',model:'test-vision'},async(url,request)=>{
  assert.equal(url,'https://example.test/v1/chat/completions');
  const body=JSON.parse(request.body);assert.equal(body.store,false);assert.equal(body.response_format.json_schema.strict,true);assert.equal(body.messages[1].content[1].image_url.url,image);
  return {ok:true,json:async()=>({choices:[{finish_reason:'stop',message:{content:JSON.stringify(result)}}]})};
 });assert.deepEqual(actual,result);
 await assert.rejects(()=>recognize([image],{base:'https://example.test',key:'x',model:'x'},async()=>({ok:true,json:async()=>({choices:[{finish_reason:'length',message:{content:'{}'}}]})})));
});
test('relay enforces authentication, input validation, and handles provider failures without leaking them',async(t)=>{
 let calls=0;let fail=false;
 const token='test-access-token-32-characters-long';
 const server=createServer({accessToken:token,recognizer:async()=>{calls++;if(fail)throw new Error('secret provider message');return result;}});
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));t.after(()=>server.close());
 const url=`http://127.0.0.1:${server.address().port}/v1/recognize`;
 const statusUrl=`http://127.0.0.1:${server.address().port}/v1/status`;
 assert.equal((await fetch(statusUrl)).status,401);
 const status=await fetch(statusUrl,{headers:{Authorization:`Bearer ${token}`}});
 assert.equal(status.status,200);assert.deepEqual(await status.json(),{status:'ok'});assert.equal(calls,0);
 const request=(body,auth=token)=>fetch(url,{method:'POST',headers:{Authorization:`Bearer ${auth}`,'Content-Type':'application/json'},body:JSON.stringify(body)});
 assert.equal((await request({images:[image]},'wrong')).status,401);assert.equal(calls,0);
 assert.equal((await request({images:[]})).status,400);assert.equal(calls,0);
 const response=await request({images:[image]});assert.equal(response.status,200);assert.deepEqual(await response.json(),result);
 fail=true;const bad=await request({images:[image]});assert.equal(bad.status,502);assert.deepEqual(await bad.json(),{error:'recognition_failed'});
});

test('requires every page, preserves partial results and checks evidence on its source page',()=>{
 const two={...raw,pages:[{page:1,text:raw.pages[0].text,status:'ok'},{page:2,text:'[неразборчиво]',status:'unreadable'}]};
 const valid=validateResult(two,2);assert.equal(valid.pages.length,2);assert.equal(valid.pages[1].status,'unreadable');assert.equal(valid.tasks[0].sourcePage,1);
 assert.throws(()=>validateResult(raw,2));
 assert.throws(()=>validateResult({...two,pages:[two.pages[0],two.pages[0]]},2));
 assert.throws(()=>validateResult({...two,tasks:[{...two.tasks[0],sourcePage:2}]},2));
 assert.deepEqual(validateResult(legacyResult),legacyResult);
 const repeated=validateResult({...raw,tasks:[raw.tasks[0],raw.tasks[0]]},1);assert.equal(repeated.tasks.length,1);
});

async function pageAPI(t,recognizer,now=Date.now){
  const accessToken='test-access-token-32-characters-long';
  const server=createServer({accessToken,recognizer,now});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  t.after(()=>server.close());
  return async(body,token=accessToken)=>{
    const response=await fetch(`http://127.0.0.1:${server.address().port}/v1/recognize`,{
      method:'POST',headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},
      body:JSON.stringify(body)
    });
    return [response.status,await response.json()];
  };
}
test('polling exposes isolated stage counters only, including after reattachment',async t=>{
  const pending=[];
  const post=await pageAPI(t,async(_,opts)=>{
    const gate=Promise.withResolvers();
    pending.push({gate,stage:opts.onStage});
    return gate.promise;
  });
  const a=crypto.randomUUID(),b=crypto.randomUUID();
  const poll=pageId=>post({pageId,action:'status'});
  const first={pageId:a,images:[image]};
  const reading=[202,{status:'running',stage:'reading'}];
  assert.deepEqual(await post(first),reading);
  assert.deepEqual(await post({...first,pageId:b}),reading);
  pending[0].stage('handwriting');
  assert.deepEqual(await post(first),[202,{status:'running',stage:'handwriting'}]);
  assert.deepEqual(await poll(b),reading);
  for(const n of [1,2]){
    pending[0].stage('fragment',n,2);
    pending[0].stage('fragment',10,12);
    pending[0].stage('sensitive');
    assert.deepEqual(await poll(a),[202,{status:'running',stage:'fragment',fragment:n,fragments:2}]);
  }
  assert.equal(pending.length,2);
  pending[0].gate.resolve(raw);
  pending[1].gate.resolve(raw);
  assert.deepEqual(await poll(a),[200,result]);
  assert.deepEqual(await poll(b),[200,result]);
});
test('page reattachment is authenticated, idempotent and available at capacity; ack removes the result',async t=>{
  let calls=0,now=0;
  const gate=Promise.withResolvers();
  const post=await pageAPI(t,async()=>{calls++;return gate.promise},()=>now);
  const pageId=crypto.randomUUID(),second=crypto.randomUUID();
  const submit={pageId,action:null,images:[image]},poll={pageId,action:'status'};
  assert.equal((await post({...submit,images:[image,image]}))[0],400);
  assert.equal((await post(submit))[0],202);
  const extra=[second,...Array.from({length:4},()=>crypto.randomUUID())];
  const accepted=await Promise.all(extra.map(pageId=>post({...submit,pageId})));
  assert.deepEqual(accepted.map(([code])=>code),[202,202,202,202,202]);
  assert.equal(calls,6);
  assert.equal((await post({...submit,pageId:crypto.randomUUID()}))[0],429);
  assert.equal((await post(poll))[0],202);
  assert.equal((await post(submit))[0],202);
  assert.equal((await post({...submit,images:['data:image/jpeg;base64,/9gA/9k=']}))[0],409);
  gate.resolve(result);
  assert.equal((await post(poll,'wrong'))[0],401);
  assert.deepEqual(await post(poll),[200,result]);
  assert.deepEqual(await post(submit),[200,result]);
  assert.equal((await post({pageId,action:'ack'}))[0],200);
  assert.equal((await post(submit))[0],410);
  assert.equal(calls,6);
  now=901000;
  assert.equal((await post({...poll,pageId:second}))[0],404);
});
test('timeout, unavailable provider and bad structure are distinct and never expose upstream text',async t=>{
  const post=await pageAPI(t,async(_,options)=>{
    assert.equal(options.asyncPage,true);
    if(mode===504)throw new DOMException('secret','TimeoutError');
    if(mode===503)return recognize([image],{base:'https://test',...options},async()=>({ok:false}));
    return {...result,pages:[]};
  });
  let mode;
  for(mode of [504,503,502]){
    const pageId=crypto.randomUUID();
    assert.equal((await post({pageId,images:[image]}))[0],202);
    const [status,data]=await post({pageId,action:'status'});
    assert.equal(status,mode);
    assert.deepEqual(data,{error:({504:'provider_timeout',503:'provider_unavailable',502:'invalid_result'})[mode]});
  }
});

test('hourly budget pauses submissions, keeps completed pages accessible and resets',async t=>{
  let now=0,calls=0;
  const post=await pageAPI(t,async()=>{calls++;return result},()=>now);
  const submit=()=>({pageId:crypto.randomUUID(),images:[image]});
  const first=submit();
  assert.equal((await post(first))[0],202);
  for(let n=1;n<60;n++)assert.equal((await post(submit()))[0],202);
  const next=submit();
  const preflight={pageId:next.pageId,action:'status'};
  assert.deepEqual(await post(preflight),[429,{error:'hourly_limit'}]);
  assert.deepEqual(await post(next),[429,{error:'hourly_limit'}]);
  assert.deepEqual(await post({pageId:first.pageId,action:'status'}),[200,result]);
  assert.equal(calls,60);
  now=3600001;
  assert.equal((await post(preflight))[0],404);
  assert.equal((await post(next))[0],202);
  assert.equal(calls,61);
});

test('keep both follow-ups in one quote, dropping only the same date',()=>{
 const evidence='Контрольный визит 20 января и 20 июня 2027 г.';
 const tasks=['2027-01-20','2027-06-20','2027-01-20'].map(date=>({date,title:'Контрольный визит',evidence,sourcePage:1}));
 const expected=tasks.slice(0,2).map(t=>t.date);
 assert.deepEqual(validateResult({...raw,pages:[{page:1,text:evidence,status:'ok'}],tasks},1).tasks.map(t=>t.date),expected);
 assert.deepEqual(validateResult({...legacyResult,text:evidence,tasks}).tasks.map(t=>t.date),expected);
});

test('native text is immutable, only metadata is generated, and evidence must refer to the selected part',async t=>{
  const pageId=crypto.randomUUID();
  const sourceText='Лист «Анализы»\nA1 = Железо | B1 = 7,04 мкмоль/л\n'+legacyResult.text;
  let calls=0;
  const post=await pageAPI(t,(images,options)=>recognize(images,{...options,model:'cheap',base:'https://example.test',key:'test'},async(_,req)=>{
    const body=JSON.parse(req.body);
    calls++;
    assert.equal(body.model,'cheap');
    assert.equal(body.store,false);
    assert.equal(body.messages[1].content,sourceText);
    assert.equal(body.response_format.json_schema.schema.properties.pages,undefined);
    const data={...raw,pages:[{text:'70,4'}],tasks:[...raw.tasks,{...raw.tasks[0],evidence:'Выдуманный визит'}]};
    return {ok:true,json:async()=>({choices:[{finish_reason:'stop',message:{content:JSON.stringify(data)}}]})};
  }));
  const submit={pageId,images:[],sourceText,handwritten:false};
  assert.deepEqual(await post(submit),[202,{status:'running',stage:'text'}]);
  const [code,value]=await post({pageId,action:'status'});
  assert.equal(code,200);
  assert.deepEqual(value.pages,[{page:1,text:sourceText,status:'ok',checkedPrint:true}]);
  assert.deepEqual(value.tasks,raw.tasks);
  assert.deepEqual(await post(submit),[200,value]);
  assert.equal((await post({...submit,sourceText:'Другой лист'}))[0],409);
  assert.equal((await post({pageId,images:[image]}))[0],409);
  assert.equal(calls,1);
  assert.equal((await post({pageId,action:'ack'}))[0],200);
  assert.equal((await post({pageId,action:'status'}))[0],410);
});
test('text requires an authenticated page with exactly one bounded input',async t=>{
  let calls=0;
  const post=await pageAPI(t,()=>{calls++;return result});
  const valid={pageId:crypto.randomUUID(),sourceText:'Текст'};
  assert.equal((await post(valid,'not-valid'))[0],401);
  for(const delta of [{action:'status'},{images:[image]},{handwritten:true},{pageId:undefined},
      {sourceText:' \n'},{sourceText:1},{sourceText:'a\0b'},{sourceText:'a'.repeat(25001)}]){
    assert.equal((await post({...valid,...delta}))[0],400);
  }
  assert.equal(calls,0);
});
