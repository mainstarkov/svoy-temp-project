'use strict';
const $ = id => document.getElementById(id);
const rink = $('rink'), fire = $('fire'), stone = $('stone'), arrow = $('arrow');
const reduced = matchMedia('(prefers-reduced-motion: reduce)');
const fmt = n => Number(n).toLocaleString('ru-RU');
const setText = (node,text) => { if (node.textContent!==text) node.textContent=text; };
const pulse = () => window.SvoyCurling?.pulse?.();
const calls = new Map();
let serial = 0;
window.curlingResponse = (id,ok,reply) => {
  const request = calls.get(id);
  if (!request) return;
  calls.delete(id);
  clearTimeout(request.timer);
  if (ok) request.resolve(reply);
  else request.reject(new Error(reply?.error || 'Нет связи с сервером'));
};
function api(action,data={}) {
  return new Promise((resolve,reject) => {
    if (!window.SvoyCurling) throw new Error('Открой игру в приложении спортсмена');
    const id=++serial;
    const timer=setTimeout(()=>{
      if (calls.delete(id)) reject(new Error('Сервер не ответил'));
    },18000);
    calls.set(id,{resolve,reject,timer});
    window.SvoyCurling.send(JSON.stringify({id,action,data}));
  });
}

const levels={easy:'Просто',medium:'Сложно'};
let mode='easy';
try{const saved=localStorage.getItem('curl-mode');if(saved==='medium'||saved==='expert')mode='medium'}catch{}
let round, stage, shot, turn, phase='loading', results=[];
let elapsed=0, lastTime=0, frame=0, direction=0, strength=0;
let width,height,scaleX,scaleY,base,stoneSize,flight;
let pane='', panelSource, panelVersion=0;
const ctx=$('spray').getContext('2d');
const move=(el,x,y)=>{el.style.left=x+'px';el.style.top=y+'px'};
const size=(el,n)=>{el.style.width=n+'px';el.style.height=n+'px'};
const yAt = power => base-scaleY*power;
// Identical to curlingGain on the server. A unit of scoring distance is circular on screen.
function position(power,dx){
  const k=power/stage.aim;
  return {x:width/2+scaleX*(dx*k), y:yAt(power)};
}
function setTarget(node,goal){
  move(node,width/2+goal.offset*scaleX,yAt(goal.aim));
  size(node,2*scaleX*goal.radiusX);
}
function layout(){
  width=rink.clientWidth; height=rink.clientHeight;
  const density=Math.min(2,window.devicePixelRatio || 1);
  ctx.canvas.width=Math.round(width*density);
  ctx.canvas.height=Math.round(height*density);
  ctx.setTransform(density,0,0,density,0,0);
  if(!stage || !width || !height)return;
  base=height*.895;
  scaleX=Math.min(width*1.28,.78*height*stage.radiusY/(.4*stage.radiusX));
  scaleY=.4*scaleX*stage.radiusX/stage.radiusY;
  stoneSize=Math.max(26,Math.min(58,width*.145,height*.113));
  size(stone,stoneSize);
  size($('origin'),stoneSize*1.27);
  move($('origin'),width/2,base);
  setTarget($('target'),stage);
  $('guide').style.top=yAt(stage.aim)+'px';
  $('gold').hidden=!stage.gold;
  if(stage.gold)setTarget($('gold'),stage.gold);
  const reach=Math.min(scaleY*.30,stoneSize*2.7);
  arrow.style.height=reach+'px';
  arrow.style.width=reach*52/146+'px';
  move(arrow,width/2,base-reach);
  aimArrow();
  paintStone(phase==='slide'?Math.min(1,elapsed/flight):shot?1:0);
}
new ResizeObserver(layout).observe(rink);
function aimArrow(){
  arrow.classList.toggle('aligned',mode==='easy' && Math.abs(direction-stage.offset)<=stage.radiusX*.19);
  const angle=Math.atan2(direction*scaleX,stage.aim*scaleY);
  arrow.style.transform='translateX(-50%) rotate('+angle+'rad)';
}
function paintStone(t){
  const d=shot?shot.power*(1-(1-t)**2):0;
  const {x,y}=position(d,shot?.dx||0);
  stone.style.transform='translate3d('+(x-stoneSize/2)+'px,'+(y-stoneSize/2)+'px,0)';
  move($('impact'),x,y);
  if(reduced.matches || !shot)return;
  ctx.clearRect(0,0,width,height);
  if(t===1)return;
  // Only past positions form the ice spray. The final path is never previewed.
  for(let i=1;i<=16;i++){
    const u=i/16, p=position(Math.max(0,d-u*.19),shot.dx);
    const spread=u*stoneSize*.48;
    ctx.fillStyle='rgba(255,255,255,'+(1-u)*.74+')';
    ctx.beginPath();
    ctx.arc(p.x+spread*Math.sin(i*42),p.y+spread*.32,1+(1-u)*2,0,2*Math.PI);
    ctx.fill();
  }
}
function counter(id,n){
  const el=$(id);
  const text=fmt(n);
  if(el.textContent===text)return;
  el.classList.toggle('long',text.length>6);
  el.textContent=text;
  if(!reduced.matches)el.animate([{transform:'scale(.89)'},{transform:'scale(1.09)'},{transform:'none'}],{duration:280,easing:'ease-out'});
}
function progress(){
  $('results').replaceChildren(...round.stages.map((s,i)=>{
    const pip=document.createElement('i');
    pip.className=i<results.length?results[i]===500?'bonus':results[i]?'gain':'miss':i===turn?'active':'';
    return pip;
  }));
  $('results').setAttribute('aria-label','Выполнено бросков: '+results.length+' из '+round.stages.length);
}
function action(mode,label,hint,symbol,enabled=true){
  phase=mode;elapsed=lastTime=0;
  $('controls').dataset.phase=mode;
  $('hint').textContent=hint;
  fire.disabled=!enabled;
  fire.querySelector('span').textContent=label;
  const icon=fire.querySelector('svg');
  icon.style.display=symbol?'':'none';
  if(symbol)icon.querySelector('use').setAttribute('href','#'+symbol);
  const power=mode==='power';
  $('mode').disabled=!(mode==='aim'&&turn===0||mode==='end'||mode==='error');
  $('sweet').hidden=!(mode==='power' && $('play').classList.contains('easy'));
  $('meter').hidden=!power;
  $('reaim').hidden=!power;
  arrow.style.visibility=mode==='aim'||power?'visible':'hidden';
  run();
}
function feedback(main,detail){
  $('feedback').style.top=shot && yAt(shot.power)>height*.4?'26%':'53%';
  $('feedback').querySelector('strong').textContent=main;
  $('feedback').querySelector('span').textContent=detail;
  $('feedback').hidden=false;
}
function resetField(){
  $('feedback').hidden=true;
  $('impact').style.display='none';
  $('target').classList.remove('arrive');
  ctx.clearRect(0,0,width||0,height||0);
  stone.style.opacity='1';
}
function ready(){
  shot=null;direction=strength=0;
  stage=round.stages[turn];
  resetField();
  $('sweet').style.left=100*stage.aim+'%';
  $('sweet').style.width=100*2*.19*stage.radiusY/.4+'%';
  action('aim','Прицелиться',stage.gold?'Золотая мишень даёт 500 очков':mode==='easy'?'Нажми, когда стрелка станет зелёной':'Направь стрелку в центр мишени','crosshair');
  progress();
  layout();
  $('target').classList.add('arrive');
}
function failure(error){
  feedback('Раунд прерван',error.message);
  action('error','Новый раунд','Не удалось подтвердить бросок','again');
}
let startedAt=0;
async function begin(){
  stage=shot=null;results=[];turn=0;
  $('results').replaceChildren();
  resetField();
  $('gold').hidden=true;
  $('lane').hidden=true;
  counter('points',0);
  action('loading','Загрузка…','Готовим лёд…',null,false);
  try{
    const delay=startedAt+2100-Date.now();
    if(delay>0)await new Promise(resolve=>setTimeout(resolve,delay));
    // Both UI levels use the server's straight-ice preset. Only timing and hints differ.
    round=await api('start',{mode:'easy'});
    startedAt=Date.now();
    if(round.stages.some(s=>Number(s.curl)!==0))throw new Error('Не удалось загрузить прямую дорожку');
    $('play').classList.toggle('easy',mode==='easy');
    $('mode').textContent=levels[mode]+' ▾';
    counter('bank',round.lifetime??0);
    $('lane').hidden=false;
    ready();
  }catch(error){
    feedback('Игра пока недоступна',error.message);
    action('error','Попробовать ещё раз','Проверь подключение','again');
  }
}
function charge(){
  strength=1-Math.abs(1-(elapsed/(mode==='easy'?stage.duration:1250-turn*112))%2);
  const pct=(strength*100).toFixed(2)+'%';
  $('fill').style.clipPath='inset(0 '+(100-strength*100)+'% 0 0 round 8px)';
  $('pin').style.left=pct;
  setText($('hint'),(mode==='easy'?'Зелёная зона · ':'Сила · ')+Math.round(strength*100)+' %');
}
function run(){
  if(frame || pane || document.hidden)return;
  if(['aim','power','slide','hit'].includes(phase))frame=requestAnimationFrame(tick);
}
function pause(){
  cancelAnimationFrame(frame);frame=0;lastTime=0;
}
document.addEventListener('visibilitychange',()=>document.hidden?pause():run());
function tick(now){
  frame=0;
  if(pane || document.hidden)return;
  if(lastTime)elapsed+=Math.min(70,now-lastTime);
  lastTime=now;
  if(phase==='aim'){
    direction=.30*Math.sin(elapsed*Math.PI/(mode==='easy'?1500:1040-turn*78));
    aimArrow();
  }else if(phase==='power')charge();
  else if(phase==='slide'){
    const t=Math.min(1,elapsed/flight);
    paintStone(t);
    if(t>=1)submit();
  }else if(phase==='hit' && elapsed>1570)ready();
  run();
}
$('reaim').onclick=()=>{if((phase==='power')&&!pane){pulse(); ready()}};
fire.onclick=()=>{
  if(pane||fire.disabled)return;
  pulse();
  if(phase==='end'||phase==='error'){begin();return}
  if(phase==='aim'){
    action('power','Бросить','','bolt');
    charge();
  }else if(phase==='power'){
    // Lock exactly the last displayed power and direction, including on slow devices.
    shot={id:round.id,turn,power:strength,dx:direction};
    flight=reduced.matches?730:850+strength*570;
    action('slide','Камень скользит…','Сила · '+Math.round(strength*100)+' %',null,false);
  }
};
function advice(){
  const {x}=position(shot.power,shot.dx);
  const distance=goal=>Math.hypot(x-width/2-goal.offset*scaleX,(shot.power-goal.aim)*scaleY);
  const goal=stage.gold&&distance(stage.gold)<distance(stage)?stage.gold:stage;
  const horizontal=(x-width/2-goal.offset*scaleX)/(scaleX*goal.radiusX);
  const vertical=.4*(shot.power-goal.aim)/goal.radiusY;
  if(Math.abs(vertical)>Math.abs(horizontal))return vertical>0?'Перелёт · бросай слабее':'Недолёт · добавь силы';
  return horizontal>0?'Правее цели · целься левее':'Левее цели · целься правее';
}
async function submit(){
  action('saving','Проверяем бросок…','Камень остановился',null,false);
  try{
    const reply=await api('throw',shot);
    const gain=reply.gain;
    results.push(gain);
    turn=reply.turn;
    progress();
    counter('points',reply.score);
    $('target').classList.remove('arrive');
    stone.style.opacity='.7';
    $('impact').style.display='block';
    feedback(gain===500?'Золото! +500':gain===100?'В яблочко! +100':gain?'+'+gain:'Мимо',
      gain===500?'Дальняя мишень':gain===100?'Точно в центр':gain?'Попадание':advice());
    if(gain>=100 && !reduced.matches&&!pane){
      $('fox').animate([{transform:'translateY(0)'},{transform:'translateY(-13px) rotate(5deg)'},{transform:'translateY(0)'}],{duration:390,easing:'ease-out'});
      const {x,y}=position(shot.power,shot.dx);
      for(let i=0;i<14;i++){
        const spark=document.createElement('i');
        spark.style.cssText='position:absolute;width:6px;height:6px;border-radius:50%;background:'+(i%2?'#fff':'#ffb520');
        move(spark,x-3,y-3);
        $('lane').append(spark);
        const radius=stoneSize*(1.15+.45*(i%2)),angle=i*2*Math.PI/14;
        const anim=spark.animate([{transform:'scale(1.3)',opacity:1},
          {transform:'translate('+radius*Math.cos(angle)+'px,'+radius*Math.sin(angle)+'px) scale(.5)',opacity:0}],
          {duration:620,easing:'ease-out'});
        anim.onfinish=()=>spark.remove();
      }
      pulse();
    }
    if(reply.finished){
      counter('bank',reply.lifetime);
      action('end','Ещё раунд','В рейтинге · '+fmt(reply.lifetime)+' очк.','again');
      $('earned').textContent='+'+fmt(reply.score)+' в рейтинг';
      $('roundNote').textContent=(reply.availableBonus?'Забери звёзды в «Событиях» · ':'')+'В центре '+reply.centers+' из '+results.length+'  ·  Всего очков '+fmt(reply.lifetime);
      $('history').replaceChildren(...results.map(value=>{
        const item=document.createElement('span');
        item.className=value===500?'bonus':value?'':'miss';
        item.textContent=value?'+'+value:'0';
        return item;
      }));
      openPane('summary');
    }else{
      action('hit','Следующий бросок…','Сила · '+Math.round(shot.power*100)+' %',null,false);
    }
  }catch(error){failure(error)}
}

