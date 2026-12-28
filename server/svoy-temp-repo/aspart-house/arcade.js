'use strict';
const $=id=>document.getElementById(id),games=[
 ['Турбо','Снежное ралли','Обгони 8 машин','Уходи от погони на оранжевой машине. Нажимай слева или справа, чтобы менять полосу. Обгон засчитывается, когда машина полностью позади.',8],
 ['Башня','Лисья башня','Запрыгни на 6 коробок','Прыгай, когда коробка приблизится к лисёнку. Коробка остановится под лапами. Старайся ставить её по центру башни.\nПодарок +10 ❄ · Золото +5 ★\nАлмаз +50 ❄',6],
 ['Крылья','Снегирь','Пролети 5 ворот','Касайся экрана, чтобы взмахнуть крыльями. Собирай звёзды. Щит на 18-х воротах спасает от одного удара за минуту. Следующий — через 25 ворот после потери.',5],
 ['Кёрлинг','Кёрлинг']
];
const key='tempo.arcade.1.'+new URLSearchParams(location.search).get('owner'),coin='<i class="coin">★</i>';
let data=JSON.parse(localStorage.getItem(key)||'{"coins":0}'),day,featured;
const atlas=new Image(),back=new Image();atlas.src='arcade-sprites.png';back.src='winter-valley.webp';
const mark=new Path2D('M132,28 C142,28 150,36 150,45 C150,55 142,63 132,63 C122,63 115,55 115,45 C115,36 122,28 132,28 Z M42,93 C50,73 65,58 83,58 C103,55 118,68 133,76 C144,82 153,79 165,70 C158,92 147,100 132,100 C114,101 100,89 86,81 C72,73 59,79 42,93 Z M24,160 C39,137 54,117 72,105 C90,94 104,95 119,103 C137,113 141,129 130,147 C128,129 118,118 105,117 C88,116 71,135 53,160 Z');
let c,kind=-1,state='menu',frame,t,last,points,x,y,velocity,lane,things,delay,side,lift;
const field=$('field'),W=360,H=540;
function box(x,y,w,h,r,color){c.fillStyle=color;c.beginPath();c.roundRect(x,y,w,h,r);c.fill()}
function dot(x,y,r,color){c.fillStyle=color;c.beginPath();c.arc(x,y,r,0,Math.PI*2);c.fill()}
// Source rectangles and anchors keep feet, chest and axles stable across poses.
function car(cx,cy,player,variant=0,tilt=0){
 c.save();c.translate(cx,cy);c.rotate(tilt);
 box(-23,-39,46,89,13,'#09183066');
 const sx=player?89:variant?904:492;
 c.drawImage(atlas,sx,780,270,474,-27,-46,54,92);
 if(player){c.translate(-11,-4);c.scale(.115,.115);c.fillStyle='#132754';c.fill(mark)}
 c.restore()
}
const raceY=370, introTime=3.1;
let roadOffset,crash,siren,audio,master;
const clamp01=v=>Math.max(0,Math.min(1,v));
function smooth(v){v=clamp01(v);return v*v*(3-2*v)}
// Bundle samples locally: Android WebView blocks network and file fetches.
let decoding,voices=[],soundGeneration=0;
function loadRaceSounds(){
 if(decoding)return decoding;
 decoding=Promise.all(Object.entries(raceSamples).map(async ([name,encoded])=>{
  const bytes=Uint8Array.from(atob(encoded),ch=>ch.charCodeAt(0));
  const buffer=await audio.decodeAudioData(bytes.buffer);
  return [name,buffer]
 })).then(entries=>Object.fromEntries(entries));
 return decoding
}
function playSample(buffer,level,offset=0){
 if(offset>=buffer.duration)return;
 const source=audio.createBufferSource(),gain=audio.createGain();
 source.buffer=buffer;
 gain.gain.value=level;source.connect(gain);gain.connect(master);
 source.start(0,offset);voices.push(source);
 source.onended=()=>{source.disconnect();gain.disconnect();voices=voices.filter(v=>v!==source)};
 return {source,gain}
}
let buffers;
function mixRace(){

 if(crash){playImpact(t-crash.time);return}

 if(t<introTime)siren=playSample(buffers.siren,0,t);
}
function startSound(){
 if(kind!==0)return;
 const generation=++soundGeneration;
 try{
  if(!audio){
   audio=new AudioContext();master=audio.createGain();master.gain.value=0;
   const limiter=audio.createDynamicsCompressor();
   limiter.threshold.value=-10;limiter.ratio.value=5;limiter.attack.value=.004;
   master.connect(limiter);limiter.connect(audio.destination)
  }
  Promise.all([audio.resume(),loadRaceSounds()]).then(([,bank])=>{
   if(generation!==soundGeneration||state!=='run'||kind!==0)return;
   buffers=bank;mixRace();master.gain.setTargetAtTime(.85,audio.currentTime,.018)
  }).catch(()=>{if(generation===soundGeneration){decoding=null}})
 }catch(e){decoding=null}
}
function hush(){
 soundGeneration++;
 if(!master)return;
 master.gain.setTargetAtTime(0,audio.currentTime,.008);
 for(const source of voices)source.stop(audio.currentTime+.04);
 voices=[];siren=null
}
window.addEventListener('pagehide',hush);
function patrolSound(distance){
 if(!siren||state!=='run')return;
 const fade=crash?1-smooth((t-crash.time-2.20)/.42):1;
 siren.gain.gain.setTargetAtTime(.42*distance*fade,audio.currentTime,.065)
}
function playImpact(age){
 playSample(buffers.skid,.51,age);
 siren=playSample(buffers.siren,0,3.55+age)
}
function impact(){
 if(!buffers)return;
 playImpact(0)
}
function raceStep(dt){
 if(crash){
  const age=t-crash.time;
  roadOffset=(roadOffset+dt*320*Math.max(0,1-age/.65))%70;
  for(const a of things)a.y+=dt*(a.y>raceY?260:-195);
  if(age>=2.65)end('Патруль догнал тебя');
  return
 }
 if(t<introTime){
  roadOffset=(roadOffset+dt*(140+188*smooth((t-1.3)/1.7)))%70;
  delay=.1;return
 }
 x+=(80+lane*100-x)*(1-Math.exp(-16*dt));
 const speed=Math.min(350,158+points*8);
 roadOffset=(roadOffset+(speed+170)*dt)%70;
 if(delay<=0){things.push({x:80+100*Math.floor(Math.random()*3),y:-50,variant:Math.floor(Math.random()*2)});delay=242/speed}
 for(const a of things){
  a.y+=speed*dt;
  if(Math.abs(a.y-raceY)<86&&Math.abs(a.x-x)<46){
   crash={time:t,dir:x===a.x?(x>180?-1:1):Math.sign(x-a.x),hitY:(a.y+raceY)/2};
   impact();return
  }
  if(a.y>raceY+92&&!a.pass){points++;a.pass=true}
 }
 things=things.filter(a=>a.y<610)
}
function drawChase(){
 const age=crash?t-crash.time:0;
 const escape=smooth((t-1.4)/1.7),catchup=smooth((age-.5)/1.38);
 const py=crash?640-171*catchup:610-193*smooth(t/1.26)+223*escape;
 const px=crash?180+(x-180)*catchup:180+23*Math.sin(t*2)*(1-escape);
 const dist=clamp01((600-py)/165);
 patrolSound(dist);
 const shake=crash&&!reduced.matches?5*(1-smooth(age/.36)):0;
 c.save();c.translate(Math.sin(age*107)*shake,Math.cos(age*83)*shake);
 box(-8,-8,W+16,H+16,0,'#1d314e');box(33,-8,294,H+16,0,'#394e6d');
 for(const a of [130,230])for(let i=-1;i<10;i++)box(a-2,i*70+roadOffset,4,34,2,'#d7eaff');
 for(const a of [26,326])for(let i=-1;i<10;i++)box(a,i*70+roadOffset,8,33,2,'#ff7754');
 for(const a of things)car(a.x,a.y,false,a.variant);
 if(py<605){
  for(const dir of [-1,1]){
   const glow=c.createRadialGradient(px+dir*22,py,0,px+dir*22,py,125);
   const pulse=reduced.matches?.35:.36+.25*dir*Math.sin(t*7);
   glow.addColorStop(0,dir<0?'rgba(40,132,255,'+pulse+')':'rgba(255,45,57,'+pulse+')');
   glow.addColorStop(1,'transparent');c.fillStyle=glow;c.fillRect(0,0,W,H)
  }
  patrol(px,py)
 }
 if(crash){
  const turn=1-Math.pow(1-clamp01(age/.76),3);
  const cx=x+crash.dir*19*turn;
  for(const dir of [-1,1]){
   c.beginPath();c.moveTo(x+dir*14,402);c.quadraticCurveTo(x+dir*14,392,cx+dir*14,392-35*turn);
   c.strokeStyle='#131b2f99';c.lineWidth=5;c.stroke()
  }
  car(cx,raceY-20*turn,true,0,crash.dir*1.35*turn);
  if(age<.55)for(let k=0;k<16;k++){
   const r=age*(90+k%5*35);
   dot(x+Math.cos(k*2.4)*r,crash.hitY+Math.sin(k*2.4)*r+age*age*100,2.7*(1-age/.55),k%2?'#ff9023':'#fff3ba')
  }
  if(age<1.6)for(let k=0;k<8;k++){
   const life=(age+k*.09)%1;
   dot(cx+Math.sin(k*3)*20,340-66*life,7+14*life,'rgba(215,228,244,'+(.22*(1-life))+')')
  }
 }else car(x,280+90*escape,true,0,(80+lane*100-x)*.0018);
 c.restore();
 const locked=!!crash||t<introTime;
 for(const b of $('controls').children)if(b.disabled!==locked)b.disabled=locked;
 if(crash)badge(86,82,188,age<1.82?'Занос!':'Патруль догнал','#962833');
 else if(t<introTime+.62)badge(86,82,188,t<1.4?'Погоня!':t<introTime?'Отрываемся…':'Вперёд!',t<1.4?'#962833':'#10305c')
}
function patrol(px,py){
 c.save();c.translate(px,py);c.rotate((x-px)*.002);
 car(0,0,false);
 box(-12,-5,24,21,3,'#f4f9ff');
 c.fillStyle='#132550';c.textAlign='center';c.font='bold 6px system-ui';c.fillText('ДПС',0,11);
 box(-20,-6,40,9,3,'#142d50');
 const flash=reduced.matches?0:Math.sin(t*7);
 for(const dir of [-1,1]){
  const hue=dir<0?'#229cff':'#ff343e';
  c.shadowColor=hue;c.shadowBlur=18+dir*flash*12;
  box(dir*10-8,-5,16,7,2,hue);
  c.globalAlpha=.5+.4*dir*flash;box(dir*10-6,-4,12,4,2,'white');c.globalAlpha=1
 }
 c.restore()
}
function bird(cx,cy,time,speed=0){
 const pose=[0,1,2,1][Math.floor(time*12)%4];
 const [sx,sy,w,h,ax,ay]=[[20,411,348,324,235,237],[436,518,390,198,256,98],[855,510,382,256,238,83]][pose];
 c.save();c.translate(cx,cy);c.rotate(Math.max(-.4,Math.min(.57,speed*.0017)));
 c.scale(.16,.16);c.drawImage(atlas,sx,sy,w,h,-ax,-ay,w,h);c.restore()
}
const sheet=new Image();sheet.src='tower.png';
const frames=[[5,63,291,380],[315,120,316,320],[634,78,295,361],[934,22,313,372],
 [2,471,296,293],[312,490,300,340],[630,523,299,345],[943,565,310,305]];
