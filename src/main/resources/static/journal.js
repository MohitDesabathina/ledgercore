'use strict';
const $=id=>document.getElementById(id);
const value=id=>$(id).value;
const number=id=>Number(value(id));
const text=(id,msg)=>{$(id).textContent=msg};
const visible=(id,show)=>{$(id).hidden=!show};
const el=(tag,content,cls)=>{
  const node=document.createElement(tag);
  if(content!=null)node.textContent=content;
  if(cls)node.className=cls;
  return node;
};
let dark=false;
try{dark=localStorage.dark==='true'}catch{}
function theme(d){
  document.body.classList.toggle('dark',d);
  text('theme',d?'Light mode':'Dark mode');
}
theme(location.hash==='#dark'||(!location.hash&&dark));
$('theme').onclick=()=>{
  const d=!document.body.classList.contains('dark');
  theme(d);
  try{localStorage.dark=String(d)}catch{}
};

const money=n=>{
  if(!Number.isSafeInteger(n))throw Error('Amounts exceed the browser’s exact integer range.');
  const value=BigInt(n),abs=value<0n?-value:value;
  return (value<0n?'-':'')+(abs/100n).toLocaleString('en-US')+'.'+String(abs%100n).padStart(2,'0');
};
const delta=n=>(n>0?'+':'')+money(n);
let state=null,statement=null,pending=null,busy=false,historical=true,offset=0;
const size=40;
const storageKey='ledgercore.pending.v2';
try{
  pending=JSON.parse(sessionStorage.getItem(storageKey));
  if(!pending&&sessionStorage.pending)pending={body:JSON.parse(sessionStorage.pending),head:null};
}catch{}
function remember(entry){
  pending=entry;
  try{
    if(entry)sessionStorage.setItem(storageKey,JSON.stringify(entry));
    else {sessionStorage.removeItem(storageKey);sessionStorage.removeItem('pending')}
  }catch{}
}
function message(msg=''){
  visible('error',!!msg);
  text('error',msg);
}
function row(id,values){
  const r=$(id).insertRow();
  for(const value of values){
    const c=r.insertCell();
    if(value instanceof Node)c.append(value);
    else c.textContent=value;
  }
}
function metrics(id,pairs){
  $(id).replaceChildren(...pairs.map(([name,n])=>{
    const group=el('div');
    group.append(el('dt',name),el('dd',money(n)));
    return group;
  }));
}
function guarded(){
  return !state?.valid || historical || value('at')!=='' || state.at!==state.head;
}
function controls(){
  const locked=busy||guarded()||!!pending;
  $('entry').disabled=$('submit').disabled=locked;
  for(const b of document.querySelectorAll('#holds button'))b.disabled=locked;
  for(const b of document.querySelectorAll('#events button,#history button,#at,#statement input,#statement select,#inspect'))b.disabled=busy;
  visible('retry',!!pending);
  $('retry').disabled=busy||guarded();
  $('export').disabled=busy||!statement?.reconciled||!state?.valid;
  $('previous').disabled=busy||!statement||!offset;
  $('next').disabled=busy||!statement||offset+size>=statement.matching;
  visible('mode',!!pending||guarded());
  if(pending)text('mode','Outcome uncertain for '+pending.body.kind+' · '+pending.body.request+'. Load Latest, then retry the same request to retrieve its receipt.');
  else if(!state?.valid)text('mode','Posting locked until the latest journal is available and reconciled.');
  else if(guarded())text('mode','Read only. Select Latest to return to the current journal and resume posting.');
}
async function api(path,command){
  const options=command?{method:'POST',headers:{'Content-Type':'application/json','X-Lab':'local',
    ...(command.head!=null?{'X-Expected-Seq':String(command.head)}:{})},body:JSON.stringify(command.body)}:{};
  const response=await fetch('/api/'+path,{...options,cache:'no-store',signal:AbortSignal.timeout(20000)});
  if(response.status===500 && (await response.json().catch(()=>null))?.code==='JOURNAL_INCONSISTENT')
    throw Object.assign(Error('Journal integrity check failed. Stop posting and inspect the database.'),{integrity:true});
  if(!response.ok)throw Object.assign(Error(response.status===400?'Check the sequence range or instruction fields.':
    response.status===409?'Conflict. Review the current journal, funds, hold and request ID.':'Ledger service unavailable.'),{status:response.status});
  return response.json();
}
async function run(fn){
  if(busy)return;
  busy=true;
  controls();
  message();
  text('progress','');
  try{await fn()}
  catch(e){message(e.status?e.message:'Could not confirm the result. Check the connection and reload Latest.')}
  finally{busy=false;controls()}
}
function preview(){
  const balance=state?.balances.find(b=>b.account===value('src')&&b.code===value('code'));
  const units=Math.round(number('amount')*100);
  $('dst').setCustomValidity(value('src')===value('dst')?'Choose a different destination.':'');
  if(!balance)return;
  const available=balance.posted-balance.held;
  if(!$('amount').validity.valid)return text('preview','Enter a positive amount with at most two decimals.');
  text('preview',units>available?'Only '+money(available)+' '+balance.code+' available.':
    money(available-units)+' '+balance.code+' available after this '+value('kind').toLowerCase()+'.');
}
function render(){
  const d=state;
  text('health',d.valid?'✓ Journal reconciled':'Integrity check failed');
  $('health').classList.toggle('flag',!d.valid);
  text('counter','Sequence '+d.at+' of '+d.head);
  text('snapshot','Sequence '+d.at+(historical?' · Pinned':' · Latest'));
  for(const id of ['balances','events','holds'])$(id).replaceChildren();
  metrics('totals',['USD','EUR'].map(code=>[code+' posted',d.balances.filter(b=>b.code===code).reduce((sum,b)=>sum+b.posted,0)]));
  for(const b of d.balances)row('balances',[b.account,b.code,money(b.posted),money(b.held),money(b.posted-b.held)]);
  for(const e of d.events){
    const seq=el('button',e.seq),details=el('details');
    seq.setAttribute('aria-label','View sequence '+e.seq);
    seq.setAttribute('aria-current',String(e.seq===d.at));
    seq.onclick=()=>{$('at').value=e.seq;run(()=>load(String(e.seq))).then(()=>$('live').focus())};
    details.append(el('summary',e.digest.slice(0,14)+'…'),el('code',e.digest),el('code',e.request));
    row('events',[seq,e.kind,e.src+' → '+e.dst,money(e.units)+' '+e.currency,details]);
  }
  text('empty',d.events.length?'':'No posted instructions through this sequence.');
  visible('open',d.holds.length>0);
  for(const hold of d.holds){
    const line=el('div',null,'row');
    line.append(el('span','#'+hold.seq+' · '+hold.src+' → '+hold.dst+' · '+money(hold.units)+' '+hold.currency));
    for(const kind of ['CAPTURE','RELEASE']){
      const button=el('button',kind);
      button.setAttribute('aria-label',kind+' hold '+hold.seq);
      button.onclick=()=>post({kind,src:hold.src,dst:hold.dst,currency:hold.currency,units:hold.units,ref:hold.request,request:crypto.randomUUID()});
      line.append(button);
    }
    $('holds').append(line);
  }
  preview();
}
function criteria(){
  return {account:value('account'),currency:value('currency'),from:number('from'),to:state.at};
}
function statementPage(query,start,limit){
  const {account,currency,from,to}=query;
  return api('statement?'+new URLSearchParams({account,currency,from,to,offset:start,limit}));
}
function invalidate(){
  statement=null;
  visible('details',false);
  text('verdict','Load range');
  text('progress','');
  controls();
}
async function browse(start=0){
  const query=criteria();
  invalidate();
  const s=await statementPage(query,start,size);
  if(s.to!==state.at)throw Error('Statement version changed.');
  if(s.head!==state.head)historical=true;
  offset=start;
  statement=s;
  text('range',s.account+' · '+s.currency+' · Opening at sequence '+s.from+' · Through sequence '+s.to);
  text('verdict',s.reconciled?'Reconciled':'Review differences');
  $('verdict').classList.toggle('flag',!s.reconciled);
  metrics('figures',[['Opening posted',s.opening.posted],['Debits',s.debits],['Credits',s.credits],['Closing posted',s.closing.posted]]);
  $('lines').replaceChildren();
  for(const e of s.entries)row('lines',[e.seq,e.kind,e.src+' → '+e.dst,delta(e.postedDelta),delta(e.reservedDelta),
    money(e.posted),money(e.reserved),money(e.available)]);
  text('page',s.matching?(offset+1)+'–'+(offset+s.entries.length)+' of '+s.matching:'No movements in this range');
  visible('details',true);
}
async function load(at=''){
  historical=true;
  invalidate();
  const result=await api('state'+(at===''?'':'?at='+encodeURIComponent(at)));
  state=result;
  historical=at!==''||state.at!==state.head;
  $('at').value=at;
  $('from').max=state.at;
  if(number('from')>state.at||!$('from').validity.valid)$('from').value='0';
  render();
  await browse();
}
function post(body,retry=false){
  if(guarded()||busy||(!retry&&pending))return;
  run(async()=>{
    if(!retry)remember({body,head:state.head});
    text('notice','Submitting…');
    try{
      const result=await api('instructions',pending);
      remember(null);
      text('notice','Recorded at sequence '+result.seq);
    }catch(e){
      if(e.integrity){
        remember(null);
        state.valid=false;
        text('notice',e.message);
        return;
      }else if([400,409].includes(e.status)){
        remember(null);
        text('notice','Rejected. Check the accounts, balance and hold.');
        message(e.message);
      }else{
        text('notice','Outcome unknown. Retry with the same request ID.');
        return;
      }
    }
    await load();
  });
}
function download(){
  return run(async()=>{
    const pin=statement;
    if(!pin?.reconciled||!state?.valid)return;
    const cols=['seq','request','kind','ref','src','dst','units','postedDelta','reservedDelta','posted','reserved','available'];
    const lines=['account,currency,openingSequence,closingSequence,'+cols.join(',')+'\r\n'];
    let read=0,posted=pin.opening.posted,reserved=pin.opening.reserved,last=pin.from;
    do{
      const page=await statementPage(pin,read,200);
      if(!page.reconciled||page.matching!==pin.matching||page.to!==pin.to||page.from!==pin.from||
        page.account!==pin.account||page.currency!==pin.currency||(!page.entries.length&&read<pin.matching))
        throw Error('Snapshot mismatch');
      for(const e of page.entries){
        posted+=e.postedDelta;
        reserved+=e.reservedDelta;
        if(e.seq<=last||e.seq>pin.to||e.posted!==posted||e.reserved!==reserved||e.available!==posted-reserved)
          throw Error('Entry mismatch');
        lines.push([pin.account,pin.currency,pin.from,pin.to,...cols.map(c=>e[c])].join(',')+'\r\n');
        last=e.seq;
        read++;
      }
      text('progress','Verified '+read+' of '+pin.matching+' movements');
    }while(read<pin.matching);
    if(read!==pin.matching||posted!==pin.closing.posted||reserved!==pin.closing.reserved)
      throw Error('Closing balance mismatch');
    const link=el('a');
    link.href=URL.createObjectURL(new Blob(lines,{type:'text/csv;charset=utf-8'}));
    link.download='statement-'+pin.account+'-'+pin.currency+'-'+pin.from+'-'+pin.to+'.csv';
    link.click();
    setTimeout(()=>URL.revokeObjectURL(link.href),30000);
  });
}
$('export').onclick=download;
$('retry').onclick=()=>post(pending.body,true);
$('post').oninput=preview;
$('post').onsubmit=e=>{
  e.preventDefault();
  post({request:crypto.randomUUID(),kind:value('kind'),src:value('src'),dst:value('dst'),
    units:Math.round(number('amount')*100),currency:value('code')});
};
$('at').oninput=controls;
$('history').onsubmit=e=>{e.preventDefault();run(()=>load(value('at')))};
$('live').onclick=()=>run(()=>load());
$('statement').oninput=invalidate;
$('statement').onsubmit=e=>{e.preventDefault();run(()=>browse())};
$('previous').onclick=()=>run(()=>browse(Math.max(0,offset-size)));
$('next').onclick=()=>run(()=>browse(offset+size));
run(()=>load());

