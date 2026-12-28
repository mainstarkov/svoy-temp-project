function gameFrame(panel,title,url,back){
  panel.classList.add('game-stage');
  panel.innerHTML=`<iframe title="${title}" class="court" src="${esc(url)}" data-back="${back}"></iframe>`;
}
async function winterPage(root,route,loggedIn){
  root.innerHTML='<section class="trail"></section>';
  const panel=root.firstElementChild,owner=state.user?.id||'guest';
  const source=page()[1];
  if(route==='games')return gameFrame(panel,'Игры с Рико','/arcade.html?v=riko1537&owner='+encodeURIComponent(owner),source==='trail'?'trail':'activity');
  if(route==='slope'){
    const back=source==='games'&&page()[2]==='trail'?'games/trail':
      ['games','events','trail','ranking'].includes(source)?source:'activity';
    return gameFrame(panel,'Кёрлинг','/ice.html?v=ice2',back);
  }
  panel.textContent='Загружаем прогресс…';
  let stats;
  if(loggedIn)try{stats=await api('athlete/rewards')}catch{
    if(!panel.isConnected)return;
    panel.innerHTML='<p role="status">Не удалось загрузить прогресс.</p><button class="button primary">Повторить</button>';
    panel.querySelector('button').onclick=()=>winterPage(root,route,loggedIn);
    return;
  }
  if(!panel.isConnected)return;
  const count=Number(stats?.weeklyTrainings)||0,goal=Number(stats?.weeklyGoal)||3;
  if(route==='rewards'){
    panel.innerHTML=`<a href="#activity">‹ Активность</a><h1>Звёзды и задания</h1>
    <article class="gobi-rank">Прогресс недели<strong>${Number(stats.stars)||0} ★</strong>Звёзды за тренировки и события идут в общий рейтинг.</article>
    <article class="app-home-card grouped-home-links">
    ${homeLink(menuIcons['calendar-days'],'Путь недели',count+' из '+goal+' тренировок','#trail')}
    ${homeLink(menuIcons['clipboard-list'],'События','Задания на день, неделю и месяц','#events')}
    ${homeLink(workspaceIcons.profile,'Таблица лидеров','Рейтинг спортсменов','#ranking')}</article>`;
    return;
  }
  if(route==='ranking'){
    const leaders=Array.isArray(stats.leaders)?stats.leaders:[];
    panel.innerHTML=`<a href="#rewards">‹ Звёзды и задания</a><h1>Рейтинг спортсменов</h1>
    <article class="gobi-rank"><strong>${Number(stats.stars)||0} ★</strong> ${stats.rank?'Ваше место · '+Number(stats.rank):'Звёзды за занятия и задания'}</article>
    ${leaders.map(p=>`<div class="snow-row" ${p.you?'aria-current="true"':''}>${Number(p.rank)}. ${p.you?'Вы':'Спортсмен'} <b>${Number(p.stars)} ★</b></div>`).join('') || '<p>Рейтинг пока пуст.</p>'}
    <a class="button" href="#slope/ranking">Кёрлинг и рейтинг игры</a>`;
    return;
  }
  const q=new URLSearchParams({owner,done:count,stars:Number(stats?.stars)||0});
  if(stats?.eventDate)for(const [key,val] of Object.entries({date:stats.eventDate,rounds:stats.todayRounds,centers:stats.todayCenters,month:stats.monthTrainings,claims:JSON.stringify(stats.claimed||{}),best:stats.curlingBest??-1,chest:!!stats.chestEarned}))q.set(key,val);
  if(route==='events')q.set('events','1');
  q.set('view','web35');
  gameFrame(panel,'Путь недели','/alpine.html?'+q,!loggedIn?'/':source==='activity'?'activity':'rewards');
  panel.classList.add('week-stage');
  const frame=panel.querySelector('iframe');
  frame.dataset.date=stats?.eventDate||'';
}
window.addEventListener('message',async event=>{
  const frame=document.querySelector('.trail iframe');
  if(!frame || event.origin!==location.origin || event.source!==frame.contentWindow || typeof event.data!=='string')return;
  const msg=event.data;
  if(msg==='alpine:exit'&&frame.dataset.back){location.href=frame.dataset.back==='/'?'/':'#'+frame.dataset.back;return}
  if(!state.user && msg.startsWith('alpine:')){location.href='/auth/start';return}
  if(msg==='alpine:games')location.hash='games/trail';
  if(msg==='alpine:play')location.hash='slope/'+(page()[0]==='games'&&page()[1]==='trail'?'games/trail':page()[0]);
  if(msg==='alpine:training')location.hash='catalog';
  if(msg==='alpine:ranking')location.hash='ranking';
  if(/^alpine:claim-(round|centers|month|chest|game)$/.test(msg)&&frame.dataset.date){
    const kind=msg.slice('alpine:claim-'.length);
    try{
      const updated=await api('athlete/rewards/claim',{kind,date:frame.dataset.date});
      if(frame.isConnected)frame.contentWindow.claimResult(kind,updated.stars);
    }catch(error){
      if(frame.isConnected)frame.contentWindow.claimResult(kind,null,error.message);
    }
  }
});