$('mode').onclick=()=>openPane('modes');
for(const option of document.querySelectorAll('[data-level]'))option.onclick=()=>{
  const level=option.dataset.level;
  closePane();
  if(mode===level && stage && phase!=='end')return;
  mode=level;
  try{localStorage.setItem('curl-mode',mode)}catch{}
  begin();
};
const headings={modes:'Сложность',rules:'Как играть',leaders:'Рейтинг',profile:'Мой профиль',summary:'Раунд завершён',leave:'Выйти из раунда?'};
const stack=[];
function openPane(id){
  if(pane===id || phase==='saving')return;
  if(!pane && $('shade').hidden)panelSource=document.activeElement;
  else if(pane)stack.push(pane);
  pause();
  pane=id;
  const version=++panelVersion;
  $('play').inert=true;
  $('shade').hidden=false;
  for(const section of $('sheetBody').children)section.hidden=section.id!==id;
  $('sheetTitle').textContent=headings[id];
  $('sheetBody').scrollTop=0;
  $('resume').textContent=id==='summary'?'Ещё раунд':stack.length?'Назад':'Вернуться на лёд';
  $('close').focus({preventScroll:true});
  if(id==='modes')for(const el of document.querySelectorAll('[data-level]'))el.setAttribute('aria-pressed',String(el.dataset.level===mode));
  if(id==='profile'||id==='leaders')loadRanking(id,version);
}
function closePane(){
  if(stack.length){
    const id=stack.pop();
    pane='';
    openPane(id);
    return;
  }
  pane='';panelVersion++;
  $('shade').hidden=true;
  $('play').inert=false;
  panelSource?.focus({preventScroll:true});
  run();
}
function returnFromGame(){
  if(pane)closePane();
  else if(phase==='slide'||phase==='saving')return true;
  else if(results.length && phase!=='end'&&phase!=='error')openPane('leave');
  else return false;
  return true;
}
window.curlingBack=returnFromGame;
function exitGame(){location.href='exit'}
$('back').onclick=()=>{if(!returnFromGame())exitGame()};
$('quit').onclick=exitGame;
$('resume').onclick=()=>{const replay=pane==='summary';closePane();if(replay)begin()};
$('close').onclick=closePane;
$('shade').onclick=e=>{if(e.target===$('shade'))closePane()};
$('profileRanking').onclick=$('roundRanking').onclick=$('ranking').onclick=()=>openPane('leaders');
$('profileButton').onclick=()=>openPane('profile');
$('help').onclick=()=>openPane('rules');
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&pane){e.preventDefault();closePane()}});
function lineFor(player,hits){
  const line=document.createElement('div');
  line.className='line'+(player.you?' you':'')+(player.rank<=3?' top3':'');
  const rank=document.createElement('em'),name=document.createElement('span');
  const label=document.createElement('b'),detail=document.createElement('small'),score=document.createElement('strong');
  if(player.rank===1)line.classList.add('champion');
  rank.textContent=player.rank;
  label.textContent=player.you?'Вы':player.name;
  detail.textContent=hits?'Очки · '+fmt(player.score):'В центре · '+fmt(player.centers);
  score.textContent=fmt(hits?player.centers:player.score);
  name.append(label,detail);
  line.append(rank,name,score);
  return line;
}
async function loadRanking(id,version){
  $('myPlace').textContent=$('standing').textContent='Загрузка…';
  $('rankTabs').hidden=true;
  $('rankList').replaceChildren();
  $('myScore').textContent=$('bank').textContent;
  $('centers').textContent='—';
  $('note').textContent='';
  try{
    const result=await api('rank');
    if(version!==panelVersion)return;
    const own=result.leaders.find(p=>p.you);
    const rank=result.rank||own?.rank;
    const place=rank?'Место · '+fmt(rank):'Пока без места';
    if(id==='profile'){
      $('myPlace').textContent=place;
      if(own)$('myScore').textContent=fmt(own.score);
      $('centers').textContent=fmt(own?.centers??0);
      $('note').textContent='Учитываются только завершённые раунды.';
    }else{
      function draw(hits){
        const list=hits?result.centerLeaders:result.leaders;
        const pos=hits?result.centerRank:rank;
        $('byHits').setAttribute('aria-pressed',String(hits));
        $('byScore').setAttribute('aria-pressed',String(!hits));
        $('standing').textContent=(pos===1?'Вы на первом месте!':pos?'Моё место · '+fmt(pos):'Пока без места')+' · '+(hits?'Попадания в центр за всё время':'Очки за всё время');
        $('rankList').replaceChildren(...list.map(p=>lineFor(p,hits)));
        if(!list.length)$('rankList').textContent=hits?'Попади в центр и закончи раунд, чтобы войти в рейтинг.':'Закончи первый раунд.';
      }
      $('rankTabs').hidden=!result.centerLeaders;
      $('byHits').onclick=()=>draw(true);
      $('byScore').onclick=()=>draw(false);
      draw(!!result.centerLeaders);
    }
  }catch(error){
    if(version!==panelVersion)return;
    $('myPlace').textContent='Нет данных';
    $('note').textContent=$('standing').textContent=error.message;
  }
}
begin();
