// Compare the same synthetic pages via the production prompt, schema and validator.
import { readFileSync, appendFileSync, existsSync } from 'node:fs';
import { recognize } from '../server.mjs';
if(process.argv[2]!=='--run-paid-synthetic' || !process.env.LLM_API_KEY ||
   process.env.LLM_BASE_URL!=='https://api.deepinfra.com/v1/openai') throw Error('See README: opt-in and DeepInfra credentials required');
const catalog = JSON.parse(readFileSync('manifest.json','utf8'));
if(catalog.length!==10||catalog.some((d,i)=>d.id!=='doc-'+String(i+1).padStart(2,'0')))throw Error('Use generate.py first');
const models=['Qwen/Qwen3-VL-235B-A22B-Instruct','Qwen/Qwen3-VL-30B-A3B-Instruct','google/gemma-3-27b-it'];
const done=existsSync('metrics.jsonl')?readFileSync('metrics.jsonl','utf8').trim().split('\n').filter(Boolean).map(JSON.parse):[];
const work=catalog.flatMap(doc=>models.map(model=>({model,doc}))).filter(({model,doc})=>!done.some(x=>x.model===model&&x.id===doc.id));
async function run(){
 while(work.length){
  const {model,doc}=work.shift();
  const url='data:image/jpeg;base64,'+readFileSync(doc.id+'.jpg').toString('base64');
  const start=performance.now(), m={model,id:doc.id};
  try{
   const r=await recognize([url],{model,base:process.env.LLM_BASE_URL,key:process.env.LLM_API_KEY},async (u,o)=>{
    const resp=await fetch(u,{...o,signal:AbortSignal.timeout(240000)});
    m.http=resp.status;
    if(resp.ok){
     const result=await resp.clone().json();
     m.cost=result.usage?.estimated_cost??null;
     m.input=result.usage?.prompt_tokens;m.output=result.usage?.completion_tokens;m.stop=result.choices?.[0]?.finish_reason;
    }
    return resp
   });
   const text=r.pages[0].text.replace(/\s+/gu,' ').replace(/[\s|:]+/gu,' ').trim();
   m.rows=doc.rows.filter(x=>text.includes(x.marker+' '+x.value+' ')).length;
   m.units=doc.rows.filter((x,i)=>text.includes(x.marker+' '+x.value+' '+['ммоль/л','г/л','мкмоль/л','Ед/л','%'][(i+1)%5]+' ')).length;
   m.date=r.date===doc.date;m.task=r.tasks.some(t=>t.date===doc.task_date);m.end=text.includes(doc.end_marker);
   m.status=r.pages[0].status;
   appendFileSync('synthetic-results.jsonl',JSON.stringify({model,id:doc.id,r})+'\n');
  }catch(e){m.error=/^[a-z ]+$/.test(e.message)?e.message:e.name;}
  m.s=+(0.001*(performance.now()-start)).toFixed(2);
  appendFileSync('metrics.jsonl',JSON.stringify(m)+'\n'); console.log(JSON.stringify(m));
 }
}
await Promise.all([run(),run(),run(),run()]);