function cub(cx,feet,pose,facing,width){
 const [sx,sy,w,h]=frames[pose];
 c.save();c.translate(cx,feet);c.scale(facing*width/300,width/300);
 c.drawImage(sheet,sx,sy,w,h,-w/2,-h,w,h);c.restore()
}
function crate(x,y,type=0){
 const top=type===1?950:973;
 c.drawImage(sheet,[3,316,628,941][type],top,309,1162-top,x-49,y+(top-973)*.21,98,40+(973-top)*.21);
 c.save();c.translate(x-10,y+11);c.scale(.11,.11);c.fillStyle=type===1?'white':'#132445';c.fill(mark);c.restore()
}
function badge(x,y,w,str,color='#112949ed'){
 box(x,y,w,28,12,color);c.fillStyle='white';c.font='bold 14px system-ui';c.textAlign='center';c.fillText(str,x+w/2,y+19,w-8)
}
const goals=[[10,5],[20,10],[50,40],[100,100]];
function target(n){
 return goals.find(([count])=>count>n)||[100*(1+Math.floor(n/100)),100]
}
let stack,shield,spawn,nextShield,notice,until,earned,landing;
data.purses??=[{snow:0,stars:0},{snow:0,stars:0},{snow:0,stars:0}];
function award(snow,stars){
 const purse=data.purses[kind];
 purse.snow+=snow;purse.stars+=stars;earned.snow+=snow;earned.stars+=stars;
 notice=[snow?'+'+snow+' ❄':'',stars?'+'+stars+' ★':''].filter(Boolean).join('  ');
 until=t+1.1;save()
}
function landed(type,center){
 stack.unshift({type,x:center});stack.length=4;landing=t;
 const [goal,bonus]=target(points-1);
 const flakes=(type===1?10:type===3?50:0)+(points===goal?bonus:0);
 if(flakes||type===2)award(flakes,type===2?5:0)
}
function special(n){
 if(n%31===0)return 3;
 if(n%17===0)return 2;
 return n%7===0?1:0
}
function pickup(a){
 const blue=a.item==='shield';
 dot(a.x,a.y,16,'#ffffffaa');dot(a.x,a.y,13,blue?'#1666dc':'#f29a07');
 c.fillStyle='white';
 if(blue){c.save();c.translate(a.x,a.y);c.fill(new Path2D('M0 -9 L8 -6 Q8 5 0 10 Q-8 5 -8 -6Z'));c.restore()}
 else{c.font='bold 20px system-ui';c.textAlign='center';c.fillText('★',a.x,a.y+7)}
}
function picture(canvas,i,hero=false){
 c=canvas.getContext('2d');c.save();c.scale(canvas.width/140,canvas.height/140);
 if(!hero){const g=c.createLinearGradient(0,0,140,140);g.addColorStop(0,['#97e3ff','#ffe8be','#c8bcff','#c6f8ff'][i]);g.addColorStop(1,['#4482eb','#ff9943','#7858d2','#54a2ed'][i]);box(0,0,140,140,0,g)}
 for(let j=0;j<10;j++)dot(j*41%138,j*j*23%139,2,'#ffffffaa');
 if(i===0){c.translate(70,70);c.rotate(.32);c.scale(1.28,1.28);car(0,0,true)}
 if(i===1){crate(70,111);cub(70,113,0,1,86)}
 if(i===2){c.translate(88,93);c.scale(2,2);bird(0,0,0)}
 if(i===3){for(const [r,col] of [[56,'#ec4341'],[43,'white'],[33,'#1761b9'],[19,'white'],[10,'#ff8728']])dot(68,67,r,col);dot(96,99,26,'#1c3556');dot(96,95,24,'#edfaff');dot(96,95,15,'#ff7024');box(83,89,26,8,4,'#ffad45')}
 c.restore()
}
function resetDay(){
 day=Math.floor((Date.now()+10800000)/86400000);featured=day%3;
 if(data.day!==day)Object.assign(data,{day,best:[0,0,0],claimed:[false,false,false]})
}
function save(){localStorage.setItem(key,JSON.stringify(data))}
const hero=$('hero'),pages=$('pages'),reduced=matchMedia('(prefers-reduced-motion: reduce)');
let slide=0,rotation,holding=false;
function autoSlide(){
 clearTimeout(rotation);
 if(state!=='menu'||document.hidden||holding||reduced.matches)return;
 rotation=setTimeout(()=>{if(state==='menu'&&!hero.querySelector(':focus-visible'))showSlide((slide+1)%games.length);autoSlide()},6000)
}
function showSlide(n){
 hero.scrollTo({left:hero.clientWidth*n,behavior:reduced.matches?'instant':'smooth'})
}
function highlight(){
 if(!hero.clientWidth)return;
 slide=Math.round(hero.scrollLeft/hero.clientWidth);
 Array.from(pages.children).forEach((b,i)=>b.setAttribute('aria-current',String(i===slide)));
 autoSlide()
}
hero.onscroll=highlight;
hero.onpointerdown=()=>{holding=true;clearTimeout(rotation)};
hero.onpointerup=hero.onpointercancel=()=>{holding=false;autoSlide()};
function banners(){
 hero.replaceChildren();pages.replaceChildren();
 const colors=['#295798','#913a24','#2261c4','#156975'];
 [featured,(featured+1)%3,(featured+2)%3,3].forEach((i,n)=>{
  const game=games[i],card=document.createElement('article');
  card.style.background='linear-gradient(115deg,#11234a,'+colors[i]+')';
  card.innerHTML='<canvas width="420" height="420"></canvas><small>'+(n===0?'ИГРА ДНЯ':'МИНИ-ИГРА')+'</small><h2>'+game[1]+'</h2><p>'+(game[2]?game[2]+' за раунд':'Попади в центр мишени')+'</p><button class="cta">Играть</button>';
  card.lastChild.onclick=()=>openGame(i);
  hero.append(card);picture(card.firstChild,i,true);
  const tab=document.createElement('button');tab.setAttribute('aria-label',game[1]);tab.onclick=()=>showSlide(n);pages.append(tab)
 });
 hero.scrollLeft=slide*hero.clientWidth;highlight()
}
function menu(){
 hush();
 cancelAnimationFrame(frame);kind=-1;state='menu';resetDay();
 $('lobby').hidden=false;$('play').hidden=true;
 $('wallet').innerHTML=data.coins+' '+coin;
 banners();
 $('tiles').replaceChildren();$('tasks').replaceChildren();
 games.forEach(([label,title],i)=>{
  let b=document.createElement('button');b.innerHTML='<canvas width="280" height="280"></canvas>'+label;b.onclick=()=>openGame(i);$('tiles').append(b);picture(b.firstChild,i)
 });
 for(let i of [featured,(featured+1)%3,(featured+2)%3]){
  let [label,title,goal,,target]=games[i],done=data.claimed[i],ready=data.best[i]>=target,reward=i===featured?10:5;
  let row=document.createElement('div');row.className='task';
  row.innerHTML='<div><b>'+goal+'</b><p>'+label+' · '+Math.min(target,data.best[i])+' из '+target+' за раунд</p></div><button class="reward '+(done?'claimed':ready?'ready':'')+'">'+(done?'Получено':(ready?'Забрать ':'+')+reward+' '+coin)+'</button>';
  const b=row.lastChild;b.disabled=done;b.onclick=()=>{
   if(!ready)return openGame(i);
   const old=day;resetDay();if(day===old&&!data.claimed[i]){data.coins+=reward;data.claimed[i]=true;save()}menu()
  };
  const bar=document.createElement('div');bar.className='track';bar.innerHTML='<i style="width:'+Math.min(100,data.best[i]*100/target)+'%"></i>';
  $('tasks').append(row,bar)
 }
}
function clock(){
 const left=86400-Math.floor(Date.now()/1000+10800)%86400;
 $('timer').textContent='До смены · '+[Math.floor(left/3600),Math.floor(left/60)%60,left%60].map(x=>String(x).padStart(2,'0')).join(':');
 if(state==='menu'&&day!==Math.floor((Date.now()+10800000)/86400000))menu()
}
function dialog(mode,title,desc,start){
 hush();state=mode;cancelAnimationFrame(frame);$('title').textContent=title;$('desc').textContent=desc;$('start').textContent=start;$('overlay').hidden=false
}
function openGame(i){
 if(i===3){parent.postMessage('alpine:play',location.origin);return}
 kind=i;$('lobby').hidden=true;$('play').hidden=false;$('name').textContent=games[i][1];
 $('controls').replaceChildren();
 for(const label of i===0?['← Влево','Вправо →']:[i===1?'Прыгнуть':'Взмах']){
  const b=document.createElement('button');b.className='cta';b.textContent=label;b.onclick=()=>input(label.startsWith('←')?-1:1);$('controls').append(b)
 }
 init();dialog('intro',games[i][1],games[i][3],'Начать')
}
function init(){
 stack=Array.from({length:4},()=>({x:180,type:0}));nextShield=18;shield=spawn=until=0;landing=-1;earned={snow:0,stars:0};
 crash=null;roadOffset=0;
 t=0;points=0;x=180;lane=1;y=kind===1?396:260;velocity=0;things=[];delay=.45;side=1;lift=0;
 field.width=720;field.height=1080;c=field.getContext('2d');c.scale(2,2);draw()
}
function input(dir){
 if(state!=='run')return;
 if(kind===0&&!crash&&t>=introTime)lane=Math.min(2,Math.max(0,lane+dir));
 if(kind===1&&y===396)velocity=-405;
 if(kind===2)velocity=-218
}
field.onpointerdown=e=>{
 const rect=field.getBoundingClientRect();
 input(e.clientX<rect.left+rect.width/2?-1:1);
};
function pause(){if(state==='run')dialog('pause','Пауза','Результат · '+points,'Продолжить')}
window.arcadeBack=()=>{if(kind<0)return false;if(state==='run')pause();else menu();return true};
$('leave').onclick=window.arcadeBack;$('quit').onclick=menu;
$('return').onclick=()=>parent.postMessage('alpine:exit',location.origin);
document.addEventListener('keydown',e=>{
 if(e.altKey||e.ctrlKey||e.metaKey||e.repeat)return;
 if(e.key==='Escape'){
  if(!window.arcadeBack())$('return').click();
  return;
 }
 if(state!=='run')return;
 if(kind===0&&(e.key==='ArrowLeft'||e.key==='ArrowRight')){
  e.preventDefault();input(e.key==='ArrowLeft'?-1:1);
 }else if(kind!==0&&(e.code==='Space'||e.key==='ArrowUp')){
  e.preventDefault();input(1);
 }
});
document.onvisibilitychange=()=>{if(document.hidden)pause();autoSlide()};
$('start').onclick=()=>{
 if(state!=='pause')init();
 startSound();
 $('overlay').hidden=true;state='run';last=performance.now();frame=requestAnimationFrame(loop)
};
function end(reason){
 resetDay();data.best[kind]=Math.max(data.best[kind],points);save();
 const gained=kind===1?'За раунд  '+earned.snow+' ❄   '+earned.stars+' ★\n':kind===2?'За раунд  '+earned.stars+' ★\n':'';
 dialog('end','Результат · '+points,(reason?reason+'\n':'')+gained+'Рекорд дня · '+data.best[kind]+'\n'+(data.claimed[kind]?'Награда дня получена':data.best[kind]>=games[kind][4]?'Забери монеты в испытаниях':games[kind][2]+' за раунд'),'Ещё раз')
}
function gateItem(){
 spawn++;
 if(shield>0||spawn<nextShield)return 'star';
 nextShield=spawn+25;
 return 'shield'
}
function loseShield(){
 shield=0;
 // Include gates already on screen when counting down to the next pickup.
 nextShield=points+25
}
function step(dt){
 t+=dt;delay-=dt;
 if(kind===0){
  raceStep(dt)
 }else if(kind===1){
  lift=Math.max(0,lift-dt*210);
  if(delay<=0&&!things.length)things.push({x:180+side*240,type:special(points+1)});
  const old=y;velocity+=970*dt;y+=velocity*dt;
  if(y>=396){y=396;velocity=0}
  if(things.length){
   const b=things[0],start=b.x;
   b.x-=side*Math.min(292,164+points*8)*dt;
   if(old<=357&&y>=357&&velocity>0){
    // Interpolate at foot contact so frame timing cannot shift the box.
    const center=start+(b.x-start)*(357-old)/(y-old);
    if(Math.abs(center-180)<=39){
     if(Math.abs(center-stack[0].x)>49)return end('Коробка потеряла опору');
     points++;landed(b.type,center);y=396;velocity=0;lift=39;things=[];side*=-1;delay=.32;
     if(Math.abs(center-180)<5&&t>=until){notice='Точно в центр!';until=t+.65}
     return
    }
    if(Math.abs(center-180)<=61)return end('Лапы соскользнули с края')
   }
   if((y>357&&Math.abs(b.x-180)<61)||side*(b.x-180)<-62)return end('Попробуй изменить момент прыжка')
  }
 }else{
  if(shield>0&&(shield-=dt)<=0)loseShield();
  velocity+=590*dt;y+=velocity*dt;
  if(y<16||y>523)return end();
  if(delay<=0){things.push({x:396,item:gateItem(),y:140+Math.random()*245,gap:Math.max(75,109-points*2)});delay=1.86}
  for(const a of things){
   a.x-=Math.min(190,115+points*4)*dt;
   if(a.item&&Math.hypot(a.x-84,a.y-y)<31){
    if(a.item==='shield'){shield=60;notice='Щит на минуту';until=t+1}
    else award(0,1);
    a.item=null
   }
   if(!a.safe&&Math.abs(a.x-84)<37&&Math.abs(a.y-y)>a.gap-15){
    if(!shield)return end();
    loseShield();a.safe=true;a.item=null;notice='Щит спас от удара';until=t+1;
    y=a.y;velocity=0
   }
   if(a.x<45&&!a.pass){a.pass=true;points++}
  }
  things=things.filter(a=>a.x>-40)
 }
}
function draw(){
 $('score').textContent=points>=games[kind][4]?points+' ✓':points+' / '+games[kind][4];
 if(kind!==0)c.drawImage(back,0,0,W,H);
 if(kind===0){
  drawChase()
 }else if(kind===1){
  for(let i=0;i<4;i++)crate(stack[i].x,396+i*39-lift,stack[i].type);
  if(things.length)crate(things[0].x,357,things[0].type);
  const pose=y===396?(t-landing<.13?7:t-landing<.25?1:things.length?1:0):
    velocity< -290?2:velocity< -65?3:velocity<75?4:velocity<245?5:6;
  const [next,reward]=target(points);
  badge(12,12,147,points+' / '+next+'   +'+reward+' ❄');
  badge(201,12,147,data.purses[1].snow+' ❄   '+data.purses[1].stars+' ★');
  if(t<until)badge(120,196,120,notice,'#046954');
  c.save();c.translate(180,396-lift);c.scale(1,.17);dot(0,0,Math.max(14,32-(396-y)*.18),'#50230744');c.restore();
  const facing=t-landing<.21?-side:side;
  cub(180-10*facing,y-lift+2,pose,facing,91)
 }else{
  for(const a of things)for(const dir of [-1,1]){
    let edge=a.y+dir*a.gap;
    box(a.x-20,dir<0?0:edge,40,dir<0?edge:H-edge,8,'#234987');box(a.x-15,dir<0?0:edge,11,dir<0?edge:H-edge,5,'#3979ba');
    box(a.x-25,edge-8,50,16,6,'#1f9aad');box(a.x-26,edge-10,52,7,4,'#fff')
  }
  for(const a of things)if(a.item)pickup(a);
  badge(12,12,95,data.purses[2].stars+' ★');
  if(shield>0){
   badge(236,12,112,'Щит · '+Math.ceil(shield)+' с','#1859ac');
   if(shield>5||Math.sin(t*16)>0){
    dot(84,y,35,'#38c8ff55');c.strokeStyle='#087fe1';c.lineWidth=2;c.stroke()
   }
  }
  if(t<until)badge(102,54,156,notice);
  bird(84,y,Math.max(0,(velocity+218)/590),velocity)
 }
}
function loop(now){
 if(state!=='run')return;
 let dt=Math.min(.06,(now-last)/1000);last=now;
 while(dt>0&&state==='run'){let part=Math.min(dt,1/120);step(part);dt-=part}
 draw();if(state==='run')frame=requestAnimationFrame(loop)
}
Promise.all([sheet.decode(),atlas.decode(),back.decode()]).then(()=>{
 $('problem').hidden=true;menu();clock();setInterval(clock,1000)
}).catch(()=>{
 $('problem').textContent='Не удалось загрузить игры. ';
 const retry=document.createElement('button');retry.textContent='Повторить';retry.onclick=()=>location.reload();
 $('problem').append(retry)
});
